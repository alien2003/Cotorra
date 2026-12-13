package io.github.alien2003.cotorra.algo.numeric

import kotlin.math.abs

/**
 * Robust statistics of the personal reference (ADR 0006 section 4; the NightBaseline "personal range", median and
 * MAD x 1.4826). Inputs are never modified; empty inputs give NaN.
 */
public object RobustStats {
    /** Consistency factor that makes the MAD estimate the standard deviation of a normal distribution. */
    public const val MAD_TO_SD: Double = 1.4826

    /** Percentile of the heart-rate low reference `hrLow` (P10, ADR 0006 4.1). */
    public const val P10: Double = 10.0

    /** Median (mean of the two middle values for an even size). */
    public fun median(values: DoubleArray): Double = Stats.median(values)

    /** Median absolute deviation from the median, not scaled. */
    public fun mad(values: DoubleArray): Double {
        if (values.isEmpty()) return Double.NaN
        val center = Stats.median(values)
        val deviations = DoubleArray(values.size) { abs(values[it] - center) }
        return Stats.median(deviations)
    }

    /** Robust spread: [MAD_TO_SD] x [mad]. */
    public fun robustSd(values: DoubleArray): Double = MAD_TO_SD * mad(values)

    /** Percentile [p] (0..100), numpy's default "linear" method ([Stats.percentile]). */
    public fun percentile(
        values: DoubleArray,
        p: Double,
    ): Double = Stats.percentile(values, p)

    /** The 10th percentile ([P10]), numpy linear. */
    public fun p10(values: DoubleArray): Double = Stats.percentile(values, P10)
}
