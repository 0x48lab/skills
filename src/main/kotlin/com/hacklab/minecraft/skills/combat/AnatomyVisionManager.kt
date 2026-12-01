package com.hacklab.minecraft.skills.combat

import com.hacklab.minecraft.skills.Skills
import com.hacklab.minecraft.skills.skill.SkillType
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Color
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.entity.Display
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Anatomy の熟練者だけが見える戦闘情報
 *
 * 1. ダメージ数字（Anatomy [DAMAGE_NUMBER_SKILL] 以上）
 *    攻撃が当たった位置に与えたダメージを浮かべる。攻撃した本人にだけ見える。
 * 2. 頭上HP（Anatomy [HEALTH_BAR_SKILL] 以上）
 *    半径 [HEALTH_BAR_RANGE] ブロック以内の他プレイヤーの頭上に HP を表示する。見る資格のある人にだけ見える。
 *
 * どちらも TextDisplay を isVisibleByDefault = false で出し、Player#showEntity で見せる相手を限定する。
 * HP 表示は乗り物（passenger）にせず毎 tick 追従させる（passenger があるとプレイヤーのテレポートが失敗するため）。
 */
class AnatomyVisionManager(private val plugin: Skills) : Listener {

    companion object {
        const val DAMAGE_NUMBER_SKILL = 50.0
        const val HEALTH_BAR_SKILL = 70.0
        const val HEALTH_BAR_RANGE = 16.0

        /** ダメージ数字の表示時間（tick） */
        private const val DAMAGE_NUMBER_LIFETIME = 20L
        /** 頭上HPの位置（頭の上、名前の上） */
        private const val HEALTH_BAR_OFFSET = 0.75
        /** 見える相手・表示内容の更新間隔（tick） */
        private const val VISIBILITY_INTERVAL = 10L
    }

    /** 対象プレイヤー UUID → その頭上に出している HP 表示 */
    private val healthBars = ConcurrentHashMap<UUID, TextDisplay>()
    /** 対象プレイヤー UUID → HP 表示が見えている閲覧者 */
    private val healthBarViewers = ConcurrentHashMap<UUID, MutableSet<UUID>>()
    /** 表示中のダメージ数字（プラグイン停止時の後始末用） */
    private val damageNumbers = ConcurrentHashMap.newKeySet<TextDisplay>()

    private var followTask: BukkitTask? = null
    private var visibilityTask: BukkitTask? = null

    fun start() {
        plugin.server.pluginManager.registerEvents(this, plugin)
        followTask = plugin.server.scheduler.runTaskTimer(plugin, Runnable { followTargets() }, 1L, 1L)
        visibilityTask = plugin.server.scheduler.runTaskTimer(
            plugin, Runnable { updateHealthBars() }, VISIBILITY_INTERVAL, VISIBILITY_INTERVAL
        )
    }

    fun shutdown() {
        HandlerList.unregisterAll(this)
        followTask?.cancel()
        visibilityTask?.cancel()
        healthBars.values.forEach { it.remove() }
        healthBars.clear()
        healthBarViewers.clear()
        damageNumbers.forEach { it.remove() }
        damageNumbers.clear()
    }

    private fun anatomyOf(player: Player): Double =
        plugin.playerDataManager.getPlayerData(player).getSkillValue(SkillType.ANATOMY)

    // ========== ダメージ数字 ==========

