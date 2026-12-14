package com.hacklab.minecraft.skills.magic

import com.hacklab.minecraft.skills.Skills
import com.hacklab.minecraft.skills.i18n.MessageKey
import com.hacklab.minecraft.skills.skill.SkillType
import com.hacklab.minecraft.skills.skill.StatCalculator
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.SmallFireball
import org.bukkit.persistence.PersistentDataType
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitRunnable
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.random.Random

class SpellManager(private val plugin: Skills) {

    companion object {
        // Negative Jump Boost amplifier disables jumping.
        // Since 1.20.5 the amplifier is sent as a VarInt, so the old "128 wraps to -128"
        // trick no longer works and would instead grant a huge jump boost.
        const val NO_JUMP_AMPLIFIER = -128
    }

    // PDC keys for spell projectiles
    val spellCasterKey = NamespacedKey(plugin, "spell_caster")
    val spellDamageKey = NamespacedKey(plugin, "spell_damage")
    val spellTypeKey = NamespacedKey(plugin, "spell_type")

    // Entities currently receiving spell damage via damageMobBySpell (main thread only)
    private val spellDamageTargets: MutableSet<UUID> = mutableSetOf()

    /**
     * Attempt to cast a spell
     * @param targetPlayer For PLAYER_OR_SELF spells, the pre-selected target player (from command argument)
     */
    fun castSpell(player: Player, spell: SpellType, useScroll: Boolean = false, targetPlayer: Player? = null): CastResult {
        val data = plugin.playerDataManager.getPlayerData(player)

        // Check if using scroll
        if (useScroll) {
            // Scrolls bypass spellbook and reagent requirements, but still need mana.
            // Must match the cost actually charged in finalizeCast (consumeMana).
            if (!plugin.manaManager.hasEnoughMana(player, spell)) {
                plugin.messageSender.send(player, MessageKey.MAGIC_NO_MANA)
                return CastResult.NO_MANA
            }
        } else {
            // Check spellbook
            if (!plugin.spellbookManager.hasSpell(player, spell)) {
                plugin.messageSender.send(player, MessageKey.MAGIC_SPELL_NOT_IN_BOOK)
                return CastResult.NO_SPELLBOOK
            }

            // Check reagents
            if (!plugin.reagentManager.hasReagents(player, spell)) {
                plugin.messageSender.send(player, MessageKey.MAGIC_NO_REAGENTS)
                return CastResult.NO_REAGENTS
            }

            // Check mana
            if (!plugin.manaManager.hasEnoughMana(player, spell)) {
                plugin.messageSender.send(player, MessageKey.MAGIC_NO_MANA)
                return CastResult.NO_MANA
            }
        }

        // Start casting
        plugin.messageSender.send(player, MessageKey.MAGIC_CAST_START, "spell" to spell.displayName)

        // Start cast sequence (casting time is calculated by CastingManager)
        startCastSequence(player, spell, useScroll, targetPlayer)

        return CastResult.CASTING
    }

    private fun startCastSequence(player: Player, spell: SpellType, useScroll: Boolean, targetPlayer: Player? = null) {
        // Use the new CastingManager for casting with BossBar display
        plugin.castingManager.startCasting(player, spell, useScroll, targetPlayer)
    }

    /**
     * Raycast to find an entity in the player's line of sight
     */
    fun raycastForEntity(player: Player, maxDistance: Double): RaycastResult {
        val eyeLocation = player.eyeLocation
        val direction = eyeLocation.direction

        // First check for entities along the ray
        val rayTraceResult = player.world.rayTraceEntities(
            eyeLocation,
            direction,
            maxDistance,
            1.2  // Ray size for more forgiving target selection
        ) { entity -> entity != player && entity is LivingEntity }

        if (rayTraceResult != null && rayTraceResult.hitEntity != null) {
            return RaycastResult(
                rayTraceResult.hitEntity as? LivingEntity,
                rayTraceResult.hitPosition.toLocation(player.world)
            )
        }

        // If no entity hit, check for block
        val blockResult = player.world.rayTraceBlocks(
            eyeLocation,
            direction,
            maxDistance
        )

        val hitLocation = blockResult?.hitPosition?.toLocation(player.world)
            ?: eyeLocation.add(direction.multiply(maxDistance))

        return RaycastResult(null, hitLocation)
    }

    /**
     * Raycast to find a location (block or max range)
     */
    fun raycastForLocation(player: Player, maxDistance: Double): RaycastResult {
        val eyeLocation = player.eyeLocation
        val direction = eyeLocation.direction

        // Check for entities first (for area spells that can hit entities)
        val entityResult = player.world.rayTraceEntities(
            eyeLocation,
            direction,
            maxDistance,
            1.2  // Ray size for more forgiving target selection
        ) { entity -> entity != player && entity is LivingEntity }

        if (entityResult != null && entityResult.hitEntity != null) {
            return RaycastResult(
                entityResult.hitEntity as? LivingEntity,
                entityResult.hitPosition.toLocation(player.world)
            )
        }

        // Check for block
        val blockResult = player.world.rayTraceBlocks(
            eyeLocation,
            direction,
            maxDistance
        )

        val hitLocation = blockResult?.hitPosition?.toLocation(player.world)
            ?: eyeLocation.add(direction.multiply(maxDistance))

        return RaycastResult(null, hitLocation)
    }

    data class RaycastResult(
        val entity: LivingEntity?,
        val location: Location
    )

    /**
     * Finalize spell cast after targeting (if applicable)
     */
    fun finalizeCast(
        caster: Player,
        spell: SpellType,
        entityTarget: LivingEntity?,
        locationTarget: Location?,
        useScroll: Boolean
    ): Boolean {
        val data = plugin.playerDataManager.getPlayerData(caster)

        // Read scroll quality BEFORE consuming (consuming removes item from hand)
        val scrollQualityBonus = if (useScroll) {
            getScrollQualityBonus(caster, spell)
        } else 0.0

        // Re-validate resources at fire time: the player may have dropped reagents,
        // the scroll or lost mana during the cast. Fizzle without effect if so.
        if (!plugin.manaManager.hasEnoughMana(caster, spell)) {
            plugin.messageSender.send(caster, MessageKey.MAGIC_NO_MANA)
            return false
        }
        if (useScroll) {
            // Consume scroll (consumed on both success and failure, but not on cancel)
            if (!plugin.scrollManager.consumeScroll(caster, spell)) {
                plugin.messageSender.send(caster, MessageKey.MAGIC_SCROLL_MISSING, "spell" to spell.displayName)
                return false
            }
        } else if (!plugin.reagentManager.hasReagents(caster, spell)) {
            plugin.messageSender.send(caster, MessageKey.MAGIC_NO_REAGENTS)
            return false
        }

        // Calculate success chance
        val magerySkill = data.getSkillValue(SkillType.MAGERY)
        val intBonus = data.int / 5.0  // +20% at INT 100
        val baseSuccess = 50.0 + magerySkill - (spell.circle.number * 10) + intBonus
        // Scroll quality bonus (LQ +10%, NQ +20%, HQ +30%, EX +40%)
        val successChance = (baseSuccess + scrollQualityBonus).coerceIn(5.0, 100.0)

        // Roll for success
        if (Random.nextDouble() * 100 > successChance) {
            plugin.messageSender.send(caster, MessageKey.MAGIC_CAST_FAILED, "spell" to spell.displayName)
            // Play fizzle sound (fart-like "puff" sound)
            caster.world.playSound(caster.location, Sound.ENTITY_PLAYER_BURP, 0.5f, 0.5f)
            // Still consume resources on failure (reagents only if not using scroll)
            if (!useScroll) {
                plugin.reagentManager.consumeReagents(caster, spell)
            }
            plugin.manaManager.consumeMana(caster, spell)
            // Magery skill gain on failure too (UO spec: success/failure both trigger gain)
            if (!useScroll) {
                plugin.skillManager.tryGainSkill(caster, SkillType.MAGERY, spell.difficulty)
            }
            return false
        }

        // Consume resources
        if (!useScroll) {
            plugin.reagentManager.consumeReagents(caster, spell)
        }
        plugin.manaManager.consumeMana(caster, spell)

        // Try skill gain (only when casting from spellbook, not scrolls)
        if (!useScroll) {
            plugin.skillManager.tryGainSkill(caster, SkillType.MAGERY, spell.difficulty)
        }

        // Execute spell effect
        executeSpellEffect(caster, spell, entityTarget, locationTarget)

        plugin.messageSender.send(caster, MessageKey.MAGIC_CAST_SUCCESS, "spell" to spell.displayName)
        return true
    }

