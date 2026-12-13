package io.github.alien2003.cotorra.cli.synthetic

import io.github.alien2003.cotorra.algo.detector.CalibrationFlag
import io.github.alien2003.cotorra.algo.detector.DecisionFlag
import io.github.alien2003.cotorra.algo.detector.Detector
import io.github.alien2003.cotorra.algo.detector.DetectorAction
import io.github.alien2003.cotorra.algo.detector.DetectorConfig
import io.github.alien2003.cotorra.algo.detector.DetectorParams
import io.github.alien2003.cotorra.algo.detector.EpochDecision
import io.github.alien2003.cotorra.algo.detector.RingReason
import io.github.alien2003.cotorra.algo.detector.UntrackedReason
import io.github.alien2003.cotorra.algo.features.EpochFeatures
import io.github.alien2003.cotorra.algo.synthetic.HeartRateStep
import io.github.alien2003.cotorra.algo.synthetic.RateChange
import io.github.alien2003.cotorra.algo.synthetic.SyntheticNightGenerator
import io.github.alien2003.cotorra.algo.synthetic.SyntheticNightSpec
import io.github.alien2003.cotorra.algo.synthetic.SyntheticStage
import io.github.alien2003.cotorra.data.WakeMethod
import java.util.Locale
import java.util.Random

/**
 * Result of one synthetic sanity check (protocol section 10).
 *
 * @property number Check number 1-10.
 * @property name Short name.
 * @property failures Failed conditions; empty when the check passes.
 * @property info Reported values (noise floors, counts).
 */
data class CheckResult(
    val number: Int,
    val name: String,
    val failures: List<String>,
    val info: List<String> = emptyList(),
) {
    /** Whether every condition held. */
    val passed: Boolean
        get() = failures.isEmpty()
}

/** One detector run over a synthetic night. */
internal class SyntheticRun(
    val detector: Detector,
    val features: List<EpochFeatures>,
    val decisions: List<EpochDecision>,
)

/**
 * Detector-level synthetic checks 1-4 and 6 on `SyntheticNightGenerator` nights, seeds 0..199: a 45-min calibration
 * (epochs 0..269) and a 30-min window (epochs 270..449), grid origin 0.
 */
object DetectorChecks {
    /** Seeds 0..199. */
    const val SEEDS: Int = 200

    /** First window epoch. */
    const val WINDOW_START: Int = 270

    /** Epochs of a night: calibration and window. */
    const val EPOCHS: Int = 450

    /** Window, minutes. */
    const val WINDOW_MINUTES: Int = 30

    /** Detector parameters: ADR 0006 start values (NORMAL, on-change heart-rate hold 300 s). */
    val PARAMS: DetectorParams = DetectorParams()

    private const val EPOCHS_PER_STAGE = 3
    private const val LOOKBACK = 30
    private const val HOLD_FIRST_VALID = 2
    private const val HOLD_EPOCHS = 30
    private const val ON_CHANGE_NOISE_SD = 1.0
    private const val HR_STEP_FACTOR = 1.25
    private const val HR_STEP_MARGIN = 10
    private const val HR_STEP_RANGE = 150
    private const val HR_RING_WITHIN = 5
    private const val EPOCH_MS = 10_000L
    private const val MIN_BURST_GAP = 2

    /** A still night: accelerometer noise only, constant heart rate, light sleep throughout. */
    fun still(epochs: Int = EPOCHS): SyntheticNightSpec =
        SyntheticNightSpec(
            durationEpochs = epochs,
            hypnogram = List((epochs + EPOCHS_PER_STAGE - 1) / EPOCHS_PER_STAGE) { SyntheticStage.LIGHT },
            randomMovement = false,
            hrNoiseSd = 0.0,
        )

    internal fun run(
        spec: SyntheticNightSpec,
        seed: Long,
        method: WakeMethod = WakeMethod.LIGHT_SLEEP,
    ): SyntheticRun = detect(SyntheticNightGenerator(seed).features(spec, PARAMS), method)

    internal fun detect(
        features: List<EpochFeatures>,
        method: WakeMethod = WakeMethod.LIGHT_SLEEP,
    ): SyntheticRun {
        val detector = Detector(DetectorConfig(method, WINDOW_MINUTES, 0L, WINDOW_START), PARAMS)
        return SyntheticRun(detector, features, detector.replay(features))
    }

