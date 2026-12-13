package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.Alarm
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.OccurrenceState
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Skip once of a repeating alarm (ADR 0005, section 4). The caller stores [date] as the alarm's `skipDate` (an alarm
 * edit) and [state] as its runtime state, and keeps this action for [Schedule.undoSkip].
 *
 * @property alarmId Id of the alarm.
 * @property date The skipped occurrence's date: the active occurrence if any, else the next candidate.
 * @property state The runtime state with the skipped occurrence handled (`lastHandledDate = date`).
 * @property previousLastHandledDate `lastHandledDate` before the skip, restored by an undo.
 */
public data class SkipAction(
    val alarmId: String,
    val date: LocalDate,
    val state: OccurrenceState,
    val previousLastHandledDate: LocalDate?,
)

/**
 * The schedule of ADR 0005 sections 3-6: pure functions of (alarms, runtime state, now, zone). Nothing here reads the
 * system clock or the JVM default time zone.
 */
public object Schedule {
    /** Local dates searched for a candidate; needing more is a defect (section 6.1). */
    public const val SEARCH_DAYS: Int = 16

    /** Extended search of the production mode of [next] after an overrun (section 6.1). */
    public const val EXTENDED_SEARCH_DAYS: Int = 400

    /** An overdue occurrence at most this late rings now; a later one is missed (section 6.3) **[start value]**. */
    public const val LATE_RING_LIMIT_MINUTES: Long = 60

    /** [LATE_RING_LIMIT_MINUTES] as a duration. */
    public val LATE_RING_LIMIT: Duration = Duration.ofMinutes(LATE_RING_LIMIT_MINUTES)

    /** Order of [ScheduleResult.snoozeRings]: by snooze end, then [Occurrence.ORDER]. */
    private val SNOOZE_RING_ORDER: Comparator<SnoozeRing> =
        compareBy<SnoozeRing> { it.at }.thenBy(Occurrence.ORDER) { it.occurrence }

    /** Start date `s = max(localDate(armedSince) - 1 day, lastHandledDate + 1 day)` of the candidate search (6.1). */
    public fun searchStart(
        state: OccurrenceState,
        zone: ZoneId,
    ): LocalDate = CandidateSearch.startDate(state, zone)

    /**
     * The earliest unhandled occurrence of [alarm] in [zone] (section 6.1), or `null` for a disabled or deleted alarm
     * and for a once-alarm whose pinned date is handled or not after `armedSince`. Its deadline depends only on the
     * alarm, [state] and [zone]; [plannedAt] (the instant the occurrence is first planned) only chooses the plan
     * (section 6.2).
     *
     * @throws ScheduleSearchOverrunException if a repeating alarm has no candidate within [searchDays] dates.
     */
    public fun candidate(
        alarm: Alarm,
        state: OccurrenceState,
        zone: ZoneId,
        plannedAt: Instant,
        searchDays: Int = SEARCH_DAYS,
    ): Occurrence? =
        when (val outcome = CandidateSearch.search(alarm, state, zone, searchDays)) {
            is SearchOutcome.Found -> occurrence(alarm, outcome.date, outcome.deadline, plannedAt)
            SearchOutcome.NotFound -> null
            SearchOutcome.Overrun -> throw ScheduleSearchOverrunException("alarm ${alarm.id}: no candidate within $searchDays dates")
        }

    /**
     * The occurrence of [alarm] on [date] with the given [deadline], planned at [plannedAt]: window start and tracking
     * start by instant arithmetic (`EXACT`: both equal the deadline), plan by [TrackingPlans.plan].
     */
    public fun occurrence(
        alarm: Alarm,
        date: LocalDate,
        deadline: Instant,
        plannedAt: Instant,
    ): Occurrence {
        val smart = TrackingPlans.isSmart(alarm.method)
        val windowStart = if (smart) deadline.minus(Duration.ofMinutes(alarm.windowMinutes.toLong())) else deadline
        val trackingStart = if (smart) windowStart.minus(TrackingPlans.CALIBRATION) else deadline
        val choice = TrackingPlans.plan(alarm.method, alarm.windowMinutes, deadline, plannedAt)
        return Occurrence(
            alarmId = alarm.id,
            date = date,
            createdAt = alarm.createdAt,
            method = alarm.method,
            deadline = deadline,
            windowStart = windowStart,
            trackingStart = trackingStart,
            plan = choice.plan,
            effectiveMethod = choice.effectiveMethod,
        )
    }

