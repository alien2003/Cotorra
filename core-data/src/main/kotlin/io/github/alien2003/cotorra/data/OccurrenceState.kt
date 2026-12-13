@file:UseSerializers(LocalDateIsoSerializer::class)

package io.github.alien2003.cotorra.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.LocalDate

/** Phase of the occurrence that is currently active (ADR 0005, section 2.4). */
@Serializable
public enum class OccurrencePhase {
    /** Sensors run (calibration, window, gentle phase) before any ring. */
    TRACKING,

    /** The full alarm is ringing. */
    RINGING,

    /** A ring was snoozed (manually or automatically); the next ring is at `snoozeUntil`. */
    SNOOZED,
}

/**
 * The occurrence currently tracked, in its window, ringing or snoozed (ADR 0005, section 2.4).
 *
 * @property date Local date of the occurrence's deadline.
 * @property phase Current phase.
 * @property snoozeUntil Epoch ms of the next ring while [phase] is [OccurrencePhase.SNOOZED], else `null`.
 * @property autoSnoozes Auto-snoozes counted from the first ring at or after the deadline (ADR 0005, section 5).
 * @property ringStartedAt Epoch ms at which the current ring started while [phase] is [OccurrencePhase.RINGING], else
 *   `null`. A `RINGING` state without it, or older than the ring timeout, or carried over a process start, is a ring
 *   whose service died: it no longer blocks a ring entry point (ADR 0005, section 5: if the ringing service dies, the
 *   deadline still rings).
 * @property manualSnooze True while [phase] is [OccurrencePhase.SNOOZED] by a user action: the snooze end replaces the
 *   deadline alarm of the occurrence (ADR 0005, section 5). False for an auto-snooze, which never replaces it.
 */
@Serializable
public data class ActiveOccurrence(
    val date: LocalDate,
    val phase: OccurrencePhase,
    val snoozeUntil: Long? = null,
    val autoSnoozes: Int = 0,
    val ringStartedAt: Long? = null,
    val manualSnooze: Boolean = false,
)

/**
 * Watch-local runtime state of one alarm (ADR 0005, section 2.4), persisted in device-protected storage; not part of
 * the user's alarm document.
 *
 * @property armedSince Epoch ms; occurrences with `deadline <= armedSince` never ring. Set to now when the alarm is
 *   created, enabled, or its `hour`, `minute` or `repeatDays` change.
 * @property lastHandledDate Latest handled occurrence date; only later dates are candidates.
 * @property active The active occurrence, if any.
 */
@Serializable
public data class OccurrenceState(
    val armedSince: Long,
    val lastHandledDate: LocalDate? = null,
    val active: ActiveOccurrence? = null,
) {
    /** The state after the alarm was (re-)armed at [now]: created, enabled, or its time or repeat days changed. */
    public fun armed(now: Long): OccurrenceState = copy(armedSince = now)

    /**
     * The state after a `TIME_SET` or a boot at [now] (ADR 0005, section 2.4): if the clock is now before `armedSince`,
     * `armedSince` becomes [now]; `lastHandledDate` is kept so a handled date still cannot ring twice.
     */
    public fun afterClockCheck(now: Long): OccurrenceState = if (now < armedSince) copy(armedSince = now) else this

    /**
     * The state after the occurrence of [date] was handled: `lastHandledDate` advances to [date] (never backwards) and
     * the active occurrence of that date ends.
     */
    public fun handled(date: LocalDate): OccurrenceState {
        val last = lastHandledDate
        return copy(
            lastHandledDate = if (last == null || date.isAfter(last)) date else last,
            active = active?.takeIf { it.date != date },
        )
    }
}

/**
 * The persisted runtime-state document of the watch: one [OccurrenceState] per alarm id.
 *
 * @property schemaVersion Format version, [Schema.VERSION].
 * @property states Runtime state by alarm id.
 */
@Serializable
public data class RuntimeState(
    val schemaVersion: Int = Schema.VERSION,
    val states: Map<String, OccurrenceState> = emptyMap(),
)
