package com.hacklab.minecraft.skills

import com.hacklab.minecraft.skills.combat.CombatManager
import com.hacklab.minecraft.skills.combat.InternalHealthManager
import com.hacklab.minecraft.skills.command.*
import com.hacklab.minecraft.skills.armor.ArmorManager
import com.hacklab.minecraft.skills.config.ArmorConfig
import com.hacklab.minecraft.skills.config.CombatConfig
import com.hacklab.minecraft.skills.config.SkillsConfig
import com.hacklab.minecraft.skills.economy.ChunkLimitManager
import com.hacklab.minecraft.skills.economy.MobRewardListener
import com.hacklab.minecraft.skills.economy.MobRewardManager
import com.hacklab.minecraft.skills.economy.VaultHook
import com.hacklab.minecraft.skills.crafting.CraftingManager
import com.hacklab.minecraft.skills.crafting.CraftingSessionManager
import com.hacklab.minecraft.skills.crafting.DurabilityManager
import com.hacklab.minecraft.skills.crafting.QualityManager
import com.hacklab.minecraft.skills.crafting.StackBonusManager
import com.hacklab.minecraft.skills.data.PlayerDataManager
import com.hacklab.minecraft.skills.database.Database
import com.hacklab.minecraft.skills.database.DatabaseFactory
import com.hacklab.minecraft.skills.database.DatabaseType
import com.hacklab.minecraft.skills.database.MigrationManager
import com.hacklab.minecraft.skills.gathering.AutoFarmingManager
import com.hacklab.minecraft.skills.gathering.AutoFishingManager
import com.hacklab.minecraft.skills.gathering.ChainChoppingManager
import com.hacklab.minecraft.skills.gathering.GatheringManager
import com.hacklab.minecraft.skills.nms.NmsManager
import com.hacklab.minecraft.skills.guide.GuideManager
import com.hacklab.minecraft.skills.i18n.MessageKey
import com.hacklab.minecraft.skills.i18n.MessageManager
import com.hacklab.minecraft.skills.i18n.MessageSender
import com.hacklab.minecraft.skills.i18n.PlayerLocaleManager
import com.hacklab.minecraft.skills.listener.*
import com.hacklab.minecraft.skills.magic.*
import com.hacklab.minecraft.skills.moblimit.MobLimitManager
import com.hacklab.minecraft.skills.skill.SkillBookManager
import com.hacklab.minecraft.skills.skill.SkillManager
import com.hacklab.minecraft.skills.skill.SkillTitleManager
import com.hacklab.minecraft.skills.taming.AnimalLoreManager
import com.hacklab.minecraft.skills.taming.TamingManager
import com.hacklab.minecraft.skills.taming.VeterinaryManager
import com.hacklab.minecraft.skills.thief.*
import com.hacklab.minecraft.skills.scoreboard.ScoreboardManager
import com.hacklab.minecraft.skills.stamina.StaminaManager
import com.hacklab.minecraft.skills.util.CooldownManager
import com.hacklab.minecraft.skills.vengeful.VengefulMobsListener
import com.hacklab.minecraft.skills.dragon.EnderDragonManager
import com.hacklab.minecraft.skills.party.PartyManager
import com.hacklab.minecraft.skills.party.PartyTeleportManager
import com.hacklab.minecraft.skills.vengeful.VengefulMobsManager
import com.hacklab.minecraft.skills.integration.NotorietyIntegration
import com.hacklab.minecraft.skills.api.SkillsAPI
import com.hacklab.minecraft.skills.api.SkillsAPIImpl
import org.bukkit.plugin.ServicePriority
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitRunnable

class Skills : JavaPlugin() {

    // Config
    lateinit var skillsConfig: SkillsConfig
        private set
    lateinit var combatConfig: CombatConfig
        private set
    lateinit var armorConfig: ArmorConfig
        private set

