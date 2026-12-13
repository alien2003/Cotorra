package io.github.alien2003.cotorra.data.nightlog

import io.github.alien2003.cotorra.data.WakeMethod
import kotlinx.serialization.Serializable

/** `result` of the outcome line (night-log format, section 2.4). */
@Serializable
public enum class OutcomeResult {
    /** Light-sleep trigger. */
    SMART,

    /** Response to gentle pulses (BOTH only). */
    GENTLE_RESPONSE,

    /** Ring at the deadline. */
    DEADLINE,

    /** Late ring after a clock change or boot (ADR 0005, section 6.3). */
    LATE_RING,

    /** "I'm awake" during gentle pulses. */
    USER_AWAKE,

    /** Skipped once. */
    SKIPPED,

    /** More than 60 min overdue; not rung. */
    MISSED,

    /** Unattended ring stopped after the auto-snooze limit. */
    UNANSWERED,

    /** Clock or zone change, or a method / window / time / repeat edit. */
    RESCHEDULED,

    /** Disable or delete. */
    CANCELLED,
}

/** The morning screen's line (night-log format, section 2.4). */
@Serializable
public enum class MorningLine {
    /** Sleep was tracked. */
    TRACKED,

    /** "Sleep was not tracked". */
    NOT_TRACKED,

    ;

    /** The `morningLine` rule of the format. */
    public companion object {
        private const val PLAN_NONE = "NONE"
        private val NO_MORNING_SCREEN =
            setOf(OutcomeResult.SKIPPED, OutcomeResult.MISSED, OutcomeResult.CANCELLED, OutcomeResult.RESCHEDULED)

        /**
         * `morningLine` by outcome (night-log format, table in section 2.4): `null` (no line) for the `EXACT` method and
         * for `SKIPPED`, `MISSED`, `CANCELLED`, `RESCHEDULED`; [TRACKED] for `SMART` and `GENTLE_RESPONSE`;
         * [NOT_TRACKED] for `LATE_RING` and plan `NONE`; otherwise ([OutcomeResult.DEADLINE], [OutcomeResult.UNANSWERED],
         * [OutcomeResult.USER_AWAKE]) [TRACKED] if [tracked], else [NOT_TRACKED].
         *
         * @param method The alarm's method (header `method`).
         * @param plan The tracking plan (header `plan`).
         */
        public fun forOutcome(
            method: WakeMethod,
            plan: String,
            result: OutcomeResult,
            tracked: Boolean,
        ): MorningLine? =
            when {
                result in NO_MORNING_SCREEN -> null
                method == WakeMethod.EXACT -> null
                result == OutcomeResult.SMART || result == OutcomeResult.GENTLE_RESPONSE -> TRACKED
                result == OutcomeResult.LATE_RING || plan == PLAN_NONE -> NOT_TRACKED
                tracked -> TRACKED
                else -> NOT_TRACKED
            }
    }
}

/**
 * Outcome line `o`, written once when the occurrence is finished (night-log format, section 2.4).
 *
 * @property result What ended the occurrence.
 * @property ringReason Ring reason (ADR 0006, section 11), or `null`.
 * @property tracked Whether the detector ran and was not untracked before the (first) ring; false for `EXACT` and
 *   plan `NONE`.
 * @property untrackedReason Untracked reason (ADR 0006, section 10), or `null`.
 * @property decisionEpochEnd Smart decision: end of the decision epoch, epoch ms; `null` otherwise.
 * @property triggerAtMs Smart decision: wall time of the action, epoch ms; `null` otherwise.
 * @property minutesBeforeDeadline `(deadline - triggerAtMs)` in minutes, 1 decimal; 0 for deadline rings; `null` when
 *   nothing rang.
 * @property firstRingAtMs First ring, epoch ms.
 * @property dismissedAtMs Dismissal, epoch ms.
 * @property snoozes Number of snoozes.
 * @property morningLine Morning line, see [MorningLine.forOutcome].
 */
@Serializable
public data class NightOutcome(
    val result: OutcomeResult,
    val ringReason: String? = null,
    val tracked: Boolean,
    val untrackedReason: String? = null,
    val decisionEpochEnd: Long? = null,
    val triggerAtMs: Long? = null,
    val minutesBeforeDeadline: Double? = null,
    val firstRingAtMs: Long? = null,
    val dismissedAtMs: Long? = null,
    val snoozes: Int = 0,
    val morningLine: MorningLine? = null,
)

/** The owner's morning rating (night-log format, section 2.5). */
@Serializable
public enum class MorningRating {
    /** Waking up was hard. */
    HARD,

    /** Normal. */
    NORMAL,

    /** Easy. */
    EASY,
}

/**
 * Rating line `r`; zero or more after the outcome, the last one counts (night-log format, section 2.5).
 *
 * @property rating The rating.
 * @property at Epoch ms of the rating.
 */
@Serializable
public data class RatingLine(
    val rating: MorningRating,
    val at: Long,
)
