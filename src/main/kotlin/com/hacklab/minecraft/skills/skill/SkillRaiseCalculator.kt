package com.hacklab.minecraft.skills.skill

import com.hacklab.minecraft.skills.data.PlayerData
import kotlin.math.roundToLong

/**
 * Result of planning a bulk skill raise under the 700-point total cap.
 *
 * All values are in skill points, rounded to 0.1 (the skill system's resolution).
 *
 * @property skill        The skill being raised
 * @property currentValue Value of [skill] before the raise
 * @property targetValue  Requested target (clamped to 0..[SkillType.MAX_SKILL_VALUE])
 * @property finalValue   Value of [skill] after the raise (may be below [targetValue] when capped)
 * @property decreases    Skills that must be lowered to make room, in the order they are lowered,
 *                        mapped to the (positive) amount each one goes down
 */
data class SkillRaisePlan(
    val skill: SkillType,
    val currentValue: Double,
    val targetValue: Double,
    val finalValue: Double,
    val decreases: Map<SkillType, Double>
) {
    enum class Status {
        /** The skill can be raised all the way to [targetValue]. */
        FULL,
        /** The skill can only be raised part of the way (total cap, nothing more to lower). */
        PARTIAL,
        /** The skill is already at or above [targetValue]; nothing happens. */
        ALREADY_AT_TARGET,
        /** The total cap is reached and no skill can be lowered; nothing happens. */
        BLOCKED_BY_CAP
    }

    val raiseAmount: Double get() = toPoints(toTenths(finalValue) - toTenths(currentValue))

    val totalDecrease: Double get() = toPoints(decreases.values.sumOf { toTenths(it) })

    val status: Status
        get() = when {
            toTenths(currentValue) >= toTenths(targetValue) -> Status.ALREADY_AT_TARGET
            toTenths(finalValue) <= toTenths(currentValue) -> Status.BLOCKED_BY_CAP
            toTenths(finalValue) < toTenths(targetValue) -> Status.PARTIAL
            else -> Status.FULL
        }

    /** True if applying this plan changes anything. */
    val canApply: Boolean get() = status == Status.FULL || status == Status.PARTIAL
}

/**
 * Pure (Bukkit-free) computation of "raise skill X to N" while respecting the
 * total skill cap ([SkillType.TOTAL_SKILL_CAP]).
 *
 * When the total would exceed the cap, only skills the player set to DOWN (▼) are lowered,
 * least-recently-used first, in the order of [PlayerData.getSkillsToDecrease]. Unlike natural
 * gain, UP (▲) skills are never lowered: a book or an API call must not silently take away a
 * skill the player wants to keep (bingo decision #28). LOCKED and the raised skill stay too.
 * Natural gain lowers the first candidate by 0.1 per 0.1 gained; since lowering does not
 * change a skill's lastUsed, repeating that step N times is the same as draining the
 * candidates in order, which is what this does in one pass.
 *
 * If the candidates cannot free enough points, the raise is reduced to what fits.
 *
 * Arithmetic is done in integer tenths to avoid IEEE 754 drift (see SkillSeesawTest).
 */
object SkillRaiseCalculator {

    /**
     * Plan raising [skill] to [target]. Does not modify [data].
     */
    fun plan(data: PlayerData, skill: SkillType, target: Double): SkillRaisePlan {
        val currentT = toTenths(data.getSkillValue(skill))
        val targetT = toTenths(target.coerceIn(0.0, SkillType.MAX_SKILL_VALUE))
        val capT = toTenths(SkillType.TOTAL_SKILL_CAP)

        if (currentT >= targetT) {
            return SkillRaisePlan(skill, toPoints(currentT), toPoints(targetT), toPoints(currentT), emptyMap())
        }

        val needT = targetT - currentT
        val totalT = SkillType.entries.sumOf { toTenths(data.getSkillValue(it)) }
        val freeT = (capT - totalT).coerceAtLeast(0)

        val decreases = LinkedHashMap<SkillType, Double>()
        var overflowT = (needT - freeT).coerceAtLeast(0)
        var freedT = 0L
        if (overflowT > 0) {
            for (candidate in data.getSkillsToDecrease(exclude = skill)) {
                if (overflowT <= 0) break
                if (data.getSkill(candidate).lockMode != SkillLockMode.DOWN) continue
                if (!data.getSkill(candidate).canDecrease()) continue
                val availableT = toTenths(data.getSkillValue(candidate))
                if (availableT <= 0) continue
                val takeT = minOf(availableT, overflowT)
                decreases[candidate] = toPoints(takeT)
                overflowT -= takeT
                freedT += takeT
            }
        }

        val raiseT = minOf(needT, freeT + freedT)
        return SkillRaisePlan(
            skill = skill,
            currentValue = toPoints(currentT),
            targetValue = toPoints(targetT),
            finalValue = toPoints(currentT + raiseT),
            decreases = decreases
        )
    }

    /**
     * Apply a plan previously produced by [plan] to [data].
     * Lowers the listed skills, then sets the raised skill to [SkillRaisePlan.finalValue].
     * Does nothing if the plan cannot be applied.
     */
    fun apply(data: PlayerData, plan: SkillRaisePlan) {
        if (!plan.canApply) return
        plan.decreases.forEach { (type, amount) ->
            val newT = (toTenths(data.getSkillValue(type)) - toTenths(amount)).coerceAtLeast(0)
            data.setSkillValue(type, toPoints(newT))
        }
        data.setSkillValue(plan.skill, plan.finalValue)
        data.dirty = true
    }
}

internal fun toTenths(points: Double): Long = (points * 10.0).roundToLong()

internal fun toPoints(tenths: Long): Double = tenths / 10.0
