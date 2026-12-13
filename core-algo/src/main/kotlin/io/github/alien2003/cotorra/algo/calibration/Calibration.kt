package io.github.alien2003.cotorra.algo.calibration

import io.github.alien2003.cotorra.algo.detector.CalibrationFlag
import io.github.alien2003.cotorra.algo.detector.DetectorParams
import io.github.alien2003.cotorra.algo.numeric.RobustStats
import io.github.alien2003.cotorra.data.nightlog.NightEvent
import io.github.alien2003.cotorra.data.nightlog.NightLog
import io.github.alien2003.cotorra.data.nightlog.OwnCalibration
import io.github.alien2003.cotorra.data.nightlog.PriorCount
import io.github.alien2003.cotorra.data.nightlog.UsedCalibration
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The calibration values of one finished night, as stored in its `CALIBRATED` event (ADR 0006 4.2).
 *
 * @property logId Log id of that night.
 * @property deadlineMs Its deadline, epoch ms (age and recency).
 * @property accelName Accelerometer name from its header, or `null`.
 * @property accelVendor Accelerometer vendor from its header, or `null`.
 * @property own Its own segment values (`CALIBRATED.own`).
 */
public data class PriorNight(
    val logId: String,
    val deadlineMs: Long,
    val accelName: String?,
    val accelVendor: String?,
    val own: OwnCalibration,
) {
    /** Whether its own movement values can serve as a prior. */
    public val movementUsable: Boolean
        get() = own.movValid && own.c != null && own.s != null

    /** Whether its own heart-rate values can serve as a prior. */
    public val heartRateUsable: Boolean
        get() = own.hrValid && own.hrMed != null && own.hrLow != null

    /** Construction from a night log. */
    public companion object {
        /** The prior-night values of [log], or `null` if it has no `CALIBRATED` event. */
        public fun fromLog(log: NightLog): PriorNight? =
            log.calibration()?.let { calibrated ->
                PriorNight(
                    logId = log.header.logId,
                    deadlineMs = log.header.deadline.ms,
                    accelName =
                        log.header.sensors.accel
                            ?.name,
                    accelVendor =
                        log.header.sensors.accel
                            ?.vendor,
                    own = calibrated.own,
                )
            }
    }
}

/**
 * What tonight's calibration is compared with when choosing prior nights (ADR 0006 4.2).
 *
 * @property deadlineMs Tonight's deadline, epoch ms.
 * @property accelName Tonight's accelerometer name, or `null`.
 * @property accelVendor Tonight's accelerometer vendor, or `null`.
 */
public data class TonightContext(
    val deadlineMs: Long,
    val accelName: String? = null,
    val accelVendor: String? = null,
)

/**
 * Movement reference (ADR 0006 sections 4.3 and 5).
 *
 * @property c Centre of `x = ln(M + eps)`.
 * @property s Spread (clamped).
 * @property threshold Movement threshold `T` in m/s^2 (clamped).
 */
public data class MovementReference(
    val c: Double,
    val s: Double,
    val threshold: Double,
)

/**
 * Result of the calibration at the window start (ADR 0006 section 4).
 *
 * @property own Tonight's own segment values.
 * @property movement The movement reference used; `null` = no calibration (untracked).
 * @property hrMed Heart-rate median used; `null` = heart-rate rules off.
 * @property hrLow Heart-rate P10 used; `null` with [hrMed].
 * @property movementFlag Movement flag (4.3).
 * @property hrFlag Heart-rate flag (4.3).
 * @property movementPriorIds Log ids of the prior nights combined for movement (empty if none were used).
 * @property hrPriorIds Log ids of the prior nights combined for heart rate (empty if none were used).
 */
