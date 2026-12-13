@file:UseSerializers(LocalDateIsoSerializer::class)

package io.github.alien2003.cotorra.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.LocalDate

/**
 * One alarm as the user configured it (ADR 0005, section 2.1). The deadline is the local wall-clock time
 * [hour]:[minute], read as "not later than"; the schedule (`:core-algo`) resolves it to instants.
 *
 * @property id Random UUID v4, lowercase, generated on the device that creates the alarm. Immutable.
 * @property hour Hour of the deadline, 0..23.
 * @property minute Minute of the deadline, 0..59.
 * @property repeatDays ISO days of week (1 = Monday .. 7 = Sunday) of the deadline's local date, sorted and unique;
 *   empty = once.
 * @property method Wake-up method.
 * @property windowMinutes Window length, one of [WINDOW_CHOICES]. Kept for `EXACT` (ignored by the schedule there).
 * @property sound Whether the ring plays a sound (strong vibration always).
 * @property soundUri Sound to play; `null` = the system default alarm sound with the bundled fallback.
 * @property enabled Whether the alarm is on.
 * @property onceDate Local date of the pinned occurrence of an enabled once-alarm (section 3.2); `null` otherwise.
 * @property skipDate Local date of an occurrence skipped once (section 4); always `null` for once-alarms.
 * @property createdAt Epoch ms of creation, never changed.
 * @property lastModifiedAt Epoch ms of the last user change, see [SyncRule.nextModifiedAt].
 * @property modifiedBy Device of the last change.
 * @property deleted Tombstone for sync; a deleted alarm is never scheduled.
 */
@Serializable
public data class Alarm(
    val id: String,
    val hour: Int,
    val minute: Int,
    val repeatDays: List<Int> = emptyList(),
    val method: WakeMethod = WakeMethod.EXACT,
    val windowMinutes: Int = AlarmTemplate.DEFAULT_WINDOW_MINUTES,
    val sound: Boolean = false,
    val soundUri: String? = null,
    val enabled: Boolean = true,
    val onceDate: LocalDate? = null,
    val skipDate: LocalDate? = null,
    val createdAt: Long,
    override val lastModifiedAt: Long,
    override val modifiedBy: DeviceRole,
    val deleted: Boolean = false,
) : SyncRecord {
    /** True for a once-alarm (empty [repeatDays]); `RepeatKind.ONCE` of ADR 0005 section 3.1. */
    public val isOnce: Boolean
        get() = repeatDays.isEmpty()

    /** The template fields of this alarm as it is now (ADR 0005, section 2.3). */
    public fun template(): AlarmTemplate =
        AlarmTemplate(
            repeatDays = repeatDays,
            method = method,
            windowMinutes = windowMinutes,
            sound = sound,
            soundUri = soundUri,
        )

    /**
     * Validation errors (ADR 0005, section 2.1); empty when the alarm is valid. Rules: non-blank [id], [hour] and
     * [minute] ranges, [repeatDays] sorted, unique and in 1..7, [windowMinutes] in [WINDOW_CHOICES], [onceDate] set
     * if and only if the alarm is an enabled once-alarm, no [skipDate] on a once-alarm.
     */
    public fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (id.isBlank()) errors += "id is blank"
        if (hour !in 0..MAX_HOUR) errors += "hour $hour is not in 0..$MAX_HOUR"
        if (minute !in 0..MAX_MINUTE) errors += "minute $minute is not in 0..$MAX_MINUTE"
        errors += AlarmRules.repeatDaysErrors(repeatDays)
        if (windowMinutes !in WINDOW_CHOICES) errors += "windowMinutes $windowMinutes is not one of $WINDOW_CHOICES"
        val pinned = isOnce && enabled
        if (pinned && onceDate == null) errors += "onceDate is missing on an enabled once-alarm"
        if (!pinned && onceDate != null) errors += "onceDate is set but the alarm is not an enabled once-alarm"
        if (isOnce && skipDate != null) errors += "skipDate is set on a once-alarm"
        return errors
    }

    /** Value ranges of an alarm. */
    public companion object {
        /** Largest [hour]. */
        public const val MAX_HOUR: Int = 23

        /** Largest [minute]. */
        public const val MAX_MINUTE: Int = 59

        /** Allowed [windowMinutes] values. */
        public val WINDOW_CHOICES: List<Int> = listOf(15, 30, 45)

        /** Days after `lastModifiedAt` after which a tombstone ([deleted]) is purged **[start value]**. */
        public const val TOMBSTONE_RETENTION_DAYS: Long = 30
    }
}

/** Validation helpers shared by [Alarm] and [AlarmTemplate]. */
internal object AlarmRules {
    private const val FIRST_ISO_DAY = 1
    private const val LAST_ISO_DAY = 7

    fun repeatDaysErrors(days: List<Int>): List<String> {
        val errors = mutableListOf<String>()
        if (days.any { it !in FIRST_ISO_DAY..LAST_ISO_DAY }) errors += "repeatDays $days has a day outside $FIRST_ISO_DAY..$LAST_ISO_DAY"
        if (days != days.distinct().sorted()) errors += "repeatDays $days is not sorted and unique"
        return errors
    }
}
