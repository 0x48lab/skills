package com.hacklab.minecraft.skills.compat

import com.hacklab.minecraft.skills.crafting.CraftDifficulty
import com.hacklab.minecraft.skills.gathering.GatheringDifficulty
import com.hacklab.minecraft.skills.listener.EnvironmentalDamage
import com.hacklab.minecraft.skills.listener.SleepListener
import org.bukkit.DyeColor
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.EntityType
import org.bukkit.event.EventHandler
import org.bukkit.event.entity.EntityDamageEvent.DamageCause
import org.bukkit.event.world.ClockTimeSkipEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.InputStreamReader

/**
 * 1.21.11 → 26.3 で追加・変更されたコンテンツへの対応漏れ（穴）を検出する。
 *
 * 追加された Material / EntityType はすべて
 *   - スキル設定で扱われている、または
 *   - 「扱わない」と判断済み（理由付き）
 * のどちらかでなければならない。新しい Paper に上げたらこの一覧を更新すること
 * （1.21.11 と 26.3 の paper-api の enum 差分から作成）。
 */
class Mc263NewContentTest {

    // ========== 追加された Material ==========

    private val colorVariants = DyeColor.entries.flatMap { c ->
        listOf("CONCRETE_SLAB", "CONCRETE_STAIRS", "CUSHION", "WOOL_SLAB", "WOOL_STAIRS").map { "${c.name}_$it" }
    }

    private val materialsAddedIn263 = colorVariants + """
        ABANDONED_CAMP_MAP BURIED_ANCIENT_CITY_MAP BURIED_MINESHAFT_MAP BURIED_TREASURE_MAP BURIED_TRIAL_CHAMBERS_MAP
        CHISELED_CINNABAR CHISELED_SULFUR CINNABAR CINNABAR_BRICK_SLAB CINNABAR_BRICK_STAIRS CINNABAR_BRICK_WALL
        CINNABAR_BRICKS CINNABAR_SLAB CINNABAR_STAIRS CINNABAR_WALL DESERT_PYRAMID_MAP DESERT_VILLAGE_MAP
        GOLDEN_DANDELION JUNGLE_PYRAMID_MAP MUSIC_DISC_BOUNCE OCEAN_MONUMENT_MAP ORANGE_POPLAR_LEAVES
        PLAINS_VILLAGE_MAP POLISHED_CINNABAR POLISHED_CINNABAR_SLAB POLISHED_CINNABAR_STAIRS POLISHED_CINNABAR_WALL
        POLISHED_SULFUR POLISHED_SULFUR_SLAB POLISHED_SULFUR_STAIRS POLISHED_SULFUR_WALL POPLAR_BOAT POPLAR_BUTTON
        POPLAR_CHEST_BOAT POPLAR_DOOR POPLAR_FENCE POPLAR_FENCE_GATE POPLAR_HANGING_SIGN POPLAR_LOG POPLAR_PLANKS
        POPLAR_PRESSURE_PLATE POPLAR_SAPLING POPLAR_SHELF POPLAR_SIGN POPLAR_SLAB POPLAR_STAIRS POPLAR_TRAPDOOR
        POPLAR_WALL_HANGING_SIGN POPLAR_WALL_SIGN POPLAR_WOOD POTENT_SULFUR POTTED_GOLDEN_DANDELION
        POTTED_POPLAR_SAPLING RED_POPLAR_LEAVES RED_SHRUB SAVANNA_VILLAGE_MAP SHELF_MUSHROOM SNOWY_VILLAGE_MAP
        STRAW_BED STRIPPED_POPLAR_LOG STRIPPED_POPLAR_WOOD SULFUR SULFUR_BRICK_SLAB SULFUR_BRICK_STAIRS
        SULFUR_BRICK_WALL SULFUR_BRICKS SULFUR_CUBE_BUCKET SULFUR_CUBE_SPAWN_EGG SULFUR_SLAB SULFUR_SPIKE
        SULFUR_STAIRS SULFUR_WALL SWAMP_HUT_MAP TAIGA_VILLAGE_MAP WARM_OCEAN_RUINS_MAP WOODLAND_MANSION_MAP
        YELLOW_POPLAR_LEAVES
    """.trim().split(Regex("\\s+"))

