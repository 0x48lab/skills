package com.hacklab.minecraft.skills.compat

import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.classfile.Annotation
import java.lang.classfile.AnnotationValue
import java.lang.classfile.AttributedElement
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassModel
import java.lang.classfile.constantpool.ClassEntry
import java.lang.classfile.constantpool.FieldRefEntry
import java.lang.classfile.constantpool.MemberRefEntry
import java.lang.reflect.Modifier

/**
 * Paper 26.3 API 監査テスト
 *
 * プラグインのコンパイル済みバイトコードが参照している API を 26.3 の paper-api と突き合わせ、
 * コンパイルは通るが将来・実行時に壊れる使い方を検出する。
 *
 * - 削除予定（forRemoval / ScheduledForRemoval）の API → 失敗
 * - 内部 API（ApiStatus.Internal）の呼び出し → 失敗
 * - 非推奨 API → 既知の一覧（[knownDeprecated]）にないもの = 新たに増えた非推奨 → 失敗
 * - 親クラスとハンドラーリストを共有するイベントを受けている → 親だけが発火されると届かない
 */
class Mc263ApiAuditTest {

    private val apiPackages = listOf(
        "org/bukkit/", "io/papermc/", "com/destroystokyo/", "net/kyori/", "org/spigotmc/", "net/md_5/"
    )

    private val mainClassesDir: File =
        File(javaClass.protectionDomain.codeSource.location.toURI())
            .resolve("../../../classes/kotlin/main").normalize()

    // ========== バイトコード解析 ==========

    private val classCache = HashMap<String, ClassModel?>()

    private fun loadModel(internalName: String): ClassModel? = classCache.getOrPut(internalName) {
        javaClass.classLoader.getResourceAsStream("$internalName.class")?.use { ClassFile.of().parse(it.readAllBytes()) }
    }

    private fun isApi(internalName: String) = apiPackages.any { internalName.startsWith(it) }

    private data class Flags(val deprecated: Boolean, val forRemoval: Boolean, val internal: Boolean)

    private fun flagsOf(annotations: List<Annotation>): Flags {
        var deprecated = false
        var forRemoval = false
        var internal = false
        annotations.forEach { a ->
            when (a.className().stringValue()) {
                "Ljava/lang/Deprecated;" -> {
                    deprecated = true
                    if (a.elements().any { it.name().stringValue() == "forRemoval" &&
                            (it.value() as? AnnotationValue.OfBoolean)?.booleanValue() == true }) forRemoval = true
                }
                "Lorg/jetbrains/annotations/ApiStatus\$ScheduledForRemoval;" -> { deprecated = true; forRemoval = true }
                "Lorg/jetbrains/annotations/ApiStatus\$Internal;" -> internal = true
            }
        }
        return Flags(deprecated, forRemoval, internal)
    }

    private fun annotationsOf(element: AttributedElement): List<Annotation> =
        element.findAttribute(Attributes.runtimeVisibleAnnotations()).map { it.annotations() }.orElse(emptyList()) +
            element.findAttribute(Attributes.runtimeInvisibleAnnotations()).map { it.annotations() }.orElse(emptyList())

