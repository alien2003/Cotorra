package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.ActiveOccurrence
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.OccurrenceState
import io.github.alien2003.cotorra.data.Settings
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** What happens when an unattended ring reaches its timeout (ADR 0005, section 5). */
public sealed interface RingTimeoutResult {
    /**
     * The ring stops and rings again at [until]; the deadline alarm stays registered.
     *
     * @property until Instant of the next ring, never after the deadline while the deadline is still ahead.
     * @property autoSnoozes The occurrence's auto-snooze counter after this auto-snooze.
     */
    public data class AutoSnooze(
        val until: Instant,
        val autoSnoozes: Int,
    ) : RingTimeoutResult

    /** The ring stops for good: the occurrence is handled with outcome `UNANSWERED`. */
    public data object Unanswered : RingTimeoutResult
}

/** Snooze, ring timeout and ring-entry rules (ADR 0005, section 5; ADR 0006, section 9). */
public object Rings {
    /** Manual snooze (user action): the next ring is at `now + snoozeMinutes`, even past the deadline. */
    public fun manualSnoozeUntil(
        now: Instant,
        settings: Settings,
    ): Instant = now.plus(Duration.ofMinutes(settings.snoozeMinutes.toLong()))

    /**
     * The active occurrence after a manual snooze at [now]: `SNOOZED` until [manualSnoozeUntil], marked as a manual
     * snooze (its end replaces the deadline alarm, section 5); the auto-snooze counter restarts because the auto-snoozes
     * are counted "in a row" **[decision]**.
     */
    public fun afterManualSnooze(
        active: ActiveOccurrence,
        now: Instant,
        settings: Settings,
    ): ActiveOccurrence =
        active.copy(
            phase = OccurrencePhase.SNOOZED,
            snoozeUntil = manualSnoozeUntil(now, settings).toEpochMilli(),
            autoSnoozes = 0,
            ringStartedAt = null,
            manualSnooze = true,
        )

    /**
     * The active occurrence after an auto-snooze [result] (section 5): `SNOOZED` until [RingTimeoutResult.AutoSnooze.until]
     * with its counter; not a manual snooze, so the deadline alarm stays registered.
     */
    public fun afterAutoSnooze(
        active: ActiveOccurrence,
        result: RingTimeoutResult.AutoSnooze,
    ): ActiveOccurrence =
        active.copy(
            phase = OccurrencePhase.SNOOZED,
            snoozeUntil = result.until.toEpochMilli(),
            autoSnoozes = result.autoSnoozes,
            ringStartedAt = null,
            manualSnooze = false,
        )

    /**
     * The active occurrence after a ring of [date] started at [now] through a ring entry point: `RINGING` with
     * `ringStartedAt = now`. The auto-snooze counter is kept when [active] is the same occurrence.
     */
    public fun afterRingStart(
        active: ActiveOccurrence?,
        date: LocalDate,
        now: Instant,
    ): ActiveOccurrence =
        ActiveOccurrence(
            date = date,
            phase = OccurrencePhase.RINGING,
            autoSnoozes = active?.takeIf { it.date == date }?.autoSnoozes ?: 0,
            ringStartedAt = now.toEpochMilli(),
        )

    /**
     * The next ring after an auto-snooze at [now]: `min(now + snoozeMinutes, deadline)` while the deadline is not past,
     * so an auto-snooze never passes over the deadline ring; after the deadline `now + snoozeMinutes`.
     */
    public fun autoSnoozeUntil(
        now: Instant,
        deadline: Instant,
        settings: Settings,
    ): Instant {
        val snoozeEnd = manualSnoozeUntil(now, settings)
        return if (now.isAfter(deadline)) snoozeEnd else minOf(snoozeEnd, deadline)
    }

    /** Instant at which a ring started at [ringStart] times out (`ringTimeoutMinutes`). */
    public fun ringTimeoutAt(
        ringStart: Instant,
        settings: Settings,
    ): Instant = ringStart.plus(Duration.ofMinutes(settings.ringTimeoutMinutes.toLong()))

    /**
     * An unattended ring started at [ringStart] timed out at [now]. Only rings that started at or after the deadline
     * count: when [autoSnoozes] of them already reached [Settings.AUTO_SNOOZE_LIMIT], the result is
     * [RingTimeoutResult.Unanswered]; otherwise an auto-snooze to [autoSnoozeUntil] (counted only for a ring that
     * started at or after the deadline). `UNANSWERED` therefore never happens before the deadline has rung.
     */
    public fun onRingTimeout(
        ringStart: Instant,
        now: Instant,
        deadline: Instant,
        autoSnoozes: Int,
        settings: Settings,
    ): RingTimeoutResult {
        val counted = !ringStart.isBefore(deadline)
        return if (counted && autoSnoozes >= Settings.AUTO_SNOOZE_LIMIT) {
            RingTimeoutResult.Unanswered
        } else {
            RingTimeoutResult.AutoSnooze(autoSnoozeUntil(now, deadline, settings), if (counted) autoSnoozes + 1 else autoSnoozes)
        }
    }

    /**
     * The single check of every ring entry point (deadline, snooze end, smart decision, late ring), made under one lock
     * on the occurrence state at [now]: the occurrence of [date] is not handled and not already ringing. A deadline
     * alarm that fires while the occurrence rings is therefore a no-op. A persisted `RINGING` counts as ringing only
     * while it is live: `ringStartedAt` is set and `now < ringStartedAt + ringTimeoutMinutes` ([ringTimeoutAt]). A
     * `RINGING` without `ringStartedAt` (e.g. cleared by [Schedule.next] after a process start) or past its timeout is a
     * ring whose service died, and the deadline still rings (section 5).
     */
    public fun canStartRing(
        state: OccurrenceState,
        date: LocalDate,
        now: Instant,
        settings: Settings,
    ): Boolean {
        val last = state.lastHandledDate
        val handled = last != null && !date.isAfter(last)
        val ring = state.active?.takeIf { it.date == date && it.phase == OccurrencePhase.RINGING }
        val ringing = ring?.ringStartedAt?.let { now.isBefore(ringTimeoutAt(Instant.ofEpochMilli(it), settings)) } == true
        return !handled && !ringing
    }

    /**
     * Late-decision gate (ADR 0006, section 9): a detector action (`RING`, `START_GENTLE`, `PULSE`) acted on at
     * [actionAt] is accepted only if `actionAt < deadline` and the occurrence is still `TRACKING`; anything else is
     * dropped and logged as `LATE_DECISION_DROPPED`.
     */
    public fun acceptsDetectorAction(
        actionAt: Instant,
        deadline: Instant,
        phase: OccurrencePhase?,
    ): Boolean = actionAt.isBefore(deadline) && phase == OccurrencePhase.TRACKING
}
