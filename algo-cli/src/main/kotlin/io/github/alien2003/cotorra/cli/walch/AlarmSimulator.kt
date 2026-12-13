package io.github.alien2003.cotorra.cli.walch

import io.github.alien2003.cotorra.algo.calibration.CalibrationResult
import io.github.alien2003.cotorra.algo.detector.DecisionFlag
import io.github.alien2003.cotorra.algo.detector.Detector
import io.github.alien2003.cotorra.algo.detector.DetectorAction
import io.github.alien2003.cotorra.algo.detector.DetectorConfig
import io.github.alien2003.cotorra.algo.detector.DetectorParams
import io.github.alien2003.cotorra.algo.detector.EpochDecision
import io.github.alien2003.cotorra.algo.detector.LateDecisionRule
import io.github.alien2003.cotorra.algo.detector.RingReason
import io.github.alien2003.cotorra.algo.features.EpochFeatures
import io.github.alien2003.cotorra.algo.features.ExtractorConfig
import io.github.alien2003.cotorra.algo.features.FeatureExtractor
import io.github.alien2003.cotorra.algo.features.HeartRateAccuracy
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.WakeMethod

/**
 * Samples of one night as read from the converted files (protocol section 4), times in ms since PSG start, sorted.
 * Flat sample columns, hence the long constructor; not a data class because it holds arrays.
 *
 * @property id Public subject id.
 * @property accelT Accelerometer times.
 * @property ax Acceleration x, m/s^2.
 * @property ay Acceleration y, m/s^2.
 * @property az Acceleration z, m/s^2.
 * @property hrT Heart-rate times, or `null` without a heart-rate file.
 * @property hrBpm Heart rate, bpm.
 * @property hypnogram PSG labels.
 */
@Suppress("LongParameterList")
class SubjectData(
    val id: String,
    val accelT: LongArray,
    val ax: DoubleArray,
    val ay: DoubleArray,
    val az: DoubleArray,
    val hrT: LongArray?,
    val hrBpm: DoubleArray?,
    val hypnogram: Hypnogram,
) {
    /** `ME`: time of the last accelerometer sample. */
    val motionEndMs: Long
        get() = accelT.last()
}

/**
 * One simulated alarm as the detector sees it.
 *
 * @property deadlineMs Deadline `D`, ms since PSG start.
 * @property windowMinutes Window `W`.
 * @property method Wake method.
 */
data class AlarmSpec(
    val deadlineMs: Long,
    val windowMinutes: Int,
    val method: WakeMethod,
)

/**
 * Runs one alarm through the same `FeatureExtractor` and `Detector` the watch uses (protocol section 4): samples with
 * `D - W - 45 min <= t < D` in time order, ordered input without lateness, no step-detector or off-body stream.
 *
 * @param base Fixed parameters (ADR 0006 values with the interval-sampled heart-rate hold of 30 s).
 */