    private fun executeSpellEffect(
        caster: Player,
        spell: SpellType,
        entityTarget: LivingEntity?,
        locationTarget: Location?
    ) {
        val casterData = plugin.playerDataManager.getPlayerData(caster)
        val evalIntSkill = casterData.getSkillValue(SkillType.EVALUATING_INTELLIGENCE)
        val magerySkill = casterData.getSkillValue(SkillType.MAGERY)

        when (spell) {
            // === Attack Spells ===
            SpellType.MAGIC_ARROW -> {
                // Fire a magic projectile towards the target location
                val targetLoc = locationTarget ?: return
                val eyeLoc = caster.eyeLocation
                val world = eyeLoc.world ?: return

                // Calculate direction from caster to target
                val direction = targetLoc.clone().subtract(eyeLoc).toVector().normalize()
                val maxDistance = 30.0
                val speed = 1.0  // blocks per tick
                val calculatedDamage = StatCalculator.calculateMagicDamage(spell.baseDamage, magerySkill, evalIntSkill)

                // Play launch sound
                world.playSound(eyeLoc, Sound.ENTITY_ARROW_SHOOT, 1.0f, 1.5f)

                // Spawn initial particle at caster's position
                world.spawnParticle(Particle.WITCH, eyeLoc, 10, 0.2, 0.2, 0.2, 0.05)

                // Create projectile task with captured values
                val startX = eyeLoc.x
                val startY = eyeLoc.y
                val startZ = eyeLoc.z
                val dirX = direction.x
                val dirY = direction.y
                val dirZ = direction.z
                val casterRef = caster

                object : BukkitRunnable() {
                    var traveled = 0.0

                    override fun run() {
                        traveled += speed

                        // Calculate current position
                        val currentX = startX + dirX * traveled
                        val currentY = startY + dirY * traveled
                        val currentZ = startZ + dirZ * traveled
                        val currentLoc = Location(world, currentX, currentY, currentZ)

                        // Spawn trail particles (more visible)
                        world.spawnParticle(Particle.WITCH, currentLoc, 5, 0.1, 0.1, 0.1, 0.02)
                        world.spawnParticle(Particle.END_ROD, currentLoc, 2, 0.05, 0.05, 0.05, 0.0)

                        // Check for entity collision
                        val nearbyEntities = world.getNearbyEntities(currentLoc, 0.8, 0.8, 0.8)
                            .filterIsInstance<LivingEntity>()
                            .filter { it.uniqueId != casterRef.uniqueId }
                            .filter { it !is Player || !plugin.partyManager.isInSameParty(casterRef.uniqueId, it.uniqueId) }

                        if (nearbyEntities.isNotEmpty()) {
                            val hitTarget = nearbyEntities.first()
                            applyMagicDamage(casterRef, hitTarget, calculatedDamage)
                            // Impact effect
                            world.spawnParticle(Particle.WITCH, hitTarget.location.add(0.0, 1.0, 0.0), 20, 0.4, 0.4, 0.4, 0.1)
                            world.playSound(hitTarget.location, Sound.ENTITY_ARROW_HIT_PLAYER, 1.0f, 1.5f)
                            cancel()
                            return
                        }

                        // Check for block collision
                        if (currentLoc.block.type.isSolid) {
                            // Hit a block - impact effect
                            world.spawnParticle(Particle.WITCH, currentLoc, 15, 0.3, 0.3, 0.3, 0.1)
                            world.playSound(currentLoc, Sound.BLOCK_STONE_HIT, 0.5f, 1.5f)
                            cancel()
                            return
                        }

                        // Check max distance
                        if (traveled >= maxDistance) {
                            cancel()
                        }
                    }
                }.runTaskTimer(plugin, 1L, 1L)  // Start after 1 tick delay
            }

            SpellType.HARM -> {
                entityTarget?.let { target ->
                    val damage = StatCalculator.calculateMagicDamage(spell.baseDamage, magerySkill, evalIntSkill)
                    applyMagicDamage(caster, target, damage)
                    // Visual: Dark damage effect
                    target.world.spawnParticle(Particle.CRIT, target.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.5, 0.3, 0.1)
                    target.world.spawnParticle(Particle.SMOKE, target.location.add(0.0, 1.0, 0.0), 10, 0.3, 0.5, 0.3, 0.05)
                    target.world.playSound(target.location, Sound.ENTITY_PLAYER_HURT, 1.0f, 0.8f)
                }
            }

            SpellType.ENERGY_BOLT -> {
                entityTarget?.let { target ->
                    val damage = StatCalculator.calculateMagicDamage(spell.baseDamage, magerySkill, evalIntSkill)
                    applyMagicDamage(caster, target, damage)
                    // Visual: Purple energy bolt effect
                    val world = target.world
                    val targetLoc = target.location.add(0.0, 1.0, 0.0)
                    world.spawnParticle(Particle.DRAGON_BREATH, targetLoc, 30, 0.3, 0.5, 0.3, 0.1)
                    world.spawnParticle(Particle.END_ROD, targetLoc, 20, 0.4, 0.6, 0.4, 0.05)
                    world.spawnParticle(Particle.PORTAL, targetLoc, 25, 0.3, 0.5, 0.3, 0.2)
                    world.playSound(target.location, Sound.ENTITY_ENDERMAN_HURT, 1.0f, 1.5f)
                    world.playSound(target.location, Sound.ENTITY_ELDER_GUARDIAN_CURSE, 0.5f, 2.0f)
                }
            }

            SpellType.FIREBALL -> {
                // Spawn a real SmallFireball entity (like Blaze)
                val targetLoc = locationTarget ?: return
                val eyeLoc = caster.eyeLocation
                val world = eyeLoc.world ?: return

                // Calculate direction from caster to target
                val direction = targetLoc.clone().subtract(eyeLoc).toVector().normalize()
                val calculatedDamage = StatCalculator.calculateMagicDamage(spell.baseDamage, magerySkill, evalIntSkill)

                // Play launch sound
                world.playSound(eyeLoc, Sound.ENTITY_BLAZE_SHOOT, 1.0f, 1.0f)

                // Spawn the fireball slightly in front of the caster
                val spawnDir = direction.clone()
                val spawnLoc = eyeLoc.clone().add(spawnDir.clone().multiply(1.5))
                val fireball = world.spawn(spawnLoc, SmallFireball::class.java) { fb ->
                    fb.shooter = caster
                    fb.setDirection(spawnDir)
                    fb.setYield(0f)  // No block destruction
                    fb.setIsIncendiary(false)  // Don't set blocks on fire

                    // Store spell data in PDC
                    fb.persistentDataContainer.set(spellCasterKey, PersistentDataType.STRING, caster.uniqueId.toString())
                    fb.persistentDataContainer.set(spellDamageKey, PersistentDataType.DOUBLE, calculatedDamage)
                    fb.persistentDataContainer.set(spellTypeKey, PersistentDataType.STRING, spell.name)
                }

                // Set velocity for faster travel
                fireball.velocity = spawnDir.clone().multiply(1.5)
            }

            SpellType.LIGHTNING -> {
                // Strike lightning at target location or entity
                val targetLoc = entityTarget?.location ?: locationTarget ?: return
                val world = targetLoc.world ?: return
                val damage = StatCalculator.calculateMagicDamage(spell.baseDamage, magerySkill, evalIntSkill)

                // Strike lightning effect
                world.strikeLightningEffect(targetLoc)

                // Damage nearby entities
                world.getNearbyEntities(targetLoc, 2.0, 2.0, 2.0).forEach { entity ->
                    if (entity is LivingEntity && entity != caster) {
                        if (entity is Player && plugin.partyManager.isInSameParty(caster.uniqueId, entity.uniqueId)) return@forEach
                        applyMagicDamage(caster, entity, damage)
                        entity.fireTicks = 20  // Brief fire
                    }
                }
            }

            SpellType.FIRE_WALL -> {
                val targetLoc = locationTarget ?: return
                val world = targetLoc.world ?: return

                // Use player's yaw to calculate perpendicular direction for wall
                val yawRadians = Math.toRadians(caster.location.yaw.toDouble())
                // Wall is perpendicular to player's facing direction
                val perpX = kotlin.math.cos(yawRadians)
                val perpZ = kotlin.math.sin(yawRadians)

                val wallLength = 4  // 4 blocks wide
                val durationSeconds = 10 + (magerySkill / 10).toInt()  // 10-20 seconds
                val durationTicks = durationSeconds * 20
                // Fire Wall does damage per tick, so use lower per-tick damage
                val perTickDamage = StatCalculator.calculateMagicDamage(spell.baseDamage / 10.0, magerySkill, evalIntSkill)

                // Calculate wall positions (capture as primitive values)
                val wallPositions = mutableListOf<Triple<Double, Double, Double>>()

                for (i in -wallLength / 2..wallLength / 2) {
                    val x = targetLoc.x + perpX * i
                    val z = targetLoc.z + perpZ * i
                    // Use target's Y position (ground level where player clicked)
                    val y = targetLoc.y
                    wallPositions.add(Triple(x, y, z))
                }

                // Play initial sound
                world.playSound(targetLoc, Sound.ENTITY_BLAZE_SHOOT, 1.0f, 0.8f)
                world.playSound(targetLoc, Sound.BLOCK_FIRE_AMBIENT, 1.0f, 1.0f)

                // Capture references for runnable
                val casterRef = caster

                // Create fire wall effect task (every 2 ticks for performance)
                object : BukkitRunnable() {
                    var ticksRemaining = durationTicks

                    override fun run() {
                        if (ticksRemaining <= 0) {
                            // Final extinguish effect
                            wallPositions.forEach { (x, y, z) ->
                                world.spawnParticle(Particle.SMOKE, Location(world, x, y + 1.0, z), 10, 0.3, 0.5, 0.3, 0.02)
                            }
                            world.playSound(targetLoc, Sound.BLOCK_FIRE_EXTINGUISH, 1.0f, 1.0f)
                            cancel()
                            return
                        }

                        // Spawn fire particles at wall positions (tall flames)
                        wallPositions.forEach { (x, y, z) ->
                            // Ground level flames
                            world.spawnParticle(Particle.FLAME, Location(world, x, y + 0.5, z), 3, 0.1, 0.2, 0.1, 0.02)
                            // Mid-height flames
                            world.spawnParticle(Particle.FLAME, Location(world, x, y + 1.0, z), 4, 0.15, 0.3, 0.15, 0.03)
                            // Top flames
                            world.spawnParticle(Particle.FLAME, Location(world, x, y + 1.5, z), 2, 0.1, 0.2, 0.1, 0.02)
                            // Smoke rising
                            world.spawnParticle(Particle.SMOKE, Location(world, x, y + 2.0, z), 1, 0.1, 0.1, 0.1, 0.01)
                        }

                        // Play fire sound occasionally
                        if (ticksRemaining % 20 == 0) {
                            world.playSound(targetLoc, Sound.BLOCK_FIRE_AMBIENT, 0.5f, 1.0f)
                        }

                        // Apply damage every 10 ticks (0.5 seconds)
                        if (ticksRemaining % 10 == 0) {
                            wallPositions.forEach { (x, y, z) ->
                                val pos = Location(world, x, y + 1.0, z)
                                world.getNearbyEntities(pos, 1.0, 2.0, 1.0).forEach { entity ->
                                    if (entity is LivingEntity) {
                                        if (entity is Player && plugin.partyManager.isInSameParty(casterRef.uniqueId, entity.uniqueId)) return@forEach
                                        if (entity is Player) {
                                            applyMagicDamage(casterRef, entity, perTickDamage)
                                        } else {
                                            damageMobBySpell(casterRef, entity, perTickDamage)
                                        }
                                        entity.fireTicks = 60  // Set on fire
                                    }
                                }
                            }
                        }

                        ticksRemaining -= 2
                    }
                }.runTaskTimer(plugin, 0L, 2L)
            }

            SpellType.MIND_BLAST -> {
                entityTarget?.let { target ->
                    if (target is Player) {
                        // Drain hunger (mana equivalent)
                        val currentFood = target.foodLevel
                        target.foodLevel = (currentFood - 3).coerceAtLeast(0)
                        plugin.skillManager.tryGainSkill(caster, SkillType.EVALUATING_INTELLIGENCE, 50)
                        // Visual: Mind effect
                        target.world.spawnParticle(Particle.ENCHANT, target.location.add(0.0, 2.0, 0.0), 30, 0.3, 0.3, 0.3, 0.5)
                        target.world.playSound(target.location, Sound.ENTITY_ILLUSIONER_CAST_SPELL, 1.0f, 0.5f)
                    }
                }
            }

            SpellType.EXPLOSION -> {
                val targetLoc = locationTarget ?: entityTarget?.location ?: return
                val world = targetLoc.world ?: return
                val radius = 5.0

                // Apply magic damage to nearby entities (before explosion visual)
                world.getNearbyEntities(targetLoc, radius, radius, radius).forEach { entity ->
                    if (entity is LivingEntity && entity != caster) {
                        if (entity is Player && plugin.partyManager.isInSameParty(caster.uniqueId, entity.uniqueId)) return@forEach
                        val distance = entity.location.distance(targetLoc)
                        val falloff = 1.0 - (distance / radius)
                        val damage = StatCalculator.calculateMagicDamage(spell.baseDamage * falloff, magerySkill, evalIntSkill)
                        applyMagicDamage(caster, entity, damage)
                    }
                }

                // TNT-style explosion visual (no block damage, no fire)
                // Power 2.0 gives good visual without destroying blocks when setBlockBreak is false
                world.createExplosion(targetLoc, 2.0f, false, false, caster)

                // Extra particles for magical effect
                world.spawnParticle(Particle.FLASH, targetLoc, 1, 0.0, 0.0, 0.0, 0.0)
                world.spawnParticle(Particle.SMOKE, targetLoc, 30, 1.5, 1.5, 1.5, 0.1)
            }

            SpellType.METEOR_SWARM -> {
                val targetLoc = locationTarget ?: entityTarget?.location ?: return
                val world = targetLoc.world ?: return
                val radius = 8.0
                val baseDamage = spell.baseDamage
                val casterRef = caster

                // Play initial sound
                world.playSound(targetLoc, Sound.ENTITY_BLAZE_SHOOT, 2.0f, 0.5f)

                // Spawn falling meteors from the sky
                val meteorCount = 5 + (magerySkill / 20).toInt()  // 5-10 meteors
                object : BukkitRunnable() {
                    var meteorsSpawned = 0

                    override fun run() {
                        if (meteorsSpawned >= meteorCount) {
                            cancel()
                            return
                        }

                        // Random position within radius
                        val offsetX = (Random.nextDouble() - 0.5) * radius * 2
                        val offsetZ = (Random.nextDouble() - 0.5) * radius * 2
                        val impactLoc = targetLoc.clone().add(offsetX, 0.0, offsetZ)
                        val startLoc = impactLoc.clone().add(0.0, 15.0, 0.0)

                        // Spawn falling fireball entity
                        val fireball = world.spawn(startLoc, SmallFireball::class.java) { fb ->
                            fb.shooter = casterRef
                            fb.setDirection(Vector(0.0, -1.0, 0.0))
                            fb.setYield(0f)
                            fb.setIsIncendiary(false)
                            // Mark as meteor
                            fb.persistentDataContainer.set(spellCasterKey, PersistentDataType.STRING, casterRef.uniqueId.toString())
                            fb.persistentDataContainer.set(spellDamageKey, PersistentDataType.DOUBLE,
                                StatCalculator.calculateMagicDamage(baseDamage * 0.3, magerySkill, evalIntSkill))
                            fb.persistentDataContainer.set(spellTypeKey, PersistentDataType.STRING, "METEOR")
                        }
                        fireball.velocity = Vector(0.0, -1.5, 0.0)

                        // Trailing particles
                        world.spawnParticle(Particle.FLAME, startLoc, 10, 0.3, 0.3, 0.3, 0.05)
                        world.playSound(startLoc, Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 0.5f, 0.5f)

                        meteorsSpawned++
                    }
                }.runTaskTimer(plugin, 0L, 4L)  // Spawn meteor every 4 ticks (0.2 sec)

                // Apply main damage after short delay
                object : BukkitRunnable() {
                    override fun run() {
                        world.getNearbyEntities(targetLoc, radius, radius, radius).forEach { entity ->
                            if (entity is LivingEntity && entity != casterRef) {
                                if (entity is Player && plugin.partyManager.isInSameParty(casterRef.uniqueId, entity.uniqueId)) return@forEach
                                val distance = entity.location.distance(targetLoc)
                                val falloff = 1.0 - (distance / radius)
                                val damage = StatCalculator.calculateMagicDamage(baseDamage * falloff, magerySkill, evalIntSkill)
                                applyMagicDamage(casterRef, entity, damage)
                                entity.fireTicks = 100
                            }
                        }
                        // Final explosion effect
                        world.createExplosion(targetLoc, 0f, false, false)
                        world.playSound(targetLoc, Sound.ENTITY_GENERIC_EXPLODE, 2.0f, 0.8f)
                    }
                }.runTaskLater(plugin, 40L)  // 2 seconds after cast
            }

            // === Healing Spells (can target self or other players) ===
            SpellType.HEAL -> {
                val target = (entityTarget as? Player) ?: caster
                val healAmount = 3.0 + (magerySkill / 25.0)  // 3-7 HP (spec: 3 + Magery/25)
                plugin.combatManager.healPlayer(target, healAmount * 10)
                if (target == caster) {
                    plugin.messageSender.send(caster, MessageKey.HEAL_AMOUNT, "amount" to healAmount.toInt())
                } else {
                    plugin.messageSender.send(caster, MessageKey.HEAL_TARGET, "target" to target.name, "amount" to healAmount.toInt())
                    plugin.messageSender.send(target, MessageKey.HEAL_SELF, "caster" to caster.name, "amount" to healAmount.toInt())
                }
                // Visual: Green hearts on target
                target.world.spawnParticle(Particle.HEART, target.location.add(0.0, 1.5, 0.0), 8, 0.3, 0.3, 0.3, 0.0)
                target.world.spawnParticle(Particle.HAPPY_VILLAGER, target.location.add(0.0, 1.0, 0.0), 15, 0.4, 0.5, 0.4, 0.0)
                target.world.playSound(target.location, Sound.ENTITY_PLAYER_LEVELUP, 0.5f, 1.5f)
            }

            SpellType.CURE -> {
                val target = (entityTarget as? Player) ?: caster
                target.removePotionEffect(PotionEffectType.POISON)
                target.removePotionEffect(PotionEffectType.WITHER)
                target.removePotionEffect(PotionEffectType.WEAKNESS)
                target.removePotionEffect(PotionEffectType.SLOWNESS)
                // Visual: Cleansing effect on target
                target.world.spawnParticle(Particle.END_ROD, target.location.add(0.0, 1.0, 0.0), 20, 0.4, 0.6, 0.4, 0.05)
                target.world.playSound(target.location, Sound.BLOCK_BEACON_ACTIVATE, 0.8f, 1.5f)
            }

            SpellType.GREATER_HEAL -> {
                val target = (entityTarget as? Player) ?: caster
                val healAmount = 8.0 + (magerySkill / 15.0)  // 8-14.7 HP (spec: 8 + Magery/15)
                plugin.combatManager.healPlayer(target, healAmount * 10)
                if (target == caster) {
                    plugin.messageSender.send(caster, MessageKey.HEAL_AMOUNT, "amount" to healAmount.toInt())
                } else {
                    plugin.messageSender.send(caster, MessageKey.HEAL_TARGET, "target" to target.name, "amount" to healAmount.toInt())
                    plugin.messageSender.send(target, MessageKey.HEAL_SELF, "caster" to caster.name, "amount" to healAmount.toInt())
                }
                // Visual: Intense healing on target
                target.world.spawnParticle(Particle.HEART, target.location.add(0.0, 1.5, 0.0), 15, 0.5, 0.5, 0.5, 0.0)
                target.world.spawnParticle(Particle.HAPPY_VILLAGER, target.location.add(0.0, 1.0, 0.0), 30, 0.5, 0.8, 0.5, 0.0)
                target.world.spawnParticle(Particle.END_ROD, target.location.add(0.0, 0.5, 0.0), 20, 0.3, 1.0, 0.3, 0.02)
                target.world.playSound(target.location, Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f)
            }

            // === Buff Spells (can target self or other players) ===
            SpellType.BLESS -> {
                val target = (entityTarget as? Player) ?: caster
                val duration = 600 + (magerySkill * 4).toInt()  // 30s + Magery/5 sec (spec)
                target.addPotionEffect(PotionEffect(PotionEffectType.STRENGTH, duration, 0))
                // Visual: Golden blessing on target
                target.world.spawnParticle(Particle.ENCHANT, target.location.add(0.0, 1.5, 0.0), 40, 0.5, 0.8, 0.5, 0.5)
                target.world.spawnParticle(Particle.ENCHANT, target.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.5, 0.3, 0.5)
                target.world.playSound(target.location, Sound.BLOCK_BEACON_POWER_SELECT, 1.0f, 1.2f)
            }

            SpellType.FLY -> {
                // Check already flying
                if (plugin.activeSpellManager.hasEffect(caster.uniqueId, SpellType.FLY)) {
                    plugin.messageSender.send(caster, MessageKey.FLY_ALREADY_FLYING)
                    return
                }
                // Start fly effect via ActiveSpellManager
                plugin.activeSpellManager.addEffect(FlyEffect(caster.uniqueId, plugin))
            }

            SpellType.PROTECTION -> {
                val target = (entityTarget as? Player) ?: caster
                val duration = 600 + (magerySkill * 4).toInt()  // 30s + Magery/5 sec (spec)
                target.addPotionEffect(PotionEffect(PotionEffectType.RESISTANCE, duration, 0))
                // Visual: Shield effect on target
                target.world.spawnParticle(Particle.ENCHANTED_HIT, target.location.add(0.0, 1.0, 0.0), 30, 0.5, 0.8, 0.5, 0.3)
                target.world.spawnParticle(Particle.SOUL_FIRE_FLAME, target.location.add(0.0, 0.5, 0.0), 15, 0.6, 0.1, 0.6, 0.0)
                target.world.playSound(target.location, Sound.ITEM_ARMOR_EQUIP_DIAMOND, 1.0f, 0.8f)
            }

            SpellType.INVISIBILITY -> {
                val target = (entityTarget as? Player) ?: caster
                val duration = 400 + (magerySkill * 4).toInt()  // 20s + Magery/5 sec (spec)
                target.addPotionEffect(PotionEffect(PotionEffectType.INVISIBILITY, duration, 0))
                // Visual: Fade effect on target
                target.world.spawnParticle(Particle.SNEEZE, target.location.add(0.0, 1.0, 0.0), 20, 0.4, 0.6, 0.4, 0.02)
                target.world.playSound(target.location, Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1.0f, 1.0f)
            }

            // === Utility Spells ===
            SpellType.CREATE_FOOD -> {
                // Create cooked beef (steak) in player's inventory
                val steakAmount = 1 + (magerySkill / 25).toInt()  // 1-5 steaks based on skill
                val steak = org.bukkit.inventory.ItemStack(Material.COOKED_BEEF, steakAmount)
                val leftover = caster.inventory.addItem(steak)

                // If inventory full, drop on ground
                if (leftover.isNotEmpty()) {
                    leftover.values.forEach { item ->
                        plugin.stackBonusManager.applyStackBonusWithSync(item, caster)
                        caster.world.dropItemNaturally(caster.location, item)
                    }
                }

                // Visual: Food appearing effect
                caster.world.spawnParticle(Particle.HAPPY_VILLAGER, caster.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.3, 0.3, 0.0)
                caster.world.playSound(caster.location, Sound.ENTITY_ITEM_PICKUP, 1.0f, 1.0f)
            }

            SpellType.NIGHT_SIGHT -> {
                val target = (entityTarget as? Player) ?: caster
                val duration = 1200 + (magerySkill * 4).toInt()  // 60s + Magery/5 sec (spec)
                target.addPotionEffect(PotionEffect(PotionEffectType.NIGHT_VISION, duration, 0))
                // Visual: Eye glow
                target.world.spawnParticle(Particle.END_ROD, target.eyeLocation, 10, 0.1, 0.1, 0.1, 0.02)
                target.world.playSound(target.location, Sound.ENTITY_ENDERMAN_TELEPORT, 0.5f, 1.5f)
            }

            SpellType.FEATHER_FALL -> {
                val target = (entityTarget as? Player) ?: caster
                val duration = 600 + (magerySkill * 4).toInt()  // 30s + Magery/5 sec
                target.addPotionEffect(PotionEffect(PotionEffectType.SLOW_FALLING, duration, 0))
                // Visual: Feather effect
                target.world.spawnParticle(Particle.CLOUD, target.location.add(0.0, 0.5, 0.0), 20, 0.4, 0.2, 0.4, 0.02)
                target.world.spawnParticle(Particle.END_ROD, target.location.add(0.0, 1.0, 0.0), 10, 0.3, 0.5, 0.3, 0.01)
                target.world.playSound(target.location, Sound.ENTITY_ENDER_DRAGON_FLAP, 0.5f, 1.5f)
            }

            SpellType.WATER_BREATHING -> {
                val target = (entityTarget as? Player) ?: caster
                val duration = 1200 + (magerySkill * 4).toInt()  // 60s + Magery/5 sec
                target.addPotionEffect(PotionEffect(PotionEffectType.WATER_BREATHING, duration, 0))
                // Visual: Bubble effect
                target.world.spawnParticle(Particle.BUBBLE_POP, target.location.add(0.0, 1.0, 0.0), 25, 0.3, 0.5, 0.3, 0.02)
                target.world.spawnParticle(Particle.DRIPPING_WATER, target.location.add(0.0, 1.5, 0.0), 15, 0.4, 0.3, 0.4, 0.0)
                target.world.playSound(target.location, Sound.ENTITY_DOLPHIN_SPLASH, 0.8f, 1.2f)
            }

            SpellType.TELEPORT -> {
                locationTarget?.let { loc ->
                    val maxRange = 15.0
                    if (loc.distance(caster.location) <= maxRange) {
                        // Visual: Departure effect
                        caster.world.spawnParticle(Particle.PORTAL, caster.location.add(0.0, 1.0, 0.0), 50, 0.3, 0.5, 0.3, 0.5)
                        caster.world.playSound(caster.location, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 1.0f)
                        // Find safe location (not inside blocks)
                        val safeLoc = loc.clone()
                        safeLoc.y = loc.world?.getHighestBlockYAt(loc)?.toDouble()?.plus(1) ?: loc.y
                        caster.teleport(safeLoc)
                        // Visual: Arrival effect
                        caster.world.spawnParticle(Particle.PORTAL, safeLoc.add(0.0, 1.0, 0.0), 50, 0.3, 0.5, 0.3, 0.5)
                        caster.world.playSound(safeLoc, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 1.2f)
                    }
                }
            }

            SpellType.MARK -> {
                // Mark the held rune with current location
                val rune = plugin.runeManager.getHeldRune(caster)
                if (rune != null) {
                    val loc = caster.location
                    val locationName = "${loc.world?.name ?: "World"} (${loc.blockX}, ${loc.blockY}, ${loc.blockZ})"
                    plugin.runeManager.markRune(rune, loc, locationName)
                    // Visual: Rune marking
                    caster.world.spawnParticle(Particle.ENCHANT, loc.add(0.0, 0.5, 0.0), 40, 0.5, 0.2, 0.5, 0.3)
                    caster.world.playSound(loc, Sound.BLOCK_ENCHANTMENT_TABLE_USE, 1.0f, 1.0f)
                }
            }

            SpellType.RECALL -> {
                // Check for runebook pending location first
                var targetLoc = plugin.runebookListener.getPendingRecallLocation(caster)

                // Fall back to held rune if no runebook location
                if (targetLoc == null) {
                    val rune = plugin.runeManager.getMarkedRune(caster)
                    if (rune != null) {
                        targetLoc = plugin.runeManager.getMarkedLocation(rune)
                    }
                }

                if (targetLoc != null) {
                    // Visual: Departure
                    caster.world.spawnParticle(Particle.REVERSE_PORTAL, caster.location.add(0.0, 1.0, 0.0), 60, 0.3, 0.8, 0.3, 0.1)
                    caster.world.playSound(caster.location, Sound.BLOCK_PORTAL_TRAVEL, 0.5f, 1.5f)
                    caster.teleport(targetLoc)
                    // Visual: Arrival
                    caster.world.spawnParticle(Particle.REVERSE_PORTAL, targetLoc.clone().add(0.0, 1.0, 0.0), 60, 0.3, 0.8, 0.3, 0.1)
                }
            }

            SpellType.PARALYZE -> {
                entityTarget?.let { target ->
                    if (target is LivingEntity) {
                        val duration = 40 + (magerySkill / 2).toInt()  // 2-4.5 seconds
                        target.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, duration, 100))
                        target.addPotionEffect(PotionEffect(PotionEffectType.JUMP_BOOST, duration, NO_JUMP_AMPLIFIER))
                        // Visual: Freeze effect
                        target.world.spawnParticle(Particle.SNOWFLAKE, target.location.add(0.0, 1.0, 0.0), 30, 0.4, 0.6, 0.4, 0.02)
                        target.world.spawnParticle(Particle.ELECTRIC_SPARK, target.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.5, 0.3, 0.05)
                        target.world.playSound(target.location, Sound.BLOCK_GLASS_BREAK, 0.8f, 1.5f)
                    }
                }
            }