    // Database
    lateinit var database: Database
        private set
    lateinit var migrationManager: MigrationManager
        private set

    // i18n
    lateinit var messageManager: MessageManager
        private set
    lateinit var localeManager: PlayerLocaleManager
        private set
    lateinit var messageSender: MessageSender
        private set

    // Data
    lateinit var playerDataManager: PlayerDataManager
        private set

    // Skills
    lateinit var skillManager: SkillManager
        private set
    lateinit var skillTitleManager: SkillTitleManager
        private set
    lateinit var skillBookManager: SkillBookManager
        private set

    // Combat
    lateinit var combatManager: CombatManager
        private set
    lateinit var healthManager: InternalHealthManager
        private set
    lateinit var armorManager: ArmorManager
        private set

    // Magic
    lateinit var spellManager: SpellManager
        private set
    lateinit var castingManager: CastingManager
        private set
    lateinit var targetManager: TargetManager
        private set
    lateinit var manaManager: ManaManager
        private set
    lateinit var reagentManager: ReagentManager
        private set
    lateinit var spellbookManager: SpellbookManager
        private set
    lateinit var scrollManager: ScrollManager
        private set
    lateinit var runeManager: RuneManager
        private set
    lateinit var gateManager: GateManager
        private set
    lateinit var runebookManager: RunebookManager
        private set
    lateinit var summonManager: SummonManager
        private set
    lateinit var floatingTextManager: FloatingTextManager
        private set
    lateinit var activeSpellManager: ActiveSpellManager
        private set

    // Crafting
    lateinit var craftingManager: CraftingManager
        private set
    lateinit var craftingSessionManager: CraftingSessionManager
        private set
    lateinit var qualityManager: QualityManager
        private set
    lateinit var durabilityManager: DurabilityManager
        private set
    lateinit var stackBonusManager: StackBonusManager
        private set

    // Gathering
    lateinit var gatheringManager: GatheringManager
        private set
    lateinit var chainChoppingManager: ChainChoppingManager
        private set
    lateinit var autoFarmingManager: AutoFarmingManager
        private set
    lateinit var autoFishingManager: AutoFishingManager
        private set

    // Thief
    lateinit var hidingManager: HidingManager
        private set
    lateinit var detectingManager: DetectingManager
        private set
    lateinit var snoopingManager: SnoopingManager
        private set
    lateinit var stealingManager: StealingManager
        private set
    lateinit var poisonItemManager: PoisonItemManager
        private set
    lateinit var poisoningManager: PoisoningManager
        private set

    // Taming
    lateinit var tamingManager: TamingManager
        private set
    lateinit var animalLoreManager: AnimalLoreManager
        private set
    lateinit var veterinaryManager: VeterinaryManager
        private set

    // Utility
    lateinit var cooldownManager: CooldownManager
        private set

    // Guide
    lateinit var guideManager: GuideManager
        private set

    // VengefulMobs
    lateinit var vengefulMobsManager: VengefulMobsManager
        private set

    // Scoreboard
    lateinit var scoreboardManager: ScoreboardManager

    // Anatomy vision (damage numbers / overhead HP for skilled players)
    lateinit var anatomyVisionManager: com.hacklab.minecraft.skills.combat.AnatomyVisionManager
        private set

    // scoreboardManager is only initialized when the scoreboard is enabled in config
    fun isScoreboardInitialized(): Boolean = ::scoreboardManager.isInitialized

    // Stamina
    lateinit var staminaManager: StaminaManager
        private set

    // Economy
    lateinit var vaultHook: VaultHook
        private set
    lateinit var chunkLimitManager: ChunkLimitManager
        private set
    lateinit var mobRewardManager: MobRewardManager
        private set

    // Integration
    lateinit var notorietyIntegration: NotorietyIntegration
        private set

    // Mob Limit
    lateinit var mobLimitManager: MobLimitManager
        private set

    // Dragon
    lateinit var enderDragonManager: EnderDragonManager
        private set

