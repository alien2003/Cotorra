package io.github.alien2003.cotorra.data.nightlog

import io.github.alien2003.cotorra.data.Schema
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Event line `ev` (night-log format, section 2.3). Every event has the common keys `at` (wall ms), `k` (epoch index or
 * `null`) and `type`, then type-specific keys. Vocabularies owned by the detector (plans, reasons, states, flags) are
 * plain strings so that a reader never fails on a value added later.
 */
public sealed class NightEvent {
    /** Wall time of the event, epoch ms. */
    public abstract val at: Long

    /** Epoch index, or `null`. */
    public abstract val k: Int?

    /** Event type, the `type` key. */
    public abstract val type: String

    /** The type-specific keys (everything except `t`, `at`, `k`, `type`). */
    internal abstract fun extraFields(): JsonObject

    /**
     * `TRACKING_START`.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property plan `FULL`, `SHORT_CALIBRATION` or `NONE`.
     * @property actualStartMs When tracking actually started, epoch ms.
     */
    @Serializable
    public data class TrackingStart(
        override val at: Long,
        override val k: Int? = null,
        val plan: String,
        val actualStartMs: Long,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "TRACKING_START"
        }
    }

    /**
     * `SENSOR`: registration status of one sensor.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property sensor `ACCEL`, `HR`, `STEP` or `OFFBODY`.
     * @property status `REGISTERED`, `UNAVAILABLE`, `FAILED` or `PERMISSION_DENIED`.
     */
    @Serializable
    public data class SensorStatus(
        override val at: Long,
        override val k: Int? = null,
        val sensor: String,
        val status: String,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "SENSOR"
        }
    }

    /**
     * `CALIBRATED` (ADR 0006, section 4). [used] is stored at full double precision; a restarted detector loads it.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property flag `CALIB_COMBINED`, `CALIB_OWN`, `CALIB_PRIORS_ONLY`, `CALIB_OWN_ACTIVE`, ... (ADR 0006, 4.3).
     * @property own Tonight's own calibration values.
     * @property used The reference actually used.
     * @property priorCount Number of prior nights combined.
     */
    @Serializable
    public data class Calibrated(
        override val at: Long,
        override val k: Int? = null,
        val flag: String,
        val own: OwnCalibration,
        val used: UsedCalibration,
        val priorCount: PriorCount,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "CALIBRATED"
        }
    }

    /**
     * `STATE`: detector state change.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property from Previous state.
     * @property to New state.
     * @property reason Why.
     */
    @Serializable
    public data class StateChange(
        override val at: Long,
        override val k: Int? = null,
        val from: String,
        val to: String,
        val reason: String,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "STATE"
        }
    }

    /**
     * `GENTLE_PLAN` (ADR 0006, section 8).
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property gentleStartMs Start of the gentle phase, epoch ms.
     * @property deep Result of the deep check; `null` for a sensorless gentle phase.
     * @property checkEpoch Epoch used by the deep check, or `null`.
     * @property decidedAtMs Wall time of the decision, epoch ms.
     * @property skippedPulses Pulses skipped because the decision was late.
     */
    @Serializable
    public data class GentlePlan(
        override val at: Long,
        override val k: Int? = null,
        val gentleStartMs: Long,
        val deep: Boolean? = null,
        val checkEpoch: Int? = null,
        val decidedAtMs: Long,
        val skippedPulses: Int = 0,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "GENTLE_PLAN"
        }
    }

    /**
     * `PULSE`: one gentle pulse.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property i Pulse index from the gentle start.
     * @property level Intensity level (1..3, ADR 0006 section 8).
     * @property startMs Pulse start, epoch ms.
     * @property endMs Pulse end, epoch ms.
     */
    @Serializable
    public data class Pulse(
        override val at: Long,
        override val k: Int? = null,
        val i: Int,
        val level: Int,
        val startMs: Long,
        val endMs: Long,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "PULSE"
        }
    }

    /**
     * `RING_START`.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property reason Ring reason (ADR 0006, section 11).
     * @property decisionEpochEnd End of the decision epoch, epoch ms; `null` for scheduler rings.
     */
    @Serializable
    public data class RingStart(
        override val at: Long,
        override val k: Int? = null,
        val reason: String,
        val decisionEpochEnd: Long? = null,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "RING_START"
        }
    }

    /**
     * `SNOOZE`.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property untilMs Next ring, epoch ms.
     * @property auto Whether it was an auto-snooze (unattended ring).
     */
    @Serializable
    public data class Snooze(
        override val at: Long,
        override val k: Int? = null,
        val untilMs: Long,
        val auto: Boolean,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "SNOOZE"
        }
    }

    /**
     * A user action without extra keys: `DISMISS`, `USER_AWAKE`, `SKIP`, `DISABLE` or `DELETE`.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property action Which action; its name is the `type`.
     */
    public data class UserAction(
        override val at: Long,
        override val k: Int? = null,
        val action: UserActionType,
    ) : NightEvent() {
        override val type: String
            get() = action.name

        override fun extraFields(): JsonObject = JsonObject(emptyMap())
    }

    /**
     * `EDIT`.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property fields Names of the changed alarm fields.
     */
    @Serializable
    public data class Edit(
        override val at: Long,
        override val k: Int? = null,
        val fields: List<String>,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "EDIT"
        }
    }

    /**
     * `LATE_DECISION_DROPPED` (ADR 0006, section 9).
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property action The dropped action.
     * @property decisionEpochEnd End of the decision epoch, epoch ms.
     * @property phase Phase in which it was dropped.
     */
    @Serializable
    public data class LateDecisionDropped(
        override val at: Long,
        override val k: Int? = null,
        val action: String,
        val decisionEpochEnd: Long,
        val phase: String,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "LATE_DECISION_DROPPED"
        }
    }

    /**
     * `ANCHOR`: new time base after a reboot (ADR 0006, section 10). The latest anchor replaces the header's
     * `t0ElapsedNs`.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property bootCount Boot count of the new boot, `null` if unavailable.
     * @property t0ElapsedNs Grid origin in the new boot's `elapsedRealtimeNanos` base.
     */
    @Serializable
    public data class Anchor(
        override val at: Long,
        override val k: Int? = null,
        val bootCount: Int? = null,
        val t0ElapsedNs: Long,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "ANCHOR"
        }
    }

    /**
     * `UNTRACKED` (ADR 0006, section 10).
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property reason Untracked reason.
     */
    @Serializable
    public data class Untracked(
        override val at: Long,
        override val k: Int? = null,
        val reason: String,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "UNTRACKED"
        }
    }

    /**
     * `CLOCK_CHANGE` (ADR 0005, section 6.3).
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property oldDeadlineMs Deadline before the change, epoch ms.
     * @property newDeadlineMs Deadline after the change, epoch ms.
     * @property zone Time-zone id after the change.
     */
    @Serializable
    public data class ClockChange(
        override val at: Long,
        override val k: Int? = null,
        val oldDeadlineMs: Long,
        val newDeadlineMs: Long,
        val zone: String,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "CLOCK_CHANGE"
        }
    }

    /**
     * `SERVICE_RESTART` (ADR 0006, section 10).
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property gapEpochs Epochs lost in the gap (counted as invalid).
     */
    @Serializable
    public data class ServiceRestart(
        override val at: Long,
        override val k: Int? = null,
        val gapEpochs: Int,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "SERVICE_RESTART"
        }
    }

    /**
     * `TRACKING_STOP`.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property reason `DONE`, `UNTRACKED`, `SKIP`, `DISABLE`, `DELETE`, `EDIT`, `CLOCK_CHANGE` or `USER_AWAKE`.
     */
    @Serializable
    public data class TrackingStop(
        override val at: Long,
        override val k: Int? = null,
        val reason: String,
    ) : NightEvent() {
        override val type: String
            get() = TYPE

        override fun extraFields(): JsonObject = extra(serializer(), this)

        /** Type name. */
        public companion object {
            /** `type` value. */
            public const val TYPE: String = "TRACKING_STOP"
        }
    }

    /**
     * An event of a type this reader does not know (written by a newer version); kept as is.
     *
     * @property at Wall time, epoch ms.
     * @property k Epoch index, or `null`.
     * @property type The unknown type.
     * @property fields Its type-specific keys.
     */
    public data class Unknown(
        override val at: Long,
        override val k: Int?,
        override val type: String,
        val fields: JsonObject,
    ) : NightEvent() {
        override fun extraFields(): JsonObject = fields
    }
}

