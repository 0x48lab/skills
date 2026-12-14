package com.hacklab.minecraft.skills.listener

import com.hacklab.minecraft.skills.Skills
import com.hacklab.minecraft.skills.combat.CombatManager
import com.hacklab.minecraft.skills.skill.WeaponType
import com.hacklab.minecraft.skills.skill.SkillType
import com.hacklab.minecraft.skills.skill.StatCalculator
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.SmallFireball
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityRegainHealthEvent
import org.bukkit.event.entity.EntityShootBowEvent
import org.bukkit.event.entity.ProjectileHitEvent
import org.bukkit.event.player.PlayerItemDamageEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.potion.PotionEffectType
import java.util.UUID

class CombatListener(private val plugin: Skills) : Listener {

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onEntityDamageByEntity(event: EntityDamageByEntityEvent) {
        val damager = event.damager
        val target = event.entity

        // Get the attacker (handle projectiles)
        val attacker = when (damager) {
            is Player -> damager
            is Projectile -> damager.shooter as? Player
            else -> null
        }

        // Determine if this is a ranged attack
        val isRangedAttack = damager is Projectile

        // Calculate distance for ranged attacks
        val distance = if (isRangedAttack && attacker != null) {
            attacker.location.distance(target.location)
        } else {
            0.0
        }

        // Spell damage to mobs is already fully calculated by SpellManager;
        // don't run it through the melee/ranged pipeline again
        if (plugin.spellManager.isSpellDamageInProgress(target)) return

        // Player attacking
        if (attacker != null && target is LivingEntity) {
            // Cancel attack if player is in spell targeting mode, and process the target click instead
            val castingState = plugin.castingManager.getCastingState(attacker.uniqueId)
            if (castingState != null && castingState.phase == com.hacklab.minecraft.skills.magic.CastingManager.CastPhase.TARGETING) {
                event.isCancelled = true
                plugin.castingManager.processTargetClick(attacker)
                return
            }

            // Party friendly fire check - cancel damage between party members
            if (target is Player && plugin.partyManager.isInSameParty(attacker.uniqueId, target.uniqueId)) {
                event.isCancelled = true
                return
            }

            // Check backstab BEFORE breaking hiding
            val wasHidden = plugin.hidingManager.isHidden(attacker.uniqueId)

            // Break hiding/invisibility on attack
            if (wasHidden) {
                plugin.hidingManager.breakHiding(attacker, "attack")
            } else if (attacker.hasPotionEffect(PotionEffectType.INVISIBILITY)) {
                // Magic invisibility - remove it on attack
                attacker.removePotionEffect(PotionEffectType.INVISIBILITY)
            }

            val weapon = attacker.inventory.itemInMainHand

            val result = if (isRangedAttack) {
                // Ranged attack - hit is already determined by vanilla
                // Pass distance for falloff calculation and movement penalty
                val wasMoving = plugin.combatManager.wasShooterMoving(damager.uniqueId)
                plugin.combatManager.processRangedAttack(
                    attacker, target, weapon, event.damage, distance, wasMoving
                )
            } else {
                // Melee attack - use UO hit chance system
                plugin.combatManager.processPlayerAttack(
                    attacker, target, weapon, event.damage
                )
            }

            // Check if attack hit
            if (!result.isHit) {
                // Miss - cancel damage entirely
                event.isCancelled = true
                return
            }

            // Check for poison hit (only on successful hit)
            if (plugin.poisoningManager.isPoisoned(weapon)) {
                plugin.poisoningManager.processPoisonHit(attacker, target, weapon)
            }

            // Check for unarmed stun effect (only on melee hit)
            if (!isRangedAttack) {
                val weaponStats = plugin.combatConfig.getWeaponStats(weapon)
                val isUnarmed = weaponStats.weaponType == WeaponType.FIST &&
                                (weapon.type == Material.AIR)

                if (isUnarmed) {
                    val wrestlingSkill = plugin.playerDataManager.getPlayerData(attacker)
                        .getSkillValue(SkillType.WRESTLING)
                    plugin.combatManager.tryStunOnUnarmedHit(attacker, target, wrestlingSkill)
                }
            }

            // Apply backstab bonus (Hiding state -> first attack)
            // Multiplier: 2.0 + (Hiding / 100) * 3.0 = 2.0 ~ 5.0
            // Does NOT stack with critical (backstab replaces it)
            var finalDamage = result.damage
            if (wasHidden && !isRangedAttack) {
                val hidingSkill = plugin.playerDataManager.getPlayerData(attacker)
                    .getSkillValue(SkillType.HIDING)
                val backstabMod = 2.0 + (hidingSkill / 100.0) * 3.0
                if (result.isCritical) {
                    // Backstab always >= critical(2.0), replace critical with backstab
                    finalDamage = finalDamage / CombatManager.CRITICAL_MULTIPLIER * backstabMod
                } else {
                    finalDamage *= backstabMod
                }
                plugin.messageSender.sendActionBar(attacker, com.hacklab.minecraft.skills.i18n.MessageKey.COMBAT_BACKSTAB,
                    "multiplier" to String.format("%.1f", backstabMod))
                // Visual feedback
                val loc = target.location.add(0.0, 1.0, 0.0)
                target.world.spawnParticle(Particle.CRIT, loc, 20, 0.3, 0.5, 0.3, 0.1)
                target.world.playSound(loc, Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.0f, 0.6f)
            }

            // Modify damage based on calculation
            // Apply calculated damage directly to mob (already in vanilla scale)
            event.damage = finalDamage
        }

        // Player being attacked - apply to internal HP
        if (target is Player) {
            // 既に死亡しているプレイヤーへのダメージ処理をスキップ（多重死亡防止）
            if (target.isDead) return

            val isMagic = event.cause == EntityDamageEvent.DamageCause.MAGIC ||
                    event.cause == EntityDamageEvent.DamageCause.DRAGON_BREATH

            // Check if this is a projectile attack (arrows can be blocked with shield)
            // Pass the actual damager entity (not just Player) so mob difficulty can be resolved
            val actualAttacker: Entity? = when (damager) {
                is Projectile -> damager.shooter as? Entity
                else -> damager
            }
            // When attacker is a player, AR is already applied in processPlayerAttack/processRangedAttack
            val attackerIsPlayer = attacker != null
            val defenseResult = plugin.combatManager.processPlayerDefense(
                target, actualAttacker, event.damage, isMagic, isRangedAttack, attackerIsPlayer
            )

            // Apply damage to internal HP
            val data = plugin.playerDataManager.getPlayerData(target)
            val internalDamage = defenseResult.damage * plugin.skillsConfig.baseDamageMultiplier
            data.damage(internalDamage)

            // Cancel vanilla damage - we handle HP ourselves
            event.damage = 0.0

            // Manually apply durability damage since vanilla won't do it with damage=0
            // Defender's armor takes durability damage
            if (defenseResult.damage > 0) {
                applyArmorDurability(target)
            }
            // Attacker's weapon takes durability damage (melee only)
            if (damager is Player && !isRangedAttack) {
                applyWeaponDurability(damager)
            }

            // Sync internal HP to vanilla (this will show the correct health)
            plugin.server.scheduler.runTask(plugin, Runnable {
                if (target.isOnline) {
                    StatCalculator.syncHealthToVanilla(target, data)
                }
            })

            // Break hiding on taking damage
            if (plugin.hidingManager.isHidden(target.uniqueId)) {
                plugin.hidingManager.breakHiding(target, "damage")
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onEntityDamage(event: EntityDamageEvent) {
        val entity = event.entity

        // Skip if already handled by onEntityDamageByEntity
        if (event is EntityDamageByEntityEvent) {
            return
        }

        // Handle environmental damage to players (fall, fire, drowning, etc.)
        if (entity is Player) {
            // 既に死亡しているプレイヤーへのダメージ処理をスキップ（多重死亡防止）
            if (entity.isDead) return

            val data = plugin.playerDataManager.getPlayerData(entity)
            val internalDamage = event.damage * plugin.skillsConfig.baseDamageMultiplier
            data.damage(internalDamage)

            // Cancel vanilla damage - we handle HP ourselves
            event.damage = 0.0

            // Sync internal HP to vanilla
            plugin.server.scheduler.runTask(plugin, Runnable {
                if (entity.isOnline) {
                    StatCalculator.syncHealthToVanilla(entity, data)
                }
            })

            // Break hiding on taking damage
            if (plugin.hidingManager.isHidden(entity.uniqueId)) {
                plugin.hidingManager.breakHiding(entity, "damage")
            }
        }
    }

    /**
     * Handle vanilla health regeneration.
     * All regeneration sources are synced to internal HP system.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onEntityRegainHealth(event: EntityRegainHealthEvent) {
        val entity = event.entity

        if (entity is Player) {
            // Apply all healing to internal HP
            val data = plugin.playerDataManager.getPlayerData(entity)
            val internalHeal = event.amount * plugin.skillsConfig.baseDamageMultiplier
            data.heal(internalHeal)

            // Cancel vanilla healing and sync internal HP to vanilla
            // This ensures internal HP is the source of truth
            event.isCancelled = true
            plugin.server.scheduler.runTask(plugin, Runnable {
                if (entity.isOnline) {
                    StatCalculator.syncHealthToVanilla(entity, data)
                }
            })
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onEntityDeath(event: EntityDeathEvent) {
        val entity = event.entity
        val killer = entity.killer

        // Process kill for skill gains (Anatomy) - summons can't be farmed
        if (killer != null && !plugin.summonManager.isSummoned(entity)) {
            plugin.combatManager.processKill(killer, entity)
        }
    }

    /**
     * Track player movement state when shooting bow/crossbow
     * Used to apply movement penalty to ranged attacks
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onEntityShootBow(event: EntityShootBowEvent) {
        val shooter = event.entity
        val projectile = event.projectile

        if (shooter is Player) {
            val wasMoving = plugin.combatManager.isPlayerMoving(shooter)
            plugin.combatManager.recordProjectileShot(projectile.uniqueId, wasMoving)
        }
    }

    /**
     * Handle spell fireball hits
     */
    @EventHandler(priority = EventPriority.HIGH)
    fun onProjectileHit(event: ProjectileHitEvent) {
        val projectile = event.entity

        // Check if this is a spell fireball
        if (projectile !is SmallFireball) return

        val pdc = projectile.persistentDataContainer
        val casterUuidStr = pdc.get(plugin.spellManager.spellCasterKey, PersistentDataType.STRING) ?: return
        val damage = pdc.get(plugin.spellManager.spellDamageKey, PersistentDataType.DOUBLE) ?: return

        val caster = plugin.server.getPlayer(UUID.fromString(casterUuidStr))
        val hitEntity = event.hitEntity
        val hitBlock = event.hitBlock
        val world = projectile.world

        if (hitEntity != null && hitEntity is LivingEntity && hitEntity.uniqueId.toString() != casterUuidStr) {
            // Hit an entity - apply magic damage
            plugin.spellManager.applyMagicDamage(caster, hitEntity, damage)

            // Apply fire effect
            hitEntity.fireTicks = 60  // 3 seconds

            // Impact particles and sound
            val loc = hitEntity.location.add(0.0, 1.0, 0.0)
            world.spawnParticle(Particle.FLAME, loc, 40, 0.6, 0.6, 0.6, 0.1)
            world.spawnParticle(Particle.LAVA, loc, 20, 0.4, 0.4, 0.4, 0.0)
            world.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 1.2f)
        } else if (hitBlock != null) {
            // Hit a block - just explosion effect
            val loc = hitBlock.location.add(0.5, 0.5, 0.5)
            world.spawnParticle(Particle.FLAME, loc, 30, 0.5, 0.5, 0.5, 0.1)
            world.spawnParticle(Particle.LAVA, loc, 15, 0.4, 0.4, 0.4, 0.0)
            world.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 0.6f, 1.2f)
        }
    }

    /**
     * Check if durability damage should be applied, considering Unbreaking enchantment.
     * Vanilla formula: chance to consume durability = 1 / (unbreaking_level + 1)
     * Unbreaking 0: 100%, I: 50%, II: 33%, III: 25%
     */
    private fun passesUnbreakingCheck(item: org.bukkit.inventory.ItemStack): Boolean {
        val unbreakingLevel = item.getEnchantmentLevel(org.bukkit.enchantments.Enchantment.UNBREAKING)
        if (unbreakingLevel <= 0) return true
        return kotlin.random.Random.nextDouble() < 1.0 / (unbreakingLevel + 1)
    }

    /**
     * Apply durability damage to a single item, firing PlayerItemDamageEvent
     * for quality bonus processing. Unbreaking is checked before this.
     * @return true if item broke
     */
    private fun damageItem(player: Player, item: org.bukkit.inventory.ItemStack): Boolean {
        val damageEvent = PlayerItemDamageEvent(player, item, 1, 1)
        plugin.server.pluginManager.callEvent(damageEvent)
        if (damageEvent.isCancelled) return false

        val meta = item.itemMeta as? org.bukkit.inventory.meta.Damageable ?: return false
        meta.damage = meta.damage + damageEvent.damage
        item.itemMeta = meta
        return meta.damage >= item.type.maxDurability
    }

    /**
     * Manually apply durability damage to defender's armor pieces.
     * Called because vanilla skips durability when event.damage = 0.
     */
    private fun applyArmorDurability(player: Player) {
        val slots = intArrayOf(39, 38, 37, 36) // helmet, chest, legs, boots
        for (slot in slots) {
            val armor = player.inventory.getItem(slot) ?: continue
            if (armor.type.isAir || armor.type.maxDurability <= 0) continue
            if (!passesUnbreakingCheck(armor)) continue
            if (damageItem(player, armor)) {
                player.inventory.setItem(slot, null)
                player.world.playSound(player.location, Sound.ENTITY_ITEM_BREAK, 1.0f, 1.0f)
            }
        }
    }

    /**
     * Manually apply durability damage to attacker's weapon.
     * Called because vanilla skips durability when event.damage = 0 (target is Player).
     */
    private fun applyWeaponDurability(player: Player) {
        val weapon = player.inventory.itemInMainHand
        if (weapon.type.isAir || weapon.type.maxDurability <= 0) return
        if (!passesUnbreakingCheck(weapon)) return
        if (damageItem(player, weapon)) {
            player.inventory.setItemInMainHand(null)
            player.world.playSound(player.location, Sound.ENTITY_ITEM_BREAK, 1.0f, 1.0f)
        }
    }
}