public data class CalibrationResult(
    val own: OwnCalibration,
    val movement: MovementReference?,
    val hrMed: Double?,
    val hrLow: Double?,
    val movementFlag: CalibrationFlag,
    val hrFlag: CalibrationFlag,
    val movementPriorIds: List<String> = emptyList(),
    val hrPriorIds: List<String> = emptyList(),
) {
    /** Every prior night combined, for the header's `priorNights`. */
    public val priorNightIds: List<String>
        get() = (movementPriorIds + hrPriorIds).distinct()

    /**
     * `CALIBRATED.used` at full precision. Without a movement reference `c`, `s` and `T` are written as 0 (the flag
     * `NO_CALIBRATION` says they are not used).
     */
    public fun used(): UsedCalibration =
        UsedCalibration(
            c = movement?.c ?: 0.0,
            s = movement?.s ?: 0.0,
            threshold = movement?.threshold ?: 0.0,
            hrMed = hrMed,
            hrLow = hrLow,
        )

    /** The `CALIBRATED` event at wall time [at] and epoch [k]. */
    public fun toEvent(
        at: Long,
        k: Int?,
    ): NightEvent.Calibrated =
        NightEvent.Calibrated(
            at = at,
            k = k,
            flag = movementFlag.name,
            own = own,
            used = used(),
            priorCount = PriorCount(mov = movementPriorIds.size, hr = hrPriorIds.size),
        )

    /** Restoring a logged calibration (ADR 0006 section 10: loaded, not recomputed). */
    public companion object {
        /**
         * The calibration logged in [event]. The heart-rate flag is derived from `own.hrValid` and `priorCount.hr`;
         * prior ids are not in the event (they are in the header) and stay empty.
         */
        public fun fromEvent(event: NightEvent.Calibrated): CalibrationResult {
            val movementFlag = CalibrationFlag.entries.firstOrNull { it.name == event.flag } ?: CalibrationFlag.NO_CALIBRATION
            val used = event.used
            val hrFlag =
                when {
                    used.hrMed == null || used.hrLow == null -> CalibrationFlag.HR_NO_CALIBRATION
                    event.own.hrValid && event.priorCount.hr > 0 -> CalibrationFlag.CALIB_COMBINED
                    event.own.hrValid -> CalibrationFlag.CALIB_OWN
                    else -> CalibrationFlag.CALIB_PRIORS_ONLY
                }
            val hrUsed = hrFlag != CalibrationFlag.HR_NO_CALIBRATION
            return CalibrationResult(
                own = event.own,
                movement =
                    if (movementFlag == CalibrationFlag.NO_CALIBRATION) null else MovementReference(used.c, used.s, used.threshold),
                hrMed = if (hrUsed) used.hrMed else null,
                hrLow = if (hrUsed) used.hrLow else null,
                movementFlag = movementFlag,
                hrFlag = hrFlag,
            )
        }
    }
}

/** Calibration of ADR 0006 section 4: tonight's segment, prior nights and their combination. */
public object Calibration {
    private const val DAY_MS = 86_400_000L

    /**
     * Tonight's own values (4.1) from the calibration epochs that were not excluded: [movementLogs] = `ln(M_k + eps)`
     * of the movement-valid ones with [samplesPerEpoch] their sample counts `n_k` (same order), [smoothedHeartRates] =
     * their non-null `H_k`.
     */
    public fun ownSegment(
        movementLogs: DoubleArray,
        samplesPerEpoch: IntArray,
        smoothedHeartRates: DoubleArray,
        params: DetectorParams,
    ): OwnCalibration {
        require(movementLogs.size == samplesPerEpoch.size) { "movementLogs and samplesPerEpoch differ in size" }
        val nMov = movementLogs.size
        val nHr = smoothedHeartRates.size
        val c = if (nMov > 0) RobustStats.median(movementLogs) else null
        val s = if (nMov > 0) RobustStats.robustSd(movementLogs) else null
        val nCal = if (nMov > 0) RobustStats.median(DoubleArray(nMov) { samplesPerEpoch[it].toDouble() }).roundToInt() else 0
        val hrMed = if (nHr > 0) RobustStats.median(smoothedHeartRates) else null
        val hrLow = if (nHr > 0) RobustStats.percentile(smoothedHeartRates, params.hrLowPercentile) else null
        val hrInRange = hrMed != null && hrMed in params.hrCalibrationMinBpm..params.hrCalibrationMaxBpm
        val hrValid = nHr >= params.calibrationMinEpochs && hrInRange
        return OwnCalibration(
            c = c,
            s = s,
            hrMed = hrMed,
            hrLow = hrLow,
            nMov = nMov,
            nHr = nHr,
            nCal = nCal,
            movValid = nMov >= params.calibrationMinEpochs,
            hrValid = hrValid,
        )
    }

