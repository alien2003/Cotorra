package io.github.alien2003.cotorra.cli.walch

import io.github.alien2003.cotorra.algo.schedule.TrackingPlans

/** Simulated alarms of protocol section 5. */
object AlarmPlacement {
    /** `SO`: the first run of at least this many consecutive scored non-wake PSG epochs (10 min). */
    const val ONSET_RUN_EPOCHS: Int = 20

    /** `D_0 = SO + 120 min`. */
    const val FIRST_DEADLINE_AFTER_ONSET_MS: Long = 120 * MS_PER_MINUTE

    /** `D_(j+1) = D_j + 30 min`. */
    const val DEADLINE_STEP_MS: Long = 30 * MS_PER_MINUTE

    /** The morning stratum: the last 3 deadlines of each night. */
    const val MORNING_DEADLINES: Int = 3

    /** Alarms with more unscored PSG epochs in `[windowStart, deadline)` than this share are excluded (section 3). */
    const val MAX_UNSCORED_SHARE: Double = 0.20

    /** Primary window, minutes. */
    const val PRIMARY_WINDOW: Int = 30

    /** Primary and secondary windows, minutes (section 5). */
    val WINDOWS: List<Int> = listOf(SHORT_WINDOW, PRIMARY_WINDOW, LONG_WINDOW)

    /** Sleep onset `SO`, ms since PSG start, or `null` if the night has none. */
    fun sleepOnsetMs(hypnogram: Hypnogram): Long? {
        var run = 0
        var onset: Long? = null
        for ((i, stage) in hypnogram.stages.withIndex()) {
            run = if (stage.sleep) run + 1 else 0
            if (run >= ONSET_RUN_EPOCHS && onset == null) onset = (i - ONSET_RUN_EPOCHS + 1) * Hypnogram.PSG_EPOCH_MS
        }
        return onset
    }

    /**
     * Final awakening `FA`: the start of the final run of wake-or-unscored epochs that reaches the last label row; the
     * end of the last label row if that row is sleep.
     */
    fun finalAwakeningMs(hypnogram: Hypnogram): Long {
        var i = hypnogram.stages.size
        while (i > 0 && !hypnogram.stages[i - 1].sleep) i--
        return i * Hypnogram.PSG_EPOCH_MS
    }

    /** Deadlines `D_j = SO + 120 min + j * 30 min` while `D_j <= min(FA, ME)`; empty without `SO`. */
    fun deadlines(
        hypnogram: Hypnogram,
        motionEndMs: Long,
    ): List<Long> {
        val onset = sleepOnsetMs(hypnogram) ?: return emptyList()
        val limit = minOf(finalAwakeningMs(hypnogram), motionEndMs)
        val result = ArrayList<Long>()
        var deadline = onset + FIRST_DEADLINE_AFTER_ONSET_MS
        while (deadline <= limit) {
            result += deadline
            deadline += DEADLINE_STEP_MS
        }
        return result
    }

    /** Whether deadline [j] of a night with [count] deadlines belongs to the morning stratum (`j >= jmax - 2`). */
    fun isMorning(
        j: Int,
        count: Int,
    ): Boolean = j >= count - MORNING_DEADLINES

    /** Tracking start `D - W - 45 min` (plan `FULL`). */
    fun trackingStartMs(
        deadlineMs: Long,
        windowMinutes: Int,
    ): Long = deadlineMs - (windowMinutes + TrackingPlans.CALIBRATION_MINUTES) * MS_PER_MINUTE

    /** Window start `D - W`. */
    fun windowStartMs(
        deadlineMs: Long,
        windowMinutes: Int,
    ): Long = deadlineMs - windowMinutes * MS_PER_MINUTE
}

/**
 * One simulated alarm of a night (protocol section 5), independent of window, method and parameters.
 *
 * @property j Deadline index `j`.
 * @property deadlineMs `D_j`, ms since PSG start.
 * @property onsetMs `SO` of the night.
 * @property count Number of deadlines of the night (`jmax + 1`).
 */
data class AlarmSlot(
    val j: Int,
    val deadlineMs: Long,
    val onsetMs: Long,
    val count: Int,
) {
    /** In the morning stratum (primary). */
    val morning: Boolean
        get() = AlarmPlacement.isMorning(j, count)

    /** The alarm closest to `FA` (the last deadline of the night). */
    val closestToFinalAwakening: Boolean
        get() = j == count - 1

    /** Time stratum of S15 by hours since `SO` of the deadline. */
    val stratum: String
        get() {
            val hours = (deadlineMs - onsetMs) / MS_PER_HOUR
            return when {
                hours < STRATUM_3_H -> "2-3 h"
                hours < STRATUM_4_H -> "3-4 h"
                hours < STRATUM_5_H -> "4-5 h"
                else -> "> 5 h"
            }
        }

    /** Strata of S15 in report order. */
    companion object {
        /** All strata labels. */
        val STRATA: List<String> = listOf("2-3 h", "3-4 h", "4-5 h", "> 5 h")
        private const val STRATUM_3_H = 3
        private const val STRATUM_4_H = 4
        private const val STRATUM_5_H = 5
    }
}

internal const val MS_PER_MINUTE: Long = 60_000L
internal const val MS_PER_HOUR: Long = 3_600_000L
private const val SHORT_WINDOW = 15
private const val LONG_WINDOW = 45
