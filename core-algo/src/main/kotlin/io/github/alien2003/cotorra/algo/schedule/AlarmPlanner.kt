package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.Alarm
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.OccurrenceState
import io.github.alien2003.cotorra.data.WakeMethod
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Result of planning one alarm in [Schedule.next]. */
internal data class AlarmOutcome(
    val alarm: Alarm,
    val state: OccurrenceState,
    val upcoming: Occurrence?,
    val lateRing: Occurrence?,
    val missed: Occurrence?,
    val silentlyMissed: List<Occurrence>,
    val activeRing: Occurrence?,
    val trackingChange: TrackingChange?,
    val issues: List<ScheduleIssue>,
) {
    /** True if an occurrence of the alarm was handled as missed in this recomputation. */
    val handledHere: Boolean
        get() = missed != null || silentlyMissed.isNotEmpty()
}

/** Per-alarm part of [Schedule.next] (ADR 0005, sections 6.1-6.3). */
internal class AlarmPlanner(
    private val now: Instant,
    private val zone: ZoneId,
    private val reason: RecomputeReason,
    private val previous: Map<String, Occurrence>,
    private val strict: Boolean,
) {
    fun plan(
        alarm: Alarm,
        initial: OccurrenceState,
    ): AlarmOutcome {
        val issues = mutableListOf<ScheduleIssue>()
        val overdue = mutableListOf<Occurrence>()
        var state = initial
        var current = find(alarm, state, issues)
        while (current != null && !current.deadline.isAfter(now) && !isActiveRing(state, current)) {
            overdue += current
            state = state.handled(current.date)
            current = find(alarm, state, issues)
        }
        val last = overdue.lastOrNull()
        val late = last?.takeIf { Duration.between(it.deadline, now) <= Schedule.LATE_RING_LIMIT }
        val upcoming = current?.takeIf { late == null && it.deadline.isAfter(now) }
        // A late ring is handled by its dismiss (or UNANSWERED), not here.
        val finalState = if (late != null) overdue.dropLast(1).fold(initial) { s, o -> s.handled(o.date) } else state
        return AlarmOutcome(
            alarm = alarm,
            state = finalState,
            upcoming = upcoming,
            lateRing = late?.copy(plan = TrackingPlan.NONE, effectiveMethod = WakeMethod.EXACT),
            missed = last?.takeIf { late == null },
            silentlyMissed = overdue.dropLast(1),
            activeRing = current?.takeIf { late == null && !it.deadline.isAfter(now) },
            trackingChange = trackingChange(alarm, initial, overdue, upcoming),
            issues = issues,
        )
    }

    private fun isActiveRing(
        state: OccurrenceState,
        occurrence: Occurrence,
    ): Boolean {
        val active = state.active
        return active != null && active.date == occurrence.date && active.phase != OccurrencePhase.TRACKING
    }

    /** The candidate after [state], with the plan of [previous] kept when the occurrence is unchanged. */
    private fun find(
        alarm: Alarm,
        state: OccurrenceState,
        issues: MutableList<ScheduleIssue>,
    ): Occurrence? {
        val found = search(alarm, state, issues) ?: return null
        val fresh = Schedule.occurrence(alarm, found.date, found.deadline, now)
        val prior = previous[alarm.id]
        return if (prior != null && prior.sameScheduleAs(fresh)) {
            fresh.copy(plan = prior.plan, effectiveMethod = prior.effectiveMethod)
        } else {
            fresh
        }
    }

    private fun search(
        alarm: Alarm,
        state: OccurrenceState,
        issues: MutableList<ScheduleIssue>,
    ): SearchOutcome.Found? {
        val first = CandidateSearch.search(alarm, state, zone, Schedule.SEARCH_DAYS)
        return when {
            first != SearchOutcome.Overrun -> first as? SearchOutcome.Found
            strict -> throw ScheduleSearchOverrunException("alarm ${alarm.id}: no candidate within ${Schedule.SEARCH_DAYS} dates")
            else -> extendedSearch(alarm, state, issues)
        }
    }

    private fun extendedSearch(
        alarm: Alarm,
        state: OccurrenceState,
        issues: MutableList<ScheduleIssue>,
    ): SearchOutcome.Found? {
        val found = CandidateSearch.search(alarm, state, zone, Schedule.EXTENDED_SEARCH_DAYS) as? SearchOutcome.Found
        val kind = if (found != null) ScheduleIssueKind.SEARCH_OVERRUN else ScheduleIssueKind.UNSCHEDULABLE
        issues += ScheduleIssue(kind, alarm.id, alarm.hour, alarm.minute)
        return found
    }

    /** Section 5 (edits) and the "active" row of section 6.3 (clock or zone change during tracking). */
    private fun trackingChange(
        alarm: Alarm,
        initial: OccurrenceState,
        overdue: List<Occurrence>,
        upcoming: Occurrence?,
    ): TrackingChange? {
        val active = initial.active?.takeIf { it.phase == OccurrencePhase.TRACKING }
        val prior = previous[alarm.id]?.takeIf { it.date == active?.date }
        val kind =
            when {
                active == null || overdue.any { it.date == active.date } -> null
                upcoming == null || upcoming.date != active.date -> TrackingChangeKind.END
                prior == null || prior.sameScheduleAs(upcoming) -> null
                isEdit(prior, upcoming) -> TrackingChangeKind.RESCHEDULE
                now.isBefore(upcoming.trackingStart) -> TrackingChangeKind.RESCHEDULE
                else -> TrackingChangeKind.MOVE
            }
        val occurrence = if (kind == TrackingChangeKind.END) null else upcoming
        return kind?.let { TrackingChange(it, alarm.id, prior, occurrence) }
    }

    /** True if [upcoming] differs from [prior] by a user edit (method, window, or any change under [RecomputeReason.EDIT]). */
    private fun isEdit(
        prior: Occurrence,
        upcoming: Occurrence,
    ): Boolean = reason == RecomputeReason.EDIT || prior.method != upcoming.method || prior.window != upcoming.window
}
