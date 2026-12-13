package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.data.nightlog.NightEvent

/**
 * One planned gentle pulse (ADR 0006 section 8).
 *
 * @property index Pulse index `i` from the gentle start.
 * @property level Intensity level 1..3.
 * @property startMs Nominal start, epoch ms.
 * @property endMs Nominal end (start + pattern length), epoch ms.
 */
public data class PlannedPulse(
    val index: Int,
    val level: Int,
    val startMs: Long,
    val endMs: Long,
)

/**
 * The gentle phase of one occurrence (ADR 0006 section 8): pulses at `gentleStart + i * 60 s` while before the
 * deadline. The pulse player executes this plan on the elapsed clock; the detector only fixes it.
 *
 * @property gentleStartMs Start of the gentle phase, epoch ms.
 * @property deadlineMs The deadline, epoch ms.
 * @property deep Result of the deep check; `null` for a sensorless gentle phase (section 10).
 * @property checkEpoch Epoch of the deep check, `null` for a sensorless gentle phase.
 */
public data class GentlePlan(
    val gentleStartMs: Long,
    val deadlineMs: Long,
    val deep: Boolean?,
    val checkEpoch: Int?,
) {
    /** All pulses of the plan, in order. */
    public fun pulses(params: DetectorParams): List<PlannedPulse> {
        val intervalMs = params.pulseIntervalSeconds * MS_PER_SECOND
        val result = ArrayList<PlannedPulse>()
        var i = 0
        var start = gentleStartMs
        while (start < deadlineMs) {
            val level = params.pulseLevel(i)
            result += PlannedPulse(i, level, start, start + params.pattern(level).lengthMs)
            i++
            start += intervalMs
        }
        return result
    }

    /** Pulses due before [decidedAtMs], skipped because the decision came late (section 8). */
    public fun skippedPulses(
        decidedAtMs: Long,
        params: DetectorParams,
    ): Int = pulses(params).count { it.startMs < decidedAtMs }

    /** The `GENTLE_PLAN` event at wall time [at] and epoch [k], decided at [decidedAtMs]. */
    public fun toEvent(
        at: Long,
        k: Int?,
        decidedAtMs: Long,
        params: DetectorParams,
    ): NightEvent.GentlePlan =
        NightEvent.GentlePlan(
            at = at,
            k = k,
            gentleStartMs = gentleStartMs,
            deep = deep,
            checkEpoch = checkEpoch,
            decidedAtMs = decidedAtMs,
            skippedPulses = skippedPulses(decidedAtMs, params),
        )

    /** Plans without sensors. */
    public companion object {
        private const val MS_PER_SECOND = 1000L
        private const val MS_PER_MINUTE = 60_000L

        /**
         * The sensorless gentle phase from `deadline - G` (no deep extension, no response; sections 8 and 10, ADR 0005
         * 6.2), or `null` when the window has no gentle length.
         */
        public fun sensorless(
            deadlineMs: Long,
            windowMinutes: Int,
            params: DetectorParams,
        ): GentlePlan? {
            val gentleMinutes = params.gentleMinutes(windowMinutes)
            return if (gentleMinutes > 0) GentlePlan(deadlineMs - gentleMinutes * MS_PER_MINUTE, deadlineMs, null, null) else null
        }
    }
}