class AlarmSimulator(
    private val base: DetectorParams = WALCH_BASE,
) {
    /** The quantised epoch features of the alarm with deadline [deadlineMs] and window [windowMinutes]. */
    fun features(
        subject: SubjectData,
        deadlineMs: Long,
        windowMinutes: Int,
    ): List<EpochFeatures> {
        val t0 = AlarmPlacement.trackingStartMs(deadlineMs, windowMinutes)
        val result = ArrayList<EpochFeatures>()
        val config =
            ExtractorConfig(
                t0ElapsedNs = t0 * NS_PER_MS,
                heartRate = subject.hrT != null,
                stepDetector = false,
                offBody = false,
                orderedInput = true,
            )
        val extractor = FeatureExtractor(config, base) { result += it }
        val hrT = subject.hrT ?: LongArray(0)
        val hrBpm = subject.hrBpm ?: DoubleArray(0)
        var a = lowerBound(subject.accelT, t0)
        var h = lowerBound(hrT, t0)
        while (true) {
            val ta = if (a < subject.accelT.size && subject.accelT[a] < deadlineMs) subject.accelT[a] else Long.MAX_VALUE
            val th = if (h < hrT.size && hrT[h] < deadlineMs) hrT[h] else Long.MAX_VALUE
            if (ta == Long.MAX_VALUE && th == Long.MAX_VALUE) break
            if (ta <= th) {
                extractor.onAccelerometer(ta * NS_PER_MS, subject.ax[a], subject.ay[a], subject.az[a])
                a++
            } else {
                extractor.onHeartRate(th * NS_PER_MS, hrBpm[h], HeartRateAccuracy.HIGH)
                h++
            }
        }
        extractor.finaliseThrough(deadlineMs * NS_PER_MS)
        return result
    }

    /** One detector run of [alarm] with [set] over [features] (a fresh detector, calibration on tonight only). */
    fun run(
        features: List<EpochFeatures>,
        hypnogram: Hypnogram,
        alarm: AlarmSpec,
        set: ParamSet,
    ): AlarmOutcome {
        val (deadlineMs, windowMinutes, method) = alarm
        val params = set.params(base)
        val windowStart = AlarmPlacement.windowStartMs(deadlineMs, windowMinutes)
        val t0 = AlarmPlacement.trackingStartMs(deadlineMs, windowMinutes)
        val config = DetectorConfig.of(method, windowMinutes, windowStart, t0, params, offBodySensor = false)
        val detector = Detector(config, params)
        val decisions = detector.replay(features)
        val trigger =
            decisions.firstOrNull {
                it.action is DetectorAction.Ring && LateDecisionRule.accept(it.epochEndMs, deadlineMs, OccurrencePhase.TRACKING)
            }
        val untracked = decisions.firstOrNull { it.action is DetectorAction.Untracked }
        val status =
            when {
                trigger != null -> AlarmStatus.TRIGGER
                untracked != null -> AlarmStatus.UNTRACKED
                else -> AlarmStatus.DEADLINE
            }
        val ring = trigger?.action as? DetectorAction.Ring
        val reason = ring?.reason?.name ?: (untracked?.action as? DetectorAction.Untracked)?.reason?.name
        val tDec = trigger?.epochEndMs
        val context = RunContext(features, decisions, config, params, hypnogram)
        val plan = detector.gentlePlan
        return AlarmOutcome(
            status = status,
            reason = if (status == AlarmStatus.DEADLINE) null else reason,
            tDecMs = tDec,
            stageAtTrigger = tDec?.let { hypnogram.before(it) },
            stageAtRing = tDec?.let { hypnogram.before(it + RING_LATENCY_MS) },
            preMovementStage = trigger?.let { context.preMovementStage(it, ring?.reason, detector.calibration) },
            stageAtDeadline = hypnogram.before(deadlineMs),
            calibration = diagnostics(detector.calibration, params),
            gentleStartMs = plan?.gentleStartMs,
            deep = plan?.deep,
            deepCounts = context.deepCounts(),
        )
    }

    private fun diagnostics(
        result: CalibrationResult?,
        params: DetectorParams,
    ): CalibrationDiagnostics? =
        result?.let { r ->
            val ref = r.movement
            val own = r.own.s
            val raw = ref?.let { StrictMath.exp(it.c + params.kMove * it.s) - params.eps }
            CalibrationDiagnostics(
                flag = r.movementFlag.name,
                c = ref?.c,
                s = ref?.s,
                threshold = ref?.threshold,
                ownSpread = own,
                spreadClamped = ref != null && outside(own, params.spreadMin, params.spreadMax),
                thresholdClamped = outside(raw, params.thresholdMin, params.thresholdMax),
                hrMed = r.hrMed,
            )
        }

    private fun outside(
        value: Double?,
        min: Double,
        max: Double,
    ): Boolean = value != null && (value < min || value > max)

    /** Constants. */
    companion object {
        /** ADR 0006 start values with the heart-rate hold of interval-sampled sources (Walch, 30 s). */
        val WALCH_BASE: DetectorParams = DetectorParams(hrHoldSeconds = DetectorParams.HR_HOLD_INTERVAL_SECONDS)

        /** S12: the ring is assumed 90 s after the decision epoch end. */
        const val RING_LATENCY_MS: Long = 90_000L

        /** S17: the pre-movement stage is taken 60 s before the movement. */
        const val PRE_MOVEMENT_MS: Long = 60_000L

        private const val NS_PER_MS = 1_000_000L

        /** First index of [sorted] with a value `>= key`. */
        fun lowerBound(
            sorted: LongArray,
            key: Long,
        ): Int {
            var lo = 0
            var hi = sorted.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (sorted[mid] < key) lo = mid + 1 else hi = mid
            }
            return lo
        }
    }
}

/** The decisions of one run with what is needed to read them against the PSG labels. */
private class RunContext(
    val features: List<EpochFeatures>,
    val decisions: List<EpochDecision>,
    val config: DetectorConfig,
    val params: DetectorParams,
    val hypnogram: Hypnogram,
) {
    /** Deep flags against N3 over the scored window epochs while the detector tracked. */
    fun deepCounts(): DeepCounts {
        var flagged = 0
        var flaggedN3 = 0
        var n3 = 0
        var scored = 0
        for (d in decisions) {
            val stage = hypnogram.containing(config.epochStartMs(d.index, params))
            if (d.index >= config.windowStartEpoch && d.state.tracking && stage.scored) {
                val deep = DecisionFlag.DEEP in d.flags
                scored++
                if (stage == PsgStage.N3) n3++
                if (deep) flagged++
                if (deep && stage == PsgStage.N3) flaggedN3++
            }
        }
        return DeepCounts(flagged, flaggedN3, n3, scored)
    }

    /**
     * S17: the stage 60 s before the start of the first movement epoch counted in `m5` at the trigger; for a
     * `LIGHT_HEART_RATE` trigger without movement epochs, 60 s before the start of the current run of epochs whose
     * `H_k` exceeds `hrFactor * hrMed`.
     */
    fun preMovementStage(
        trigger: EpochDecision,
        reason: RingReason?,
        calibration: CalibrationResult?,
    ): PsgStage? {
        val k = trigger.index
        val threshold = calibration?.movement?.threshold
        val from = (k - params.lightLookbackEpochs + 1).coerceAtLeast(0)
        val firstMove = if (threshold == null) null else (from..k).firstOrNull { isMovement(it, threshold) }
        val start =
            when {
                firstMove != null -> firstMove
                reason == RingReason.LIGHT_HEART_RATE -> heartRateRunStart(k, calibration?.hrMed)
                else -> null
            }
        return start?.let { hypnogram.before(config.epochStartMs(it, params) - AlarmSimulator.PRE_MOVEMENT_MS) }
    }

    /** Movement epoch as counted by the detector: before the window flagged with `T` at calibration, then per decision. */
    private fun isMovement(
        j: Int,
        threshold: Double,
    ): Boolean =
        if (j < config.windowStartEpoch) {
            features[j].movement?.let { it >= threshold } == true
        } else {
            decisions[j].movementEpoch == true
        }

    private fun heartRateRunStart(
        k: Int,
        hrMed: Double?,
    ): Int? {
        val factor = params.hrFactor
        return if (factor == null || hrMed == null) {
            null
        } else {
            val limit = factor * hrMed
            var j = k
            while (j > 0 && (features[j - 1].smoothedHeartRate ?: Double.NEGATIVE_INFINITY) > limit) j--
            j
        }
    }
}