    /**
     * The date a once-alarm with time [hour]:[minute] saved enabled at [now] is pinned to (section 3.2): the date of the
     * first deadline after [now] in [zone] (resolved with `armedSince = now`; dates without an occurrence are passed).
     */
    public fun pinnedOnceDate(
        hour: Int,
        minute: Int,
        now: Instant,
        zone: ZoneId,
    ): LocalDate {
        val dates = generateSequence(LocalDate.ofInstant(now, zone).minusDays(1)) { it.plusDays(1) }
        return dates.first { Deadlines.deadlineInstant(it, hour, minute, zone, now)?.isAfter(now) == true }
    }

    /**
     * "Skip once" of a repeating [alarm] (section 4): the active occurrence if any, else the next candidate, is handled
     * and never tracked or rung. `null` for a once-alarm (its action is "turn off"), a disabled or deleted alarm, or
     * when there is nothing to skip.
     */
    public fun skip(
        alarm: Alarm,
        state: OccurrenceState,
        zone: ZoneId,
    ): SkipAction? {
        if (alarm.isOnce || !alarm.enabled || alarm.deleted) return null
        val next = CandidateSearch.search(alarm, state, zone, EXTENDED_SEARCH_DAYS) as? SearchOutcome.Found
        val date = state.active?.date ?: next?.date
        return date?.let { SkipAction(alarm.id, it, state.handled(it), state.lastHandledDate) }
    }

    /**
     * "Undo skip" (section 4): before the deadline of the alarm's `skipDate`, the runtime state with `lastHandledDate`
     * restored to its value before the skip ([action] if it is the action of that skip, else the day before
     * `skipDate`). The caller clears `skipDate`. `null` when there is no skip or its deadline has passed.
     */
    public fun undoSkip(
        alarm: Alarm,
        state: OccurrenceState,
        now: Instant,
        zone: ZoneId,
        action: SkipAction? = null,
    ): OccurrenceState? {
        val skipDate = alarm.skipDate
        val armedSince = Instant.ofEpochMilli(state.armedSince)
        val deadline = skipDate?.let { Deadlines.deadlineInstant(it, alarm.hour, alarm.minute, zone, armedSince) }
        val restored =
            if (action != null && action.alarmId == alarm.id && action.date == skipDate) {
                action.previousLastHandledDate
            } else {
                skipDate?.minusDays(1)
            }
        return if (deadline != null && now.isBefore(deadline)) state.copy(lastHandledDate = restored) else null
    }

    /**
     * True when the alarm's `skipDate` is in the past and is cleared automatically (section 4): the deadline of the
     * skipped date has passed (or, for a date without an occurrence, the local date of [now] is after it).
     */
    public fun isSkipStale(
        alarm: Alarm,
        now: Instant,
        zone: ZoneId,
    ): Boolean {
        val skipDate = alarm.skipDate ?: return false
        val deadline = Deadlines.deadlineInstant(skipDate, alarm.hour, alarm.minute, zone)
        return if (deadline != null) !now.isBefore(deadline) else LocalDate.ofInstant(now, zone).isAfter(skipDate)
    }