    /** メンバーの宣言元（スーパークラス・インターフェースを辿る）と、その注釈 */
    private fun resolveMember(owner: String, name: String, desc: String, isField: Boolean): Pair<String, Flags>? {
        val queue = ArrayDeque(listOf(owner))
        val seen = HashSet<String>()
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!seen.add(current)) continue
            val model = loadModel(current) ?: continue
            val hit: AttributedElement? = if (isField) {
                model.fields().firstOrNull { it.fieldName().stringValue() == name && it.fieldType().stringValue() == desc }
            } else {
                model.methods().firstOrNull { it.methodName().stringValue() == name && it.methodType().stringValue() == desc }
            }
            if (hit != null) return current to flagsOf(annotationsOf(hit))
            model.superclass().ifPresent { queue.add(it.asInternalName()) }
            model.interfaces().forEach { queue.add(it.asInternalName()) }
        }
        return null
    }

    private data class Usage(val api: String, val flags: Flags, val usedIn: String)

    /** プラグインが参照している API メンバー・クラスと、その注釈 */
    private val apiUsages: List<Usage> by lazy {
        assertTrue(mainClassesDir.isDirectory, "main classes not found: $mainClassesDir")
        val result = mutableListOf<Usage>()
        mainClassesDir.walkTopDown().filter { it.extension == "class" }.forEach { file ->
            val model = ClassFile.of().parse(file.readBytes())
            val usedIn = model.thisClass().asInternalName().substringAfterLast("/")
            model.constantPool().forEach { entry ->
                when (entry) {
                    is MemberRefEntry -> {
                        val owner = entry.owner().asInternalName()
                        // 自クラス経由の継承メンバー（BukkitRunnable#runTaskTimer 等）も宣言元で判定する
                        val resolved = resolveMember(owner, entry.name().stringValue(), entry.type().stringValue(), entry is FieldRefEntry)
                            ?: return@forEach
                        val (declaring, flags) = resolved
                        if (!isApi(declaring)) return@forEach
                        // 宣言元クラス自体の注釈も合わせる
                        val classFlags = loadModel(declaring)?.let { flagsOf(annotationsOf(it)) } ?: Flags(false, false, false)
                        val merged = Flags(
                            flags.deprecated || classFlags.deprecated,
                            flags.forRemoval || classFlags.forRemoval,
                            // クラスが Internal でもメンバーが公開 API として使われることは少ないので、メンバー注釈のみで判定
                            flags.internal
                        )
                        result += Usage("${declaring.replace('/', '.')}#${entry.name().stringValue()}", merged, usedIn)
                    }
                    is ClassEntry -> {
                        val name = entry.asInternalName()
                        if (name.startsWith("[") || !isApi(name)) return@forEach
                        val flags = loadModel(name)?.let { flagsOf(annotationsOf(it)) } ?: return@forEach
                        result += Usage(name.replace('/', '.'), flags, usedIn)
                    }
                    else -> {}
                }
            }
        }
        result
    }

    // ========== テスト ==========

    @Test
    fun `参照している API がすべて 26_3 に存在する`() {
        // コンパイル済みのクラスが参照する API クラスが paper-api 26.3 から読めるか
        val missing = mutableSetOf<String>()
        mainClassesDir.walkTopDown().filter { it.extension == "class" }.forEach { file ->
            ClassFile.of().parse(file.readBytes()).constantPool().forEach { entry ->
                if (entry is ClassEntry) {
                    val name = entry.asInternalName()
                    if (!name.startsWith("[") && isApi(name) && loadModel(name) == null) missing += name
                }
            }
        }
        assertTrue(missing.isEmpty(), "26.3 に存在しない API クラス: $missing")
    }

    /**
     * 既知の削除予定 API（1.21 から forRemoval。26.3 で新たに増えたものではない）。
     * TODO: StatCalculator を NamespacedKey ベースの AttributeModifier に移行する。
     *       既存プレイヤーに UUID 由来キー（minecraft:<uuid>）の修飾子が永続化されているため、移行時は旧キーの除去も必要。
     */
    private val knownForRemoval = setOf(
        "org.bukkit.attribute.AttributeInstance#getModifier", // StatCalculator
        "org.bukkit.attribute.AttributeModifier#<init>",      // StatCalculator
    )

    @Test
    fun `新たな削除予定 API を使っていない`() {
        val hits = apiUsages.filter { it.flags.forRemoval }.groupBy({ it.api }, { it.usedIn })
            .filterKeys { it !in knownForRemoval }
        assertTrue(hits.isEmpty(), report("削除予定（forRemoval）", hits))
    }

    /**
     * 意図的に呼んでいる内部 API（イベントのコンストラクタ）。
     * 保護プラグインへの問い合わせ・耐久度処理の連携のためにイベントを自前で発火している。
     * コンストラクタの引数が変わるとここで実行時エラーになるので、Paper 更新時は要確認。
     */
    private val knownInternal = setOf(
        "org.bukkit.event.block.BlockBreakEvent#<init>",        // ChainChoppingManager: 連鎖伐採の保護チェック
        "org.bukkit.event.player.PlayerItemDamageEvent#<init>", // CombatListener
    )

    @Test
    fun `新たな内部 API（ApiStatus_Internal）を呼んでいない`() {
        val hits = apiUsages.filter { it.flags.internal }.groupBy({ it.api }, { it.usedIn })
            .filterKeys { it !in knownInternal }
        assertTrue(hits.isEmpty(), report("内部 API", hits))
    }

    @Test
    fun `意図的な内部 API 呼び出しのコンストラクタが 26_3 に存在する`() {
        // ChainChoppingManager: BlockBreakEvent(Block, Player)
        org.bukkit.event.block.BlockBreakEvent::class.java
            .getConstructor(org.bukkit.block.Block::class.java, org.bukkit.entity.Player::class.java)
    }

    /**
     * 26.3 移行時点で使っている非推奨 API。
     * ここにない非推奨 API を使い始めると失敗する（= 新たな非推奨の検出）。
     * 置き換えたらここから消すこと（消し忘れも [既知の非推奨一覧に使われていないものが残っていない] で検出）。
     */
    private val knownDeprecated = setOf(
        // 1.21.11 以前から非推奨（26.3 で新たに非推奨になったものではない）
        "org.bukkit.Bukkit#createInventory",                                   // SnoopingManager（String タイトル版）
        "org.bukkit.Nameable#setCustomName",                                   // SummonManager（String 版）
        "org.bukkit.attribute.AttributeInstance#getModifier",                  // StatCalculator（UUID 版）
        "org.bukkit.attribute.AttributeModifier#<init>",                       // StatCalculator（UUID 版）
        "org.bukkit.entity.Damageable#getMaxHealth",                           // AnimalLoreManager, SpellManager, VeterinaryManager
        "org.bukkit.event.entity.EntityDamageEvent\$DamageCause#DRAGON_BREATH", // 26.3 でもサーバーが発火することを確認済み
        "org.bukkit.inventory.ItemStack#setType",                              // PotionBonusManager
        "org.bukkit.inventory.meta.ItemMeta#setDisplayName",                   // SnoopingManager
        "org.bukkit.potion.PotionEffectType#getName",                          // AnimalLoreManager
    )

    @Test
    fun `新たな非推奨 API を使っていない`() {
        val deprecated = apiUsages.filter { it.flags.deprecated }.groupBy({ it.api }, { it.usedIn })
        println("=== 非推奨 API の使用 (${deprecated.size}) ===")
        deprecated.toSortedMap().forEach { (api, usedIn) -> println("        \"$api\", // ${usedIn.distinct().sorted().joinToString()}") }
        val unknown = deprecated.filterKeys { it !in knownDeprecated }
        assertTrue(unknown.isEmpty(), report("新たな非推奨", unknown))
    }

    @Test
    fun `既知の非推奨一覧に使われていないものが残っていない`() {
        val used = apiUsages.filter { it.flags.deprecated }.map { it.api }.toSet()
        val stale = knownDeprecated - used
        assertTrue(stale.isEmpty(), "置き換え済みなので knownDeprecated から削除: $stale")
    }

    /**
     * 親クラスとハンドラーリストを共有するイベント（自身に getHandlerList がない）を @EventHandler で受けていると、
     * サーバーが親クラスのインスタンスだけを発火したときにハンドラーが呼ばれない。
     * 例: 26.3 の TimeSkipEvent は ClockTimeSkipEvent のサブクラスで、
     *     paper-global.yml の time.affects-all-worlds が true だと ClockTimeSkipEvent しか発火されない。
     */
    /**
     * 親とハンドラーリストを共有するが、サーバーが必ずサブクラスとして発火することを確認済みのイベント。
     * TimeSkipEvent はここに入れてはいけない（ClockTimeSkipEvent を受けること）。
     */
    private val reviewedSubclassEvents = setOf(
        "BlockBreakEvent", "CreatureSpawnEvent", "CraftItemEvent", "PrepareAnvilEvent",
        "EntityDamageByEntityEvent", "PlayerDeathEvent",
    )

    @Test
    fun `親イベントしか発火されない可能性のあるサブクラスイベントを受けていない`() {
        val problems = mutableListOf<String>()
        mainClassesDir.walkTopDown().filter { it.extension == "class" }.forEach { file ->
            val className = file.relativeTo(mainClassesDir).path.removeSuffix(".class").replace(File.separatorChar, '.')
            val clazz = runCatching { Class.forName(className, false, javaClass.classLoader) }.getOrNull() ?: return@forEach
            clazz.declaredMethods.filter { it.isAnnotationPresent(EventHandler::class.java) }.forEach { method ->
                val eventType = method.parameterTypes.singleOrNull() ?: return@forEach
                if (!Event::class.java.isAssignableFrom(eventType)) return@forEach
                val ownsHandlerList = eventType.declaredMethods.any { it.name == "getHandlerList" && it.parameterCount == 0 }
                val parent = eventType.superclass
                val parentIsFired = parent != null && parent != Event::class.java &&
                    !Modifier.isAbstract(parent.modifiers) && Event::class.java.isAssignableFrom(parent)
                if (!ownsHandlerList && parentIsFired && eventType.simpleName !in reviewedSubclassEvents) {
                    problems += "${clazz.simpleName}#${method.name}: ${eventType.simpleName} は ${parent.simpleName} のハンドラーリストを共有（親だけ発火されると届かない）"
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    private fun report(kind: String, hits: Map<String, List<String>>) =
        "$kind API の使用 (${hits.size}):\n" + hits.toSortedMap().entries.joinToString("\n") { (api, usedIn) ->
            "  $api ← ${usedIn.distinct().sorted().joinToString()}"
        }
}
