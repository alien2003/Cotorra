package io.github.alien2003.cotorra.spike

private const val NANOS_PER_MILLI = 1_000_000L

/**
 * One minute of night-test data. Only aggregates are kept: no raw accelerometer sample is stored. Gap and latency use
 * the sensor event timestamps (elapsedRealtimeNanos time base).
 */
class NightAggregate {
    private var accelCount = 0
    private var accelMaxGapMs = 0L
    private var accelMaxLatencyMs = 0L
    private var lastAccelTimestampNs = 0L
    private var steps = 0
    private var offBody: Float? = null
    private val heartRate = HeartRateStats("sensor_manager")

    fun onAccelerometer(
        timestampNs: Long,
        nowNs: Long,
    ) {
        accelCount++
        if (lastAccelTimestampNs > 0L) {
            accelMaxGapMs = maxOf(accelMaxGapMs, (timestampNs - lastAccelTimestampNs) / NANOS_PER_MILLI)
        }
        lastAccelTimestampNs = timestampNs
        accelMaxLatencyMs = maxOf(accelMaxLatencyMs, (nowNs - timestampNs) / NANOS_PER_MILLI)
    }

    fun onHeartRate(
        timestampNs: Long,
        bpm: Float,
        reliable: Boolean,
    ) {
        heartRate.add(timestampNs / NANOS_PER_MILLI, bpm.toDouble(), reliable)
    }

    fun onStep() {
        steps++
    }

    /** 1.0 on body, 0.0 off body (TYPE_LOW_LATENCY_OFFBODY_DETECT); the state carries over to the next minutes. */
    fun onOffBody(value: Float) {
        offBody = value
    }

    /** Values in the order of [HEADER] after the leading wall/elapsed/uptime columns, then clears the minute. */
    fun drain(): List<Any?> {
        val values =
            listOf(
                accelCount,
                accelMaxGapMs,
                accelMaxLatencyMs,
                heartRate.count,
                heartRate.medianBpm(),
                offBody,
                steps,
            )
        accelCount = 0
        accelMaxGapMs = 0L
        accelMaxLatencyMs = 0L
        steps = 0
        heartRate.reset()
        return values
    }

    companion object {
        val HEADER =
            listOf(
                "wall_time",
                "elapsed_ms",
                "uptime_ms",
                "accel_count",
                "accel_max_gap_ms",
                "accel_max_latency_ms",
                "hr_count",
                "hr_median_bpm",
                "offbody",
                "steps",
                "battery_pct",
                "charging",
                "screen_interactive",
                "device_idle",
                "flush_ok",
            )
    }
}
