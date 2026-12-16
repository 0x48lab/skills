package com.hacklab.minecraft.skills.skill

import com.hacklab.minecraft.skills.data.PlayerData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * スキルの書 / SkillsAPI.addSkill で使う「スキルを N まで上げる（合計上限 700 を守る）」計算のテスト。
 */
class SkillRaiseCalculatorTest {

    private fun createPlayerData(): PlayerData =
        PlayerData(uuid = UUID.randomUUID(), playerName = "TestPlayer")

    private fun PlayerData.set(
        type: SkillType,
        value: Double,
        lock: SkillLockMode = SkillLockMode.UP,
        lastUsed: Long = 1_000L
    ) {
        getSkill(type).apply {
            this.value = value
            this.lockMode = lock
            this.lastUsed = lastUsed
        }
    }

    /** 7 skills at 100 (=700 total), all LOCKED unless overridden afterwards. */
    private fun PlayerData.fillToCapLocked() {
        listOf(
            SkillType.MINING, SkillType.LUMBERJACKING, SkillType.FISHING, SkillType.FARMING,
            SkillType.TACTICS, SkillType.ANATOMY, SkillType.PARRYING
        ).forEach { set(it, 100.0, SkillLockMode.LOCKED) }
    }

    @Nested
    @DisplayName("通常の上昇")
    inner class NormalRaise {

        @Test
        @DisplayName("合計に余裕があれば目標値まで上がり、他スキルは下がらない")
        fun `raises to target without decreases when under cap`() {
            val data = createPlayerData()
            data.set(SkillType.SWORDSMANSHIP, 30.0)
            data.set(SkillType.MINING, 50.0)

            val plan = SkillRaiseCalculator.plan(data, SkillType.SWORDSMANSHIP, 100.0)

            assertEquals(SkillRaisePlan.Status.FULL, plan.status)
            assertEquals(30.0, plan.currentValue)
            assertEquals(100.0, plan.finalValue)
            assertEquals(70.0, plan.raiseAmount)
            assertTrue(plan.decreases.isEmpty())

            SkillRaiseCalculator.apply(data, plan)
            assertEquals(100.0, data.getSkillValue(SkillType.SWORDSMANSHIP))
            assertEquals(50.0, data.getSkillValue(SkillType.MINING))
            assertTrue(data.dirty)
        }

        @Test
        @DisplayName("plan は PlayerData を変更しない")
        fun `plan does not mutate data`() {
            val data = createPlayerData()
            data.set(SkillType.SWORDSMANSHIP, 30.0)
            SkillRaiseCalculator.plan(data, SkillType.SWORDSMANSHIP, 80.0)
            assertEquals(30.0, data.getSkillValue(SkillType.SWORDSMANSHIP))
        }

        @Test
        @DisplayName("目標値は 100 を超えない")
        fun `target is clamped to max skill value`() {
            val data = createPlayerData()
            val plan = SkillRaiseCalculator.plan(data, SkillType.MAGERY, 150.0)
            assertEquals(100.0, plan.targetValue)
            assertEquals(100.0, plan.finalValue)
        }
    }

    @Nested
    @DisplayName("すでに目標値以上")
    inner class AlreadyAtTarget {

        @Test
        @DisplayName("現在値 == N なら使用不可")
        fun `equal to target cannot be used`() {
            val data = createPlayerData()
            data.set(SkillType.MAGERY, 80.0)
            val plan = SkillRaiseCalculator.plan(data, SkillType.MAGERY, 80.0)
            assertEquals(SkillRaisePlan.Status.ALREADY_AT_TARGET, plan.status)
            assertFalse(plan.canApply)
            assertEquals(0.0, plan.raiseAmount)
        }

        @Test
        @DisplayName("現在値 > N なら使用不可で、apply しても何も変わらない")
        fun `above target cannot be used`() {
            val data = createPlayerData()
            data.set(SkillType.MAGERY, 95.0)
            val plan = SkillRaiseCalculator.plan(data, SkillType.MAGERY, 80.0)
            assertEquals(SkillRaisePlan.Status.ALREADY_AT_TARGET, plan.status)
            assertFalse(plan.canApply)

            SkillRaiseCalculator.apply(data, plan)
            assertEquals(95.0, data.getSkillValue(SkillType.MAGERY))
        }
    }

