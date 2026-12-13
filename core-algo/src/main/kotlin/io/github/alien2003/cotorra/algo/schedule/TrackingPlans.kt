package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.WakeMethod
import java.time.Duration
import java.time.Instant

/** How an occurrence is tracked, fixed when it is first planned (ADR 0005, section 6.2). */
public enum class TrackingPlan {
    /** Normal: the full calibration segment before the window. */
    FULL,

    /** Tracking starts immediately; the window is unchanged and the calibration segment is shorter (10 to 45 min). */
    SHORT_CALIBRATION,

    /** No sensors for this occurrence (also every `EXACT` alarm); it rings at the deadline. */
    NONE,
}

/**
 * The plan of one occurrence and the method actually used.
 *
 * @property plan Tracking plan.
 * @property effectiveMethod Method actually used: the alarm's method for [TrackingPlan.FULL] and
 *   [TrackingPlan.SHORT_CALIBRATION]; for [TrackingPlan.NONE] `EXACT`, or `GENTLE` (pulses only, no sensors) for a
 *   `GENTLE` / `BOTH` alarm whose remaining time still holds the gentle phase.
 */
public data class PlanChoice(
    val plan: TrackingPlan,
    val effectiveMethod: WakeMethod,
)

/** Plan rules of ADR 0005 section 6.2 and the fixed lengths they use. */
public object TrackingPlans {
    /** Calibration segment before the window, minutes **[owner]**. */
    public const val CALIBRATION_MINUTES: Long = 45

    /** Shortest calibration segment that still allows tracking, minutes (ADR 0006, section 4) **[start value]**. */
    public const val MIN_CALIBRATION_MINUTES: Long = 10

    /** The gentle phase lasts this fraction (1 / n) of the window: 15 -> 5, 30 -> 10, 45 -> 15 min (ADR 0006, section 8). */
    public const val GENTLE_WINDOW_DIVISOR: Int = 3

    /** [CALIBRATION_MINUTES] as a duration. */
    public val CALIBRATION: Duration = Duration.ofMinutes(CALIBRATION_MINUTES)

    /** [MIN_CALIBRATION_MINUTES] as a duration. */
    public val MIN_CALIBRATION: Duration = Duration.ofMinutes(MIN_CALIBRATION_MINUTES)

    /** True for the methods that use sensors (`LIGHT_SLEEP`, `GENTLE`, `BOTH`). */
    public fun isSmart(method: WakeMethod): Boolean = method != WakeMethod.EXACT

    /** True for the methods with a gentle-pulse phase (`GENTLE`, `BOTH`). */
    public fun hasGentlePhase(method: WakeMethod): Boolean = method == WakeMethod.GENTLE || method == WakeMethod.BOTH

    /** Gentle length `G` of a window of [windowMinutes] (ADR 0006, section 8). */
    public fun gentleLength(windowMinutes: Int): Duration = Duration.ofMinutes((windowMinutes / GENTLE_WINDOW_DIVISOR).toLong())

    /**
     * The plan of an occurrence of an alarm with [method] and [windowMinutes] whose deadline is [deadline], planned
     * first at [plannedAt] (`L = deadline - plannedAt`, `W` = window):
     * `L >= W + 45 min` -> [TrackingPlan.FULL]; `W + 10 min <= L < W + 45 min` -> [TrackingPlan.SHORT_CALIBRATION];
     * else [TrackingPlan.NONE] with `LIGHT_SLEEP` -> `EXACT`, `GENTLE` / `BOTH` -> `GENTLE` if `L >= G`, else `EXACT`.
     * An `EXACT` alarm always gets [TrackingPlan.NONE] / `EXACT`.
     */
    public fun plan(
        method: WakeMethod,
        windowMinutes: Int,
        deadline: Instant,
        plannedAt: Instant,
    ): PlanChoice {
        val lead = Duration.between(plannedAt, deadline)
        val window = Duration.ofMinutes(windowMinutes.toLong())
        return when {
            !isSmart(method) -> PlanChoice(TrackingPlan.NONE, WakeMethod.EXACT)
            lead >= window.plus(CALIBRATION) -> PlanChoice(TrackingPlan.FULL, method)
            lead >= window.plus(MIN_CALIBRATION) -> PlanChoice(TrackingPlan.SHORT_CALIBRATION, method)
            hasGentlePhase(method) && lead >= gentleLength(windowMinutes) -> PlanChoice(TrackingPlan.NONE, WakeMethod.GENTLE)
            else -> PlanChoice(TrackingPlan.NONE, WakeMethod.EXACT)
        }
    }
}
