package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.data.Schema
import io.github.alien2003.cotorra.data.Sensitivity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.security.MessageDigest

/**
 * Vibration pattern of one gentle-pulse level (ADR 0006 section 8).
 *
 * @property timingsMs Alternating on / off durations in ms, starting with "on".
 * @property amplitude Amplitude 1..255 where the motor has amplitude control.
 */
@Serializable
public data class PulsePattern(
    val timingsMs: List<Int>,
    val amplitude: Int,
) {
    /** Total length of the pattern in ms. */
    public val lengthMs: Int
        get() = timingsMs.sum()
}

/**
 * Every parameter of the detector (ADR 0006 section 13). The defaults are the ADR's start values with the NORMAL
 * sensitivity and the on-change heart-rate hold; [forSensitivity] gives the three user levels. Serialised into the
 * night-log header (`params`) and hashed into `paramsHash` ([paramsHash]).
 *
 * @property epochSeconds Epoch length (3.1).
 * @property binMs Bin length (3.1).
 * @property minBinChanges `C_k` needed for a movement-valid epoch (3.2).
 * @property maxAccelMagnitude Accelerometer samples with a larger magnitude are dropped, m/s^2 (2).
 * @property hrMinBpm Lowest accepted heart rate (2).
 * @property hrMaxBpm Highest accepted heart rate (2).
 * @property hrHoldSeconds Maximum sample-and-hold age of a heart-rate value (3.3); per source.
 * @property hrSmoothingEpochs Epochs in the heart-rate median `H_k` (3.3, 60 s).
 * @property hrSmoothingMinValues Non-null `h` values needed for `H_k` (3.3).
 * @property finaliseTimeoutSeconds An epoch is finalised at the latest this long after its end (3.6).
 * @property accelWatermarkMs Accelerometer watermark margin past the epoch end (3.6).
 * @property maskBeforeMs Mask margin before a pulse (3.5).
 * @property maskAfterMs Mask margin after a pulse (3.5).
 * @property rateChangeFactor Samples-per-epoch factor that flags `RATE_CHANGE` (3.2).
 * @property eps Offset of the log movement scale, m/s^2 (4.1).
 * @property calibrationMinEpochs Epochs needed for a valid own calibration (4.1).
 * @property stepExclusionEpochs Epochs after an epoch with steps that are excluded from calibration (4.1).
 * @property hrCalibrationMinBpm Lowest valid own heart-rate median (4.1).
 * @property hrCalibrationMaxBpm Highest valid own heart-rate median (4.1).
 * @property hrLowPercentile Percentile of `hrLow` (4.1).
 * @property priorMaxNights Most recent prior nights used at most (4.2).
 * @property priorMaxAgeDays Prior nights older than this are not used (4.2).
 * @property priorMinNights Prior nights needed to use them (4.3).
 * @property priorNCalTolerance Largest relative `nCal` difference of a usable prior night (4.2).
 * @property ownWeight Weight of tonight's segment in the combination (4.3).
 * @property ownActiveSpreads Guard `cOwn > med(cPrior) + this * med(sPrior)` (4.3).
 * @property spreadMin Lower clamp of the movement spread `s`, ln units (4.3).
 * @property spreadMax Upper clamp of the movement spread `s`, ln units (4.3).
 * @property thresholdMin Lower clamp of the movement threshold `T`, m/s^2 (4.3).
 * @property thresholdMax Upper clamp of the movement threshold `T`, m/s^2 (4.3).
 * @property kMove Movement threshold in robust z units (5) **[tuned]**.
 * @property nLight Movement epochs in 5 min for light sleep (6) **[tuned]**.
 * @property hrFactor Heart-rate factor of the light rule; `null` = off (6) **[tuned]**.
 * @property lightLookbackEpochs Light-rule lookback (6, 5 min).
 * @property lightMinValid Movement-valid epochs needed in the light lookback (6).
 * @property deepLookbackEpochs Deep-rule lookback (7, 10 min, two halves).
 * @property deepMinValid Movement-valid epochs needed in the deep lookback (7).
 * @property deepMaxMovementsPerHalf Movement epochs allowed in each half of the deep lookback (7).
 * @property deepHrFactor `H_k <= this * hrLow` for deep sleep (7).
 * @property stepsGate Steps in the last minute that make the occurrence untracked (10).
 * @property stepsLookbackEpochs Epochs of the steps sum `S_k` (3.4, 1 min).
 * @property offBodyEpochs Consecutive off-body epochs that make the occurrence untracked (10).
 * @property noContactEpochs Consecutive no-contact epochs (off-body substitute) that make it untracked (10).
 * @property dataLossEpochs Epochs without a movement-valid epoch that make it untracked (10).
 * @property gentleExtensionMinutes Deep extension `E` of the gentle phase (8).
 * @property gentleWindowDivisor Gentle length `G = window / this` (8).
 * @property pulseIntervalSeconds Interval of the gentle pulses (8).
 * @property responseDelayMs A response epoch starts at least this long after the pulse end (8).
 * @property pulsesPerLevel Pulses per intensity level before the next level (8).
 * @property pulseLevels Patterns of levels 1, 2, 3 (8).
 */
