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
     * The active occurrence after a manual snooze at [now]: `SNOOZED` until [manualSnoozeUntil]; the auto-snooze counter
     * restarts because the auto-snoozes are counted "in a row" **[decision]**.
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
     * on the occurrence state: the occurrence of [date] is not handled and not already `RINGING`. A deadline alarm that
     * fires while the occurrence rings is therefore a no-op.
     */
    public fun canStartRing(
        state: OccurrenceState,
        date: LocalDate,
    ): Boolean {
        val last = state.lastHandledDate
        val handled = last != null && !date.isAfter(last)
        val ringing = state.active?.let { it.date == date && it.phase == OccurrencePhase.RINGING } == true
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
