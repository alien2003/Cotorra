package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.data.WakeMethod
import io.github.alien2003.cotorra.data.nightlog.NightLogHeader

/**
 * The epoch grid of ADR 0006 3.1, aligned to the window start so that the window start and the deadline are epoch
 * boundaries.
 */
public object EpochGrid {
    /**
     * Grid origin `t0 = windowStart - epoch * ceil((windowStart - actualStart) / epoch)`, epoch ms. A tracking start at
     * or after the window start gives `t0 = windowStart`.
     */
    public fun t0Ms(
        windowStartMs: Long,
        actualStartMs: Long,
        epochMs: Long,
    ): Long {
        val before = (windowStartMs - actualStartMs).coerceAtLeast(0L)
        val epochs = (before + epochMs - 1) / epochMs
        return windowStartMs - epochs * epochMs
    }

    /** Index of the first window epoch for the grid origin [t0Ms]. */
    public fun windowStartEpoch(
        windowStartMs: Long,
        t0Ms: Long,
        epochMs: Long,
    ): Int = ((windowStartMs - t0Ms) / epochMs).toInt()
}

/**
 * What the detector of one occurrence needs to know besides its parameters.
 *
 * @property method The effective wake method (`LIGHT_SLEEP`, `GENTLE` or `BOTH`; `EXACT` runs no detector).
 * @property windowMinutes Window length `W` (15, 30 or 45).
 * @property t0Ms Grid origin, epoch ms.
 * @property windowStartEpoch Index of the first window epoch (270 with a full 45-min calibration).
 * @property offBodySensor Whether an off-body sensor is registered; without it the off-body gate uses the heart-rate
 *   contact substitute (section 10). Must match the feature extractor's configuration.
 * @property accelName Tonight's accelerometer name (prior-night matching, 4.2).
 * @property accelVendor Tonight's accelerometer vendor.
 */
public data class DetectorConfig(
    val method: WakeMethod,
    val windowMinutes: Int,
    val t0Ms: Long,
    val windowStartEpoch: Int,
    val offBodySensor: Boolean = true,
    val accelName: String? = null,
    val accelVendor: String? = null,
) {
    /** Index of the first epoch at or after the deadline (the window has `windowMinutes * 6` epochs). */
    public fun deadlineEpoch(params: DetectorParams): Int = windowStartEpoch + windowMinutes * SECONDS_PER_MINUTE / params.epochSeconds

    /** Start of epoch [k], epoch ms. */
    public fun epochStartMs(
        k: Int,
        params: DetectorParams,
    ): Long = t0Ms + k * params.epochMs

    /** End of epoch [k], epoch ms (`decisionEpochEnd` of a decision on it). */
    public fun epochEndMs(
        k: Int,
        params: DetectorParams,
    ): Long = epochStartMs(k + 1, params)

    /** Window start, epoch ms. */
    public fun windowStartMs(params: DetectorParams): Long = epochStartMs(windowStartEpoch, params)

    /** Deadline, epoch ms. */
    public fun deadlineMs(params: DetectorParams): Long = epochStartMs(deadlineEpoch(params), params)

    /** Construction from planned instants or a night-log header. */
    public companion object {
        private const val SECONDS_PER_MINUTE = 60

        /** The configuration for a window starting at [windowStartMs] with tracking actually started at [actualStartMs]. */
        public fun of(
            method: WakeMethod,
            windowMinutes: Int,
            windowStartMs: Long,
            actualStartMs: Long,
            params: DetectorParams,
            offBodySensor: Boolean = true,
            accelName: String? = null,
            accelVendor: String? = null,
        ): DetectorConfig {
            val t0 = EpochGrid.t0Ms(windowStartMs, actualStartMs, params.epochMs)
            return DetectorConfig(
                method = method,
                windowMinutes = windowMinutes,
                t0Ms = t0,
                windowStartEpoch = EpochGrid.windowStartEpoch(windowStartMs, t0, params.epochMs),
                offBodySensor = offBodySensor,
                accelName = accelName,
                accelVendor = accelVendor,
            )
        }

        /** The configuration recorded in a night-log [header] (replay); `null` without a grid origin (`EXACT`). */
        public fun fromHeader(
            header: NightLogHeader,
            params: DetectorParams,
        ): DetectorConfig? =
            header.t0Ms?.let { t0 ->
                DetectorConfig(
                    method = header.effectiveMethod,
                    windowMinutes = header.windowMinutes,
                    t0Ms = t0,
                    windowStartEpoch = EpochGrid.windowStartEpoch(header.windowStartMs, t0, params.epochMs),
                    offBodySensor = header.sensors.offBody,
                    accelName = header.sensors.accel?.name,
                    accelVendor = header.sensors.accel?.vendor,
                )
            }
    }
}
