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
    val snoozeRing: SnoozeRing?,
    val trackingChange: TrackingChange?,
    val issues: List<ScheduleIssue>,
    val disableOnce: Boolean = false,
) {
    /** True if an occurrence of the alarm was handled as missed in this recomputation. */
    val handledHere: Boolean
        get() = missed != null || silentlyMissed.isNotEmpty()

    companion object {
        /** An alarm that gets nothing scheduled: [state] unchanged. */
        fun empty(
            alarm: Alarm,
            state: OccurrenceState,
            issues: List<ScheduleIssue> = emptyList(),
            disableOnce: Boolean = false,
            missed: Occurrence? = null,
        ): AlarmOutcome = AlarmOutcome(alarm, state, null, null, missed, emptyList(), null, null, null, issues, disableOnce)
    }
}

/** Per-alarm part of [Schedule.next] (ADR 0005, sections 5 and 6.1-6.3). */
internal class AlarmPlanner(
    private val now: Instant,
    private val zone: ZoneId,
    private val reason: RecomputeReason,
    private val previous: Map<String, Occurrence>,
    private val strict: Boolean,
) {
    /** The ringing service runs in the app process: after one of these a persisted `RINGING` is a dead ring. */
    private val processStarted = reason in PROCESS_START

    fun plan(
        alarm: Alarm,
        stored: OccurrenceState,
    ): AlarmOutcome {
        val initial = afterProcessStart(stored)
        val issues = mutableListOf<ScheduleIssue>()
        val overdue = mutableListOf<Occurrence>()
        var state = initial
        var current = find(alarm, state, issues)
        while (current != null && !current.deadline.isAfter(now) && !isActiveRing(state, current)) {
            overdue += current
            state = state.handled(current.date)
            current = find(alarm, state, issues)
        }
        if (current == null && overdue.isEmpty()) unplannedOnce(alarm, initial, issues)?.let { return it }
        val last = overdue.lastOrNull()
        val late = last?.takeIf { Duration.between(it.deadline, now) <= Schedule.LATE_RING_LIMIT }
        val snoozeRing = current?.takeIf { late == null }?.let { pendingSnooze(state, it) }
        // A manual snooze replaces the deadline alarm of its occurrence (section 5); an auto-snooze never does.
        val manuallySnoozed = snoozeRing != null && state.active?.manualSnooze == true
        val upcoming = current?.takeIf { late == null && it.deadline.isAfter(now) && !manuallySnoozed }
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
            snoozeRing = snoozeRing,
            trackingChange = trackingChange(alarm, initial, overdue, upcoming),
            issues = issues,
        )
    }

    /** After a process start a persisted ring is dead: its `ringStartedAt` is cleared so no ring entry point waits on it. */
    private fun afterProcessStart(state: OccurrenceState): OccurrenceState {
        val dead = state.active?.takeIf { it.phase == OccurrencePhase.RINGING && it.ringStartedAt != null }
        return if (processStarted && dead != null) state.copy(active = dead.copy(ringStartedAt = null)) else state
    }

    /**
     * True if [occurrence] is the active occurrence and its ring is still going on: `RINGING` (unless the process
     * started since, which killed the ringing service), or `SNOOZED` with a snooze end at most
     * [Schedule.LATE_RING_LIMIT] in the past (a later one is overdue like a deadline, section 6.3).
     */
    private fun isActiveRing(
        state: OccurrenceState,
        occurrence: Occurrence,
    ): Boolean {
        val active = state.active?.takeIf { it.date == occurrence.date } ?: return false
        return when (active.phase) {
            OccurrencePhase.TRACKING -> {
                false
            }

            OccurrencePhase.RINGING -> {
                !processStarted
            }

            OccurrencePhase.SNOOZED -> {
                val until = active.snoozeUntil
                until != null && Duration.between(Instant.ofEpochMilli(until), now) <= Schedule.LATE_RING_LIMIT
            }
        }
    }

    /** The pending snooze end of [occurrence] if it is the active `SNOOZED` occurrence. */
    private fun pendingSnooze(
        state: OccurrenceState,
        occurrence: Occurrence,
    ): SnoozeRing? {
        val active = state.active?.takeIf { it.date == occurrence.date && it.phase == OccurrencePhase.SNOOZED }
        return active?.snoozeUntil?.let { SnoozeRing(occurrence, Instant.ofEpochMilli(it)) }
    }

    /**
     * An enabled once-alarm (only those reach the planner) without candidate and without overdue occurrence
     * (section 3.2): its pinned date is already handled (disable it), has no occurrence at all (disable it, "could not
     * be scheduled"), or its deadline is at or before `armedSince` and not after now, e.g. after a zone change or an
     * edit to an earlier time on the pinned day
     * (missed notice, then disable). `null` when none of these holds (the deadline is still ahead of a clock that is
     * behind `armedSince`; the clock check of section 2.4 resolves it).
     */
    private fun unplannedOnce(
        alarm: Alarm,
        state: OccurrenceState,
        issues: MutableList<ScheduleIssue>,
    ): AlarmOutcome? {
        // next() plans only enabled, non-deleted alarms; pinnedOnce is null without onceDate.
        if (!alarm.isOnce || alarm.onceDate == null) return null
        val pinned = CandidateSearch.pinnedOnce(alarm, state, zone)
        val last = state.lastHandledDate
        return when {
            pinned == null -> {
                issues += ScheduleIssue(ScheduleIssueKind.UNSCHEDULABLE, alarm.id, alarm.hour, alarm.minute)
                AlarmOutcome.empty(alarm, state, issues, disableOnce = true)
            }

            last != null && !pinned.date.isAfter(last) -> {
                AlarmOutcome.empty(alarm, state, issues, disableOnce = true)
            }

            !pinned.deadline.isAfter(now) -> {
                val missed = Schedule.occurrence(alarm, pinned.date, pinned.deadline, now)
                AlarmOutcome.empty(alarm, state.handled(pinned.date), issues, disableOnce = true, missed = missed)
            }

            else -> {
                null
            }
        }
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

    private companion object {
        /** Reasons after which the app process (and with it the ringing service) is new. */
        val PROCESS_START = setOf(RecomputeReason.BOOT, RecomputeReason.APP_START, RecomputeReason.PACKAGE_REPLACED)
    }
}