    // Party
    lateinit var partyManager: PartyManager
        private set
    lateinit var partyTeleportManager: PartyTeleportManager
        private set

    // Listeners
    private lateinit var meditationListener: MeditationListener
    private lateinit var stackBonusListener: StackBonusListener
    lateinit var survivalListener: SurvivalListener
        private set
    lateinit var runebookListener: RunebookListener
        private set

    // Sleep
    lateinit var sleepCommand: SleepCommand
        private set

    override fun onEnable() {
        // Save default config
        saveDefaultConfig()

        // Initialize config
        skillsConfig = SkillsConfig(this)
        combatConfig = CombatConfig(this)
        armorConfig = ArmorConfig(this)

        // Initialize i18n
        messageManager = MessageManager(this)
        messageManager.loadLanguages()
        localeManager = PlayerLocaleManager(this)
        messageSender = MessageSender(this)

        // Initialize database (SQLite / MySQL / PostgreSQL, selected via config.yml)
        database = createDatabase()
        database.connect()
        database.createTables()
        migrationManager = MigrationManager(this)

        // Initialize data manager
        playerDataManager = PlayerDataManager(this, database)

        // Initialize managers
        initializeManagers()

        // Register listeners
        registerListeners()

        // Register commands
        registerCommands()

        // Start scheduled tasks
        startScheduledTasks()

        // Load online players (for reload)
        server.onlinePlayers.forEach { player ->
            playerDataManager.loadPlayer(player)
        }

        // Register API for other plugins
        registerAPI()

        messageSender.log(MessageKey.SYSTEM_PLUGIN_ENABLED)
        logger.info("Skills plugin enabled!")
    }

    override fun onDisable() {
        // Unregister API
        server.servicesManager.unregisterAll(this)

        // Save all player data
        playerDataManager.saveAllPlayers()

        // Cleanup listeners
        if (::stackBonusListener.isInitialized) {
            stackBonusListener.stopNearbyItemSyncTask()
        }
        if (::meditationListener.isInitialized) {
            meditationListener.cleanup()
        }

        // Remove anatomy damage numbers / overhead HP displays
        if (::anatomyVisionManager.isInitialized) {
            anatomyVisionManager.shutdown()
        }

        // Cleanup scoreboard (restore all players to mainScoreboard)
        if (::scoreboardManager.isInitialized) {
            scoreboardManager.cleanup()
        }

        // Cleanup stamina
        if (::staminaManager.isInitialized) {
            staminaManager.stopUpdateTask()
        }

        // Cleanup active spell effects (Fly, etc.)
        if (::activeSpellManager.isInitialized) {
            activeSpellManager.shutdown()
        }

        // Remove summoned creatures
        if (::summonManager.isInitialized) {
            summonManager.dispelAllOnlineSummons()
        }

        // Cleanup floating texts
        if (::floatingTextManager.isInitialized) {
            floatingTextManager.cleanup()
        }

        // Cleanup crafting sessions
        if (::craftingSessionManager.isInitialized) {
            craftingSessionManager.clearAllSessions()
        }

        // Cleanup auto-fishing
        if (::autoFishingManager.isInitialized) {
            autoFishingManager.cleanupAll()
        }

        // Cleanup hide timeout checker
        if (::hidingManager.isInitialized) {
            hidingManager.stopTimeoutChecker()
        }

        // Cleanup dragon manager
        if (::enderDragonManager.isInitialized) {
            enderDragonManager.cleanup()
        }

        // Cleanup party system
        if (::partyManager.isInitialized) {
            partyManager.cleanup()
        }
        if (::partyTeleportManager.isInitialized) {
            partyTeleportManager.cleanup()
        }

        // Cleanup NMS
        NmsManager.cleanup()

        // Disconnect database
        database.disconnect()

        messageSender.log(MessageKey.SYSTEM_PLUGIN_DISABLED)
        logger.info("Skills plugin disabled!")
    }