    /** Check 1: still night, and the on-change heart-rate variant. */
    fun stillNight(): CheckResult {
        val failures = ArrayList<String>()
        for (seed in 0L until SEEDS) {
            val run = run(still(), seed)
            if (run.decisions.drop(WINDOW_START).any { it.movementEpoch != false }) failures += "seed $seed: a window epoch is not still"
            if (run.decisions.any { it.action != DetectorAction.None }) failures += "seed $seed: an action before the deadline"
            if (run.detector.calibration?.hrFlag != CalibrationFlag.CALIB_OWN) failures += "seed $seed: no heart-rate calibration"
            if (run.detector.onDeadlineRing()?.reason != RingReason.DEADLINE.name) failures += "seed $seed: no ring at the deadline"
            val constant = SyntheticNightGenerator(seed).features(still().copy(hrOnChange = true), PARAMS)
            val held = constant.subList(HOLD_FIRST_VALID, HOLD_EPOCHS).all { it.smoothedHeartRate != null }
            if (!held || constant[HOLD_EPOCHS].heartRate != null) failures += "seed $seed: constant on-change HR not held for exactly 300 s"
            val onChange = run(still().copy(hrOnChange = true, hrNoiseSd = ON_CHANGE_NOISE_SD), seed)
            if (onChange.detector.calibration?.hrFlag != CalibrationFlag.CALIB_OWN) failures += "seed $seed: on-change HR uncalibrated"
        }
        val info =
            listOf(
                "A constant on-change HR (one event) keeps H_k valid for the 300-s hold only.",
                "HR calibration over 45 min is checked with an on-change HR emitting on whole-bpm changes (noise sd $ON_CHANGE_NOISE_SD).",
            )
        return CheckResult(number = 1, "still night", failures, info)
    }

    /** Check 2: `nLight` posture changes within 5 min ring at the end of the `nLight`-th burst epoch. */
    fun injectedBursts(): CheckResult {
        val failures = ArrayList<String>()
        for (seed in 0L until SEEDS) {
            val random = Random(seed)
            val bursts = ArrayList<Int>()
            bursts += WINDOW_START + LOOKBACK + random.nextInt(EPOCHS - WINDOW_START - 2 * LOOKBACK)
            val maxGap = (LOOKBACK - 1) / (PARAMS.nLight - 1)
            repeat(PARAMS.nLight - 1) { bursts += bursts.last() + MIN_BURST_GAP + random.nextInt(maxGap - MIN_BURST_GAP + 1) }
            val run = run(still().copy(bursts = bursts), seed)
            val rings = run.decisions.filter { it.action is DetectorAction.Ring }
            val ring = rings.singleOrNull()
            val expectedEnd = (bursts.last() + 1) * EPOCH_MS
            val ok = ring != null && ring.action == DetectorAction.Ring(RingReason.LIGHT_MOVEMENT) && ring.epochEndMs == expectedEnd
            if (!ok) failures += "seed $seed: bursts $bursts, rings ${rings.map { it.index }}"
        }
        return CheckResult(number = 2, "injected bursts", failures)
    }

    /** Check 3: heart rate +25 % with `hrFactor` 1.15 rings `LIGHT_HEART_RATE` within 6 epochs. */
    fun heartRateStep(): CheckResult {
        val failures = ArrayList<String>()
        for (seed in 0L until SEEDS) {
            val step = WINDOW_START + HR_STEP_MARGIN + Random(seed).nextInt(HR_STEP_RANGE)
            val run = run(still().copy(hrSteps = listOf(HeartRateStep(step, HR_STEP_FACTOR))), seed)
            val ring = run.decisions.singleOrNull { it.action is DetectorAction.Ring }
            val inTime = ring != null && ring.index in step..step + HR_RING_WITHIN
            val ok = inTime && ring?.action == DetectorAction.Ring(RingReason.LIGHT_HEART_RATE)
            if (!ok) failures += "seed $seed: step at $step, ring ${ring?.index} ${ring?.action?.code}"
        }
        return CheckResult(number = 3, "heart-rate step", failures)
    }