    @Nested
    @DisplayName("合計上限による下降と部分上昇")
    inner class CapHandling {

        @Test
        @DisplayName("上限超過分は下降可能スキルから引かれ、目標値まで上がる")
        fun `lowers decreasable skills to reach target`() {
            val data = createPlayerData()
            // 6 x 100 locked = 600, + Wrestling 60 (DOWN) + Swordsmanship 40 = 700
            data.fillToCapLocked()
            data.set(SkillType.PARRYING, 0.0)                       // 600 locked
            data.set(SkillType.WRESTLING, 60.0, SkillLockMode.DOWN)
            data.set(SkillType.SWORDSMANSHIP, 40.0)
            assertEquals(700.0, data.getTotalSkillPoints(), 1e-9)

            val plan = SkillRaiseCalculator.plan(data, SkillType.SWORDSMANSHIP, 80.0)

            assertEquals(SkillRaisePlan.Status.FULL, plan.status)
            assertEquals(80.0, plan.finalValue)
            assertEquals(mapOf(SkillType.WRESTLING to 40.0), plan.decreases)
            assertEquals(40.0, plan.totalDecrease)

            SkillRaiseCalculator.apply(data, plan)
            assertEquals(80.0, data.getSkillValue(SkillType.SWORDSMANSHIP))
            assertEquals(20.0, data.getSkillValue(SkillType.WRESTLING))
            assertEquals(700.0, data.getTotalSkillPoints(), 1e-9)
        }

        @Test
        @DisplayName("空き容量を先に使い、足りない分だけ下げる")
        fun `uses free room before lowering`() {
            val data = createPlayerData()
            data.fillToCapLocked()
            data.set(SkillType.PARRYING, 0.0)                       // 600 locked
            data.set(SkillType.WRESTLING, 50.0, SkillLockMode.DOWN)
            data.set(SkillType.SWORDSMANSHIP, 40.0)                 // total 690, free 10

            val plan = SkillRaiseCalculator.plan(data, SkillType.SWORDSMANSHIP, 70.0)

            assertEquals(70.0, plan.finalValue)
            assertEquals(mapOf(SkillType.WRESTLING to 20.0), plan.decreases)
        }

        @Test
        @DisplayName("下げきれない場合は可能な所まで（例: 87）だけ上がる")
        fun `partial raise ends at 87`() {
            val data = createPlayerData()
            // 600 locked + Swordsmanship 80 + Wrestling 7 (DOWN) + Hiding 13 (LOCKED) = 700
            data.fillToCapLocked()
            data.set(SkillType.PARRYING, 0.0)
            data.set(SkillType.SWORDSMANSHIP, 80.0)
            data.set(SkillType.WRESTLING, 7.0, SkillLockMode.DOWN)
            data.set(SkillType.HIDING, 13.0, SkillLockMode.LOCKED)
            assertEquals(700.0, data.getTotalSkillPoints(), 1e-9)

            val plan = SkillRaiseCalculator.plan(data, SkillType.SWORDSMANSHIP, 100.0)

            assertEquals(SkillRaisePlan.Status.PARTIAL, plan.status)
            assertTrue(plan.canApply)
            assertEquals(87.0, plan.finalValue)
            assertEquals(mapOf(SkillType.WRESTLING to 7.0), plan.decreases)

            SkillRaiseCalculator.apply(data, plan)
            assertEquals(87.0, data.getSkillValue(SkillType.SWORDSMANSHIP))
            assertEquals(0.0, data.getSkillValue(SkillType.WRESTLING))
            assertEquals(13.0, data.getSkillValue(SkillType.HIDING), "LOCKED は下がらない")
            assertEquals(700.0, data.getTotalSkillPoints(), 1e-9)
        }

        @Test
        @DisplayName("上限到達かつ下げられるスキルが無ければ上昇量 0 で使用不可")
        fun `zero raise when nothing can be lowered`() {
            val data = createPlayerData()
            data.fillToCapLocked()                                  // 700, all LOCKED
            val plan = SkillRaiseCalculator.plan(data, SkillType.SWORDSMANSHIP, 100.0)

            assertEquals(SkillRaisePlan.Status.BLOCKED_BY_CAP, plan.status)
            assertFalse(plan.canApply)
            assertEquals(0.0, plan.raiseAmount)
            assertTrue(plan.decreases.isEmpty())

            SkillRaiseCalculator.apply(data, plan)
            assertEquals(0.0, data.getSkillValue(SkillType.SWORDSMANSHIP))
            assertEquals(700.0, data.getTotalSkillPoints(), 1e-9)
        }

        @Test
        @DisplayName("上げる対象スキル自身は下降候補にならない")
        fun `target skill itself is never lowered`() {
            val data = createPlayerData()
            data.fillToCapLocked()
            data.set(SkillType.PARRYING, 50.0, SkillLockMode.LOCKED) // 650 locked
            data.set(SkillType.SWORDSMANSHIP, 50.0, SkillLockMode.DOWN) // 700

            val plan = SkillRaiseCalculator.plan(data, SkillType.SWORDSMANSHIP, 100.0)
            assertEquals(SkillRaisePlan.Status.BLOCKED_BY_CAP, plan.status)
        }
    }