    private fun initializeManagers() {
        // Utility
        cooldownManager = CooldownManager(this)

        // Skills
        skillManager = SkillManager(this)
        skillTitleManager = SkillTitleManager(this)
        skillBookManager = SkillBookManager(this)

        // Combat
        combatManager = CombatManager(this)
        healthManager = InternalHealthManager(this)
        armorManager = ArmorManager(this)

        // Magic
        targetManager = TargetManager(this)
        manaManager = ManaManager(this)
        reagentManager = ReagentManager(this)
        spellbookManager = SpellbookManager(this)
        spellbookManager.loadLocalization()
        scrollManager = ScrollManager(this)
        runeManager = RuneManager(this)
        gateManager = GateManager(this)
        runebookManager = RunebookManager(this)
        summonManager = SummonManager(this)
        floatingTextManager = FloatingTextManager(this)
        activeSpellManager = ActiveSpellManager(this)
        castingManager = CastingManager(this)
        spellManager = SpellManager(this)

        // Crafting
        qualityManager = QualityManager(this)
        craftingManager = CraftingManager(this)
        craftingSessionManager = CraftingSessionManager(this)
        durabilityManager = DurabilityManager(this)
        stackBonusManager = StackBonusManager(this)

        // NMS (must be initialized before features that use it)
        NmsManager.initialize(logger)

        // Gathering
        gatheringManager = GatheringManager(this)
        chainChoppingManager = ChainChoppingManager(this)
        autoFarmingManager = AutoFarmingManager(this)
        autoFishingManager = AutoFishingManager(this)
        autoFishingManager.initialize()  // Uses NmsManager

        // Thief
        hidingManager = HidingManager(this)
        detectingManager = DetectingManager(this)
        snoopingManager = SnoopingManager(this)
        stealingManager = StealingManager(this)
        poisonItemManager = PoisonItemManager(this)
        poisoningManager = PoisoningManager(this)

        // Taming
        tamingManager = TamingManager(this)
        animalLoreManager = AnimalLoreManager(this)
        veterinaryManager = VeterinaryManager(this)

        // Guide
        guideManager = GuideManager(this)
        guideManager.loadGuides()

        // VengefulMobs
        vengefulMobsManager = VengefulMobsManager(this)

        // Scoreboard (only initialize if enabled)
        if (skillsConfig.scoreboardEnabled) {
            scoreboardManager = ScoreboardManager(this)
        }

        // Stamina
        staminaManager = StaminaManager(this)

        // Economy (Vault integration)
        vaultHook = VaultHook(this)
        if (vaultHook.setup()) {
            logger.info("Vault economy integration enabled")
        }
        chunkLimitManager = ChunkLimitManager(this)
        mobRewardManager = MobRewardManager(this)

        // Integration (Notoriety plugin)
        notorietyIntegration = NotorietyIntegration(this)
        notorietyIntegration.initialize()

        // Mob Limit
        mobLimitManager = MobLimitManager(this)

        // Ender Dragon Scaling
        enderDragonManager = EnderDragonManager(this)
        if (skillsConfig.enderDragonScalingEnabled) {
            enderDragonManager.initialize()
        }

        // Party
        partyManager = PartyManager(this)
        partyManager.initialize()
        partyTeleportManager = PartyTeleportManager(this)
    }

