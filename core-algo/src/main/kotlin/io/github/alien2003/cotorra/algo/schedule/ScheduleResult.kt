package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.OccurrenceState
import java.time.Instant

/** What triggered a recomputation (ADR 0005, section 6.3). Only [EDIT] changes the rules; the others are recorded. */
public enum class RecomputeReason {
    /** The app process started. */
    APP_START,

    /** `LOCKED_BOOT_COMPLETED` / `BOOT_COMPLETED` (also the first launch after a force-stop on Android 15+). */
    BOOT,

    /** `MY_PACKAGE_REPLACED`. */
    PACKAGE_REPLACED,

    /** `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`. */
    EXACT_ALARM_PERMISSION,

    /** `TIME_SET`: the wall clock was changed. */
    TIME_SET,

    /** `TIMEZONE_CHANGED`. */
    TIMEZONE_CHANGED,

    /** A user edit of the alarm document: moved instants of a tracked occurrence end its tracking (section 5). */
    EDIT,

    /** An occurrence was handled (dismiss, skip, missed, unanswered, cancel). */
    OCCURRENCE_HANDLED,
}

/**
 * Occurrences whose deadlines are the same instant: one deadline ring listing all of them; one dismiss handles all
 * (ADR 0005, section 6.4).
 *
 * @property deadline The shared deadline.
 * @property occurrences The occurrences, in [Occurrence.ORDER].
 */
public data class DeadlineGroup(
    val deadline: Instant,
    val occurrences: List<Occurrence>,
)

/** What happens to the tracking of an active (`TRACKING`) occurrence after a recomputation. */
public enum class TrackingChangeKind {
    /**
     * Tracking stops (night log outcome `RESCHEDULED`) and the occurrence is planned anew with a new night log: after a
     * method, window or time edit (section 5), or after a clock / zone change that moved the tracking start into the
     * future (`now < trackingStart`, section 6.3).
     */
    RESCHEDULE,

    /**
     * Clock or zone change with `trackingStart <= now < deadline`: tracking continues with the new instants and plan;
     * the night log records a `CLOCK_CHANGE` event (section 6.3).
     */
    MOVE,

    /** The active date is no longer a candidate (e.g. after a zone change): tracking stops with outcome `RESCHEDULED`. */
    END,
}

/**
 * A change to an active tracked occurrence.
 *
 * @property kind What happens.
 * @property alarmId Id of the alarm.
 * @property previous The occurrence as planned before, if it was given to [Schedule.next].
 * @property occurrence The recomputed occurrence ([TrackingChangeKind.RESCHEDULE], [TrackingChangeKind.MOVE]) or
 *   `null` ([TrackingChangeKind.END]).
 */
public data class TrackingChange(
    val kind: TrackingChangeKind,
    val alarmId: String,
    val previous: Occurrence?,
    val occurrence: Occurrence?,
)

/** Kind of a scheduling problem that must be logged and shown, never stop the other alarms (section 6.1). */
public enum class ScheduleIssueKind {
    /** The 16-date search found nothing; the search was extended and found a candidate. */
    SEARCH_OVERRUN,

    /**
     * Even the extended search found nothing, or planning the alarm failed (e.g. a corrupt runtime state): "Alarm 07:00
     * could not be scheduled".
     */
    UNSCHEDULABLE,
}

/**
 * A scheduling problem of one alarm.
 *
 * @property kind What happened.
 * @property alarmId Id of the alarm.
 * @property hour The alarm's hour, for the user message.
 * @property minute The alarm's minute, for the user message.
 */
public data class ScheduleIssue(
    val kind: ScheduleIssueKind,
    val alarmId: String,
    val hour: Int,
    val minute: Int,
)

/**
 * The pending ring at the end of a snooze of an active (`SNOOZED`) occurrence (ADR 0005, section 5). Reboot and
 * force-stop clear every system alarm, so the snooze end is part of the result like the deadline.
 *
 * @property occurrence The snoozed occurrence.
 * @property at The snooze end (`snoozeUntil`): `setAlarmClock(at)`; when `at <= now` it rings now through the ring
 *   entry point.
 */
public data class SnoozeRing(
    val occurrence: Occurrence,
    val at: Instant,
)

/**
 * Result of [Schedule.next]: everything the platform has to register or do now. All lists of occurrences are sorted
 * by [Occurrence.ORDER].
 *
 * @property now The instant the result was computed for.
 * @property upcoming Candidates with `deadline > now`, one per alarm at most. Each needs `setAlarmClock(deadline)`;
 *   tracked ones an exact alarm at [Occurrence.trackingAlarmAt]; gentle ones one at [Occurrence.gentleAlarmAt]. An
 *   occurrence under a manual snooze is not here: its snooze end replaces the deadline alarm ([snoozeRings]).
 * @property deadlineGroups [upcoming] grouped by equal deadline instants (one deadline alarm per group).
 * @property lateRings Overdue occurrences at most 60 min late: ring now (`LATE_RING`, method `EXACT`). Not handled
 *   in [states] yet; they are handled by the ring's dismiss or `UNANSWERED`.
 * @property missed Overdue occurrences more than 60 min late: notice "Missed alarm 07:00", outcome `MISSED`; handled
 *   in [states].
 * @property silentlyMissed Older overdue dates of an alarm that also has a late ring or a missed notice: handled in
 *   [states] with outcome `MISSED`, no separate notice (at most one ring or notice per alarm and recomputation).
 * @property activeRings Occurrences with `deadline <= now` that are already `RINGING` or `SNOOZED`: nothing new to
 *   ring; their own snooze / timeout continues. After a process start (boot, app start, package replaced) a `RINGING`
 *   occurrence is not here: its ringing service died with the process, so it is overdue again (late ring or missed). A
 *   `SNOOZED` one whose snooze end is more than 60 min past is overdue too.
 * @property snoozeRings The snooze end of every `SNOOZED` occurrence that is still active: register it again (a
 *   reboot or force-stop cleared it); ring now when it is not after [now].
 * @property trackingChanges Changes to active tracked occurrences.
 * @property states Runtime state of every scheduled alarm after this recomputation (overdue dates handled). The
 *   platform persists it.
 * @property clearSkipDates Ids of alarms whose `skipDate` lies in the past and is cleared (section 4).
 * @property disableOnceAlarms Ids of once-alarms whose occurrence was handled here (missed), or that are still enabled
 *   although their pinned date can no longer ring (already handled, or without any occurrence): set
 *   `enabled = false`, `onceDate = null` (section 3.2).
 * @property issues Scheduling problems to log and show.
 */
public data class ScheduleResult(
    val now: Instant,
    val upcoming: List<Occurrence>,
    val deadlineGroups: List<DeadlineGroup>,
    val lateRings: List<Occurrence>,
    val missed: List<Occurrence>,
    val silentlyMissed: List<Occurrence>,
    val activeRings: List<Occurrence>,
    val snoozeRings: List<SnoozeRing>,
    val trackingChanges: List<TrackingChange>,
    val states: Map<String, OccurrenceState>,
    val clearSkipDates: List<String>,
    val disableOnceAlarms: List<String>,
    val issues: List<ScheduleIssue>,
)

/** Thrown in strict mode when the candidate search of one alarm needs more dates than allowed (a defect). */
public class ScheduleSearchOverrunException(
    message: String,
) : IllegalStateException(message)