    /**
     * Usable prior nights (4.2): valid for the quantity ([forHeartRate] or movement), before tonight and within
     * `priorMaxAgeDays` of [tonight]'s deadline, the same accelerometer, `nCal` within `priorNCalTolerance` of tonight's
     * [nCal] (none if [nCal] is 0); the `priorMaxNights` most recent, newest first.
     */
    public fun selectPriors(
        priors: List<PriorNight>,
        tonight: TonightContext,
        nCal: Int,
        forHeartRate: Boolean,
        params: DetectorParams,
    ): List<PriorNight> {
        val maxAgeMs = params.priorMaxAgeDays * DAY_MS
        return priors
            .asSequence()
            .filter { if (forHeartRate) it.heartRateUsable else it.movementUsable }
            .filter { it.deadlineMs < tonight.deadlineMs && tonight.deadlineMs - it.deadlineMs <= maxAgeMs }
            .filter { it.accelName == tonight.accelName && it.accelVendor == tonight.accelVendor }
            .filter { nCal > 0 && abs(it.own.nCal - nCal) <= params.priorNCalTolerance * nCal }
            .sortedWith(compareByDescending<PriorNight> { it.deadlineMs }.thenBy { it.logId })
            .take(params.priorMaxNights)
            .toList()
    }

    /** The full calibration (4.1-4.3): [own] combined with the usable [priors]. */
    public fun calibrate(
        own: OwnCalibration,
        priors: List<PriorNight>,
        tonight: TonightContext,
        params: DetectorParams,
    ): CalibrationResult {
        val movementPriors = selectPriors(priors, tonight, own.nCal, forHeartRate = false, params = params)
        val heartRatePriors = selectPriors(priors, tonight, own.nCal, forHeartRate = true, params = params)
        return combine(own, movementPriors, heartRatePriors, params)
    }

    /** Combination of 4.3 with the guard `CALIB_OWN_ACTIVE` and the clamps; priors are used only if at least `priorMinNights`. */
    public fun combine(
        own: OwnCalibration,
        movementPriors: List<PriorNight>,
        heartRatePriors: List<PriorNight>,
        params: DetectorParams,
    ): CalibrationResult {
        val movement = combineMovement(own, movementPriors, params)
        val heartRate = combineHeartRate(own, heartRatePriors, params)
        return CalibrationResult(
            own = own,
            movement = movement.reference,
            hrMed = heartRate.med,
            hrLow = heartRate.low,
            movementFlag = movement.flag,
            hrFlag = heartRate.flag,
            movementPriorIds = if (movement.priorsUsed) movementPriors.map { it.logId } else emptyList(),
            hrPriorIds = if (heartRate.priorsUsed) heartRatePriors.map { it.logId } else emptyList(),
        )
    }

    /** Movement threshold `T = clamp(exp(c + kMove * s) - eps, thresholdMin, thresholdMax)` (section 5). */
    public fun threshold(
        c: Double,
        s: Double,
        params: DetectorParams,
    ): Double = (StrictMath.exp(c + params.kMove * s) - params.eps).coerceIn(params.thresholdMin, params.thresholdMax)