    private fun registerListeners() {
        val pm = server.pluginManager

        pm.registerEvents(PlayerListener(this), this)
        pm.registerEvents(CombatListener(this), this)
        anatomyVisionManager = com.hacklab.minecraft.skills.combat.AnatomyVisionManager(this).also { it.start() }
        pm.registerEvents(SummonListener(this), this)
        pm.registerEvents(ArmorListener(this), this)
        pm.registerEvents(CraftingListener(this), this)
        pm.registerEvents(GatheringListener(this), this)
        pm.registerEvents(TargetingListener(this), this)
        pm.registerEvents(ThiefListener(this), this)

        meditationListener = MeditationListener(this)
        pm.registerEvents(meditationListener, this)

        survivalListener = SurvivalListener(this)
        pm.registerEvents(survivalListener, this)

        // VengefulMobs
        pm.registerEvents(VengefulMobsListener(this), this)

        // Fly spell events (water, world change, death, quit)
        pm.registerEvents(FlyListener(this), this)

        // Scroll loot (mob drops and End chest)
        pm.registerEvents(ScrollLootListener(this), this)

        // Librarian trades (spellbook and scrolls)
        pm.registerEvents(LibrarianTradeListener(this), this)

        // Mob reward (economy)
        pm.registerEvents(MobRewardListener(this), this)

        // Mending integration with Blacksmithy
        pm.registerEvents(MendingListener(this), this)

        // Food consumption (Golden Apple = MP recovery)
        pm.registerEvents(FoodListener(this), this)

        // Stack size bonus based on production skills
        stackBonusListener = StackBonusListener(this)
        pm.registerEvents(stackBonusListener, this)
        stackBonusListener.startNearbyItemSyncTask()

        // Pick block fix (after StackBonusListener to handle maxStackSize mismatch)
        pm.registerEvents(PickBlockListener(this), this)

        // Runebook GUI
        runebookListener = RunebookListener(this)
        pm.registerEvents(runebookListener, this)

        // Skill book (スキルの書)
        pm.registerEvents(SkillBookListener(this), this)

        // Sleep
        pm.registerEvents(SleepListener(this), this)

        // Mob Limit (only if enabled)
        if (skillsConfig.chunkMobLimitEnabled) {
            pm.registerEvents(MobLimitListener(this), this)
            logger.info("Chunk Mob Limit enabled")
        }

        // Ender Dragon Scaling (only if enabled)
        if (skillsConfig.enderDragonScalingEnabled) {
            pm.registerEvents(EnderDragonListener(this), this)
            logger.info("Ender Dragon Scaling enabled")
        }

        // Party
        pm.registerEvents(PartyListener(this), this)
    }

    private fun registerCommands() {
        // Player commands
        val skillsCmd = SkillsCommand(this)
        getCommand("skills")?.setExecutor(skillsCmd)
        getCommand("skills")?.tabCompleter = skillsCmd
        val statsCmd = StatsCommand(this)
        getCommand("stats")?.setExecutor(statsCmd)
        getCommand("stats")?.tabCompleter = statsCmd
        val castCmd = CastCommand(this)
        getCommand("cast")?.setExecutor(castCmd)
        getCommand("cast")?.tabCompleter = castCmd
        val runeCmd = RuneCommand(this)
        getCommand("rune")?.setExecutor(runeCmd)
        getCommand("rune")?.tabCompleter = runeCmd

        // Thief commands
        getCommand("hide")?.setExecutor(HideCommand(this))
        getCommand("detect")?.setExecutor(DetectCommand(this))
        getCommand("snoop")?.setExecutor(SnoopCommand(this))
        getCommand("poison")?.setExecutor(PoisonCommand(this))

        // Taming commands
        getCommand("tame")?.setExecutor(TameCommand(this))
        getCommand("lore")?.setExecutor(LoreCommand(this))
        getCommand("evaluate")?.setExecutor(EvaluateCommand(this))
        getCommand("anatomy")?.setExecutor(AnatomyCommand(this))

        // Admin commands
        val adminCmd = SkillAdminCommand(this)
        getCommand("skilladmin")?.setExecutor(adminCmd)
        getCommand("skilladmin")?.tabCompleter = adminCmd

        // Crafting commands
        getCommand("arms")?.setExecutor(ArmsCommand(this))
        getCommand("scribe")?.setExecutor(ScribeCommand(this))

        // Sleep command
        sleepCommand = SleepCommand(this)
        getCommand("sleep")?.setExecutor(sleepCommand)

        // Dragon info command
        getCommand("dragoninfo")?.setExecutor(com.hacklab.minecraft.skills.command.DragonInfoCommand(this))

        // Party commands
        val partyCmd = PartyCommand(this)
        getCommand("party")?.setExecutor(partyCmd)
        getCommand("party")?.tabCompleter = partyCmd
        getCommand("pc")?.setExecutor(PartyChatCommand(this))
    }

