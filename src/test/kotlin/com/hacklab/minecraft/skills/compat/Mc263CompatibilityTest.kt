package com.hacklab.minecraft.skills.compat

import com.hacklab.minecraft.skills.crafting.CraftDifficulty
import com.hacklab.minecraft.skills.gathering.GatheringDifficulty
import org.bukkit.DyeColor
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.EntityType
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.InputStreamReader

/**
 * Minecraft 26.3（Paper 26.3）移行の回帰テスト
 *
 * コンパイルでは検出できない「実行時に初めて壊れる」箇所と、
 * 26.3 で追加されたブロック・アイテムへの対応漏れを検出する。
 */
class Mc263CompatibilityTest {

    // ========== 設定ファイルの名前が 26.3 でも解決できるか ==========

    private fun yaml(name: String): YamlConfiguration {
        val stream = javaClass.classLoader.getResourceAsStream(name) ?: error("$name not found")
        return InputStreamReader(stream, Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
    }

    private fun unresolvedMaterials(names: Collection<String>) = names.filter { Material.getMaterial(it) == null }

    private fun unresolvedEntities(names: Collection<String>) =
        names.filter { name -> EntityType.entries.none { it.name == name.uppercase() } }

    @Test
    fun `armor_yml の素材名がすべて存在する`() {
        val keys = yaml("armor.yml").getConfigurationSection("armor")!!.getKeys(false)
        assertTrue(unresolvedMaterials(keys).isEmpty(), "未解決: ${unresolvedMaterials(keys)}")
    }

    @Test
    fun `weapons_yml の素材名がすべて存在する`() {
        val keys = yaml("weapons.yml").getConfigurationSection("weapons")!!.getKeys(false)
        assertTrue(unresolvedMaterials(keys).isEmpty(), "未解決: ${unresolvedMaterials(keys)}")
    }

    @Test
    fun `mobs_yml のエンティティ名がすべて存在する`() {
        val keys = yaml("mobs.yml").getConfigurationSection("mobs")!!.getKeys(false) - "DEFAULT"
        assertTrue(unresolvedEntities(keys).isEmpty(), "未解決: ${unresolvedEntities(keys)}")
    }

    @Test
    fun `enchantments_yml の対象エンティティ名がすべて存在する`() {
        val section = yaml("enchantments.yml").getConfigurationSection("enchantments")!!
        val names = section.getKeys(false).flatMap { section.getStringList("$it.target_types") }
        assertTrue(unresolvedEntities(names).isEmpty(), "未解決: ${unresolvedEntities(names)}")
    }

    @Test
    fun `config_yml の vengeful_mobs のエンティティ名がすべて存在する`() {
        val config = yaml("config.yml")
        val names = config.getStringList("vengeful_mobs.enabled_mobs") +
            (config.getConfigurationSection("vengeful_mobs.overrides")?.getKeys(false) ?: emptySet())
        assertTrue(unresolvedEntities(names).isEmpty(), "未解決: ${unresolvedEntities(names)}")
    }

    // ========== イベントリスナーが 26.3 でも登録できるか ==========

    /**
     * Bukkit の SimplePluginManager#getRegistrationClass と同じ規則で HandlerList を探す。
     * 見つからないイベントを @EventHandler で受けると、プラグイン有効化時に登録が失敗する。
     */
    private fun hasRegistrationClass(eventClass: Class<*>): Boolean {
        var clazz: Class<*>? = eventClass
        while (clazz != null && clazz != Event::class.java && Event::class.java.isAssignableFrom(clazz)) {
            if (clazz.declaredMethods.any { it.name == "getHandlerList" && it.parameterCount == 0 }) return true
            clazz = clazz.superclass
        }
        return false
    }

    @Test
    fun `すべての EventHandler のイベントに HandlerList がある`() {
        val root = File(javaClass.protectionDomain.codeSource.location.toURI())
            .resolve("../../../classes/kotlin/main").normalize()
        assertTrue(root.isDirectory, "main classes not found: $root")

        val problems = mutableListOf<String>()
        var handlerCount = 0
        root.walkTopDown().filter { it.extension == "class" }.forEach { file ->
            val className = file.relativeTo(root).path.removeSuffix(".class").replace(File.separatorChar, '.')
            val clazz = runCatching { Class.forName(className, false, javaClass.classLoader) }.getOrNull()
                ?: return@forEach
            val methods = runCatching { clazz.declaredMethods }.getOrElse {
                problems += "$className: メソッドを解決できない ($it)"
                return@forEach
            }
            methods.filter { it.isAnnotationPresent(EventHandler::class.java) }.forEach { method ->
                handlerCount++
                val eventType = method.parameterTypes.singleOrNull()
                when {
                    eventType == null || !Event::class.java.isAssignableFrom(eventType) ->
                        problems += "$className#${method.name}: 引数がイベントではない"
                    !hasRegistrationClass(eventType) ->
                        problems += "$className#${method.name}: ${eventType.name} に HandlerList がない"
                }
            }
        }
        assertTrue(handlerCount > 0, "EventHandler が1つも見つからない")
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    // ========== 26.3 で追加されたコンテンツへの対応 ==========

    private val woodTypes = Material.entries
        .filter { it.name.endsWith("_PLANKS") && !it.isLegacy }
        .map { it.name.removeSuffix("_PLANKS") }

    @Test
    fun `すべての木材でオークと同じクラフト品にスキル設定がある`() {
        val oakKeys = Material.entries.filter { CraftDifficulty.getCraftInfo(it) != null }
            .map { it.name }
            .filter { it.startsWith("OAK_") || it.startsWith("STRIPPED_OAK_") }

        val missing = woodTypes.filter { it != "OAK" }.flatMap { wood ->
            oakKeys.mapNotNull { key ->
                val name = key.replaceFirst("OAK_", "${wood}_")
                Material.getMaterial(name)?.takeIf { CraftDifficulty.getCraftInfo(it) == null }?.name
            }
        }
        assertTrue(missing.isEmpty(), "クラフト設定なし: $missing")
    }

    @Test
    fun `すべての色で白と同じクラフト品にスキル設定がある`() {
        val whiteKeys = Material.entries.filter { CraftDifficulty.getCraftInfo(it) != null }
            .map { it.name }
            .filter { it.startsWith("WHITE_") }

        val missing = DyeColor.entries.map { it.name }.filter { it != "WHITE" }.flatMap { color ->
            whiteKeys.mapNotNull { key ->
                Material.getMaterial(key.replaceFirst("WHITE_", "${color}_"))
                    ?.takeIf { CraftDifficulty.getCraftInfo(it) == null }?.name
            }
        }
        assertTrue(missing.isEmpty(), "クラフト設定なし: $missing")
    }

    @Test
    fun `すべてのベッドにクラフト設定がある`() {
        val missing = Material.entries
            .filter { it.name.endsWith("_BED") && !it.isLegacy && CraftDifficulty.getCraftInfo(it) == null }
        assertTrue(missing.isEmpty(), "クラフト設定なし: $missing")
    }

    /** 26.3 で追加されたクラフト可能な建材・家具 */
    private val craftableAddedIn263 = buildList {
        DyeColor.entries.forEach { color ->
            add("${color.name}_CUSHION")
            add("${color.name}_WOOL_SLAB")
            add("${color.name}_WOOL_STAIRS")
            add("${color.name}_CONCRETE_SLAB")
            add("${color.name}_CONCRETE_STAIRS")
        }
        listOf("CINNABAR", "SULFUR").forEach { stone ->
            addAll(listOf(
                "${stone}_SLAB", "${stone}_STAIRS", "${stone}_WALL",
                "${stone}_BRICKS", "${stone}_BRICK_SLAB", "${stone}_BRICK_STAIRS", "${stone}_BRICK_WALL",
                "POLISHED_$stone", "POLISHED_${stone}_SLAB", "POLISHED_${stone}_STAIRS", "POLISHED_${stone}_WALL",
                "CHISELED_$stone"
            ))
        }
        add("STRAW_BED")
    }

    @Test
    fun `26_3 で追加された建材と家具にクラフト設定がある`() {
        val unknown = craftableAddedIn263.filter { Material.getMaterial(it) == null }
        assertTrue(unknown.isEmpty(), "26.3 に存在しない素材名: $unknown")

        val missing = craftableAddedIn263.filter { CraftDifficulty.getCraftInfo(Material.getMaterial(it)!!) == null }
        assertTrue(missing.isEmpty(), "クラフト設定なし: $missing")
    }

    @Test
    fun `26_3 で追加された木材と石材を採集スキルで扱える`() {
        assertTrue(GatheringDifficulty.isLog(Material.POPLAR_LOG), "POPLAR_LOG が原木として扱われない")
        val notMineable = listOf(Material.CINNABAR, Material.SULFUR).filter { !GatheringDifficulty.isMineable(it) }
        assertTrue(notMineable.isEmpty(), "採掘スキルの対象外: $notMineable")
    }

    @Test
    fun `すべての原木に木こり難易度が個別設定されている`() {
        val defaulted = Material.entries
            .filter { !it.isLegacy && it.name.endsWith("_LOG") && !it.name.startsWith("STRIPPED_") }
            .filter { GatheringDifficulty.getLumberDifficulty(it) == 10 && it !in setOf(Material.OAK_LOG, Material.BIRCH_LOG, Material.SPRUCE_LOG) }
        assertTrue(defaulted.isEmpty(), "既定値のまま: $defaulted")
    }

    /**
     * Paper 26.x は依存プラグイン名を大文字小文字まで区別する。
     * softdepend の綴りが違うと読み込み順が保証されず、Notoriety 連携が無効になる（26.3 移行で発生）。
     */
    @Test
    fun `softdepend のプラグイン名が実際の名前と完全一致する`() {
        val yml = YamlConfiguration.loadConfiguration(
            InputStreamReader(javaClass.classLoader.getResourceAsStream("plugin.yml")!!, Charsets.UTF_8)
        )
        val actualNames = setOf("Notoriety", "Vault")
        val soft = yml.getStringList("softdepend")
        val wrong = soft.filter { it !in actualNames && actualNames.any { n -> n.equals(it, ignoreCase = true) } }
        assertTrue(wrong.isEmpty(), "大文字小文字が違う softdepend: $wrong")
        assertTrue("Notoriety" in soft, "Notoriety が softdepend にない: $soft")
    }
}