            SpellType.GATE_TRAVEL -> {
                // Check for runebook pending location first
                var targetLoc = plugin.runebookListener.getPendingGateLocation(caster)

                // Fall back to held rune if no runebook location
                if (targetLoc == null) {
                    val rune = plugin.runeManager.getMarkedRune(caster)
                    if (rune != null) {
                        targetLoc = plugin.runeManager.getMarkedLocation(rune)
                    }
                }

                if (targetLoc != null) {
                    // Close any existing gate from this player first
                    plugin.gateManager.closeGatesForPlayer(caster.uniqueId)

                    // Gate duration is fixed at 30 seconds (UO-style)
                    val durationSeconds = 30
                    val durationTicks = durationSeconds * 20

                    // Spawn gate 2 blocks in front of caster so they don't immediately enter
                    val casterLoc = caster.location.clone()
                    val direction = casterLoc.direction.setY(0).normalize()
                    val gateLocation = casterLoc.add(direction.multiply(2.0))

                    // Create bidirectional gate
                    plugin.gateManager.createGate(
                        caster = caster,
                        locationA = gateLocation,
                        locationB = targetLoc.clone(),
                        durationTicks = durationTicks
                    )

                    plugin.messageSender.send(caster, MessageKey.GATE_CREATED,
                        "duration" to durationSeconds.toString())
                }
            }