    private fun createDatabase(): Database {
        val type = DatabaseType.fromConfig(skillsConfig.databaseType)
        val settings = DatabaseFactory.ConnectionSettings(
            type = type,
            sqliteFile = java.io.File(dataFolder, "skills.db"),
            host = skillsConfig.databaseHost,
            port = skillsConfig.databasePort,
            databaseName = skillsConfig.databaseName,
            user = skillsConfig.databaseUser,
            password = skillsConfig.databasePassword,
            poolMaxSize = skillsConfig.databasePoolMaxSize,
            poolMinIdle = skillsConfig.databasePoolMinIdle,
            connectionTimeoutMs = skillsConfig.databaseConnectionTimeoutMs
        )
        logger.info("Using ${type.name} database backend")
        return DatabaseFactory.createDatabase(settings, logger)
    }

    private fun startScheduledTasks() {
        // Auto-save task
        if (skillsConfig.autoSaveEnabled) {
            object : BukkitRunnable() {
                override fun run() {
                    playerDataManager.saveAllPlayers()
                    if (skillsConfig.debugMode) {
                        logger.info("Auto-saved player data")
                    }
                }
            }.runTaskTimerAsynchronously(
                this,
                skillsConfig.autoSaveInterval * 20L,
                skillsConfig.autoSaveInterval * 20L
            )
        }

        // Targeting timeout cleanup
        object : BukkitRunnable() {
            override fun run() {
                targetManager.cleanupExpired()
            }
        }.runTaskTimer(this, 20L, 20L) // Every second

        // Cooldown cleanup (every minute)
        object : BukkitRunnable() {
            override fun run() {
                cooldownManager.cleanupExpiredCooldowns()
            }
        }.runTaskTimerAsynchronously(this, 1200L, 1200L) // Every minute

        // VengefulMobs aggression task
        vengefulMobsManager.startAggressionTask()

        // Scoreboard update task (only if enabled)
        if (skillsConfig.scoreboardEnabled && ::scoreboardManager.isInitialized) {
            scoreboardManager.startUpdateTask()
        }

        // Stamina update task
        staminaManager.startUpdateTask()

        // Hide timeout checker
        hidingManager.startTimeoutChecker()

        // Natural mana regeneration (INT-based) every 5 seconds.
        // Independent of the scoreboard so it still runs when the scoreboard is disabled
        // and isn't affected by the scoreboard update interval.
        object : BukkitRunnable() {
            override fun run() {
                server.onlinePlayers.forEach { manaManager.processNaturalRegeneration(it) }
            }
        }.runTaskTimer(this, 100L, 100L)

        // Chunk limit cleanup (every 5 minutes)
        object : BukkitRunnable() {
            override fun run() {
                chunkLimitManager.cleanupExpired()
            }
        }.runTaskTimerAsynchronously(this, 6000L, 6000L) // Every 5 minutes

        // Stun cooldown cleanup (every 5 minutes)
        object : BukkitRunnable() {
            override fun run() {
                combatManager.cleanupStunCooldowns()
            }
        }.runTaskTimerAsynchronously(this, 6000L, 6000L) // Every 5 minutes
    }

    private fun registerAPI() {
        val api = SkillsAPIImpl(this)
        server.servicesManager.register(
            SkillsAPI::class.java,
            api,
            this,
            ServicePriority.Normal
        )
        logger.info("SkillsAPI registered for other plugins")
    }
}
