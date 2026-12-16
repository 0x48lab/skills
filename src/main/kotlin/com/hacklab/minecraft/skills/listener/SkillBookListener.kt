package com.hacklab.minecraft.skills.listener

import com.hacklab.minecraft.skills.Skills
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot

/**
 * スキルの書: 右クリック1回目で確認、2回目（10秒以内）で使用。
 */
class SkillBookListener(private val plugin: Skills) : Listener {

    @EventHandler(priority = EventPriority.NORMAL)
    fun onPlayerInteract(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return

        val item = event.item ?: return
        if (!plugin.skillBookManager.isSkillBook(item)) return

        // Never let vanilla handle the book (e.g. inserting it into a chiseled bookshelf)
        event.isCancelled = true

        // Only the main hand triggers use; the off-hand event is just cancelled
        if (event.hand != EquipmentSlot.HAND) return

        plugin.skillBookManager.handleUse(event.player, item)
    }

    @EventHandler
    fun onPlayerQuit(event: PlayerQuitEvent) {
        plugin.skillBookManager.clearPending(event.player.uniqueId)
    }
}
