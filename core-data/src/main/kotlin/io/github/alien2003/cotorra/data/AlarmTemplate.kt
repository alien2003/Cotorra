package io.github.alien2003.cotorra.data

import kotlinx.serialization.Serializable

/**
 * The fields a new alarm copies from the last created one (ADR 0005, section 2.3): everything except the time.
 *
 * @property repeatDays ISO days of week (1 = Monday .. 7 = Sunday), sorted and unique; empty = once.
 * @property method Wake-up method.
 * @property windowMinutes Window length, one of [Alarm.WINDOW_CHOICES].
 * @property sound Whether the ring plays a sound (strong vibration always).
 * @property soundUri Sound to play; `null` = the system default alarm sound with the bundled fallback.
 */
@Serializable
public data class AlarmTemplate(
    val repeatDays: List<Int> = emptyList(),
    val method: WakeMethod = WakeMethod.EXACT,
    val windowMinutes: Int = DEFAULT_WINDOW_MINUTES,
    val sound: Boolean = false,
    val soundUri: String? = null,
) {
    /** Validation errors of the template fields (same rules as [Alarm.validate]); empty when valid. */
    public fun validate(): List<String> {
        val errors = AlarmRules.repeatDaysErrors(repeatDays).toMutableList()
        if (windowMinutes !in Alarm.WINDOW_CHOICES) errors += "windowMinutes $windowMinutes is not one of ${Alarm.WINDOW_CHOICES}"
        return errors
    }

    /** Template of a fresh installation. */
    public companion object {
        /** Window of a fresh installation's template, minutes. */
        public const val DEFAULT_WINDOW_MINUTES: Int = 30

        /**
         * Template of a fresh installation **[decision]**: once, `EXACT` (works without sensor permissions), 30-min
         * window, no sound, default sound.
         */
        public val FRESH: AlarmTemplate = AlarmTemplate()
    }
}
