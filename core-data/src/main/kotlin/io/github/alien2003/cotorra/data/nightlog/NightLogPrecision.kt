package io.github.alien2003.cotorra.data.nightlog

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Decimal precision of the night-log fields (night-log format, section 2.2 and 2.4). The feature extractor quantises to
 * the same precision (ADR 0006, section 3.6) so that live detection and offline replay see identical inputs; use
 * [round] there too.
 */
public object NightLogPrecision {
    /** Decimals of `M_k` (m/s^2). */
    public const val MOVEMENT_DECIMALS: Int = 4

    /** Decimals of the robust z. */
    public const val ROBUST_Z_DECIMALS: Int = 2

    /** Decimals of heart rates `h_k` and `H_k` (bpm). */
    public const val HEART_RATE_DECIMALS: Int = 1

    /** Decimals of `minutesBeforeDeadline`. */
    public const val MINUTES_DECIMALS: Int = 1

    private const val MS_PER_MINUTE = 60_000.0

    /**
     * [value] rounded to [decimals] decimal places, half away from zero on the shortest decimal representation of the
     * double (so 0.03125 -> 0.0313 and 0.0312 stays 0.0312). Non-finite values are returned unchanged.
     */
    public fun round(
        value: Double,
        decimals: Int,
    ): Double = if (value.isFinite()) BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP).toDouble() else value

    /** [round] for nullable values. */
    public fun roundOrNull(
        value: Double?,
        decimals: Int,
    ): Double? = value?.let { round(it, decimals) }

    /** `(deadlineMs - triggerAtMs)` in minutes, rounded to [MINUTES_DECIMALS] (outcome `minutesBeforeDeadline`). */
    public fun minutesBeforeDeadline(
        deadlineMs: Long,
        triggerAtMs: Long,
    ): Double = round((deadlineMs - triggerAtMs) / MS_PER_MINUTE, MINUTES_DECIMALS)
}