    /** Check 6: 12 min without accelerometer in the window, and a calibration gap leaving less than 10 min. */
    fun gaps(): CheckResult {
        val failures = ArrayList<String>()
        val gapStart = WINDOW_START + LOOKBACK
        for (seed in 0L until SEEDS) {
            val gap = run(still().copy(accelGaps = listOf(gapStart until gapStart + WINDOW_GAP_EPOCHS)), seed)
            val untracked = gap.decisions.filter { it.action is DetectorAction.Untracked }
            val dataLoss = untracked.singleOrNull()?.action == DetectorAction.Untracked(UntrackedReason.DATA_LOSS)
            if (!dataLoss || gap.decisions.any { it.action is DetectorAction.Ring }) failures += "seed $seed: window gap not DATA_LOSS"
            if (gap.detector.onDeadlineRing()?.reason != RingReason.DEADLINE.name) failures += "seed $seed: no deadline ring after the gap"
            val short = run(still().copy(accelGaps = listOf(0 until CALIBRATION_GAP_EPOCHS)), seed)
            val noCalibration = short.decisions[WINDOW_START].action == DetectorAction.Untracked(UntrackedReason.NO_CALIBRATION)
            if (!noCalibration) failures += "seed $seed: calibration gap not NO_CALIBRATION"
        }
        val info = listOf("Calibration gap: epochs 0..219 of the 45-min calibration missing, 8 min 20 s (< 10 min) left.")
        return CheckResult(number = 6, "gaps", failures, info)
    }

    /** Flags that make a window epoch not movement-valid for check 4. */
    internal fun rateChangeEpoch(decision: EpochDecision): Boolean =
        DecisionFlag.RATE_CHANGE in decision.flags && decision.movementEpoch == null

    private const val WINDOW_GAP_EPOCHS = 72
    private const val CALIBRATION_GAP_EPOCHS = 220
}

/** Check 4: sample-rate invariance and the rate switch. */
object RateChecks {
    /** Rendered rates, Hz. */
    val RATES: List<Double> = listOf(RATE_10, RATE_25, RATE_50, RATE_66)

    /** Check 4. */
    fun sampleRates(): CheckResult {
        val failures = ArrayList<String>()
        val floors = RATES.map { ArrayList<Double>() }
        for (seed in 0L until DetectorChecks.SEEDS) {
            val random = Random(seed)
            val bursts = List(BURSTS) { DetectorChecks.WINDOW_START + random.nextInt(DetectorChecks.EPOCHS - DetectorChecks.WINDOW_START) }
            val flags =
                RATES.mapIndexed { r, hz ->
                    val run = DetectorChecks.run(DetectorChecks.still().copy(accelHz = hz, bursts = bursts), seed)
                    val window = run.features.drop(DetectorChecks.WINDOW_START)
                    floors[r] += window.filter { it.index !in bursts }.mapNotNull { it.movement }
                    run.decisions.drop(DetectorChecks.WINDOW_START).map { it.movementEpoch }
                }
            failures += disagreements(seed, flags)
        }
        failures += rateSwitch()
        val info = RATES.mapIndexed { r, hz -> "noise floor of M_k at $hz Hz: median ${median(floors[r])} m/s^2 (window, no bursts)" }
        return CheckResult(number = 4, "sample-rate invariance and rate switch", failures, info)
    }

    private fun disagreements(
        seed: Long,
        flags: List<List<Boolean?>>,
    ): List<String> {
        val failures = ArrayList<String>()
        for (i in flags.indices) {
            for (j in i + 1 until flags.size) {
                val agree = flags[i].zip(flags[j]).count { (a, b) -> a == b }
                if (agree < AGREEMENT * flags[i].size) failures += "seed $seed: ${RATES[i]} and ${RATES[j]} Hz agree on $agree"
            }
        }
        return failures
    }

    private fun rateSwitch(): List<String> {
        val failures = ArrayList<String>()
        val start = DetectorChecks.WINDOW_START
        for (seed in 0L until DetectorChecks.SEEDS) {
            val run = DetectorChecks.run(DetectorChecks.still().copy(rateChanges = listOf(RateChange(start, RATE_100))), seed)
            val untracked = run.decisions.filter { it.action is DetectorAction.Untracked }
            val flagged = run.decisions.subList(start, untracked.firstOrNull()?.index ?: start).all { DetectorChecks.rateChangeEpoch(it) }
            val dataLoss = untracked.singleOrNull()?.let { it.index == start + DATA_LOSS_AFTER && it.action == LOSS } == true
            if (!flagged || !dataLoss) failures += "seed $seed: rate switch not flagged or not DATA_LOSS after 10 min"
        }
        return failures
    }

    private fun median(values: List<Double>): String =
        if (values.isEmpty()) "-" else String.format(Locale.ROOT, "%.4f", values.sorted()[values.size / 2])

    private val LOSS = DetectorAction.Untracked(UntrackedReason.DATA_LOSS)
    private const val BURSTS = 12
    private const val AGREEMENT = 0.95
    private const val DATA_LOSS_AFTER = 59
}

private const val RATE_10 = 10.0
private const val RATE_25 = 25.0
private const val RATE_50 = 50.0
private const val RATE_66 = 66.0
private const val RATE_100 = 100.0
