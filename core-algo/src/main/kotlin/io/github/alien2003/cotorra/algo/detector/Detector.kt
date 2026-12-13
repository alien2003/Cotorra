package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.algo.calibration.Calibration
import io.github.alien2003.cotorra.algo.calibration.CalibrationResult
import io.github.alien2003.cotorra.algo.calibration.MovementReference
import io.github.alien2003.cotorra.algo.calibration.PriorNight
import io.github.alien2003.cotorra.algo.calibration.TonightContext
import io.github.alien2003.cotorra.algo.features.EpochFeatures
import io.github.alien2003.cotorra.data.WakeMethod
import io.github.alien2003.cotorra.data.nightlog.NightLogPrecision
import java.util.EnumSet

/**
 * The sleep-depth detector of one occurrence (ADR 0006): a deterministic fold over the quantised [EpochFeatures] of
 * one night, one call of [onEpoch] per epoch in index order. O(1) work and memory per epoch: ring buffers of 60
 * movement and validity bits and 6 step counts, an off-body run counter, and the calibration arrays bounded by the
 * calibration segment (median and MAD computed once at the window start).
 *
 * State machines of section 9: `LIGHT_SLEEP` `IDLE -> CALIBRATING -> WATCHING -> RINGING`; `GENTLE` `... -> WAITING ->
 * GENTLE -> RINGING` (the ring only at the deadline); `BOTH` `... -> WATCHING -> GENTLE -> RINGING`; any tracked state
 * `-> UNTRACKED` (section 10). The deadline ring ([onDeadlineRing]) and user actions ([onUserAction]) come from the
 * scheduler. Every action must still pass [LateDecisionRule] before it is acted on.
 *
 * Determinism: all transcendental functions use `StrictMath`, so the watch, `algo-cli` and the tests compute
 * bit-identical values.
 *
 * @param config The occurrence.
 * @param params Detector parameters.
 * @param priors Candidate prior nights (4.2); the detector selects the usable ones at the window start.
 * @param loadedCalibration A calibration loaded from the log's `CALIBRATED.used` after a restart (section 10); used
 *   instead of computing one at the window start.
 */
