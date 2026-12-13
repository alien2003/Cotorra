package io.github.alien2003.cotorra.data

import kotlinx.serialization.Serializable

/**
 * Settings of one installation, synced as one record (ADR 0005, section 2.2).
 *
 * @property snoozeMinutes Snooze length, one of [SNOOZE_CHOICES].
 * @property sensitivity Detector sensitivity (ADR 0006, section 5).
 * @property ringTimeoutMinutes An unattended ring auto-snoozes after this long (ADR 0005, section 5); at least 1.
 * @property template Template of the next new alarm (section 2.3).
 * @property lastCreatedAlarmId Id of the most recently created alarm, or `null` before the first one.
 * @property lastModifiedAt Epoch ms of the last change, see [SyncRule.nextModifiedAt].
 * @property modifiedBy Device of the last change.
 */
@Serializable
public data class Settings(
    val snoozeMinutes: Int = DEFAULT_SNOOZE_MINUTES,
    val sensitivity: Sensitivity = Sensitivity.NORMAL,
    val ringTimeoutMinutes: Int = DEFAULT_RING_TIMEOUT_MINUTES,
    val template: AlarmTemplate = AlarmTemplate.FRESH,
    val lastCreatedAlarmId: String? = null,
    override val lastModifiedAt: Long = 0L,
    override val modifiedBy: DeviceRole = DeviceRole.WATCH,
) : SyncRecord {
    /** Validation errors; empty when valid. */
    public fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (snoozeMinutes !in SNOOZE_CHOICES) errors += "snoozeMinutes $snoozeMinutes is not one of $SNOOZE_CHOICES"
        if (ringTimeoutMinutes < 1) errors += "ringTimeoutMinutes $ringTimeoutMinutes is below 1"
        errors += template.validate().map { "template: $it" }
        return errors
    }

    /** Defaults and limits. */
    public companion object {
        /** Default snooze length **[start value]**. */
        public const val DEFAULT_SNOOZE_MINUTES: Int = 10

        /** Allowed snooze lengths **[owner]**. */
        public val SNOOZE_CHOICES: List<Int> = listOf(5, 10, 15, 20)

        /** Default ring timeout **[start value]**. */
        public const val DEFAULT_RING_TIMEOUT_MINUTES: Int = 10

        /**
         * Auto-snoozes, counted from the first ring at or after the deadline, after which an unattended ring stops with
         * outcome `UNANSWERED` **[start value]** (ADR 0005, section 5).
         */
        public const val AUTO_SNOOZE_LIMIT: Int = 3

        /** Settings of a fresh installation, stamped with [now] (epoch ms) and the creating device [by]. */
        public fun initial(
            now: Long,
            by: DeviceRole,
        ): Settings = Settings(lastModifiedAt = now, modifiedBy = by)
    }
}
