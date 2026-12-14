package com.hacklab.minecraft.skills.listener

import com.hacklab.minecraft.skills.Skills
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDeathEvent

/**
 * Handles the death of summoned creatures.
 * Summons must not be a source of loot/XP (otherwise Summon Creature becomes
 * a blaze rod / iron farm), and must free their slot in the summon limit.
 */
class SummonListener(private val plugin: Skills) : Listener {

    @EventHandler(priority = EventPriority.LOWEST)
    fun onSummonDeath(event: EntityDeathEvent) {
        val entity = event.entity
        if (!plugin.summonManager.isSummoned(entity)) return

        event.drops.clear()
        event.droppedExp = 0
        plugin.summonManager.untrackSummon(entity)
    }
}