    @Nested
    @DisplayName("どのスキルがどれだけ下がるか（自然上昇と同じ順序）")
    inner class DecreaseOrder {

        @Test
        @DisplayName("DOWN だけを最終使用が古い順に使い切る。UP と LOCKED は下げず、足りない分は上がらない")
        fun `drains only DOWN by lastUsed, never UP or LOCKED`() {
            val data = createPlayerData()
            // locked base: 5 x 100 = 500
            listOf(SkillType.MINING, SkillType.LUMBERJACKING, SkillType.FISHING, SkillType.FARMING, SkillType.TACTICS)
                .forEach { data.set(it, 100.0, SkillLockMode.LOCKED) }
            data.set(SkillType.ANATOMY, 50.0, SkillLockMode.LOCKED)              // 550
            data.set(SkillType.WRESTLING, 10.0, SkillLockMode.DOWN, lastUsed = 3_000L)
            data.set(SkillType.MEDITATION, 5.0, SkillLockMode.DOWN, lastUsed = 1_000L)
            data.set(SkillType.COOKING, 30.0, SkillLockMode.UP, lastUsed = 2_000L)
            data.set(SkillType.HIDING, 25.0, SkillLockMode.UP, lastUsed = 500L)
            data.set(SkillType.SWORDSMANSHIP, 80.0)                               // total 700
            assertEquals(700.0, data.getTotalSkillPoints(), 1e-9)

            // need 20: Meditation 5 (DOWN, oldest) -> Wrestling 10 (DOWN) = 15, UP skills untouched -> 95
            val plan = SkillRaiseCalculator.plan(data, SkillType.SWORDSMANSHIP, 100.0)

            assertEquals(SkillRaisePlan.Status.PARTIAL, plan.status)
            assertEquals(
                listOf(SkillType.MEDITATION to 5.0, SkillType.WRESTLING to 10.0),
                plan.decreases.toList(),
                "順序と量"
            )
            assertEquals(15.0, plan.totalDecrease)

            SkillRaiseCalculator.apply(data, plan)
            assertEquals(0.0, data.getSkillValue(SkillType.MEDITATION))
            assertEquals(0.0, data.getSkillValue(SkillType.WRESTLING))
            assertEquals(25.0, data.getSkillValue(SkillType.HIDING), "UP は無傷")
            assertEquals(30.0, data.getSkillValue(SkillType.COOKING), "UP は無傷")
            assertEquals(50.0, data.getSkillValue(SkillType.ANATOMY), "LOCKED は無傷")
            assertEquals(95.0, data.getSkillValue(SkillType.SWORDSMANSHIP))
        }

        @Test
        @DisplayName("下降順は PlayerData.getSkillsToDecrease の DOWN 部分と一致する")
        fun `decrease order matches getSkillsToDecrease`() {
            val data = createPlayerData()
            data.fillToCapLocked()
            data.set(SkillType.PARRYING, 0.0)
            data.set(SkillType.WRESTLING, 30.0, SkillLockMode.DOWN, lastUsed = 2_000L)
            data.set(SkillType.STEALTH, 30.0, SkillLockMode.UP, lastUsed = 100L)
            data.set(SkillType.ARCHERY, 40.0, SkillLockMode.DOWN, lastUsed = 9_000L) // 700

            val plan = SkillRaiseCalculator.plan(data, SkillType.SWORDSMANSHIP, 100.0)
            val expectedOrder = data.getSkillsToDecrease(exclude = SkillType.SWORDSMANSHIP)
                .filter { data.getSkill(it).lockMode == SkillLockMode.DOWN }

            assertEquals(expectedOrder, plan.decreases.keys.toList())
            assertEquals(listOf(30.0, 40.0), plan.decreases.values.toList())
            assertEquals(30.0, data.getSkillValue(SkillType.STEALTH), "UP は下げない")
        }

        @Test
        @DisplayName("浮動小数点誤差のある値 (0.0999...) も 0.1 として扱う")
        fun `floating point drift is handled in tenths`() {
            val data = createPlayerData()
            data.fillToCapLocked()
            data.set(SkillType.PARRYING, 99.9, SkillLockMode.LOCKED)
            data.getSkill(SkillType.COLD_RESISTANCE).apply {
                addValue(0.3); addValue(-0.1); addValue(-0.1)  // 0.0999...
                lockMode = SkillLockMode.DOWN
            }

            val plan = SkillRaiseCalculator.plan(data, SkillType.SWORDSMANSHIP, 1.0)
            assertEquals(SkillRaisePlan.Status.PARTIAL, plan.status)
            assertEquals(0.1, plan.finalValue)
            assertEquals(mapOf(SkillType.COLD_RESISTANCE to 0.1), plan.decreases)

            SkillRaiseCalculator.apply(data, plan)
            assertEquals(0.0, data.getSkillValue(SkillType.COLD_RESISTANCE))
        }
    }

    @Test
    @DisplayName("formatValue: 整数は小数点なし、端数は 1 桁")
    fun `formatValue formats values`() {
        assertEquals("100", SkillBookManager.formatValue(100.0))
        assertEquals("87", SkillBookManager.formatValue(87.0))
        assertEquals("87.5", SkillBookManager.formatValue(87.5).replace(',', '.'))
    }
}