public class Detector(
    private val config: DetectorConfig,
    private val params: DetectorParams,
    private val priors: List<PriorNight> = emptyList(),
    private val loadedCalibration: CalibrationResult? = null,
) {
    private val windowStart = config.windowStartEpoch
    private val deadlineEpoch = config.deadlineEpoch(params)
    private val deadlineMs = config.deadlineMs(params)
    private val ringSize = maxOf(params.deepLookbackEpochs, params.dataLossEpochs, params.lightLookbackEpochs)
    private val ringIndex = IntArray(ringSize) { NO_EPOCH }
    private val ringValid = BooleanArray(ringSize)
    private val ringMove = BooleanArray(ringSize)
    private val stepRing = IntArray(params.stepsLookbackEpochs)
    private var offBodyRun = 0
    private var lastStepEpoch: Int? = null
    private val preMovement = DoubleArray(windowStart) { Double.NaN }
    private val preSamples = IntArray(windowStart)
    private val preHeartRate = DoubleArray(windowStart) { Double.NaN }
    private val preUsed = BooleanArray(windowStart)
    private val epochsPerPulse = (params.pulseIntervalSeconds / params.epochSeconds).coerceAtLeast(1)
    private val checkEpoch: Int
    private var lastIndex = NO_EPOCH
    private var reference: MovementReference? = null
    private var hrMed: Double? = null
    private var hrLow: Double? = null
    private var nCal = 0
    private var gentleStartEpoch = NO_EPOCH
    private var newCalibration: CalibrationResult? = null
    private var newPlan: GentlePlan? = null

    /** Current state. */
    public var state: DetectorState = DetectorState.IDLE
        private set

    /** The calibration, once computed or loaded at the window start. */
    public var calibration: CalibrationResult? = null
        private set

    /**
     * The gentle plan (GENTLE, BOTH): fixed at the deep check, or the sensorless plan after a non-plain untracked
     * reason; `null` before, for `LIGHT_SLEEP`, and after a plain untracked reason (`STEPS`, `OFF_BODY`: no pulses).
     */
    public var gentlePlan: GentlePlan? = null
        private set

    /** Why the occurrence became untracked, or `null`. */
    public var untrackedReason: UntrackedReason? = null
        private set

    init {
        require(config.method != WakeMethod.EXACT) { "EXACT runs no detector" }
        require(windowStart >= 0) { "windowStartEpoch $windowStart is negative" }
        val gentleAndExtensionMs = (params.gentleMinutes(config.windowMinutes) + params.gentleExtensionMinutes) * MS_PER_MINUTE
        val checkEndMs = deadlineMs - gentleAndExtensionMs - params.finaliseTimeoutSeconds * MS_PER_SECOND
        checkEpoch = (epochIndexAt(checkEndMs) - 1).coerceAtLeast(windowStart)
    }

    /** Index of the last epoch processed, or -1. */
    public val lastEpoch: Int
        get() = lastIndex

    /**
     * Processes the next epoch ([features] must have index `lastEpoch + 1`; feed [EpochFeatures.missing] for a gap,
     * or use [replay]).
     */
    public fun onEpoch(features: EpochFeatures): EpochDecision {
        require(features.index == lastIndex + 1) { "epoch ${features.index} does not follow $lastIndex" }
        val k = features.index
        lastIndex = k
        newCalibration = null
        newPlan = null
        val transitions = ArrayList<StateTransition>(1)
        if (state == DetectorState.IDLE) transitions += move(DetectorState.CALIBRATING, REASON_TRACKING_START)
        val flags = EnumSet.noneOf(DecisionFlag::class.java)
        if (features.maskedBins > 0) flags += DecisionFlag.MASKED
        if (features.binChanges < params.minBinChanges) flags += DecisionFlag.DATA_GAP
        if (features.steps > 0) flags += DecisionFlag.STEPS
        if (features.offBody) flags += DecisionFlag.OFF_BODY
        stepRing[k % stepRing.size] = features.steps
        if (features.steps > 0) lastStepEpoch = k
        offBodyRun = if (features.offBody) offBodyRun + 1 else 0
        return when {
            k < windowStart -> calibrationEpoch(features, flags, transitions)
            k < deadlineEpoch -> windowEpoch(features, flags, transitions)
            else -> decision(k, flags, DetectorAction.None, transitions, NO_MEASURES)
        }
    }

    /** Feeds [features] in order, filling index gaps with missing epochs; returns every decision. */
    public fun replay(features: List<EpochFeatures>): List<EpochDecision> {
        val decisions = ArrayList<EpochDecision>(features.size)
        for (f in features) {
            while (lastIndex + 1 < f.index) decisions += onEpoch(EpochFeatures.missing(lastIndex + 1))
            decisions += onEpoch(f)
        }
        return decisions
    }

    /**
     * The occurrence becomes untracked for an external [reason] (`SENSOR_UNAVAILABLE`, `TOO_LATE_TO_TRACK`). Returns the
     * state changes (empty if no longer tracking); [gentlePlan] then holds the sensorless plan, if any.
     */
    public fun markUntracked(reason: UntrackedReason): List<StateTransition> {
        val transitions = ArrayList<StateTransition>(1)
        if (state == DetectorState.IDLE || state.tracking) becomeUntracked(reason, transitions)
        return transitions
    }

    /**
     * The scheduler's deadline ring: `RINGING (DEADLINE)`, or `null` (a no-op) when the occurrence already rings or is
     * done (section 9).
     */
    public fun onDeadlineRing(): StateTransition? =
        if (state == DetectorState.RINGING || state == DetectorState.DONE) {
            null
        } else {
            move(DetectorState.RINGING, RingReason.DEADLINE.name)
        }

    /** A user action ([reason]: `DISMISS`, `USER_AWAKE`, `SKIP`, `DISABLE`, `DELETE`) ends the occurrence; `null` if done. */
    public fun onUserAction(reason: String): StateTransition? = if (state == DetectorState.DONE) null else move(DetectorState.DONE, reason)

    private fun calibrationEpoch(
        features: EpochFeatures,
        flags: MutableSet<DecisionFlag>,
        transitions: MutableList<StateTransition>,
    ): EpochDecision {
        val k = features.index
        val sinceSteps = lastStepEpoch?.let { k - it }
        val excluded = features.offBody || (sinceSteps != null && sinceSteps <= params.stepExclusionEpochs)
        preMovement[k] = features.movement ?: Double.NaN
        preSamples[k] = features.samples
        preHeartRate[k] = features.smoothedHeartRate ?: Double.NaN
        preUsed[k] = !excluded
        if (!excluded && (features.movement != null || features.smoothedHeartRate != null)) flags += DecisionFlag.CALIB
        return decision(k, flags, DetectorAction.None, transitions, NO_MEASURES)
    }

    private fun windowEpoch(
        features: EpochFeatures,
        flags: MutableSet<DecisionFlag>,
        transitions: MutableList<StateTransition>,
    ): EpochDecision {
        val k = features.index
        val start = if (state == DetectorState.CALIBRATING) startWindow(transitions) else DetectorAction.None
        val rateChange = isRateChange(features)
        if (rateChange) flags += DecisionFlag.RATE_CHANGE
        val m = if (rateChange) null else features.movement
        val ref = reference
        val move = ref != null && m != null && m >= ref.threshold
        push(k, m != null, move)
        val measures =
            if (ref == null) {
                NO_MEASURES
            } else {
                Measures(
                    z = m?.let { NightLogPrecision.round((ln(it) - ref.c) / ref.s, NightLogPrecision.ROBUST_Z_DECIMALS) },
                    move = if (m == null) null else move,
                    m5 = count(k, 0, params.lightLookbackEpochs - 1, ringMove),
                    v5 = count(k, 0, params.lightLookbackEpochs - 1, ringValid),
                )
            }
        val action =
            if (start == DetectorAction.None && state.tracking && ref != null) {
                evaluate(features, flags, transitions, measures)
            } else {
                start
            }
        return decision(k, flags, action, transitions, measures)
    }

    private fun startWindow(transitions: MutableList<StateTransition>): DetectorAction {
        val result = loadedCalibration ?: computeCalibration()
        calibration = result
        newCalibration = result
        reference = result.movement
        hrMed = result.hrMed
        hrLow = result.hrLow
        nCal = result.own.nCal
        val ref = result.movement
        for (j in (windowStart - ringSize).coerceAtLeast(0) until windowStart) {
            val m = preMovement[j]
            val valid = !m.isNaN()
            push(j, valid, valid && ref != null && m >= ref.threshold)
        }
        return if (ref == null) {
            becomeUntracked(UntrackedReason.NO_CALIBRATION, transitions)
        } else {
            val to = if (config.method == WakeMethod.GENTLE) DetectorState.WAITING else DetectorState.WATCHING
            transitions += move(to, REASON_WINDOW_START)
            DetectorAction.None
        }
    }

    private fun computeCalibration(): CalibrationResult {
        val logs = ArrayList<Double>(windowStart)
        val samples = ArrayList<Int>(windowStart)
        val heartRates = ArrayList<Double>(windowStart)
        for (j in 0 until windowStart) {
            if (preUsed[j] && !preMovement[j].isNaN()) {
                logs += ln(preMovement[j])
                samples += preSamples[j]
            }
            if (preUsed[j] && !preHeartRate[j].isNaN()) heartRates += preHeartRate[j]
        }
        val own = Calibration.ownSegment(logs.toDoubleArray(), samples.toIntArray(), heartRates.toDoubleArray(), params)
        val tonight = TonightContext(deadlineMs, config.accelName, config.accelVendor)
        return Calibration.calibrate(own, priors, tonight, params)
    }

    private fun evaluate(
        features: EpochFeatures,
        flags: MutableSet<DecisionFlag>,
        transitions: MutableList<StateTransition>,
        measures: Measures,
    ): DetectorAction {
        val k = features.index
        if (gentlePlan != null && state != DetectorState.GENTLE && k == gentleStartEpoch) {
            transitions += move(DetectorState.GENTLE, REASON_GENTLE_START)
        }
        val untracked = untrackedCheck()
        return if (untracked != null) {
            becomeUntracked(untracked, transitions)
        } else {
            val light = lightReason(features, measures, flags)
            val deep = deepRule(features, k, flags)
            val response = state == DetectorState.GENTLE && measures.move == true && isResponseEpoch(k)
            if (response && config.method == WakeMethod.GENTLE) flags += DecisionFlag.RESPONSE
            methodAction(k, light, deep, response, transitions)
        }
    }

    /** Section 9: LIGHT rings for LIGHT_SLEEP and BOTH, a response rings for BOTH, GENTLE only plans and pulses. */
    private fun methodAction(
        k: Int,
        light: RingReason?,
        deep: Boolean,
        response: Boolean,
        transitions: MutableList<StateTransition>,
    ): DetectorAction =
        when (config.method) {
            WakeMethod.LIGHT_SLEEP -> {
                if (light != null) ring(light, transitions) else DetectorAction.None
            }

            WakeMethod.BOTH -> {
                when {
                    response -> ring(RingReason.GENTLE_RESPONSE, transitions)
                    light != null -> ring(light, transitions)
                    else -> gentleAction(k, deep)
                }
            }

            WakeMethod.GENTLE -> {
                gentleAction(k, deep)
            }

            WakeMethod.EXACT -> {
                DetectorAction.None
            }
        }

    private fun untrackedCheck(): UntrackedReason? {
        val offBodyLimit = if (config.offBodySensor) params.offBodyEpochs else params.noContactEpochs
        return when {
            stepRing.sum() >= params.stepsGate -> UntrackedReason.STEPS
            offBodyRun >= offBodyLimit -> UntrackedReason.OFF_BODY
            count(lastIndex, 0, params.dataLossEpochs - 1, ringValid) == 0 -> UntrackedReason.DATA_LOSS
            else -> null
        }
    }

    private fun lightReason(
        features: EpochFeatures,
        measures: Measures,
        flags: MutableSet<DecisionFlag>,
    ): RingReason? {
        val v5 = measures.v5 ?: 0
        val m5 = measures.m5 ?: 0
        val lightMovement = v5 >= params.lightMinValid && m5 >= params.nLight
        val factor = params.hrFactor
        val med = hrMed
        val h = features.smoothedHeartRate
        val lightHeartRate = factor != null && med != null && h != null && h > factor * med
        if (lightMovement) flags += DecisionFlag.L_MV
        if (lightHeartRate) flags += DecisionFlag.L_HR
        return when {
            lightMovement && lightHeartRate -> RingReason.LIGHT_BOTH
            lightMovement -> RingReason.LIGHT_MOVEMENT
            lightHeartRate -> RingReason.LIGHT_HEART_RATE
            else -> null
        }
    }

    private fun deepRule(
        features: EpochFeatures,
        k: Int,
        flags: MutableSet<DecisionFlag>,
    ): Boolean {
        val half = params.deepLookbackEpochs / 2
        val valid = count(k, 0, params.deepLookbackEpochs - 1, ringValid)
        val recent = count(k, 0, half - 1, ringMove)
        val older = count(k, half, params.deepLookbackEpochs - 1, ringMove)
        val max = params.deepMaxMovementsPerHalf
        val deepMovement = valid >= params.deepMinValid && recent <= max && older <= max
        val h = features.smoothedHeartRate
        val low = hrLow
        val heartRateKnown = h != null && low != null
        val deepHeartRate = if (h != null && low != null) h <= params.deepHrFactor * low else true
        val deep = deepMovement && deepHeartRate
        if (deep) flags += DecisionFlag.DEEP
        if (deep && !heartRateKnown) flags += DecisionFlag.DEEP_NO_HR
        return deep
    }

    private fun gentleAction(
        k: Int,
        deep: Boolean,
    ): DetectorAction {
        val pulseIndex = (k - gentleStartEpoch) / epochsPerPulse
        val pulseDue =
            state == DetectorState.GENTLE && k >= gentleStartEpoch && (k - gentleStartEpoch) % epochsPerPulse == 0
        return when {
            gentlePlan == null && k == checkEpoch -> {
                val extensionMs = if (deep) params.gentleExtensionMinutes * MS_PER_MINUTE else 0L
                val gentleMs = params.gentleMinutes(config.windowMinutes) * MS_PER_MINUTE
                val startMs = (deadlineMs - gentleMs - extensionMs).coerceAtLeast(config.windowStartMs(params))
                setPlan(GentlePlan(startMs, deadlineMs, deep, checkEpoch))
                DetectorAction.StartGentle
            }

            pulseDue -> {
                DetectorAction.Pulse(params.pulseLevel(pulseIndex))
            }

            else -> {
                DetectorAction.None
            }
        }
    }

    private fun isResponseEpoch(k: Int): Boolean {
        val plan = gentlePlan
        val startMs = config.epochStartMs(k, params)
        val intervalMs = params.pulseIntervalSeconds * MS_PER_SECOND
        return if (plan == null || startMs < plan.gentleStartMs) {
            false
        } else {
            val i = ((startMs - plan.gentleStartMs) / intervalMs).toInt()
            val pulseEnd = plan.gentleStartMs + i * intervalMs + params.pattern(params.pulseLevel(i)).lengthMs
            startMs >= pulseEnd + params.responseDelayMs
        }
    }

    private fun becomeUntracked(
        reason: UntrackedReason,
        transitions: MutableList<StateTransition>,
    ): DetectorAction {
        val gentleStarted = state == DetectorState.GENTLE
        transitions += move(DetectorState.UNTRACKED, reason.name)
        untrackedReason = reason
        val gentleMethod = config.method == WakeMethod.GENTLE || config.method == WakeMethod.BOTH
        when {
            !gentleMethod -> Unit
            reason.plain -> gentlePlan = null
            !gentleStarted -> GentlePlan.sensorless(deadlineMs, config.windowMinutes, params)?.let { setPlan(it) }
            else -> Unit
        }
        return DetectorAction.Untracked(reason)
    }

    private fun setPlan(plan: GentlePlan) {
        gentlePlan = plan
        newPlan = plan
        gentleStartEpoch = epochIndexAt(plan.gentleStartMs)
    }

    private fun ring(
        reason: RingReason,
        transitions: MutableList<StateTransition>,
    ): DetectorAction {
        transitions += move(DetectorState.RINGING, reason.name)
        return DetectorAction.Ring(reason)
    }

    private fun isRateChange(features: EpochFeatures): Boolean {
        val n = features.samples
        val tooFast = n > params.rateChangeFactor * nCal
        val tooSlow = n < nCal / params.rateChangeFactor
        return nCal > 0 && n > 0 && (tooFast || tooSlow)
    }

    private fun push(
        k: Int,
        valid: Boolean,
        move: Boolean,
    ) {
        val slot = k % ringSize
        ringIndex[slot] = k
        ringValid[slot] = valid
        ringMove[slot] = move
    }

    /** Number of set bits of [bits] for the epochs `k - lastAgo .. k - firstAgo` that are in the ring. */
    private fun count(
        k: Int,
        firstAgo: Int,
        lastAgo: Int,
        bits: BooleanArray,
    ): Int {
        var n = 0
        for (ago in firstAgo..lastAgo) {
            val j = k - ago
            if (j >= 0 && ringIndex[j % ringSize] == j && bits[j % ringSize]) n++
        }
        return n
    }

    private fun move(
        to: DetectorState,
        reason: String,
    ): StateTransition {
        val transition = StateTransition(state, to, reason)
        state = to
        return transition
    }

    private fun decision(
        k: Int,
        flags: Set<DecisionFlag>,
        action: DetectorAction,
        transitions: List<StateTransition>,
        measures: Measures,
    ): EpochDecision =
        EpochDecision(
            index = k,
            epochEndMs = config.epochEndMs(k, params),
            state = state,
            flags = flags,
            action = action,
            robustZ = measures.z,
            movementEpoch = measures.move,
            recentMovement = measures.m5,
            recentValid = measures.v5,
            transitions = transitions,
            calibration = newCalibration,
            gentlePlan = newPlan,
        )

    private fun ln(movement: Double): Double = StrictMath.log(movement + params.eps)

    private fun epochIndexAt(ms: Long): Int = Math.floorDiv(ms - config.t0Ms, params.epochMs).toInt()

    private class Measures(
        val z: Double?,
        val move: Boolean?,
        val m5: Int?,
        val v5: Int?,
    )

    /** State-change reasons that are not ring, untracked or user-action names. */
    public companion object {
        /** `IDLE -> CALIBRATING`. */
        public const val REASON_TRACKING_START: String = "TRACKING_START"

        /** `CALIBRATING -> WATCHING / WAITING`. */
        public const val REASON_WINDOW_START: String = "WINDOW_START"

        /** `WATCHING / WAITING -> GENTLE`. */
        public const val REASON_GENTLE_START: String = "GENTLE_START"

        private const val NO_EPOCH = -1
        private const val MS_PER_SECOND = 1000L
        private const val MS_PER_MINUTE = 60_000L
        private val NO_MEASURES = Measures(null, null, null, null)
    }
}
