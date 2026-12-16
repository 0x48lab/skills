package com.hacklab.minecraft.skills.skill

import com.hacklab.minecraft.skills.Skills
import com.hacklab.minecraft.skills.i18n.Language
import com.hacklab.minecraft.skills.i18n.MessageKey
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * スキルの書 (Skill Book).
 *
 * One book = one skill + a target value. Using it raises that skill to the target,
 * respecting the total skill cap via [SkillRaiseCalculator] (same rule as natural gain).
 *
 * Identified only by PDC (skills:skillbook / skills:skillbook_skill / skills:skillbook_target).
 * Use is two-step: first right-click shows a confirmation, a second right-click with the
 * same kind of book within [CONFIRM_WINDOW_MS] applies it and consumes one book.
 */
class SkillBookManager(private val plugin: Skills) {
    private val skillBookKey = NamespacedKey(plugin, "skillbook")
    private val skillBookSkillKey = NamespacedKey(plugin, "skillbook_skill")
    private val skillBookTargetKey = NamespacedKey(plugin, "skillbook_target")

    private data class PendingUse(
        val skill: SkillType,
        val target: Double,
        val plan: SkillRaisePlan,
        val createdAt: Long
    )

    private val pending = ConcurrentHashMap<UUID, PendingUse>()

    // ==================== Item ====================

    fun createSkillBook(skill: SkillType, target: Double, lang: Language): ItemStack {
        val book = ItemStack(MATERIAL)
        val meta = book.itemMeta ?: return book
        val targetText = formatValue(target)

        meta.displayName(
            plugin.messageManager.getComponent(
                MessageKey.SKILLBOOK_ITEM_NAME, lang,
                "skill" to skill.displayName, "target" to targetText
            ).decoration(TextDecoration.ITALIC, false)
        )
        meta.lore(
            listOf(
                MessageKey.SKILLBOOK_ITEM_LORE_1,
                MessageKey.SKILLBOOK_ITEM_LORE_2,
                MessageKey.SKILLBOOK_ITEM_LORE_3
            ).map { key ->
                plugin.messageManager.getComponent(
                    key, lang,
                    "skill" to skill.displayName, "target" to targetText,
                    "cap" to formatValue(SkillType.TOTAL_SKILL_CAP)
                ).decoration(TextDecoration.ITALIC, false)
            }
        )

        val pdc = meta.persistentDataContainer
        pdc.set(skillBookKey, PersistentDataType.BYTE, 1)
        pdc.set(skillBookSkillKey, PersistentDataType.STRING, skill.name)
        pdc.set(skillBookTargetKey, PersistentDataType.DOUBLE, target)

        book.itemMeta = meta
        return book
    }

    fun isSkillBook(item: ItemStack?): Boolean {
        if (item == null || item.type != MATERIAL) return false
        return item.itemMeta?.persistentDataContainer?.has(skillBookKey, PersistentDataType.BYTE) == true
    }

    /** Skill stored on the book, or null if missing/unknown. */
    fun getSkill(item: ItemStack): SkillType? {
        if (!isSkillBook(item)) return null
        val name = item.itemMeta?.persistentDataContainer
            ?.get(skillBookSkillKey, PersistentDataType.STRING) ?: return null
        return SkillType.entries.find { it.name == name }
    }

    /** Target value stored on the book, or null if missing/out of range. */
    fun getTarget(item: ItemStack): Double? {
        if (!isSkillBook(item)) return null
        val value = item.itemMeta?.persistentDataContainer
            ?.get(skillBookTargetKey, PersistentDataType.DOUBLE) ?: return null
        return value.takeIf { it > 0.0 && it <= SkillType.MAX_SKILL_VALUE }
    }

    // ==================== Use ====================