            // === 1st Circle - Debuff Spells ===
            SpellType.CLUMSY -> {
                entityTarget?.let { target ->
                    val duration = 200 + (magerySkill * 4).toInt()  // 10-30 seconds
                    (target as? LivingEntity)?.addPotionEffect(
                        PotionEffect(PotionEffectType.SLOWNESS, duration, 0)
                    )
                    plugin.messageSender.send(caster, MessageKey.MAGIC_CLUMSY_CAST, "target" to target.name)
                    // Visual: Purple debuff effect
                    target.world.spawnParticle(Particle.WITCH, target.location.add(0.0, 1.0, 0.0), 20, 0.3, 0.5, 0.3, 0.05)
                    target.world.playSound(target.location, Sound.ENTITY_ILLUSIONER_CAST_SPELL, 0.8f, 0.6f)
                }
            }

            SpellType.WEAKEN -> {
                entityTarget?.let { target ->
                    val duration = 200 + (magerySkill * 4).toInt()  // 10-30 seconds
                    (target as? LivingEntity)?.addPotionEffect(
                        PotionEffect(PotionEffectType.WEAKNESS, duration, 0)
                    )
                    plugin.messageSender.send(caster, MessageKey.MAGIC_WEAKEN_CAST, "target" to target.name)
                    // Visual: Dark debuff effect
                    target.world.spawnParticle(Particle.SMOKE, target.location.add(0.0, 1.0, 0.0), 20, 0.3, 0.5, 0.3, 0.05)
                    target.world.playSound(target.location, Sound.ENTITY_ILLUSIONER_CAST_SPELL, 0.8f, 0.5f)
                }
            }