    /** プレイヤー対象のダメージ量を求めるため、ダメージ処理前の内部HPを記録する */
    private val hpBeforeHit = ConcurrentHashMap<UUID, Double>()

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onDamageBefore(event: EntityDamageByEntityEvent) {
        val target = event.entity as? Player ?: return
        hpBeforeHit[target.uniqueId] = plugin.playerDataManager.getPlayerData(target).internalHp
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onDamageDealt(event: EntityDamageByEntityEvent) {
        val target = event.entity as? LivingEntity ?: return
        val before = if (target is Player) hpBeforeHit.remove(target.uniqueId) else null
        if (event.isCancelled) return // 外れ・犯罪防止などで取り消された攻撃

        val attacker = when (val damager = event.damager) {
            is Player -> damager
            is Projectile -> damager.shooter as? Player
            else -> null
        } ?: return
        if (attacker == target) return
        if (anatomyOf(attacker) < DAMAGE_NUMBER_SKILL) return

        // プレイヤーは内部HP（skills の HP 表示と同じ単位）、それ以外はバニラの最終ダメージ
        val amount = if (target is Player && before != null) {
            before - plugin.playerDataManager.getPlayerData(target).internalHp
        } else {
            event.finalDamage
        }
        if (amount <= 0.0) return

        spawnDamageNumber(attacker, target, amount)
    }

    private fun spawnDamageNumber(viewer: Player, target: LivingEntity, amount: Double) {
        val text = if (amount >= 10) amount.roundToInt().toString() else String.format("%.1f", amount)
        // 少し左右にずらして連打でも重ならないようにする
        val spawnAt = target.location.clone().add(
            (Math.random() - 0.5) * 0.6,
            target.height + 0.2,
            (Math.random() - 0.5) * 0.6
        )

        val display = target.world.spawn(spawnAt, TextDisplay::class.java) { d ->
            d.isVisibleByDefault = false
            d.isPersistent = false
            d.text(Component.text("-$text").color(NamedTextColor.GOLD).decorate(TextDecoration.BOLD))
            d.billboard = Display.Billboard.CENTER
            d.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            d.isDefaultBackground = false
            d.isShadowed = true
            d.isSeeThrough = false
            d.teleportDuration = 2
        }
        viewer.showEntity(plugin, display)
        damageNumbers.add(display)

        // 上に昇らせてから消す
        var ticks = 0L
        plugin.server.scheduler.runTaskTimer(plugin, { task ->
            ticks += 2
            if (!display.isValid || ticks >= DAMAGE_NUMBER_LIFETIME) {
                display.remove()
                damageNumbers.remove(display)
                task.cancel()
                return@runTaskTimer
            }
            display.teleport(display.location.add(0.0, 0.08, 0.0))
        }, 2L, 2L)
    }

    // ========== 頭上HP ==========

    /** HP 表示を対象プレイヤーの頭上に追従させる（毎 tick） */
    private fun followTargets() {
        healthBars.entries.removeIf { (uuid, display) ->
            val target = plugin.server.getPlayer(uuid)
            if (target == null || !display.isValid) {
                display.remove()
                healthBarViewers.remove(uuid)
                true
            } else {
                display.teleport(healthBarLocation(target))
                false
            }
        }
    }

    private fun healthBarLocation(target: Player): Location =
        target.location.clone().add(0.0, target.height + HEALTH_BAR_OFFSET, 0.0)

    /** 誰に HP を見せるかと、HP の文字を更新する（0.5秒ごと） */
    private fun updateHealthBars() {
        val online = plugin.server.onlinePlayers.toList()
        val viewers = online.filter { anatomyOf(it) >= HEALTH_BAR_SKILL }

        for (target in online) {
            val canBeSeen = isHealthBarAllowed(target)
            val wanted = if (canBeSeen) {
                viewers.filter { viewer ->
                    viewer != target &&
                        viewer.world == target.world &&
                        viewer.location.distanceSquared(target.location) <= HEALTH_BAR_RANGE * HEALTH_BAR_RANGE
                }.map { it.uniqueId }.toSet()
            } else {
                emptySet()
            }

            if (wanted.isEmpty()) {
                removeHealthBar(target.uniqueId)
                continue
            }

            val display = healthBars[target.uniqueId]?.takeIf { it.isValid } ?: spawnHealthBar(target)
            display.text(healthText(target))

            val current = healthBarViewers.getOrPut(target.uniqueId) { ConcurrentHashMap.newKeySet() }
            // 見えなくなった人から隠す
            current.filter { it !in wanted }.forEach { id ->
                plugin.server.getPlayer(id)?.hideEntity(plugin, display)
                current.remove(id)
            }
            // 新しく見える人に見せる
            wanted.filter { it !in current }.forEach { id ->
                plugin.server.getPlayer(id)?.showEntity(plugin, display)
                current.add(id)
            }
        }

        // オフラインになった対象の表示を片付ける
        healthBars.keys.filter { plugin.server.getPlayer(it) == null }.forEach { removeHealthBar(it) }
    }

    /** 隠れている・透明・観戦中・死亡中のプレイヤーの HP は見せない */
    private fun isHealthBarAllowed(target: Player): Boolean =
        !target.isDead &&
            target.gameMode != GameMode.SPECTATOR &&
            !plugin.hidingManager.isHidden(target.uniqueId) &&
            !target.hasPotionEffect(PotionEffectType.INVISIBILITY)

    private fun spawnHealthBar(target: Player): TextDisplay {
        healthBars.remove(target.uniqueId)?.remove()
        healthBarViewers.remove(target.uniqueId)
        val display = target.world.spawn(healthBarLocation(target), TextDisplay::class.java) { d ->
            d.isVisibleByDefault = false
            d.isPersistent = false
            d.billboard = Display.Billboard.CENTER
            d.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            d.isDefaultBackground = false
            d.isShadowed = true
            d.teleportDuration = 1
        }
        healthBars[target.uniqueId] = display
        return display
    }

    private fun healthText(target: Player): Component {
        val data = plugin.playerDataManager.getPlayerData(target)
        val max = data.maxInternalHp.coerceAtLeast(1.0)
        val hp = data.internalHp.coerceIn(0.0, max)
        val ratio = hp / max
        val color = when {
            ratio > 0.7 -> NamedTextColor.GREEN
            ratio > 0.3 -> NamedTextColor.YELLOW
            else -> NamedTextColor.RED
        }
        return Component.text("❤ ${hp.roundToInt()}/${max.roundToInt()}").color(color)
    }

    private fun removeHealthBar(targetId: UUID) {
        healthBars.remove(targetId)?.remove()
        healthBarViewers.remove(targetId)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        val id = event.player.uniqueId
        removeHealthBar(id)
        hpBeforeHit.remove(id)
        healthBarViewers.values.forEach { it.remove(id) }
    }
}