    private fun combineMovement(
        own: OwnCalibration,
        priors: List<PriorNight>,
        params: DetectorParams,
    ): MovementCombination {
        val usable = priors.size >= params.priorMinNights
        val cPrior = RobustStats.median(priors.mapNotNull { it.own.c }.toDoubleArray())
        val sPrior = RobustStats.median(priors.mapNotNull { it.own.s }.toDoubleArray())
        val cOwn = own.c
        val sOwn = own.s
        val ownValues: Pair<Double, Double>? = if (own.movValid && cOwn != null && sOwn != null) cOwn to sOwn else null
        val raw = chooseMovement(ownValues, if (usable) cPrior to sPrior else null, params)
        val reference =
            raw?.let { (c, s, _) ->
                val clamped = s.coerceIn(params.spreadMin, params.spreadMax)
                MovementReference(c, clamped, threshold(c, clamped, params))
            }
        val flag = raw?.third ?: CalibrationFlag.NO_CALIBRATION
        val priorsUsed = flag != CalibrationFlag.CALIB_OWN && flag != CalibrationFlag.NO_CALIBRATION
        return MovementCombination(reference, flag, priorsUsed)
    }

    /** Rows of the table in 4.3 with the `CALIB_OWN_ACTIVE` guard; [own] and [prior] are `(c, s)` or `null`. */
    private fun chooseMovement(
        own: Pair<Double, Double>?,
        prior: Pair<Double, Double>?,
        params: DetectorParams,
    ): Triple<Double, Double, CalibrationFlag>? {
        val w = params.ownWeight
        return when {
            own != null && prior != null && own.first > prior.first + params.ownActiveSpreads * prior.second -> {
                Triple(prior.first, prior.second, CalibrationFlag.CALIB_OWN_ACTIVE)
            }

            own != null && prior != null -> {
                Triple(
                    w * own.first + (1 - w) * prior.first,
                    w * own.second + (1 - w) * prior.second,
                    CalibrationFlag.CALIB_COMBINED,
                )
            }

            own != null -> {
                Triple(own.first, own.second, CalibrationFlag.CALIB_OWN)
            }

            prior != null -> {
                Triple(prior.first, prior.second, CalibrationFlag.CALIB_PRIORS_ONLY)
            }

            else -> {
                null
            }
        }
    }

    private fun combineHeartRate(
        own: OwnCalibration,
        priors: List<PriorNight>,
        params: DetectorParams,
    ): HeartRateCombination {
        val usable = priors.size >= params.priorMinNights
        val medPrior = RobustStats.median(priors.mapNotNull { it.own.hrMed }.toDoubleArray())
        val lowPrior = RobustStats.median(priors.mapNotNull { it.own.hrLow }.toDoubleArray())
        val medOwn = own.hrMed
        val lowOwn = own.hrLow
        val ownValues: Pair<Double, Double>? = if (own.hrValid && medOwn != null && lowOwn != null) medOwn to lowOwn else null
        val w = params.ownWeight
        return when {
            ownValues != null && usable -> {
                HeartRateCombination(
                    w * ownValues.first + (1 - w) * medPrior,
                    w * ownValues.second + (1 - w) * lowPrior,
                    CalibrationFlag.CALIB_COMBINED,
                    true,
                )
            }

            ownValues != null -> {
                HeartRateCombination(ownValues.first, ownValues.second, CalibrationFlag.CALIB_OWN, false)
            }

            usable -> {
                HeartRateCombination(medPrior, lowPrior, CalibrationFlag.CALIB_PRIORS_ONLY, true)
            }

            else -> {
                HeartRateCombination(null, null, CalibrationFlag.HR_NO_CALIBRATION, false)
            }
        }
    }

    private class MovementCombination(
        val reference: MovementReference?,
        val flag: CalibrationFlag,
        val priorsUsed: Boolean,
    )

    private class HeartRateCombination(
        val med: Double?,
        val low: Double?,
        val flag: CalibrationFlag,
        val priorsUsed: Boolean,
    )
}
