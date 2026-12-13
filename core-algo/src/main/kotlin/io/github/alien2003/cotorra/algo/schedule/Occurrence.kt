package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.WakeMethod
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * Identity of one occurrence (ADR 0005, section 1).
 *
 * @property alarmId Id of the alarm.
 * @property date Local date of the deadline.
 */
public data class OccurrenceKey(
    val alarmId: String,
    val date: LocalDate,
)

/**
 * One concrete ring of an alarm with its instants (ADR 0005, section 6). All instants follow section 3.3: the deadline
 * resolves the local time, the rest is instant arithmetic, so the window always lasts its full length in real minutes.
 *
 * @property alarmId Id of the alarm.
 * @property date Local date of the deadline.
 * @property createdAt The alarm's `createdAt` (epoch ms); second sort key of overlapping occurrences (section 6.4).
 * @property method The alarm's configured method.
 * @property deadline The deadline instant ("not later than").
 * @property windowStart `deadline - windowMinutes`; equals [deadline] for an `EXACT` alarm.
 * @property trackingStart `windowStart - 45 min`; equals [deadline] for an `EXACT` alarm.
 * @property plan Tracking plan (section 6.2).
 * @property effectiveMethod Method actually used, see [PlanChoice.effectiveMethod].
 */
public data class Occurrence(
    val alarmId: String,
    val date: LocalDate,
    val createdAt: Long,
    val method: WakeMethod,
    val deadline: Instant,
    val windowStart: Instant,
    val trackingStart: Instant,
    val plan: TrackingPlan,
    val effectiveMethod: WakeMethod,
) {
    /** The occurrence's identity. */
    public val key: OccurrenceKey
        get() = OccurrenceKey(alarmId, date)

    /** True if sensors run for this occurrence (plan is not [TrackingPlan.NONE]). */
    public val tracked: Boolean
        get() = plan != TrackingPlan.NONE

    /** Window length (zero for an `EXACT` alarm). */
    public val window: Duration
        get() = Duration.between(windowStart, deadline)

    /**
     * Instant of the scheduler's gentle alarm, `deadline - G`, that starts the pulse player if it is not already running
     * (ADR 0005 section 6.1, ADR 0006 section 8); `null` when [effectiveMethod] has no gentle phase.
     */
    public val gentleAlarmAt: Instant?
        get() =
            if (TrackingPlans.hasGentlePhase(effectiveMethod)) {
                deadline.minus(TrackingPlans.gentleLength(window.toMinutes().toInt()))
            } else {
                null
            }

    /** Instant of the exact alarm that starts tracking, `max(trackingStart, now)`; `null` when not [tracked]. */
    public fun trackingAlarmAt(now: Instant): Instant? = if (tracked) maxOf(trackingStart, now) else null

    /**
     * True if [other] is the same occurrence with the same method and instants, so its plan still applies (a plan is
     * fixed once planned; only a moved deadline or a method / window edit re-plans, section 6.2).
     */
    public fun sameScheduleAs(other: Occurrence): Boolean = scheduleIdentity() == other.scheduleIdentity()

    private fun scheduleIdentity(): List<Any> = listOf(key, method, deadline, windowStart, trackingStart)

    /** Ordering of occurrences. */
    public companion object {
        /** Order of overlapping occurrences: `(deadline, createdAt, id)` (ADR 0005, section 6.4). */
        public val ORDER: Comparator<Occurrence> =
            compareBy<Occurrence> { it.deadline }
                .thenBy { it.createdAt }
                .thenBy { it.alarmId }
    }
}