            // === 2nd Circle - Buff Spells ===
            SpellType.AGILITY -> {
                val target = (entityTarget as? Player) ?: caster
                val duration = 400 + (magerySkill * 4).toInt()  // 20s + Magery/5 sec
                target.addPotionEffect(PotionEffect(PotionEffectType.SPEED, duration, 0))
                plugin.messageSender.send(caster, MessageKey.MAGIC_AGILITY_CAST)
                // Visual: Swift wind effect
                target.world.spawnParticle(Particle.CLOUD, target.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.5, 0.3, 0.05)
                target.world.spawnParticle(Particle.SWEEP_ATTACK, target.location.add(0.0, 0.5, 0.0), 5, 0.5, 0.2, 0.5, 0.0)
                target.world.playSound(target.location, Sound.ENTITY_BREEZE_WIND_BURST, 0.8f, 1.5f)
            }

            SpellType.STRENGTH -> {
                val target = (entityTarget as? Player) ?: caster
                val duration = 400 + (magerySkill * 4).toInt()  // 20s + Magery/5 sec
                target.addPotionEffect(PotionEffect(PotionEffectType.STRENGTH, duration, 0))
                plugin.messageSender.send(caster, MessageKey.MAGIC_STRENGTH_CAST)
                // Visual: Power aura
                target.world.spawnParticle(Particle.CRIT, target.location.add(0.0, 1.0, 0.0), 20, 0.4, 0.6, 0.4, 0.1)
                target.world.spawnParticle(Particle.FLAME, target.location.add(0.0, 0.5, 0.0), 10, 0.3, 0.3, 0.3, 0.02)
                target.world.playSound(target.location, Sound.ENTITY_PLAYER_ATTACK_STRONG, 1.0f, 0.8f)
            }

            SpellType.CUNNING -> {
                val target = (entityTarget as? Player) ?: caster
                val duration = 400 + (magerySkill * 4).toInt()  // 20s + Magery/5 sec
                target.addPotionEffect(PotionEffect(PotionEffectType.LUCK, duration, 0))
                plugin.messageSender.send(caster, MessageKey.MAGIC_CUNNING_CAST)
                // Visual: Mind sharpening
                target.world.spawnParticle(Particle.ENCHANT, target.eyeLocation, 30, 0.3, 0.3, 0.3, 0.5)
                target.world.spawnParticle(Particle.END_ROD, target.eyeLocation, 10, 0.2, 0.2, 0.2, 0.02)
                target.world.playSound(target.location, Sound.BLOCK_BEACON_ACTIVATE, 0.8f, 1.8f)
            }

            // === 3rd Circle - Debuff Spells ===
            SpellType.POISON -> {
                entityTarget?.let { target ->
                    val duration = 100 + (magerySkill * 2).toInt()  // 5-15 seconds
                    val amplifier = (magerySkill / 40).toInt().coerceIn(0, 2)  // Level 0-2
                    (target as? LivingEntity)?.addPotionEffect(
                        PotionEffect(PotionEffectType.POISON, duration, amplifier)
                    )
                    plugin.messageSender.send(caster, MessageKey.MAGIC_POISON_CAST, "target" to target.name)
                    // Visual: Poison cloud
                    target.world.spawnParticle(Particle.ITEM_SLIME, target.location.add(0.0, 1.0, 0.0), 25, 0.4, 0.5, 0.4, 0.05)
                    target.world.spawnParticle(Particle.HAPPY_VILLAGER, target.location.add(0.0, 1.0, 0.0), 10, 0.3, 0.4, 0.3, 0.0)
                    target.world.playSound(target.location, Sound.ENTITY_PUFFER_FISH_BLOW_UP, 0.8f, 0.6f)
                }
            }

