package com.hacklab.minecraft.skills.combat

import com.hacklab.minecraft.skills.Skills
import com.hacklab.minecraft.skills.i18n.MessageKey
import com.hacklab.minecraft.skills.skill.SkillType
import com.hacklab.minecraft.skills.skill.StatType
import org.bukkit.attribute.Attribute
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import kotlin.math.roundToInt

/**
 * Anatomy（解剖学）で対象の体の状態を調べる
 *
 * スキル値で分かる精度が変わる:
 * - 0〜29 : HP・STR・DEX を言葉で大まかに（「少し傷ついている」「たくましい」等）
 * - 30〜69: HP はおおよその数値（±20%）、STR・DEX は言葉
 * - 70〜89: HP は正確、STR・DEX はおおよその数値（±10%）
 * - 90〜  : すべて正確 + スタミナ
 *
 * プレイヤー以外（動物・モンスター）は HP のみ
 * 調べてもスキルは上がらない（上昇はとどめを刺したときのみ）
 */
object AnatomyInspector {

    private const val TIER_APPROX_HP = 30.0
    private const val TIER_EXACT_HP = 70.0
    private const val TIER_EXACT_ALL = 90.0

    private val HP_DESCRIPTIONS = listOf(
        MessageKey.ANATOMY_HP_DESC_0, // 瀕死
        MessageKey.ANATOMY_HP_DESC_1, // ひどく傷ついている
        MessageKey.ANATOMY_HP_DESC_2, // 少し傷ついている
        MessageKey.ANATOMY_HP_DESC_3  // 無傷のようだ
    )
    private val STR_DESCRIPTIONS = listOf(
        MessageKey.ANATOMY_STR_DESC_0,
        MessageKey.ANATOMY_STR_DESC_1,
        MessageKey.ANATOMY_STR_DESC_2,
        MessageKey.ANATOMY_STR_DESC_3,
        MessageKey.ANATOMY_STR_DESC_4
    )
    private val DEX_DESCRIPTIONS = listOf(
        MessageKey.ANATOMY_DEX_DESC_0,
        MessageKey.ANATOMY_DEX_DESC_1,
        MessageKey.ANATOMY_DEX_DESC_2,
        MessageKey.ANATOMY_DEX_DESC_3,
        MessageKey.ANATOMY_DEX_DESC_4
    )

    fun inspect(plugin: Skills, player: Player, target: LivingEntity) {
        val skill = plugin.playerDataManager.getPlayerData(player).getSkillValue(SkillType.ANATOMY)
        val sender = plugin.messageSender

        sender.send(player, MessageKey.ANATOMY_HEADER, "target" to targetName(target))

        if (target is Player) {
            val data = plugin.playerDataManager.getPlayerData(target)
            sender.send(player, MessageKey.ANATOMY_HP,
                "value" to describeHp(plugin, player, skill, data.internalHp, data.maxInternalHp))
            sender.send(player, MessageKey.ANATOMY_STR,
                "value" to describeStat(plugin, player, skill, data.str, STR_DESCRIPTIONS))
            sender.send(player, MessageKey.ANATOMY_DEX,
                "value" to describeStat(plugin, player, skill, data.dex, DEX_DESCRIPTIONS))
            if (skill >= TIER_EXACT_ALL) {
                sender.send(player, MessageKey.ANATOMY_STAMINA,
                    "value" to "${data.stamina.roundToInt()} / ${data.maxStamina.roundToInt()}")
            }
        } else {
            val maxHp = target.getAttribute(Attribute.MAX_HEALTH)?.value ?: target.health
            sender.send(player, MessageKey.ANATOMY_HP,
                "value" to describeHp(plugin, player, skill, target.health, maxHp))
        }

        // スキル上昇なし: Anatomy はダメージ倍率に直結するため、上がるのはとどめを刺したときだけ
        // （CombatManager.processKill）。調べるだけでは上がらない
    }

    /** Entity.name はカスタム名、なければ種類名を返す */
    private fun targetName(target: LivingEntity): String = target.name

    private fun describeHp(plugin: Skills, viewer: Player, skill: Double, hp: Double, maxHp: Double): String {
        val max = maxHp.coerceAtLeast(1.0)
        return when {
            skill >= TIER_EXACT_HP -> "${hp.roundToInt()} / ${max.roundToInt()}"
            skill >= TIER_APPROX_HP -> "~${approximate(hp, max, 0.2).roundToInt()} / ${max.roundToInt()}"
            else -> {
                val ratio = hp / max
                val index = when {
                    ratio < 0.25 -> 0
                    ratio < 0.6 -> 1
                    ratio < 0.95 -> 2
                    else -> 3
                }
                plugin.messageSender.format(viewer, HP_DESCRIPTIONS[index])
            }
        }
    }

    private fun describeStat(
        plugin: Skills,
        viewer: Player,
        skill: Double,
        value: Int,
        descriptions: List<MessageKey>
    ): String = when {
        skill >= TIER_EXACT_ALL -> value.toString()
        skill >= TIER_EXACT_HP ->
            "~${approximate(value.toDouble(), StatType.MAX_STAT_VALUE.toDouble(), 0.1).roundToInt()}"
        else -> {
            val ratio = value.toDouble() / StatType.MAX_STAT_VALUE
            val index = (ratio * descriptions.size).toInt().coerceIn(0, descriptions.lastIndex)
            plugin.messageSender.format(viewer, descriptions[index])
        }
    }

    /** 真の値に ±(max × rate) の誤差を加える（0〜max にクランプ） */
    private fun approximate(value: Double, max: Double, rate: Double): Double {
        val variance = max * rate
        return (value + (-variance..variance).random()).coerceIn(0.0, max)
    }

    private fun ClosedFloatingPointRange<Double>.random(): Double =
        start + Math.random() * (endInclusive - start)
}
