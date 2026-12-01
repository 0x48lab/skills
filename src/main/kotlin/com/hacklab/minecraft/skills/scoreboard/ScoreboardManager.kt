package com.hacklab.minecraft.skills.scoreboard

import com.hacklab.minecraft.skills.Skills
import com.hacklab.minecraft.skills.skill.StatLockMode
import com.hacklab.minecraft.skills.skill.StatType
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.scheduler.BukkitRunnable
import org.bukkit.scoreboard.Criteria
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.scoreboard.Objective
import org.bukkit.scoreboard.Scoreboard
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ScoreboardManager(private val plugin: Skills) {

    private val playerScoreboards: MutableMap<UUID, Scoreboard> = ConcurrentHashMap()
    private var updateTask: BukkitRunnable? = null
    private var tickCounter = 0

    // Team sync interval: every 30 updates (~30 seconds at 1sec interval)
    private val TEAM_SYNC_INTERVAL = 30

    companion object {
        /** Unique objective name to identify Skills plugin's scoreboard */
        const val OBJECTIVE_NAME = "skills_stats"
    }

    /**
     * Start the scoreboard update task
     */
    fun startUpdateTask() {
        updateTask = object : BukkitRunnable() {
            override fun run() {
                tickCounter++
                val shouldRegenMana = tickCounter % 5 == 0  // Every 5 seconds
                val shouldSyncTeams = tickCounter % TEAM_SYNC_INTERVAL == 0  // Every ~30 seconds

                // Sync teams periodically instead of every update
                if (shouldSyncTeams) {
                    syncTeamsToAllPlayers()
                }

                Bukkit.getOnlinePlayers().forEach { player ->
                    if (shouldUpdateScoreboard(player)) {
                        updateScoreboard(player)
                    }

                    // Natural mana regeneration (INT-based) every 5 seconds
                    if (shouldRegenMana) {
                        plugin.manaManager.processNaturalRegeneration(player)
                    }
                }
            }
        }
        // Update interval from config (default: 20 ticks = 1 second)
        val interval = plugin.skillsConfig.scoreboardUpdateInterval
        updateTask?.runTaskTimer(plugin, interval, interval)
    }

    /**
     * Check if scoreboard should be updated for this player.
     * Returns false when:
     * - Player has disabled their scoreboard visibility
     * - RESPECT mode is active and another plugin is using SIDEBAR
     */
    fun shouldUpdateScoreboard(player: Player): Boolean {
        val data = plugin.playerDataManager.getPlayerData(player)

        // Player has disabled scoreboard
        if (!data.scoreboardVisible) return false

        // Check conflict mode
        if (plugin.skillsConfig.scoreboardConflictMode == ConflictMode.ALWAYS) {
            return true
        }

        // RESPECT mode: check if other plugin is using SIDEBAR
        val currentBoard = player.scoreboard
        val sidebarObj = currentBoard.getObjective(DisplaySlot.SIDEBAR)

        // OK if SIDEBAR is empty or is our own objective
        return sidebarObj == null || sidebarObj.name == OBJECTIVE_NAME
    }

    /**
     * Stop the scoreboard update task
     */
    fun stopUpdateTask() {
        updateTask?.cancel()
        updateTask = null
    }

    /**
     * Create or update scoreboard for a player
     */
    fun updateScoreboard(player: Player) {
        val data = plugin.playerDataManager.getPlayerData(player)
        val scoreboard = getOrCreateScoreboard(player)
        val cfg = plugin.skillsConfig

        // Get or create objective
        var objective = scoreboard.getObjective(OBJECTIVE_NAME)
        if (objective == null) {
            objective = scoreboard.registerNewObjective(
                OBJECTIVE_NAME,
                Criteria.DUMMY,
                Component.text("Stats").color(NamedTextColor.GOLD).decorate(TextDecoration.BOLD)
            )
            objective.displaySlot = DisplaySlot.SIDEBAR
        }

        // Clear old scores
        scoreboard.entries.forEach { entry ->
            scoreboard.resetScores(entry)
        }

        // Add stats (scores are displayed in descending order, higher = top)
        var score = 15

        // Helper: section visible = server config ON && player setting ON
        fun showSection(section: ScoreboardSection, configEnabled: Boolean): Boolean =
            configEnabled && data.isSectionVisible(section)

        // === Crime Mode (Notoriety) ===
        // 犯罪モードを常に表示（ON は危険な状態なので目立たせる）。Notoriety がない・犯罪防止が無効なら非表示
        when (plugin.notorietyIntegration.getCrimeModeState(player.uniqueId)) {
            true -> setScore(objective, "§c§l⚔ Crime: ON", score--)
            false -> setScore(objective, "§aCrime: OFF", score--)
            null -> {}
        }

        // === Title Section ===
        if (showSection(ScoreboardSection.TITLE, cfg.scoreboardShowTitle)) {
            val titleParts = plugin.skillTitleManager.getPlayerTitleParts(player, useJapanese = false)
            if (titleParts != null) {
                setScore(objective, titleParts.first, score--)
                setScore(objective, titleParts.second, score--)
            } else {
                setScore(objective, "Adventurer", score--)
                score--
            }
            setScore(objective, "", score--)
        }

        // === HMS Section (HP, Mana, Stamina) ===
        if (showSection(ScoreboardSection.HMS, cfg.scoreboardShowHms)) {
            val hp = data.internalHp.toInt()
            val maxHp = data.maxInternalHp.toInt()
            setScore(objective, "H $hp/$maxHp", score--)

            val mana = data.mana.toInt()
            val maxMana = data.maxMana.toInt()
            setScore(objective, "M $mana/$maxMana", score--)

            val stamina = data.stamina.toInt()
            val maxStamina = data.maxStamina.toInt()
            setScore(objective, "S $stamina/$maxStamina", score--)
        }

        // === Gold Section ===
        if (showSection(ScoreboardSection.GOLD, cfg.scoreboardShowGold) && cfg.economyShowOnScoreboard && plugin.vaultHook.isEnabled()) {
            val balance = plugin.vaultHook.getBalance(player)
            val formatted = plugin.vaultHook.format(balance)
            setScore(objective, "$ $formatted", score--)
        }

        // === Stats Section (STR, DEX, INT) ===
        if (showSection(ScoreboardSection.STATS, cfg.scoreboardShowStats)) {
            // Separator if previous section exists
            if (showSection(ScoreboardSection.HMS, cfg.scoreboardShowHms) || showSection(ScoreboardSection.GOLD, cfg.scoreboardShowGold)) {
                setScore(objective, " ", score--)
            }

            val totalStats = data.getTotalStats()
            setScore(objective, "Stats: $totalStats/${StatType.TOTAL_STAT_CAP}", score--)

            val str = data.str
            val strLock = getLockIcon(data.strLock)
            setScore(objective, "STR: $str $strLock", score--)

            val dex = data.dex
            val dexLock = getLockIcon(data.dexLock)
            setScore(objective, "DEX: $dex $dexLock", score--)

            val intVal = data.int
            val intLock = getLockIcon(data.intLock)
            setScore(objective, "INT: $intVal $intLock", score--)
        }

        // === Party Section ===
        if (showSection(ScoreboardSection.PARTY, cfg.scoreboardShowParty)) {
            val party = plugin.partyManager.getParty(player.uniqueId)
            if (party != null && party.memberCount() > 1) {
                // Separator
                setScore(objective, "  ", score--) // Double space for unique separator

                setScore(objective, "§bParty", score--)
                for (memberId in party.members) {
                    if (memberId == player.uniqueId) continue
                    val memberPlayer = Bukkit.getPlayer(memberId)
                    if (memberPlayer != null) {
                        val memberData = plugin.playerDataManager.getPlayerData(memberPlayer)
                        val memberHp = memberData.internalHp.toInt()
                        val memberMaxHp = memberData.maxInternalHp.toInt()
                        val leader = if (party.isLeader(memberId)) "★" else " "
                        setScore(objective, "$leader${memberPlayer.name} $memberHp/$memberMaxHp", score--)
                    } else {
                        val offlineName = Bukkit.getOfflinePlayer(memberId).name ?: "?"
                        setScore(objective, " §7$offlineName (off)", score--)
                    }
                }
            }
        }

        // Apply scoreboard to player
        player.scoreboard = scoreboard
    }

    private fun setScore(objective: Objective, text: String, score: Int) {
        objective.getScore(text).score = score
    }

    private fun getLockIcon(mode: StatLockMode): String {
        return when (mode) {
            StatLockMode.UP -> "▲"
            StatLockMode.DOWN -> "▼"
            StatLockMode.LOCKED -> "■"
        }
    }

    private fun getOrCreateScoreboard(player: Player): Scoreboard {
        return playerScoreboards.getOrPut(player.uniqueId) {
            val newBoard = Bukkit.getScoreboardManager().newScoreboard
            // mainScoreboardのチーム情報をコピー（他プラグインとの互換性のため）
            copyTeamsFromMainScoreboard(newBoard)
            newBoard
        }
    }

    /**
     * mainScoreboardのチーム情報とBELOW_NAME Objectiveを新しいスコアボードにコピー
     */
    private fun copyTeamsFromMainScoreboard(targetBoard: Scoreboard) {
        val mainBoard = Bukkit.getScoreboardManager().mainScoreboard

        // チーム情報をコピー
        mainBoard.teams.forEach { mainTeam ->
            val team = targetBoard.getTeam(mainTeam.name) ?: targetBoard.registerNewTeam(mainTeam.name)
            // チームカラーをコピー（エラーが発生する場合はスキップ）
            try {
                val color = mainTeam.color()
                if (color is NamedTextColor) {
                    team.color(color)
                }
            } catch (e: Exception) {
                // 色の取得または設定に失敗した場合は無視
            }
            try {
                team.prefix(mainTeam.prefix())
                team.suffix(mainTeam.suffix())
            } catch (e: Exception) {
                // prefix/suffixのコピーに失敗した場合は無視
            }
            mainTeam.entries.forEach { entry ->
                if (!team.hasEntry(entry)) {
                    team.addEntry(entry)
                }
            }
        }

        // BELOW_NAME Objectiveをコピー（他プラグインの称号表示用）
        mainBoard.getObjective(DisplaySlot.BELOW_NAME)?.let { mainObjective ->
            val objective = targetBoard.getObjective(mainObjective.name)
                ?: targetBoard.registerNewObjective(
                    mainObjective.name,
                    mainObjective.trackedCriteria,
                    mainObjective.displayName()
                )
            objective.displaySlot = DisplaySlot.BELOW_NAME

            // ObjectiveレベルのデフォルトnumberFormatをコピー（称号表示用）
            mainObjective.numberFormat()?.let { objective.numberFormat(it) }

            // スコアとnumberFormatをコピー
            mainObjective.scoreboard?.entries?.forEach { entry ->
                val mainScore = mainObjective.getScore(entry)
                if (mainScore.isScoreSet) {
                    val score = objective.getScore(entry)
                    score.score = mainScore.score
                    mainScore.numberFormat()?.let { score.numberFormat(it) }
                }
            }
        }
    }

    /**
     * 全プレイヤーのスコアボードにチーム情報を再同期
     */
    fun syncTeamsToAllPlayers() {
        playerScoreboards.values.forEach { board ->
            copyTeamsFromMainScoreboard(board)
        }
    }

    /**
     * Sync teams from main scoreboard to a specific player's scoreboard
     */
    fun syncTeamsForPlayer(player: Player) {
        val board = playerScoreboards[player.uniqueId] ?: return
        copyTeamsFromMainScoreboard(board)
    }

    /**
     * Get the scoreboard for a player
     */
    fun getScoreboard(player: Player): Scoreboard? {
        return playerScoreboards[player.uniqueId]
    }

    /**
     * Remove scoreboard for a player
     */
    fun removeScoreboard(player: Player) {
        playerScoreboards.remove(player.uniqueId)
        player.scoreboard = Bukkit.getScoreboardManager().mainScoreboard
    }

    /**
     * Toggle scoreboard visibility for a player
     */
    fun toggleScoreboard(player: Player): Boolean {
        val scoreboard = playerScoreboards[player.uniqueId]
        return if (scoreboard != null && player.scoreboard == scoreboard) {
            // Hide scoreboard
            player.scoreboard = Bukkit.getScoreboardManager().mainScoreboard
            false
        } else {
            // Show scoreboard
            updateScoreboard(player)
            true
        }
    }

    /**
     * Check if player has scoreboard visible
     */
    fun isScoreboardVisible(player: Player): Boolean {
        val scoreboard = playerScoreboards[player.uniqueId]
        return scoreboard != null && player.scoreboard == scoreboard
    }

    /**
     * Cleanup when player leaves
     */
    fun cleanupPlayer(playerId: UUID) {
        playerScoreboards.remove(playerId)
    }

    /**
     * Cleanup all scoreboards (called on plugin disable).
     * Restores all players to mainScoreboard and clears cache.
     */
    fun cleanup() {
        stopUpdateTask()

        // Restore all players to main scoreboard
        Bukkit.getOnlinePlayers().forEach { player ->
            player.scoreboard = Bukkit.getScoreboardManager().mainScoreboard
        }

        playerScoreboards.clear()
    }

    /**
     * Set scoreboard visibility for a player and update accordingly.
     */
    fun setScoreboardVisibility(player: Player, visible: Boolean) {
        if (visible) {
            if (shouldUpdateScoreboard(player)) {
                updateScoreboard(player)
            }
        } else {
            removeScoreboard(player)
        }
    }
}