            // === 4th Circle - Debuff Spells ===
            SpellType.CURSE -> {
                entityTarget?.let { target ->
                    val duration = 200 + (magerySkill * 4).toInt()  // 10-30 seconds
                    (target as? LivingEntity)?.let { living ->
                        living.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, duration, 0))
                        living.addPotionEffect(PotionEffect(PotionEffectType.WEAKNESS, duration, 0))
                        living.addPotionEffect(PotionEffect(PotionEffectType.MINING_FATIGUE, duration, 0))
                    }
                    plugin.messageSender.send(caster, MessageKey.MAGIC_CURSE_CAST, "target" to target.name)
                    // Visual: Dark curse effect
                    target.world.spawnParticle(Particle.WITCH, target.location.add(0.0, 1.0, 0.0), 30, 0.4, 0.6, 0.4, 0.08)
                    target.world.spawnParticle(Particle.SOUL, target.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.5, 0.3, 0.03)
                    target.world.playSound(target.location, Sound.ENTITY_ELDER_GUARDIAN_CURSE, 0.8f, 0.6f)
                }
            }

            // === 4th Circle - Utility Spells ===
            SpellType.ARCH_CURE -> {
                val center = caster.location
                val range = 5.0
                var curedCount = 0
                caster.world.getNearbyEntities(center, range, range, range)
                    .filterIsInstance<Player>()
                    .forEach { target ->
                        target.removePotionEffect(PotionEffectType.POISON)
                        target.removePotionEffect(PotionEffectType.WITHER)
                        target.removePotionEffect(PotionEffectType.WEAKNESS)
                        target.removePotionEffect(PotionEffectType.SLOWNESS)
                        target.removePotionEffect(PotionEffectType.NAUSEA)
                        target.removePotionEffect(PotionEffectType.BLINDNESS)
                        curedCount++
                        // Visual per target
                        target.world.spawnParticle(Particle.END_ROD, target.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.5, 0.3, 0.03)
                    }
                plugin.messageSender.send(caster, MessageKey.MAGIC_ARCH_CURE_CAST, "count" to curedCount)
                // Visual: Large healing wave
                caster.world.spawnParticle(Particle.HAPPY_VILLAGER, center.add(0.0, 1.0, 0.0), 50, range, 1.0, range, 0.0)
                caster.world.playSound(center, Sound.BLOCK_BEACON_ACTIVATE, 1.0f, 1.5f)
            }

            SpellType.MANA_DRAIN -> {
                entityTarget?.let { target ->
                    if (target is Player) {
                        val targetData = plugin.playerDataManager.getPlayerData(target)
                        val drainAmount = 2.0 + (magerySkill / 20.0)  // 2-7 mana
                        val actualDrain = minOf(drainAmount, targetData.mana)

                        targetData.mana = (targetData.mana - actualDrain).coerceAtLeast(0.0)
                        casterData.mana = (casterData.mana + actualDrain).coerceAtMost(20.0)

                        plugin.messageSender.send(caster, MessageKey.MAGIC_MANA_DRAIN_CAST,
                            "target" to target.name, "amount" to actualDrain.toInt())
                        // Visual: Mana drain effect
                        target.world.spawnParticle(Particle.WITCH, target.location.add(0.0, 1.0, 0.0), 20, 0.3, 0.5, 0.3, 0.05)
                        caster.world.spawnParticle(Particle.ENCHANT, caster.location.add(0.0, 1.0, 0.0), 20, 0.3, 0.5, 0.3, 0.3)
                        target.world.playSound(target.location, Sound.ENTITY_ILLUSIONER_CAST_SPELL, 0.8f, 0.5f)
                    }
                }
            }

            // === 6th Circle - Utility Spells ===
            SpellType.REVEAL -> {
                val center = caster.location
                val range = 8.0
                val revealed = plugin.hidingManager.revealInArea(center, range, caster)
                if (revealed.isNotEmpty()) {
                    plugin.messageSender.send(caster, MessageKey.MAGIC_REVEAL_FOUND, "count" to revealed.size)
                } else {
                    plugin.messageSender.send(caster, MessageKey.MAGIC_REVEAL_NONE)
                }
                // Visual: Detection pulse
                caster.world.spawnParticle(Particle.END_ROD, center.add(0.0, 1.0, 0.0), 100, range, 2.0, range, 0.0)
                caster.world.playSound(center, Sound.BLOCK_BEACON_POWER_SELECT, 1.0f, 1.5f)
            }

            SpellType.MASS_CURSE -> {
                val center = caster.location
                val range = 5.0
                val duration = 200 + (magerySkill * 4).toInt()
                var cursedCount = 0
                caster.world.getNearbyEntities(center, range, range, range)
                    .filterIsInstance<LivingEntity>()
                    .filter { it != caster }
                    .filter { it !is Player || !plugin.partyManager.isInSameParty(caster.uniqueId, it.uniqueId) }
                    .forEach { target ->
                        target.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, duration, 0))
                        target.addPotionEffect(PotionEffect(PotionEffectType.WEAKNESS, duration, 0))
                        cursedCount++
                        // Visual per target
                        target.world.spawnParticle(Particle.WITCH, target.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.5, 0.3, 0.05)
                    }
                plugin.messageSender.send(caster, MessageKey.MAGIC_MASS_CURSE_CAST, "count" to cursedCount)
                // Visual: Dark wave
                caster.world.spawnParticle(Particle.SOUL, center.add(0.0, 1.0, 0.0), 80, range, 1.0, range, 0.02)
                caster.world.playSound(center, Sound.ENTITY_ELDER_GUARDIAN_CURSE, 1.0f, 0.5f)
            }

            SpellType.DISPEL -> {
                entityTarget?.let { target ->
                    val buffsToRemove = listOf(
                        PotionEffectType.STRENGTH,
                        PotionEffectType.SPEED,
                        PotionEffectType.RESISTANCE,
                        PotionEffectType.INVISIBILITY,
                        PotionEffectType.REGENERATION,
                        PotionEffectType.FIRE_RESISTANCE,
                        PotionEffectType.LUCK
                    )
                    (target as? LivingEntity)?.let { living ->
                        buffsToRemove.forEach { effect -> living.removePotionEffect(effect) }
                        // If target is summoned creature, remove it
                        if (plugin.summonManager.isSummoned(living)) {
                            plugin.summonManager.dispelSummon(living)
                        }
                    }
                    // Cancel ongoing spell effects (Fly, etc.)
                    if (target is Player) {
                        plugin.activeSpellManager.cancelEffects(target.uniqueId, com.hacklab.minecraft.skills.magic.EndReason.DISPELLED)
                    }
                    plugin.messageSender.send(caster, MessageKey.MAGIC_DISPEL_CAST, "target" to target.name)
                    // Visual: Dispel effect
                    target.world.spawnParticle(Particle.ELECTRIC_SPARK, target.location.add(0.0, 1.0, 0.0), 30, 0.4, 0.6, 0.4, 0.1)
                    target.world.playSound(target.location, Sound.BLOCK_BEACON_DEACTIVATE, 1.0f, 1.5f)
                }
            }

            // === 7th Circle - Utility Spells ===
            SpellType.MANA_VAMPIRE -> {
                entityTarget?.let { target ->
                    if (target is Player) {
                        val targetData = plugin.playerDataManager.getPlayerData(target)
                        val drainAmount = 4.0 + (magerySkill / 15.0)  // 4-10 mana (stronger than Mana Drain)
                        val actualDrain = minOf(drainAmount, targetData.mana)

                        targetData.mana = (targetData.mana - actualDrain).coerceAtLeast(0.0)
                        casterData.mana = (casterData.mana + actualDrain).coerceAtMost(20.0)

                        plugin.messageSender.send(caster, MessageKey.MAGIC_MANA_VAMPIRE_CAST,
                            "target" to target.name, "amount" to actualDrain.toInt())
                        // Visual: Intense mana drain
                        spawnParticleLine(target.location.add(0.0, 1.0, 0.0), caster.location.add(0.0, 1.0, 0.0), Particle.WITCH, 20)
                        target.world.spawnParticle(Particle.SOUL, target.location.add(0.0, 1.0, 0.0), 25, 0.3, 0.5, 0.3, 0.05)
                        caster.world.spawnParticle(Particle.ENCHANT, caster.location.add(0.0, 1.0, 0.0), 30, 0.3, 0.5, 0.3, 0.5)
                        target.world.playSound(target.location, Sound.ENTITY_WARDEN_HEARTBEAT, 0.8f, 0.3f)
                    }
                }
            }

            SpellType.MASS_DISPEL -> {
                val center = caster.location
                val range = 6.0
                val buffsToRemove = listOf(
                    PotionEffectType.STRENGTH,
                    PotionEffectType.SPEED,
                    PotionEffectType.RESISTANCE,
                    PotionEffectType.INVISIBILITY,
                    PotionEffectType.REGENERATION,
                    PotionEffectType.FIRE_RESISTANCE
                )
                var dispelledCount = 0
                caster.world.getNearbyEntities(center, range, range, range)
                    .filterIsInstance<LivingEntity>()
                    .filter { it != caster }
                    .filter { it !is Player || !plugin.partyManager.isInSameParty(caster.uniqueId, it.uniqueId) }
                    .forEach { target ->
                        buffsToRemove.forEach { effect -> target.removePotionEffect(effect) }
                        if (plugin.summonManager.isSummoned(target)) {
                            plugin.summonManager.dispelSummon(target)
                        }
                        // Cancel ongoing spell effects (Fly, etc.)
                        if (target is Player) {
                            plugin.activeSpellManager.cancelEffects(target.uniqueId, com.hacklab.minecraft.skills.magic.EndReason.DISPELLED)
                        }
                        dispelledCount++
                        target.world.spawnParticle(Particle.ELECTRIC_SPARK, target.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.5, 0.3, 0.05)
                    }
                plugin.messageSender.send(caster, MessageKey.MAGIC_MASS_DISPEL_CAST, "count" to dispelledCount)
                // Visual: Dispel wave
                caster.world.spawnParticle(Particle.END_ROD, center.add(0.0, 1.0, 0.0), 100, range, 2.0, range, 0.0)
                caster.world.playSound(center, Sound.BLOCK_BEACON_DEACTIVATE, 1.0f, 1.2f)
            }

            // === 7th Circle - Attack Spells ===
            SpellType.FLAMESTRIKE -> {
                entityTarget?.let { target ->
                    val damage = StatCalculator.calculateMagicDamage(spell.baseDamage, magerySkill, evalIntSkill)
                    applyMagicDamage(caster, target, damage)
                    target.fireTicks = 60  // 3 seconds fire

                    plugin.messageSender.send(caster, MessageKey.MAGIC_FLAMESTRIKE_CAST, "target" to target.name)
                    // Visual: Vertical flame pillar
                    val world = target.world
                    val loc = target.location
                    for (y in 0..4) {
                        world.spawnParticle(Particle.FLAME, loc.clone().add(0.0, y.toDouble(), 0.0), 25, 0.4, 0.2, 0.4, 0.05)
                        world.spawnParticle(Particle.LAVA, loc.clone().add(0.0, y.toDouble(), 0.0), 5, 0.3, 0.1, 0.3, 0.0)
                    }
                    world.playSound(loc, Sound.ENTITY_BLAZE_SHOOT, 1.0f, 0.5f)
                    world.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 0.6f, 1.5f)
                }
            }

            SpellType.CHAIN_LIGHTNING -> {
                entityTarget?.let { initialTarget ->
                    val maxChains = 5
                    val chainRange = 5.0
                    val damageDecay = 0.8
                    val hitTargets = mutableSetOf<LivingEntity>()
                    var currentTarget = initialTarget as? LivingEntity ?: return@let
                    var currentDamage = StatCalculator.calculateMagicDamage(spell.baseDamage, magerySkill, evalIntSkill)
                    var chainCount = 0

                    for (i in 0 until maxChains) {
                        if (currentTarget in hitTargets) break
                        hitTargets.add(currentTarget)
                        chainCount++

                        applyMagicDamage(caster, currentTarget, currentDamage)

                        // Lightning effect to target
                        currentTarget.world.strikeLightningEffect(currentTarget.location)

                        // Find next target
                        val nextTarget = currentTarget.getNearbyEntities(chainRange, chainRange, chainRange)
                            .filterIsInstance<LivingEntity>()
                            .filter { it !in hitTargets && it != caster }
                            .filter { it !is Player || !plugin.partyManager.isInSameParty(caster.uniqueId, it.uniqueId) }
                            .minByOrNull { it.location.distance(currentTarget.location) }
                            ?: break

                        // Draw lightning line between targets
                        spawnParticleLine(currentTarget.location.add(0.0, 1.0, 0.0),
                            nextTarget.location.add(0.0, 1.0, 0.0), Particle.ELECTRIC_SPARK, 15)

                        currentTarget = nextTarget
                        currentDamage *= damageDecay
                    }
                    plugin.messageSender.send(caster, MessageKey.MAGIC_CHAIN_LIGHTNING_CAST, "count" to chainCount)
                }
            }

            SpellType.EARTHQUAKE -> {
                val center = caster.location
                val range = 8.0
                val damage = StatCalculator.calculateMagicDamage(spell.baseDamage, magerySkill, evalIntSkill)

                caster.world.getNearbyEntities(center, range, range, range)
                    .filterIsInstance<LivingEntity>()
                    .filter { it != caster }
                    .filter { it !is Player || !plugin.partyManager.isInSameParty(caster.uniqueId, it.uniqueId) }
                    .forEach { target ->
                        val distance = target.location.distance(center)
                        val distanceMultiplier = 1.0 - (distance / range) * 0.5  // Closer = more damage
                        applyMagicDamage(caster, target, damage * distanceMultiplier)
                        // Shake effect (knockback)
                        val direction = target.location.subtract(center).toVector().normalize()
                        target.velocity = direction.multiply(0.3).setY(0.2)
                    }

                plugin.messageSender.send(caster, MessageKey.MAGIC_EARTHQUAKE_CAST)
                // Visual: Ground shake
                for (x in -range.toInt()..range.toInt()) {
                    for (z in -range.toInt()..range.toInt()) {
                        if (Random.nextDouble() < 0.3) {
                            val loc = center.clone().add(x.toDouble(), 0.0, z.toDouble())
                            caster.world.spawnParticle(Particle.BLOCK, loc, 5, 0.2, 0.0, 0.2, 0.0,
                                org.bukkit.Material.DIRT.createBlockData())
                        }
                    }
                }
                caster.world.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 1.0f, 0.3f)
                caster.world.playSound(center, Sound.ENTITY_RAVAGER_ROAR, 0.8f, 0.5f)
            }

            // === 3rd Circle - Field Spells ===
            SpellType.WALL_OF_STONE -> {
                val targetLoc = locationTarget ?: return
                val world = targetLoc.world ?: return

                val yawRadians = Math.toRadians(caster.location.yaw.toDouble())
                val perpX = kotlin.math.cos(yawRadians)
                val perpZ = kotlin.math.sin(yawRadians)

                val wallWidth = 5
                val wallHeight = 3
                val durationSeconds = 5 + (magerySkill / 20).toInt()  // 5-10 seconds
                val durationTicks = durationSeconds * 20L

                // Track placed blocks for restoration
                val placedBlocks = mutableListOf<Pair<Location, Material>>()

                // Place stone blocks
                for (w in -wallWidth / 2..wallWidth / 2) {
                    for (h in 0 until wallHeight) {
                        val x = targetLoc.blockX + (perpX * w).toInt()
                        val z = targetLoc.blockZ + (perpZ * w).toInt()
                        val y = targetLoc.blockY + h
                        val blockLoc = Location(world, x.toDouble(), y.toDouble(), z.toDouble())
                        val block = blockLoc.block

                        // Only replace air or replaceable blocks
                        if (block.type.isAir || block.type == Material.WATER ||
                            block.type == Material.TALL_GRASS || block.type == Material.SHORT_GRASS) {
                            placedBlocks.add(Pair(blockLoc.clone(), block.type))
                            block.type = Material.STONE
                        }
                    }
                }

                plugin.messageSender.send(caster, MessageKey.MAGIC_WALL_OF_STONE_CAST)
                world.playSound(targetLoc, Sound.BLOCK_STONE_PLACE, 1.0f, 0.8f)

                // Schedule block removal
                object : BukkitRunnable() {
                    override fun run() {
                        placedBlocks.forEach { (loc, originalType) ->
                            if (loc.block.type == Material.STONE) {
                                loc.block.type = originalType
                                world.spawnParticle(Particle.BLOCK, loc.clone().add(0.5, 0.5, 0.5), 10, 0.3, 0.3, 0.3, 0.0,
                                    Material.STONE.createBlockData())
                            }
                        }
                        world.playSound(targetLoc, Sound.BLOCK_STONE_BREAK, 1.0f, 0.8f)
                    }
                }.runTaskLater(plugin, durationTicks)
            }

            // === 6th Circle - Field Spells ===
            SpellType.PARALYZE_FIELD -> {
                val targetLoc = locationTarget ?: return
                val world = targetLoc.world ?: return

                val fieldSize = 3
                val durationSeconds = 10 + (magerySkill / 10).toInt()  // 10-20 seconds
                val durationTicks = durationSeconds * 20
                val paralyzeDuration = 40 + (magerySkill / 2).toInt()  // 2-4.5 seconds

                val fieldPositions = mutableListOf<Triple<Double, Double, Double>>()
                for (x in -fieldSize / 2..fieldSize / 2) {
                    for (z in -fieldSize / 2..fieldSize / 2) {
                        fieldPositions.add(Triple(targetLoc.x + x, targetLoc.y, targetLoc.z + z))
                    }
                }

                plugin.messageSender.send(caster, MessageKey.MAGIC_PARALYZE_FIELD_CAST)
                world.playSound(targetLoc, Sound.BLOCK_GLASS_BREAK, 1.0f, 0.5f)

                object : BukkitRunnable() {
                    var ticksRemaining = durationTicks

                    override fun run() {
                        if (ticksRemaining <= 0) {
                            cancel()
                            return
                        }

                        // Spawn field particles
                        fieldPositions.forEach { (x, y, z) ->
                            world.spawnParticle(Particle.ELECTRIC_SPARK, Location(world, x, y + 0.3, z), 2, 0.3, 0.1, 0.3, 0.01)
                        }

                        // Apply paralyze to entities in field every 10 ticks
                        if (ticksRemaining % 10 == 0) {
                            fieldPositions.forEach { (x, y, z) ->
                                val pos = Location(world, x, y + 0.5, z)
                                world.getNearbyEntities(pos, 0.6, 1.0, 0.6)
                                    .filterIsInstance<LivingEntity>()
                                    .filter { it !is Player || !plugin.partyManager.isInSameParty(caster.uniqueId, it.uniqueId) }
                                    .forEach { entity ->
                                        entity.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, paralyzeDuration, 100))
                                        entity.addPotionEffect(PotionEffect(PotionEffectType.JUMP_BOOST, paralyzeDuration, NO_JUMP_AMPLIFIER))
                                    }
                            }
                        }
                        ticksRemaining -= 2
                    }
                }.runTaskTimer(plugin, 0L, 2L)
            }

            // === 7th Circle - Field Spells ===
            SpellType.ENERGY_FIELD -> {
                val targetLoc = locationTarget ?: return
                val world = targetLoc.world ?: return

                val yawRadians = Math.toRadians(caster.location.yaw.toDouble())
                val perpX = kotlin.math.cos(yawRadians)
                val perpZ = kotlin.math.sin(yawRadians)

                val wallWidth = 5
                val wallHeight = 3
                val durationSeconds = 15 + (magerySkill / 10).toInt()  // 15-25 seconds
                val durationTicks = durationSeconds * 20

                val wallPositions = mutableListOf<Triple<Double, Double, Double>>()
                for (w in -wallWidth / 2..wallWidth / 2) {
                    for (h in 0 until wallHeight) {
                        val x = targetLoc.x + perpX * w
                        val z = targetLoc.z + perpZ * w
                        val y = targetLoc.y + h
                        wallPositions.add(Triple(x, y, z))
                    }
                }

                plugin.messageSender.send(caster, MessageKey.MAGIC_ENERGY_FIELD_CAST)
                world.playSound(targetLoc, Sound.BLOCK_BEACON_ACTIVATE, 1.0f, 1.5f)

                val casterRef = caster
                object : BukkitRunnable() {
                    var ticksRemaining = durationTicks

                    override fun run() {
                        if (ticksRemaining <= 0) {
                            world.playSound(targetLoc, Sound.BLOCK_BEACON_DEACTIVATE, 1.0f, 1.5f)
                            cancel()
                            return
                        }

                        // Spawn energy particles
                        wallPositions.forEach { (x, y, z) ->
                            world.spawnParticle(Particle.END_ROD, Location(world, x, y + 0.5, z), 1, 0.1, 0.1, 0.1, 0.0)
                            if (Random.nextDouble() < 0.2) {
                                world.spawnParticle(Particle.ELECTRIC_SPARK, Location(world, x, y + 0.5, z), 3, 0.2, 0.2, 0.2, 0.02)
                            }
                        }

                        // Block passage every 6 ticks (3 runs)
                        if (ticksRemaining % 6 == 0) {
                            wallPositions.forEach { (x, y, z) ->
                                val pos = Location(world, x, y + 0.5, z)
                                world.getNearbyEntities(pos, 0.5, 0.5, 0.5)
                                    .filterIsInstance<LivingEntity>()
                                    .filter { it != casterRef }
                                    .filter { it !is Player || !plugin.partyManager.isInSameParty(casterRef.uniqueId, it.uniqueId) }
                                    .forEach { entity ->
                                        val pushDir = entity.location.subtract(pos).toVector().normalize()
                                        entity.velocity = pushDir.multiply(0.6).setY(0.1)
                                        world.playSound(pos, Sound.BLOCK_GLASS_HIT, 0.5f, 1.5f)
                                    }
                            }
                        }
                        ticksRemaining -= 2
                    }
                }.runTaskTimer(plugin, 0L, 2L)
            }

            // === 5th Circle - Summon Spells ===
            SpellType.SUMMON_CREATURE -> {
                // Summon a creature based on Magery skill
                val summoned = plugin.summonManager.summonCreature(caster)
                if (summoned != null) {
                    // Visual: Summoning effect
                    val loc = summoned.location
                    caster.world.spawnParticle(Particle.ENCHANT, loc.add(0.0, 1.0, 0.0), 50, 0.5, 1.0, 0.5, 0.5)
                    caster.world.spawnParticle(Particle.PORTAL, loc, 30, 0.4, 0.8, 0.4, 0.3)
                    caster.world.playSound(loc, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.8f)
                    caster.world.playSound(loc, Sound.ENTITY_EVOKER_PREPARE_SUMMON, 0.8f, 1.0f)
                }
            }

            // === 8th Circle - Special Spells ===
            SpellType.WORD_OF_DEATH -> {
                entityTarget?.let { target ->
                    if (target is LivingEntity) {
                        // Word of Death only works on targets below 50% HP
                        val maxHealth = target.maxHealth
                        val currentHealth = target.health
                        val healthPercent = currentHealth / maxHealth

                        // Check if target is immune (bosses and some entities)
                        val immuneTypes = listOf(
                            org.bukkit.entity.EntityType.WARDEN,
                            org.bukkit.entity.EntityType.ENDER_DRAGON,
                            org.bukkit.entity.EntityType.WITHER
                        )

                        if (immuneTypes.contains(target.type)) {
                            plugin.messageSender.send(caster, MessageKey.MAGIC_WORD_OF_DEATH_IMMUNE)
                            target.world.spawnParticle(Particle.SMOKE, target.location.add(0.0, 1.0, 0.0), 20, 0.3, 0.5, 0.3, 0.05)
                            target.world.playSound(target.location, Sound.ENTITY_WITHER_AMBIENT, 0.8f, 0.5f)
                        } else if (healthPercent <= 0.5) {
                            // Instant kill
                            target.health = 0.0
                            plugin.messageSender.send(caster, MessageKey.MAGIC_WORD_OF_DEATH_CAST, "target" to target.name)
                            // Visual: Death effect
                            target.world.spawnParticle(Particle.SOUL, target.location.add(0.0, 1.0, 0.0), 50, 0.4, 0.8, 0.4, 0.1)
                            target.world.spawnParticle(Particle.WITCH, target.location.add(0.0, 1.0, 0.0), 30, 0.3, 0.6, 0.3, 0.08)
                            target.world.playSound(target.location, Sound.ENTITY_WITHER_SPAWN, 0.6f, 0.3f)
                            target.world.playSound(target.location, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.8f, 0.5f)
                        } else {
                            // Target is above 50% HP
                            plugin.messageSender.send(caster, MessageKey.MAGIC_WORD_OF_DEATH_FAILED)
                            target.world.spawnParticle(Particle.SMOKE, target.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.5, 0.3, 0.05)
                            target.world.playSound(target.location, Sound.ENTITY_GHAST_SCREAM, 0.5f, 2.0f)
                        }
                    }
                }
            }

            SpellType.MASS_SLEEP -> {
                val center = caster.location
                val range = 6.0
                var sleepCount = 0
                // Sleep duration based on Magery skill - 5-15 seconds
                val sleepDuration = 100 + (magerySkill * 2).toInt()

                caster.world.getNearbyEntities(center, range, range, range)
                    .filterIsInstance<LivingEntity>()
                    .filter { it != caster }
                    .filter { it !is Player || !plugin.partyManager.isInSameParty(caster.uniqueId, it.uniqueId) }
                    .forEach { target ->
                        // Apply sleep effect (slowness + blindness + weakness)
                        target.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, sleepDuration, 100))
                        target.addPotionEffect(PotionEffect(PotionEffectType.BLINDNESS, sleepDuration, 0))
                        target.addPotionEffect(PotionEffect(PotionEffectType.WEAKNESS, sleepDuration, 2))
                        target.addPotionEffect(PotionEffect(PotionEffectType.JUMP_BOOST, sleepDuration, NO_JUMP_AMPLIFIER))

                        sleepCount++

                        // Visual per target
                        target.world.spawnParticle(Particle.CLOUD, target.location.add(0.0, 1.5, 0.0), 10, 0.3, 0.3, 0.3, 0.02)
                    }

                plugin.messageSender.send(caster, MessageKey.MAGIC_MASS_SLEEP_CAST, "count" to sleepCount)
                // Visual: Sleep wave
                caster.world.spawnParticle(Particle.CLOUD, center.add(0.0, 1.0, 0.0), 80, range, 1.5, range, 0.01)
                caster.world.spawnParticle(Particle.END_ROD, center, 40, range, 2.0, range, 0.0)
                caster.world.playSound(center, Sound.ENTITY_CAT_AMBIENT, 1.0f, 0.3f)
                caster.world.playSound(center, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.0f, 0.5f)
            }
        }
    }

    /**
     * Spawn particles in a line between two locations
     */
    private fun spawnParticleLine(from: Location, to: Location, particle: Particle, count: Int) {
        val world = from.world ?: return
        val direction = to.clone().subtract(from).toVector()
        val distance = direction.length()
        direction.normalize()

        val step = distance / count
        for (i in 0 until count) {
            val point = from.clone().add(direction.clone().multiply(step * i))
            world.spawnParticle(particle, point, 1, 0.0, 0.0, 0.0, 0.0)
        }
    }

    /**
     * Get scroll quality bonus for casting success rate
     * Reads quality from the scroll item in player's inventory
     */
    private fun getScrollQualityBonus(caster: Player, spell: SpellType): Double {
        // Check main hand
        val mainHand = caster.inventory.itemInMainHand
        if (plugin.scrollManager.isScroll(mainHand) && plugin.scrollManager.getSpell(mainHand) == spell) {
            val quality = plugin.scrollManager.getScrollQuality(mainHand)
            if (quality != null) return plugin.scrollManager.getQualityBonusFromName(quality)
        }
        // Check off hand
        val offHand = caster.inventory.itemInOffHand
        if (plugin.scrollManager.isScroll(offHand) && plugin.scrollManager.getSpell(offHand) == spell) {
            val quality = plugin.scrollManager.getScrollQuality(offHand)
            if (quality != null) return plugin.scrollManager.getQualityBonusFromName(quality)
        }
        // Default NQ bonus for scrolls without quality data (legacy scrolls)
        return 20.0
    }

    /**
     * Damage a mob with spell damage, attributing it to the caster (aggro, kill credit)
     * while telling CombatListener not to run the melee pipeline on it.
     * Without the guard, the caster's held-item skill would roll hit chance and
     * Tactics/Anatomy/STR/mob defense would be applied on top of the spell damage.
     */
    private fun damageMobBySpell(caster: Player?, target: LivingEntity, damage: Double) {
        spellDamageTargets.add(target.uniqueId)
        try {
            target.damage(damage, caster)
        } finally {
            spellDamageTargets.remove(target.uniqueId)
        }
    }

    fun isSpellDamageInProgress(entity: Entity): Boolean = entity.uniqueId in spellDamageTargets

    fun applyMagicDamage(caster: Player?, target: LivingEntity, damage: Double) {
        if (target is Player) {
            // Process through combat manager for player targets
            val defenseResult = plugin.combatManager.processPlayerDefense(
                target, caster, damage, isMagicDamage = true
            )
            plugin.combatManager.applyInternalDamage(target, defenseResult.damage)

            // Try resisting spells skill gain for target (when taking magic damage)
            plugin.skillManager.tryGainSkill(target, SkillType.RESISTING_SPELLS, 50)
        } else {
            // Direct damage to mobs
            damageMobBySpell(caster, target, damage)
        }

        // Eval Int skill gain: triggers on ANY magic damage (PvE only, not PvP)
        if (caster != null && target !is Player) {
            plugin.skillManager.tryGainSkill(caster, SkillType.EVALUATING_INTELLIGENCE, 50)
        }
    }
}

enum class CastResult {
    SUCCESS,
    CASTING,
    NO_SPELLBOOK,
    NO_REAGENTS,
    NO_MANA,
    FAILED,
    INTERRUPTED
}
