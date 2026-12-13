package io.github.alien2003.cotorra.algo.features

/**
 * Features of one finalised 10-s epoch (ADR 0006 section 3), already quantised to the night-log precision
 * (`NightLogPrecision`): the detector consumes only these, so a live run and a replay of the log see identical inputs.
 *
 * @property index Epoch index `k` from the grid origin `t0`.
 * @property samples Accelerometer samples accepted in the epoch (`n_k`).
 * @property binChanges Defined bin changes `C_k`, 0..50.
 * @property movement `M_k` in m/s^2 (4 decimals), `null` when `C_k` is below the minimum.
 * @property heartRate `h_k` in bpm (1 decimal), from samples in the epoch or the held value; `null` if none.
 * @property heldAgeSeconds Age at the epoch end of the held value used for [heartRate]; `null` if [heartRate] came
 *   from samples in the epoch or is `null`.
 * @property smoothedHeartRate `H_k`, median of the last 6 `h` (1 decimal), `null` with fewer than 3.
 * @property steps Step events `s_k`.
 * @property offBody Off body at any time in the epoch (3.4); without an off-body sensor: no heart-rate contact
 *   during the whole epoch.
 * @property maskedBins Bins masked for the app's own vibration (3.5).
 * @property lateAccel Late accelerometer samples dropped while this epoch was open (3.6).
 * @property lateHeartRate Late heart-rate events dropped.
 * @property lateSteps Late step events dropped.
 * @property lateOffBody Late off-body events dropped.
 */
public data class EpochFeatures(
    val index: Int,
    val samples: Int,
    val binChanges: Int,
    val movement: Double?,
    val heartRate: Double? = null,
    val heldAgeSeconds: Int? = null,
    val smoothedHeartRate: Double? = null,
    val steps: Int = 0,
    val offBody: Boolean = false,
    val maskedBins: Int = 0,
    val lateAccel: Int = 0,
    val lateHeartRate: Int = 0,
    val lateSteps: Int = 0,
    val lateOffBody: Int = 0,
) {
    /** Factory for epochs without data. */
    public companion object {
        /** An epoch without any data (a gap, e.g. while the process was dead). */
        public fun missing(index: Int): EpochFeatures = EpochFeatures(index = index, samples = 0, binChanges = 0, movement = null)
    }
}
