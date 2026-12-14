package com.hacklab.minecraft.skills.listener

import org.bukkit.NamespacedKey
import org.bukkit.event.entity.EntityDamageEvent.DamageCause

/**
 * Classification of environmental damage that the Bukkit DamageCause alone no longer tells apart.
 *
 * Since Minecraft 26.2 the server reports magma blocks (hot_floor) and campfires as
 * DamageCause.CONTACT (DamageCause.HOT_FLOOR is deprecated and never fired), so they have to be
 * recognised by their damage type to keep counting as heat for Heat Resistance.
 */
object EnvironmentalDamage {

    private val heatContactDifficulty = mapOf(
        NamespacedKey.minecraft("hot_floor") to 25, // Magma block
        NamespacedKey.minecraft("campfire") to 30   // Campfire / soul campfire
    )

    /**
     * @return Heat Resistance difficulty when this is heat damage reported as CONTACT, otherwise null
     */
    fun heatContactDifficulty(cause: DamageCause, damageType: NamespacedKey): Int? =
        if (cause == DamageCause.CONTACT) heatContactDifficulty[damageType] else null
}