    /** スキル対象外と判断済みの追加 Material と理由 */
    private val materialsNotHandled: Map<String, String> = buildMap {
        listOf(
            "ABANDONED_CAMP_MAP", "BURIED_ANCIENT_CITY_MAP", "BURIED_MINESHAFT_MAP", "BURIED_TREASURE_MAP",
            "BURIED_TRIAL_CHAMBERS_MAP", "DESERT_PYRAMID_MAP", "DESERT_VILLAGE_MAP", "JUNGLE_PYRAMID_MAP",
            "OCEAN_MONUMENT_MAP", "PLAINS_VILLAGE_MAP", "SAVANNA_VILLAGE_MAP", "SNOWY_VILLAGE_MAP",
            "SWAMP_HUT_MAP", "TAIGA_VILLAGE_MAP", "WARM_OCEAN_RUINS_MAP", "WOODLAND_MANSION_MAP"
        ).forEach { put(it, "探検家の地図: 取引・ルート品でクラフトしない") }
        put("MUSIC_DISC_BOUNCE", "レコード: ルート品")
        put("SULFUR_CUBE_BUCKET", "Mob 入りバケツ: クラフトしない")
        put("SULFUR_CUBE_SPAWN_EGG", "スポーンエッグ")
        listOf("POPLAR_WALL_SIGN", "POPLAR_WALL_HANGING_SIGN", "POTTED_POPLAR_SAPLING", "POTTED_GOLDEN_DANDELION")
            .forEach { put(it, "設置状態のブロック: アイテムとしては存在しない") }
        listOf("POPLAR_SAPLING", "ORANGE_POPLAR_LEAVES", "RED_POPLAR_LEAVES", "YELLOW_POPLAR_LEAVES")
            .forEach { put(it, "苗木・葉: 既存の木と同じく Lumberjacking の対象外") }
        listOf("GOLDEN_DANDELION", "RED_SHRUB", "SHELF_MUSHROOM").forEach { put(it, "植物: 既存の花・キノコと同じく対象外") }
    }

    private fun isHandledBySkills(material: Material): Boolean =
        CraftDifficulty.getCraftInfo(material) != null ||
            GatheringDifficulty.isMineable(material) ||
            GatheringDifficulty.isLog(material) ||
            GatheringDifficulty.isCrop(material) ||
            GatheringDifficulty.isDiggable(material)

    @Test
    fun `追加 Material の一覧が 26_3 の API と一致する`() {
        val unknown = materialsAddedIn263.filter { Material.getMaterial(it) == null }
        assertTrue(unknown.isEmpty(), "26.3 に存在しない: $unknown")
        assertEquals(157, materialsAddedIn263.toSet().size, "1.21.11 → 26.3 の追加数と一致しない")
    }

    @Test
    fun `追加された Material はすべてスキルで扱うか対象外と判断済み`() {
        val unclassified = materialsAddedIn263
            .filter { it !in materialsNotHandled }
            .filter { !isHandledBySkills(Material.getMaterial(it)!!) }
        assertTrue(unclassified.isEmpty(), "スキル設定がなく、対象外の判断もない: $unclassified")
    }

    @Test
    fun `対象外と判断したのにスキル設定もある Material がない`() {
        val both = materialsNotHandled.keys.filter { isHandledBySkills(Material.getMaterial(it)!!) }
        assertTrue(both.isEmpty(), "対象外一覧から外す: $both")
    }

    @Test
    fun `硫黄系ブロックは Mining の対象`() {
        val notMineable = listOf(Material.SULFUR, Material.POTENT_SULFUR, Material.SULFUR_SPIKE, Material.CINNABAR)
            .filter { !GatheringDifficulty.isMineable(it) }
        assertTrue(notMineable.isEmpty(), "採掘スキルの対象外: $notMineable")
        assertEquals(15, GatheringDifficulty.getMiningDifficulty(Material.POTENT_SULFUR))
        assertEquals(10, GatheringDifficulty.getMiningDifficulty(Material.SULFUR_SPIKE))
    }

    @Test
    fun `ポプラ材のクラフト難易度がオーク材と同じ`() {
        val mismatched = Material.entries
            .filter { !it.isLegacy && (it.name.startsWith("OAK_") || it.name.startsWith("STRIPPED_OAK_")) }
            .mapNotNull { oak ->
                val poplar = Material.getMaterial(oak.name.replaceFirst("OAK_", "POPLAR_")) ?: return@mapNotNull null
                val oakInfo = CraftDifficulty.getCraftInfo(oak) ?: return@mapNotNull null
                val poplarInfo = CraftDifficulty.getCraftInfo(poplar)
                if (poplarInfo != oakInfo) "${poplar.name}: $poplarInfo (オーク: $oakInfo)" else null
            }
        assertTrue(mismatched.isEmpty(), mismatched.joinToString("\n"))
    }

    // ========== 追加された EntityType ==========

    private val entitiesAddedIn263 = listOf("CUSHION", "POPLAR_BOAT", "POPLAR_CHEST_BOAT", "SULFUR_CUBE")