    /**
     * What to do now (sections 6.1-6.4): for every enabled, non-deleted alarm, its candidate in [zone]; overdue dates
     * are handled one by one (at most one late ring or missed notice per alarm), upcoming occurrences are planned at
     * [now] unless [previous] holds the same occurrence with the same instants (its plan is kept), and active tracked
     * occurrences get a [TrackingChange] when their instants moved.
     *
     * @param states Runtime state by alarm id; an alarm without state is treated as armed at its `createdAt`.
     * @param reason What triggered this recomputation; [RecomputeReason.EDIT] ends tracking of moved occurrences.
     * @param previous The occurrences of the previous result (and the active tracked ones, with the plan of their
     *   night-log header), by alarm id. The caller removes an alarm's entry after a method or window edit.
     * @param strict Test mode: a search overrun throws [ScheduleSearchOverrunException] instead of extending the search
     *   to [EXTENDED_SEARCH_DAYS] and reporting a [ScheduleIssue].
     */
    public fun next(
        alarms: List<Alarm>,
        states: Map<String, OccurrenceState>,
        now: Instant,
        zone: ZoneId,
        reason: RecomputeReason,
        previous: Map<String, Occurrence> = emptyMap(),
        strict: Boolean = false,
    ): ScheduleResult {
        val planner = AlarmPlanner(now, zone, reason, previous, strict)
        val outcomes =
            alarms
                .filter { it.enabled && !it.deleted }
                .map { planIsolated(planner, it, states[it.id] ?: OccurrenceState(armedSince = it.createdAt), strict) }
        val upcoming = outcomes.mapNotNull { it.upcoming }.sortedWith(Occurrence.ORDER)
        return ScheduleResult(
            now = now,
            upcoming = upcoming,
            deadlineGroups = Overlap.deadlineGroups(upcoming),
            lateRings = outcomes.mapNotNull { it.lateRing }.sortedWith(Occurrence.ORDER),
            missed = outcomes.mapNotNull { it.missed }.sortedWith(Occurrence.ORDER),
            silentlyMissed = outcomes.flatMap { it.silentlyMissed }.sortedWith(Occurrence.ORDER),
            activeRings = outcomes.mapNotNull { it.activeRing }.sortedWith(Occurrence.ORDER),
            snoozeRings = outcomes.mapNotNull { it.snoozeRing }.sortedWith(SNOOZE_RING_ORDER),
            trackingChanges = outcomes.mapNotNull { it.trackingChange },
            states = states + outcomes.associate { it.alarm.id to it.state },
            clearSkipDates = outcomes.filter { isSkipStale(it.alarm, now, zone) }.map { it.alarm.id },
            disableOnceAlarms = outcomes.filter { it.alarm.isOnce && (it.handledHere || it.disableOnce) }.map { it.alarm.id },
            issues = outcomes.flatMap { it.issues },
        )
    }

    /**
     * Plans one alarm. In production mode (not [strict]) any failure of that alarm (e.g. a corrupt runtime state) is
     * isolated (section 6.1): the alarm gets an `UNSCHEDULABLE` issue, nothing scheduled and its state unchanged, and
     * the other alarms are planned as usual. In strict (test) mode the failure propagates. Catching any runtime failure
     * is the point: the defect is unknown, and it must never stop the scheduling of the other alarms.
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun planIsolated(
        planner: AlarmPlanner,
        alarm: Alarm,
        state: OccurrenceState,
        strict: Boolean,
    ): AlarmOutcome {
        if (strict) return planner.plan(alarm, state)
        return try {
            planner.plan(alarm, state)
        } catch (e: RuntimeException) {
            AlarmOutcome.empty(alarm, state, listOf(ScheduleIssue(ScheduleIssueKind.UNSCHEDULABLE, alarm.id, alarm.hour, alarm.minute)))
        }
    }

    /**
     * The runtime state after [alarm] was (re-)armed at [now] (section 2.4): created, enabled, or its `hour`, `minute`
     * or `repeatDays` changed; [alarm] is the alarm after the change (with its newly pinned `onceDate`, section 3.2).
     * `armedSince = now`; a ringing or snoozed active occurrence ends (section 5: an edit is a new intent), a tracked one
     * stays so that [next] with [RecomputeReason.EDIT] reports its [TrackingChange]; and `lastHandledDate` drops
     * back to the latest date whose deadline (new time, [zone]) is at or before [now] when it was later than that: a
     * date handled early (a smart ring dismissed before its deadline, a skip, a cancel) becomes a candidate again,
     * while dates whose deadline has passed stay handled (invariants 10 and 19); `armedSince` already blocks every
     * deadline at or before [now].
     */
    public fun rearm(
        alarm: Alarm,
        state: OccurrenceState,
        now: Instant,
        zone: ZoneId,
    ): OccurrenceState {
        val last = state.lastHandledDate
        val passed = latestPassedDate(alarm.hour, alarm.minute, now, zone)
        val handled = if (last != null && last.isAfter(passed)) passed else last
        val tracked = state.active?.takeIf { it.phase == OccurrencePhase.TRACKING }
        return state.copy(armedSince = now.toEpochMilli(), lastHandledDate = handled, active = tracked)
    }

    /**
     * The latest local date whose deadline at [hour]:[minute] in [zone], resolved with `armedSince = now` as after the
     * re-arm, is at or before [now] (dates without an occurrence skipped). Always before [pinnedOnceDate] at [now].
     */
    private fun latestPassedDate(
        hour: Int,
        minute: Int,
        now: Instant,
        zone: ZoneId,
    ): LocalDate {
        val dates = generateSequence(LocalDate.ofInstant(now, zone).plusDays(1)) { it.minusDays(1) }
        return dates.first { date -> Deadlines.deadlineInstant(date, hour, minute, zone, now)?.isAfter(now) == false }
    }
}