/** Event types without extra keys ([NightEvent.UserAction]). */
public enum class UserActionType {
    /** Ring dismissed. */
    DISMISS,

    /** "I'm awake" during gentle pulses. */
    USER_AWAKE,

    /** Occurrence skipped. */
    SKIP,

    /** Alarm disabled. */
    DISABLE,

    /** Alarm deleted. */
    DELETE,
}

/**
 * Tonight's own calibration values (`CALIBRATED.own`, ADR 0006 section 4.1).
 *
 * @property c Movement centre, or `null` if not available.
 * @property s Movement spread, or `null` if not available.
 * @property hrMed Heart-rate median, or `null`.
 * @property hrLow Heart-rate low percentile, or `null`.
 * @property nMov Movement-valid epochs.
 * @property nHr Heart-rate-valid epochs.
 * @property nCal Calibration sample count `nCal`.
 * @property movValid Whether the movement calibration is valid.
 * @property hrValid Whether the heart-rate calibration is valid.
 */
@Serializable
public data class OwnCalibration(
    val c: Double? = null,
    val s: Double? = null,
    val hrMed: Double? = null,
    val hrLow: Double? = null,
    val nMov: Int,
    val nHr: Int,
    val nCal: Int,
    val movValid: Boolean,
    val hrValid: Boolean,
)

/**
 * The reference actually used (`CALIBRATED.used`), full double precision.
 *
 * @property c Movement centre.
 * @property s Movement spread.
 * @property threshold Movement threshold `T` (JSON key `T`).
 * @property hrMed Heart-rate median, or `null`.
 * @property hrLow Heart-rate low percentile, or `null`.
 */
@Serializable
public data class UsedCalibration(
    val c: Double,
    val s: Double,
    @SerialName("T")
    val threshold: Double,
    val hrMed: Double? = null,
    val hrLow: Double? = null,
)

/**
 * Number of prior nights combined (`CALIBRATED.priorCount`).
 *
 * @property mov Prior nights used for movement.
 * @property hr Prior nights used for heart rate.
 */
@Serializable
public data class PriorCount(
    val mov: Int,
    val hr: Int,
)

private val COMMON_EVENT_KEYS = setOf("at", "k")

private fun <T> extra(
    serializer: SerializationStrategy<T>,
    value: T,
): JsonObject {
    val all = Schema.json.encodeToJsonElement(serializer, value).jsonObject
    return JsonObject(all.filterKeys { it !in COMMON_EVENT_KEYS })
}