    private val entitiesNotHandled = mapOf(
        "CUSHION" to "家具エンティティ（生物ではない）",
        "POPLAR_BOAT" to "乗り物",
        "POPLAR_CHEST_BOAT" to "乗り物",
        // 敵対しない（Enemy ではない）・繁殖可能。mobs.yml にないので戦闘値は DEFAULT、討伐報酬は 0（MobRewardPolicy）
        "SULFUR_CUBE" to "非敵対 Mob: 戦闘値は DEFAULT、報酬なし",
    )

    private fun mobsYmlKeys(): Set<String> {
        val stream = javaClass.classLoader.getResourceAsStream("mobs.yml") ?: error("mobs.yml not found")
        val yaml = InputStreamReader(stream, Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        return yaml.getConfigurationSection("mobs")!!.getKeys(false)
    }

    @Test
    fun `追加された EntityType はすべて mobs_yml にあるか対象外と判断済み`() {
        val unknown = entitiesAddedIn263.filter { name -> EntityType.entries.none { it.name == name } }
        assertTrue(unknown.isEmpty(), "26.3 に存在しない: $unknown")

        val mobs = mobsYmlKeys()
        val missing = entitiesAddedIn263.filter { it !in entitiesNotHandled && it !in mobs }
        assertTrue(missing.isEmpty(), "mobs.yml に戦闘設定がない（DEFAULT の防御・攻撃・報酬が使われる）: $missing")
    }

    @Test
    fun `mobs_yml にない非敵対 Mob は討伐報酬が出ない（繁殖・トラップでの金策防止）`() {
        val mobs = mobsYmlKeys()
        val paying = EntityType.entries
            .filter { it.isAlive && it != EntityType.PLAYER && it.name !in mobs }
            .filter { it.entityClass?.let { c -> !org.bukkit.entity.Enemy::class.java.isAssignableFrom(c) } == true }
            .filter { com.hacklab.minecraft.skills.economy.MobRewardPolicy.earnsDefaultReward(it) }
        assertTrue(paying.isEmpty(), "非敵対なのに DEFAULT 報酬が出る: $paying")
        assertTrue(!com.hacklab.minecraft.skills.economy.MobRewardPolicy.earnsDefaultReward(EntityType.SULFUR_CUBE))
        assertTrue(!com.hacklab.minecraft.skills.economy.MobRewardPolicy.earnsDefaultReward(EntityType.IRON_GOLEM))
    }

    @Test
    fun `mobs_yml にない敵対 Mob は従来どおり DEFAULT 報酬が出る`() {
        val mobs = mobsYmlKeys()
        val hostileUnlisted = listOf(EntityType.ZOMBIE_VILLAGER, EntityType.CREAKING, EntityType.PARCHED)
            .filter { it.name !in mobs }
        assertTrue(hostileUnlisted.isNotEmpty())
        val notPaying = hostileUnlisted.filter { !com.hacklab.minecraft.skills.economy.MobRewardPolicy.earnsDefaultReward(it) }
        assertTrue(notPaying.isEmpty(), "敵対 Mob なのに報酬が出ない: $notPaying")
    }

    // ========== 26.2+ で DamageCause.HOT_FLOOR が発火されなくなった ==========

    @Test
    fun `マグマブロックと焚き火の CONTACT ダメージは耐熱として扱う`() {
        assertEquals(25, EnvironmentalDamage.heatContactDifficulty(DamageCause.CONTACT, NamespacedKey.minecraft("hot_floor")))
        assertEquals(30, EnvironmentalDamage.heatContactDifficulty(DamageCause.CONTACT, NamespacedKey.minecraft("campfire")))
    }

    @Test
    fun `サボテン等の通常の CONTACT ダメージは耐熱として扱わない`() {
        listOf("cactus", "sweet_berry_bush", "stalagmite").forEach {
            assertNull(EnvironmentalDamage.heatContactDifficulty(DamageCause.CONTACT, NamespacedKey.minecraft(it)), it)
        }
        assertNull(EnvironmentalDamage.heatContactDifficulty(DamageCause.FIRE, NamespacedKey.minecraft("hot_floor")))
    }

    // ========== 26.3 で TimeSkipEvent が ClockTimeSkipEvent のサブクラスになった ==========

    @Test
    fun `睡眠の朝判定は ClockTimeSkipEvent を受ける`() {
        val handlers = SleepListener::class.java.declaredMethods
            .filter { it.isAnnotationPresent(EventHandler::class.java) }
            .map { it.parameterTypes.single() }
        assertTrue(ClockTimeSkipEvent::class.java in handlers,
            "TimeSkipEvent だけを受けると time.affects-all-worlds=true のサーバーで朝のリセットが動かない")
    }
}
