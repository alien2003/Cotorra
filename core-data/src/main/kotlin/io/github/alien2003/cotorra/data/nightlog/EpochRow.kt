package io.github.alien2003.cotorra.data.nightlog

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Epoch row `e`: one per finalised 10-s epoch (night-log format, section 2.2; ADR 0006 section in brackets). The JSON
 * keys are the short names of the format; [flags] is omitted when empty and [action] when `null`. The writer rounds
 * [movement], [robustZ], [heartRate] and [smoothedHeartRate] to [NightLogPrecision].
 *
 * @property index `k`, epoch index from the grid origin `t0`.
 * @property samples `n`, accelerometer samples in the epoch.
 * @property binChanges `c`, `C_k`, defined bin changes, 0..50 (3.2).
 * @property movement `m`, `M_k` in m/s^2 (4 decimals); `null` if not movement-valid.
 * @property robustZ `z`, robust z (2 decimals); `null` before calibration or if invalid.
 * @property movementEpoch `mv`, 1 movement epoch, 0 not; `null` before calibration or if invalid.
 * @property heartRate `h`, `h_k` in bpm (1 decimal).
 * @property heldAgeSeconds `ha`, age in seconds of the held value used when the epoch had no sample (3.3); `null` if
 *   [heartRate] came from samples in the epoch or is `null`.
 * @property smoothedHeartRate `H`, smoothed `H_k` (1 decimal).
 * @property steps `st`, step events `s_k`.
 * @property offBody `ob`, 1 if off-body at any time in the epoch.
 * @property maskedBins `mk`, bins masked for the app's own vibration (3.5).
 * @property lateAccel `lt`, late accelerometer samples dropped (3.6).
 * @property lateHeartRate `lth`, late heart-rate events dropped.
 * @property lateSteps `lts`, late step events dropped.
 * @property lateOffBody `lto`, late off-body events dropped.
 * @property recentMovement `m5`, movement epochs in the last 30; `null` before calibration.
 * @property recentValid `v5`, valid epochs in the last 30; `null` before calibration.
 * @property state `s`: `C` calibrating, `W` watching, `A` waiting, `G` gentle, `R` ringing, `U` untracked.
 * @property flags `f`: flags present (`L_MV`, `L_HR`, `DEEP`, ...).
 * @property action `a`: `START_GENTLE`, `PULSE:<level>`, `RING:<reason>`, `UNTRACKED:<reason>`; `null` for none.
 */
@Serializable
public data class EpochRow(
    @SerialName("k")
    val index: Int,
    @SerialName("n")
    val samples: Int,
    @SerialName("c")
    val binChanges: Int,
    @SerialName("m")
    val movement: Double? = null,
    @SerialName("z")
    val robustZ: Double? = null,
    @SerialName("mv")
    val movementEpoch: Int? = null,
    @SerialName("h")
    val heartRate: Double? = null,
    @SerialName("ha")
    val heldAgeSeconds: Int? = null,
    @SerialName("H")
    val smoothedHeartRate: Double? = null,
    @SerialName("st")
    val steps: Int = 0,
    @SerialName("ob")
    val offBody: Int = 0,
    @SerialName("mk")
    val maskedBins: Int = 0,
    @SerialName("lt")
    val lateAccel: Int = 0,
    @SerialName("lth")
    val lateHeartRate: Int = 0,
    @SerialName("lts")
    val lateSteps: Int = 0,
    @SerialName("lto")
    val lateOffBody: Int = 0,
    @SerialName("m5")
    val recentMovement: Int? = null,
    @SerialName("v5")
    val recentValid: Int? = null,
    @SerialName("s")
    val state: String,
    @SerialName("f")
    val flags: List<String> = emptyList(),
    @SerialName("a")
    val action: String? = null,
) {
    /** This row with its decimal features rounded to the serialised precision ([NightLogPrecision]). */
    public fun rounded(): EpochRow =
        copy(
            movement = NightLogPrecision.roundOrNull(movement, NightLogPrecision.MOVEMENT_DECIMALS),
            robustZ = NightLogPrecision.roundOrNull(robustZ, NightLogPrecision.ROBUST_Z_DECIMALS),
            heartRate = NightLogPrecision.roundOrNull(heartRate, NightLogPrecision.HEART_RATE_DECIMALS),
            smoothedHeartRate = NightLogPrecision.roundOrNull(smoothedHeartRate, NightLogPrecision.HEART_RATE_DECIMALS),
        )
}
