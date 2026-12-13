package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.data.nightlog.NightEvent

/**
 * Detector state (ADR 0006 section 9).
 *
 * @property code One-letter code of the epoch row `s` (night-log format 2.2).
 */
public enum class DetectorState(
    public val code: String,
) {
    /** Before tracking. */
    IDLE("I"),

    /** Tracking, before the window: the calibration segment. */
    CALIBRATING("C"),

    /** Window; LIGHT rings (`LIGHT_SLEEP`, `BOTH`). */
    WATCHING("W"),

    /** Window of `GENTLE`; LIGHT is logged only. */
    WAITING("A"),

    /** Gentle phase (`GENTLE`, `BOTH`). */
    GENTLE("G"),

    /** The alarm rings. */
    RINGING("R"),

    /** No smart decision any more; the ring comes at the deadline (section 10). */
    UNTRACKED("U"),

    /** Occurrence finished. */
    DONE("D"),
    ;

    /** Whether the detector still makes decisions in this state. */
    public val tracking: Boolean
        get() =
            when (this) {
                CALIBRATING, WATCHING, WAITING, GENTLE -> true
                IDLE, RINGING, UNTRACKED, DONE -> false
            }

    /** Lookup by [code]. */
    public companion object {
        /** The state with [code], or `null`. */
        public fun fromCode(code: String): DetectorState? = entries.firstOrNull { it.code == code }
    }
}

/** Per-epoch decision flags (ADR 0006 section 11; epoch row `f`). Rows list them in this order. */
public enum class DecisionFlag {
    /** Light by movement (`L_MV`). */
    L_MV,

    /** Light by heart rate (`L_HR`). */
    L_HR,

    /** Deep sleep (section 7). */
    DEEP,

    /** Deep sleep decided without heart rate. */
    DEEP_NO_HR,

    /** Steps in this epoch. */
    STEPS,

    /** Off body (or, without an off-body sensor, no heart-rate contact) in this epoch. */
    OFF_BODY,

    /** Fewer than `minBinChanges` defined bin changes. */
    DATA_GAP,

    /** Bins masked for the app's own vibration. */
    MASKED,

    /** Samples per epoch far from the calibration rate (3.2). */
    RATE_CHANGE,

    /** A response to a gentle pulse (GENTLE: logged only). */
    RESPONSE,

    /** Epoch used in the calibration segment. */
    CALIB,
}

/** Why the alarm rings (ADR 0006 section 11). */
public enum class RingReason {
    /** Light sleep by movement. */
    LIGHT_MOVEMENT,

    /** Light sleep by heart rate. */
    LIGHT_HEART_RATE,

    /** Light sleep by movement and heart rate. */
    LIGHT_BOTH,

    /** A response to a gentle pulse (`BOTH` only). */
    GENTLE_RESPONSE,

    /** The deadline. */
    DEADLINE,

    /** Scheduler: an overdue occurrence rang late. */
    LATE_RING,

    /** Scheduler: end of a snooze. */
    SNOOZE_END,
}

/**
 * Why an occurrence became untracked (ADR 0006 section 10).
 *
 * @property plain The alarm becomes plain (no gentle pulses) for this reason.
 */
public enum class UntrackedReason(
    public val plain: Boolean,
) {
    /** At least `stepsGate` steps in the last minute. */
    STEPS(true),

    /** Off the wrist. */
    OFF_BODY(true),

    /** No movement-valid epoch for `dataLossEpochs`. */
    DATA_LOSS(false),

    /** No movement calibration at the window start. */
    NO_CALIBRATION(false),

    /** No accelerometer, registration failed, permission missing or storage locked. */
    SENSOR_UNAVAILABLE(false),

    /** Plan `NONE` (ADR 0005, 6.2). */
    TOO_LATE_TO_TRACK(false),
}

/** Calibration flags (ADR 0006 section 4.3; `CALIBRATED.flag`). */
public enum class CalibrationFlag {
    /** Own segment and prior nights combined. */
    CALIB_COMBINED,

    /** Own segment only. */
    CALIB_OWN,

    /** Prior nights only. */
    CALIB_PRIORS_ONLY,

    /** Own segment too active; prior nights only. */
    CALIB_OWN_ACTIVE,

    /** No movement reference: untracked. */
    NO_CALIBRATION,

    /** No heart-rate reference: heart-rate rules off. */
    HR_NO_CALIBRATION,
}

/** Detector action of one epoch (ADR 0006 section 11; epoch row `a`). */
public sealed interface DetectorAction {
    /** Row code, `null` for [None]. */
    public val code: String?

    /** No action. */
    public data object None : DetectorAction {
        override val code: String? = null
    }

    /** The gentle plan is fixed (deep check done): the pulse player is armed for [GentlePlan.gentleStartMs]. */
    public data object StartGentle : DetectorAction {
        override val code: String = "START_GENTLE"
    }

    /**
     * A gentle pulse of [level] is due at the start of this epoch.
     *
     * @property level Intensity level 1..3.
     */
    public data class Pulse(
        val level: Int,
    ) : DetectorAction {
        override val code: String
            get() = "$PULSE_PREFIX$level"
    }

    /**
     * Ring now.
     *
     * @property reason Why.
     */
    public data class Ring(
        val reason: RingReason,
    ) : DetectorAction {
        override val code: String
            get() = "$RING_PREFIX${reason.name}"
    }

    /**
     * The occurrence becomes untracked.
     *
     * @property reason Why.
     */
    public data class Untracked(
        val reason: UntrackedReason,
    ) : DetectorAction {
        override val code: String
            get() = "$UNTRACKED_PREFIX${reason.name}"
    }

    /** Parsing of row codes. */
    public companion object {
        /** The action of a row code; `null` and unknown codes give [None]. */
        public fun parse(code: String?): DetectorAction = if (code == null) None else parseActionCode(code)
    }
}

private const val PULSE_PREFIX = "PULSE:"
private const val RING_PREFIX = "RING:"
private const val UNTRACKED_PREFIX = "UNTRACKED:"

private fun parseActionCode(code: String): DetectorAction =
    when {
        code == DetectorAction.StartGentle.code -> {
            DetectorAction.StartGentle
        }

        code.startsWith(PULSE_PREFIX) -> {
            code.removePrefix(PULSE_PREFIX).toIntOrNull()?.let { DetectorAction.Pulse(it) }
        }

        code.startsWith(RING_PREFIX) -> {
            RingReason.entries.firstOrNull { it.name == code.removePrefix(RING_PREFIX) }?.let { DetectorAction.Ring(it) }
        }

        code.startsWith(UNTRACKED_PREFIX) -> {
            UntrackedReason.entries.firstOrNull { it.name == code.removePrefix(UNTRACKED_PREFIX) }?.let { DetectorAction.Untracked(it) }
        }

        else -> {
            null
        }
    } ?: DetectorAction.None

/**
 * A state change (night-log event `STATE`).
 *
 * @property from Previous state.
 * @property to New state.
 * @property reason Why: `TRACKING_START`, `WINDOW_START`, `GENTLE_START`, a ring or untracked reason, or a user action.
 */
public data class StateTransition(
    val from: DetectorState,
    val to: DetectorState,
    val reason: String,
) {
    /** The `STATE` event at wall time [at] and epoch [k]. */
    public fun toEvent(
        at: Long,
        k: Int?,
    ): NightEvent.StateChange = NightEvent.StateChange(at = at, k = k, from = from.name, to = to.name, reason = reason)
}