    /**
     * Handle a right-click with a skill book in the main hand.
     * The caller is responsible for cancelling the interact event.
     */
    fun handleUse(player: Player, item: ItemStack) {
        val skill = getSkill(item)
        val target = getTarget(item)
        if (skill == null || target == null) {
            plugin.messageSender.send(player, MessageKey.SKILLBOOK_INVALID)
            return
        }

        val data = plugin.playerDataManager.getPlayerData(player)
        val plan = SkillRaiseCalculator.plan(data, skill, target)
        val now = System.currentTimeMillis()

        when (plan.status) {
            SkillRaisePlan.Status.ALREADY_AT_TARGET -> {
                pending.remove(player.uniqueId)
                plugin.messageSender.send(
                    player, MessageKey.SKILLBOOK_ALREADY_AT_TARGET,
                    "skill" to skill.displayName,
                    "current" to formatValue(plan.currentValue),
                    "target" to formatValue(plan.targetValue)
                )
                return
            }
            SkillRaisePlan.Status.BLOCKED_BY_CAP -> {
                pending.remove(player.uniqueId)
                plugin.messageSender.send(
                    player, MessageKey.SKILLBOOK_CAP_BLOCKED,
                    "skill" to skill.displayName,
                    "cap" to formatValue(SkillType.TOTAL_SKILL_CAP)
                )
                return
            }
            else -> Unit
        }

        val previous = pending[player.uniqueId]
            ?.takeIf { it.skill == skill && it.target == target }
        val elapsed = previous?.let { now - it.createdAt } ?: Long.MAX_VALUE

        // Ignore a duplicate event fired by the same physical click
        if (elapsed < MIN_CONFIRM_INTERVAL_MS) return

        val isConfirmation = previous != null &&
            elapsed <= CONFIRM_WINDOW_MS &&
            previous.plan == plan

        if (!isConfirmation) {
            // First click, expired, different book, or the situation changed since the
            // confirmation was shown: (re)show the confirmation instead of applying.
            pending[player.uniqueId] = PendingUse(skill, target, plan, now)
            sendConfirmation(player, plan)
            return
        }

        pending.remove(player.uniqueId)
        consumeOne(player, item)
        SkillRaiseCalculator.apply(data, plan)
        data.updateMaxStats()

        plan.decreases.forEach { (type, amount) ->
            plugin.messageSender.send(
                player, MessageKey.SKILL_DECREASE,
                "skill" to type.displayName,
                "amount" to formatValue(amount),
                "current" to String.format("%.1f", data.getSkillValue(type))
            )
        }
        plugin.messageSender.send(
            player, MessageKey.SKILLBOOK_USED,
            "skill" to skill.displayName,
            "from" to formatValue(plan.currentValue),
            "to" to formatValue(plan.finalValue)
        )
        if (plan.status == SkillRaisePlan.Status.PARTIAL) {
            plugin.messageSender.send(
                player, MessageKey.SKILLBOOK_USED_PARTIAL,
                "target" to formatValue(plan.targetValue),
                "cap" to formatValue(SkillType.TOTAL_SKILL_CAP)
            )
        }
        player.world.playSound(player.location, Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.2f)
    }

    fun clearPending(playerId: UUID) {
        pending.remove(playerId)
    }

    private fun sendConfirmation(player: Player, plan: SkillRaisePlan) {
        val skillName = plan.skill.displayName
        if (plan.status == SkillRaisePlan.Status.PARTIAL) {
            plugin.messageSender.send(
                player, MessageKey.SKILLBOOK_CONFIRM_RAISE_PARTIAL,
                "skill" to skillName,
                "from" to formatValue(plan.currentValue),
                "to" to formatValue(plan.finalValue),
                "target" to formatValue(plan.targetValue),
                "cap" to formatValue(SkillType.TOTAL_SKILL_CAP)
            )
        } else {
            plugin.messageSender.send(
                player, MessageKey.SKILLBOOK_CONFIRM_RAISE,
                "skill" to skillName,
                "from" to formatValue(plan.currentValue),
                "to" to formatValue(plan.finalValue)
            )
        }
        if (plan.decreases.isNotEmpty()) {
            plugin.messageSender.send(
                player, MessageKey.SKILLBOOK_CONFIRM_DECREASE,
                "skills" to plan.decreases.entries.joinToString(", ") { (type, amount) ->
                    "${type.displayName} -${formatValue(amount)}"
                },
                "amount" to formatValue(plan.totalDecrease)
            )
        }
        plugin.messageSender.send(
            player, MessageKey.SKILLBOOK_CONFIRM_PROMPT,
            "seconds" to (CONFIRM_WINDOW_MS / 1000).toString()
        )
        player.world.playSound(player.location, Sound.ITEM_BOOK_PAGE_TURN, 0.5f, 1.0f)
    }

    private fun consumeOne(player: Player, item: ItemStack) {
        val hand = player.inventory.itemInMainHand
        val stack = if (hand.isSimilar(item)) hand else item
        if (stack.amount <= 1) {
            if (stack === hand) {
                player.inventory.setItemInMainHand(null)
            } else {
                stack.amount = 0
            }
        } else {
            stack.amount = stack.amount - 1
        }
    }

    companion object {
        /** Base item: enchanted book has no vanilla right-click action (interact is still cancelled). */
        val MATERIAL: Material = Material.ENCHANTED_BOOK

        /** Second right-click must come within this window to apply the book. */
        const val CONFIRM_WINDOW_MS = 10_000L

        /** Clicks closer than this are treated as the same physical click (duplicate events). */
        const val MIN_CONFIRM_INTERVAL_MS = 300L

        /** "100.0" -> "100", "87.5" -> "87.5" */
        fun formatValue(value: Double): String {
            val tenths = toTenths(value)
            return if (tenths % 10 == 0L) (tenths / 10).toString() else String.format("%.1f", value)
        }
    }
}
