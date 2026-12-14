package com.hacklab.minecraft.skills.economy

import org.bukkit.entity.Enemy
import org.bukkit.entity.EntityType

/**
 * Which mobs missing from mobs.yml may still pay the DEFAULT kill reward.
 *
 * Only hostile mobs do. Passive mobs (breedable animals, golems, fish...) that aren't listed
 * would otherwise pay the DEFAULT reward and become money farms whenever Minecraft adds one
 * (e.g. 26.3's Sulfur Cube).
 */
object MobRewardPolicy {
    fun earnsDefaultReward(type: EntityType): Boolean =
        type.entityClass?.let { Enemy::class.java.isAssignableFrom(it) } == true
}