@Serializable
public data class DetectorParams(
    val epochSeconds: Int = EPOCH_SECONDS,
    val binMs: Int = BIN_MS,
    val minBinChanges: Int = MIN_BIN_CHANGES,
    val maxAccelMagnitude: Double = MAX_ACCEL_MAGNITUDE,
    val hrMinBpm: Double = HR_MIN_BPM,
    val hrMaxBpm: Double = HR_MAX_BPM,
    val hrHoldSeconds: Int = HR_HOLD_ON_CHANGE_SECONDS,
    val hrSmoothingEpochs: Int = HR_SMOOTHING_EPOCHS,
    val hrSmoothingMinValues: Int = HR_SMOOTHING_MIN_VALUES,
    val finaliseTimeoutSeconds: Int = FINALISE_TIMEOUT_SECONDS,
    val accelWatermarkMs: Int = ACCEL_WATERMARK_MS,
    val maskBeforeMs: Int = MASK_BEFORE_MS,
    val maskAfterMs: Int = MASK_AFTER_MS,
    val rateChangeFactor: Double = RATE_CHANGE_FACTOR,
    val eps: Double = EPS,
    val calibrationMinEpochs: Int = CALIBRATION_MIN_EPOCHS,
    val stepExclusionEpochs: Int = STEP_EXCLUSION_EPOCHS,
    val hrCalibrationMinBpm: Double = HR_CALIBRATION_MIN_BPM,
    val hrCalibrationMaxBpm: Double = HR_CALIBRATION_MAX_BPM,
    val hrLowPercentile: Double = HR_LOW_PERCENTILE,
    val priorMaxNights: Int = PRIOR_MAX_NIGHTS,
    val priorMaxAgeDays: Int = PRIOR_MAX_AGE_DAYS,
    val priorMinNights: Int = PRIOR_MIN_NIGHTS,
    val priorNCalTolerance: Double = PRIOR_N_CAL_TOLERANCE,
    val ownWeight: Double = OWN_WEIGHT,
    val ownActiveSpreads: Double = OWN_ACTIVE_SPREADS,
    val spreadMin: Double = SPREAD_MIN,
    val spreadMax: Double = SPREAD_MAX,
    val thresholdMin: Double = THRESHOLD_MIN,
    val thresholdMax: Double = THRESHOLD_MAX,
    val kMove: Double = NORMAL_K_MOVE,
    val nLight: Int = NORMAL_N_LIGHT,
    val hrFactor: Double? = NORMAL_HR_FACTOR,
    val lightLookbackEpochs: Int = LIGHT_LOOKBACK_EPOCHS,
    val lightMinValid: Int = LIGHT_MIN_VALID,
    val deepLookbackEpochs: Int = DEEP_LOOKBACK_EPOCHS,
    val deepMinValid: Int = DEEP_MIN_VALID,
    val deepMaxMovementsPerHalf: Int = DEEP_MAX_MOVEMENTS_PER_HALF,
    val deepHrFactor: Double = DEEP_HR_FACTOR,
    val stepsGate: Int = STEPS_GATE,
    val stepsLookbackEpochs: Int = STEPS_LOOKBACK_EPOCHS,
    val offBodyEpochs: Int = OFF_BODY_EPOCHS,
    val noContactEpochs: Int = NO_CONTACT_EPOCHS,
    val dataLossEpochs: Int = DATA_LOSS_EPOCHS,
    val gentleExtensionMinutes: Int = GENTLE_EXTENSION_MINUTES,
    val gentleWindowDivisor: Int = GENTLE_WINDOW_DIVISOR,
    val pulseIntervalSeconds: Int = PULSE_INTERVAL_SECONDS,
    val responseDelayMs: Int = RESPONSE_DELAY_MS,
    val pulsesPerLevel: Int = PULSES_PER_LEVEL,
    val pulseLevels: List<PulsePattern> = DEFAULT_PULSE_LEVELS,
) {
    /** Epoch length in ms. */
    public val epochMs: Long
        get() = epochSeconds * MS_PER_SECOND

    /** Bins per epoch (50 with the defaults). */
    public val binsPerEpoch: Int
        get() = (epochMs / binMs).toInt()

    /** Validation errors; empty when valid. */
    public fun validate(): List<String> {
        val errors = mutableListOf<String>()
        validateGrid(errors)
        validateReference(errors)
        validateRules(errors)
        return errors
    }

    private fun validateGrid(errors: MutableList<String>) {
        if (epochSeconds <= 0 || binMs <= 0 || epochMs % binMs != 0L) {
            errors += "epoch $epochSeconds s is not a multiple of bin $binMs ms"
        }
        if (minBinChanges !in 1..binsPerEpoch) errors += "minBinChanges $minBinChanges outside 1..$binsPerEpoch"
        if (hrMinBpm >= hrMaxBpm) errors += "hrMinBpm $hrMinBpm >= hrMaxBpm $hrMaxBpm"
        if (hrHoldSeconds < 0) errors += "hrHoldSeconds $hrHoldSeconds is negative"
        if (hrSmoothingMinValues !in 1..hrSmoothingEpochs) errors += "hrSmoothingMinValues outside 1..$hrSmoothingEpochs"
        if (rateChangeFactor <= 1.0) errors += "rateChangeFactor $rateChangeFactor <= 1"
    }

    private fun validateReference(errors: MutableList<String>) {
        if (eps <= 0.0) errors += "eps $eps <= 0"
        if (spreadMin <= 0.0 || spreadMin > spreadMax) errors += "spread clamp [$spreadMin, $spreadMax] is invalid"
        if (thresholdMin <= 0.0 || thresholdMin > thresholdMax) errors += "threshold clamp [$thresholdMin, $thresholdMax] is invalid"
        if (ownWeight !in 0.0..1.0) errors += "ownWeight $ownWeight outside 0..1"
        if (calibrationMinEpochs < 1) errors += "calibrationMinEpochs $calibrationMinEpochs < 1"
        if (priorMinNights < 1) errors += "priorMinNights $priorMinNights < 1"
    }

    private fun validateRules(errors: MutableList<String>) {
        if (kMove <= 0.0) errors += "kMove $kMove <= 0"
        if (nLight !in 1..lightLookbackEpochs) errors += "nLight $nLight outside 1..$lightLookbackEpochs"
        val factor = hrFactor
        if (factor != null && factor <= 1.0) errors += "hrFactor $factor <= 1"
        if (lightMinValid > lightLookbackEpochs) errors += "lightMinValid $lightMinValid > lightLookbackEpochs"
        if (deepLookbackEpochs % 2 != 0 || deepMinValid > deepLookbackEpochs) errors += "deep lookback $deepLookbackEpochs is invalid"
        if (pulseLevels.isEmpty() || pulseLevels.any { it.timingsMs.isEmpty() }) errors += "pulseLevels must not be empty"
        if (pulsesPerLevel < 1) errors += "pulsesPerLevel $pulsesPerLevel < 1"
        if (pulseIntervalSeconds * MS_PER_SECOND % epochMs != 0L) errors += "pulse interval is not a whole number of epochs"
    }

    /** Gentle length `G` in minutes for a window of [windowMinutes] (15 -> 5, 30 -> 10, 45 -> 15; section 8). */
    public fun gentleMinutes(windowMinutes: Int): Int = windowMinutes / gentleWindowDivisor

    /** Intensity level (1-based) of pulse [index] (0-based): 0..2 level 1, 3..5 level 2, from 6 the last level. */
    public fun pulseLevel(index: Int): Int = (index / pulsesPerLevel + 1).coerceAtMost(pulseLevels.size)

    /** Pattern of [level] (1-based). */
    public fun pattern(level: Int): PulsePattern = pulseLevels[level - 1]

    /**
     * Largest number of bins one pulse can mask (3.5): the span `[pulseStart - maskBefore, pulseEnd + maskAfter]` of the
     * longest pattern, at any offset to the bin grid. 13 with the defaults.
     */
    public fun maxMaskedBins(): Int {
        val longest = pulseLevels.maxOf { it.lengthMs }
        val span = maskBeforeMs + longest + maskAfterMs
        return (span + binMs - 1) / binMs + 1
    }

    /** The parameters as a JSON object (night-log header `params`). */
    public fun toJsonObject(): JsonObject = Schema.json.encodeToJsonElement(serializer(), this).jsonObject

    /** SHA-256 (lowercase hex) of the canonical JSON of these parameters: keys sorted at every level, no spaces. */
    public fun paramsHash(): String {
        val canonical = canonical(toJsonObject()).toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> (byte.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0') }
    }

    /** Start values and the three sensitivity levels. */
    public companion object {
        /** Epoch length, s. */
        public const val EPOCH_SECONDS: Int = 10

        /** Bin length, ms. */
        public const val BIN_MS: Int = 200

        /** `C_k >= 25`. */
        public const val MIN_BIN_CHANGES: Int = 25

        /** Glitch limit, m/s^2. */
        public const val MAX_ACCEL_MAGNITUDE: Double = 80.0

        /** Lowest accepted bpm. */
        public const val HR_MIN_BPM: Double = 30.0

        /** Highest accepted bpm. */
        public const val HR_MAX_BPM: Double = 200.0

        /** Hold of on-change `SensorManager` heart rate, s. */
        public const val HR_HOLD_ON_CHANGE_SECONDS: Int = 300

        /** Hold of interval-sampled heart rate (Walch, Health Services), s. */
        public const val HR_HOLD_INTERVAL_SECONDS: Int = 30

        /** `H_k` over 6 epochs. */
        public const val HR_SMOOTHING_EPOCHS: Int = 6

        /** At least 3 non-null `h`. */
        public const val HR_SMOOTHING_MIN_VALUES: Int = 3

        /** Finalisation timeout, s. */
        public const val FINALISE_TIMEOUT_SECONDS: Int = 90

        /** Accelerometer watermark margin, ms. */
        public const val ACCEL_WATERMARK_MS: Int = 200

        /** Mask before a pulse, ms. */
        public const val MASK_BEFORE_MS: Int = 200

        /** Mask after a pulse, ms. */
        public const val MASK_AFTER_MS: Int = 1000

        /** Rate-change factor. */
        public const val RATE_CHANGE_FACTOR: Double = 1.5

        /** Log-scale offset, m/s^2. */
        public const val EPS: Double = 0.01

        /** Calibration minimum, epochs (10 min). */
        public const val CALIBRATION_MIN_EPOCHS: Int = 60

        /** Epochs excluded after steps. */
        public const val STEP_EXCLUSION_EPOCHS: Int = 3

        /** Valid own heart-rate median from, bpm. */
        public const val HR_CALIBRATION_MIN_BPM: Double = 35.0

        /** Valid own heart-rate median up to, bpm. */
        public const val HR_CALIBRATION_MAX_BPM: Double = 110.0

        /** P10. */
        public const val HR_LOW_PERCENTILE: Double = 10.0

        /** Prior nights, at most. */
        public const val PRIOR_MAX_NIGHTS: Int = 14

        /** Prior nights within, days. */
        public const val PRIOR_MAX_AGE_DAYS: Int = 30

        /** Prior nights needed. */
        public const val PRIOR_MIN_NIGHTS: Int = 3

        /** `nCal` tolerance. */
        public const val PRIOR_N_CAL_TOLERANCE: Double = 0.25

        /** Own weight. */
        public const val OWN_WEIGHT: Double = 0.5

        /** Guard spreads. */
        public const val OWN_ACTIVE_SPREADS: Double = 2.0

        /** Spread floor, ln units. */
        public const val SPREAD_MIN: Double = 0.30

        /** Spread ceiling, ln units. */
        public const val SPREAD_MAX: Double = 1.50

        /** Threshold floor, m/s^2. */
        public const val THRESHOLD_MIN: Double = 0.10

        /** Threshold ceiling, m/s^2. */
        public const val THRESHOLD_MAX: Double = 3.0

        /** LOW `kMove`. */
        public const val LOW_K_MOVE: Double = 3.0

        /** NORMAL `kMove`. */
        public const val NORMAL_K_MOVE: Double = 2.5

        /** HIGH `kMove`. */
        public const val HIGH_K_MOVE: Double = 2.0

        /** LOW `nLight`. */
        public const val LOW_N_LIGHT: Int = 4

        /** NORMAL `nLight`. */
        public const val NORMAL_N_LIGHT: Int = 3

        /** HIGH `nLight`. */
        public const val HIGH_N_LIGHT: Int = 2

        /** LOW `hrFactor`. */
        public const val LOW_HR_FACTOR: Double = 1.20

        /** NORMAL `hrFactor`. */
        public const val NORMAL_HR_FACTOR: Double = 1.15

        /** HIGH `hrFactor`. */
        public const val HIGH_HR_FACTOR: Double = 1.10

        /** Light lookback, epochs (5 min). */
        public const val LIGHT_LOOKBACK_EPOCHS: Int = 30

        /** `V5 >= 20`. */
        public const val LIGHT_MIN_VALID: Int = 20

        /** Deep lookback, epochs (10 min). */
        public const val DEEP_LOOKBACK_EPOCHS: Int = 60

        /** At least 40 valid. */
        public const val DEEP_MIN_VALID: Int = 40

        /** At most 1 movement per 5 min. */
        public const val DEEP_MAX_MOVEMENTS_PER_HALF: Int = 1

        /** `1.05 * hrLow`. */
        public const val DEEP_HR_FACTOR: Double = 1.05

        /** `S_k >= 5`. */
        public const val STEPS_GATE: Int = 5

        /** Steps over 6 epochs. */
        public const val STEPS_LOOKBACK_EPOCHS: Int = 6

        /** Off body for 3 epochs (30 s). */
        public const val OFF_BODY_EPOCHS: Int = 3

        /** No contact for 18 epochs (3 min). */
        public const val NO_CONTACT_EPOCHS: Int = 18

        /** Data loss after 60 epochs (10 min). */
        public const val DATA_LOSS_EPOCHS: Int = 60

        /** `E = 5 min`. */
        public const val GENTLE_EXTENSION_MINUTES: Int = 5

        /** `G = W / 3`. */
        public const val GENTLE_WINDOW_DIVISOR: Int = 3

        /** One pulse a minute. */
        public const val PULSE_INTERVAL_SECONDS: Int = 60

        /** Response from 1 s after the pulse end. */
        public const val RESPONSE_DELAY_MS: Int = 1000

        /** Three pulses per level. */
        public const val PULSES_PER_LEVEL: Int = 3

        /** Levels 1..3 (section 8 table). */
        public val DEFAULT_PULSE_LEVELS: List<PulsePattern> =
            listOf(
                PulsePattern(listOf(150), 70),
                PulsePattern(listOf(150, 250, 150), 130),
                PulsePattern(listOf(200, 250, 200, 250, 200), 190),
            )

        private const val MS_PER_SECOND = 1000L
        private const val BYTE_MASK = 0xFF
        private const val HEX_RADIX = 16

        /** NORMAL with the on-change heart-rate hold. */
        public val NORMAL: DetectorParams = DetectorParams()

        /**
         * Parameters of a user [sensitivity] level (ADR 0006 section 5) with the heart-rate hold of the source
         * ([HR_HOLD_ON_CHANGE_SECONDS] or [HR_HOLD_INTERVAL_SECONDS]).
         */
        public fun forSensitivity(
            sensitivity: Sensitivity,
            hrHoldSeconds: Int = HR_HOLD_ON_CHANGE_SECONDS,
        ): DetectorParams =
            when (sensitivity) {
                Sensitivity.LOW -> {
                    DetectorParams(
                        kMove = LOW_K_MOVE,
                        nLight = LOW_N_LIGHT,
                        hrFactor = LOW_HR_FACTOR,
                        hrHoldSeconds = hrHoldSeconds,
                    )
                }

                Sensitivity.NORMAL -> {
                    DetectorParams(
                        kMove = NORMAL_K_MOVE,
                        nLight = NORMAL_N_LIGHT,
                        hrFactor = NORMAL_HR_FACTOR,
                        hrHoldSeconds = hrHoldSeconds,
                    )
                }

                Sensitivity.HIGH -> {
                    DetectorParams(
                        kMove = HIGH_K_MOVE,
                        nLight = HIGH_N_LIGHT,
                        hrFactor = HIGH_HR_FACTOR,
                        hrHoldSeconds = hrHoldSeconds,
                    )
                }
            }

        /** Parameters read back from a night-log header's `params`. */
        public fun fromJsonObject(json: JsonObject): DetectorParams = Schema.json.decodeFromJsonElement(serializer(), json)

        private fun canonical(element: JsonElement): JsonElement =
            when (element) {
                is JsonObject -> JsonObject(element.entries.sortedBy { it.key }.associate { it.key to canonical(it.value) })
                is JsonArray -> JsonArray(element.map { canonical(it) })
                else -> element
            }
    }
}
