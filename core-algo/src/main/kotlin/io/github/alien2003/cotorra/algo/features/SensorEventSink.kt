package io.github.alien2003.cotorra.algo.features

/** Accuracy of a heart-rate event (`SensorManager.SENSOR_STATUS_*`, platform-facts section 3). */
public enum class HeartRateAccuracy {
    /** `SENSOR_STATUS_NO_CONTACT`. */
    NO_CONTACT,

    /** `SENSOR_STATUS_UNRELIABLE`. */
    UNRELIABLE,

    /** `SENSOR_STATUS_ACCURACY_LOW`. */
    LOW,

    /** `SENSOR_STATUS_ACCURACY_MEDIUM`. */
    MEDIUM,

    /** `SENSOR_STATUS_ACCURACY_HIGH`. */
    HIGH,
    ;

    /** Whether values with this accuracy are used (not `UNRELIABLE` or `NO_CONTACT`; ADR 0006 section 2). */
    public val reliable: Boolean
        get() = this != NO_CONTACT && this != UNRELIABLE
}

/** The input streams of the feature extractor (ADR 0006 section 2). */
public enum class SensorStream {
    /** Accelerometer. */
    ACCEL,

    /** Heart rate. */
    HEART_RATE,

    /** Step detector. */
    STEP,

    /** Off-body detector. */
    OFF_BODY,
}

/**
 * Receiver of sensor events. All timestamps are monotonic nanoseconds in the `elapsedRealtimeNanos()` base
 * (`SensorEvent.timestamp`). Implemented by [FeatureExtractor]; the synthetic generator emits into it.
 */
public interface SensorEventSink {
    /** One accelerometer sample, m/s^2 (gravity included). */
    public fun onAccelerometer(
        timestampNs: Long,
        x: Double,
        y: Double,
        z: Double,
    )

    /** One heart-rate event in bpm with its accuracy. */
    public fun onHeartRate(
        timestampNs: Long,
        bpm: Double,
        accuracy: HeartRateAccuracy,
    )

    /** A heart-rate accuracy change without a value (`onAccuracyChanged`), stamped by the caller. */
    public fun onHeartRateAccuracy(
        timestampNs: Long,
        accuracy: HeartRateAccuracy,
    )

    /** One step-detector event. */
    public fun onStep(timestampNs: Long)

    /** One off-body event: [onBody] true = on the wrist (1.0), false = off (0.0). */
    public fun onOffBody(
        timestampNs: Long,
        onBody: Boolean,
    )
}
