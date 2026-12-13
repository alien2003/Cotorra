package io.github.alien2003.cotorra.cli.synthetic

import io.github.alien2003.cotorra.algo.detector.DetectorAction
import io.github.alien2003.cotorra.algo.detector.LateDecisionRule
import io.github.alien2003.cotorra.algo.features.EpochFeatures
import io.github.alien2003.cotorra.algo.features.ExtractorConfig
import io.github.alien2003.cotorra.algo.features.FeatureExtractor
import io.github.alien2003.cotorra.algo.features.SensorEventSink
import io.github.alien2003.cotorra.algo.synthetic.SyntheticNightGenerator
import io.github.alien2003.cotorra.algo.synthetic.SyntheticNightSpec
import io.github.alien2003.cotorra.algo.synthetic.SyntheticStage
import io.github.alien2003.cotorra.cli.walch.Alarm
import io.github.alien2003.cotorra.cli.walch.AlarmPlacement
import io.github.alien2003.cotorra.cli.walch.AlarmSimulator
import io.github.alien2003.cotorra.cli.walch.AlarmStatus
import io.github.alien2003.cotorra.cli.walch.Analysis
import io.github.alien2003.cotorra.cli.walch.Bootstrap
import io.github.alien2003.cotorra.cli.walch.Hypnogram
import io.github.alien2003.cotorra.cli.walch.ParamGrid
import io.github.alien2003.cotorra.cli.walch.ParamSet
import io.github.alien2003.cotorra.cli.walch.PsgStage
import io.github.alien2003.cotorra.cli.walch.SubjectData
import io.github.alien2003.cotorra.cli.walch.SubjectRun
import io.github.alien2003.cotorra.cli.walch.WalchReader
import io.github.alien2003.cotorra.cli.walch.WalchSim
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.WakeMethod
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import kotlin.math.sqrt

/** Checks 5, 7, 8 and 9 of protocol section 10 (units, alignment, determinism, never late). */
object PipelineChecks {
    /** Bursts of the toy night at 10-s epochs 1210, 1215, 1220 since PSG start (12 100-12 200 s, inside its N3). */
    val TOY_BURSTS: List<Int> = listOf(TOY_BURST_1, TOY_BURST_2, TOY_BURST_3)

    /** Check 5: 1 g in a converted file reads as 9.80665 m/s^2; a night fed in g is caught by the clamp diagnostics. */
    fun units(): CheckResult {
        val failures = ArrayList<String>()
        val series = WalchReader.series(sequenceOf("0,0.000000,0.000000,9.806650", "40,9.806650,0.000000,0.000000"), ACCEL_VALUES)
        for (i in series.times.indices) {
            val (x, y, z) = Triple(series.columns[0][i], series.columns[1][i], series.columns[2][i])
            if (abs(sqrt(x * x + y * y + z * z) - GRAVITY) > ONE_G_TOLERANCE) failures += "row $i: 1 g does not read as 9.80665 m/s^2"
        }
        var caught = 0
        var clampedInMs2 = 0
        for (seed in 0L until DetectorChecks.SEEDS) {
            if (clamped(features(seed, inG = true))) caught++
            if (clamped(features(seed, inG = false))) clampedInMs2++
        }
        val seeds = DetectorChecks.SEEDS
        if (caught < seeds) failures += "only $caught of $seeds nights in g hit the threshold clamp"
        val info =
            listOf(
                "The converter's g -> m/s^2 conversion is tested by the tools/train pytest (test_one_g_is_standard_gravity_in_m_per_s2).",
                "Threshold clamp hit: $caught of $seeds nights in g, $clampedInMs2 of $seeds nights in m/s^2.",
            )
        return CheckResult(number = 5, "units", failures, info)
    }

    /** Check 7: stage at trigger on a toy night with known labels and samples; deadlines on hand-made hypnograms. */
    fun alignment(): CheckResult {
        val failures = ArrayList<String>()
        val run = SubjectRun.simulate(toyNight(), AlarmSimulator())
        val expectedDeadlines = listOf(TOY_D0, TOY_D1, TOY_D2, TOY_D3, TOY_D4, TOY_D5)
        if (run.slots.map { it.deadlineMs } != expectedDeadlines) failures += "toy deadlines ${run.slots.map { it.deadlineMs }}"
        if (run.slots.map { it.morning } != listOf(false, false, false, true, true, true)) failures += "toy morning stratum is wrong"
        val normal = ParamGrid.indexOf(ParamSet(NORMAL_K, NORMAL_N, NORMAL_HR))
        val alarms = run.alarms(AlarmPlacement.PRIMARY_WINDOW, WakeMethod.LIGHT_SLEEP, normal)
        val triggered = alarms.filter { it.outcome.status == AlarmStatus.TRIGGER }
        val trigger = triggered.singleOrNull()
        val triggerOk = trigger?.outcome?.let { it.tDecMs == TOY_T_DEC_MS && it.stageAtTrigger == PsgStage.N3 } == true
        if (trigger?.slot?.j != TOY_TRIGGER_J) failures += "toy trigger not at deadline index $TOY_TRIGGER_J"
        if (!triggerOk) failures += "toy triggers ${triggered.map { "j=${it.slot.j} ${it.outcome}" }}"
        val next = alarms.firstOrNull { it.slot.j == TOY_TRIGGER_J + 1 }?.outcome
        val nextOk = next != null && next.status == AlarmStatus.DEADLINE && next.stageAtDeadline == PsgStage.N2
        if (!nextOk) failures += "toy deadline alarm $next"
        failures += handMadeDeadlines()
        return CheckResult(number = 7, "alignment", failures)
    }

    /**
     * Check 8: two full simulations of the same synthetic converted files give byte-identical result files. Returns the
     * check and the analysis of the first run (for check 9).
     */
    fun determinism(): Pair<CheckResult, Analysis> {
        val root = Files.createTempDirectory("algo-cli-simulate")
        try {
            val input = root.resolve("input")
            val subjects = List(DETERMINISM_SUBJECTS) { SyntheticSubjects.randomNight("${SUBJECT_ID_BASE + it}", it.toLong(), HOURS) }
            SyntheticSubjects.writeConverted(input, subjects)
            val quiet = PrintStream(OutputStream.nullOutputStream())
            val first = WalchSim.simulate(input, quiet, Bootstrap.RESAMPLES)
            WalchSim.write(first, root.resolve("out1"))
            WalchSim.write(WalchSim.simulate(input, quiet, Bootstrap.RESAMPLES), root.resolve("out2"))
            val one = files(root.resolve("out1"))
            val two = files(root.resolve("out2"))
            val failures = ArrayList<String>()
            if (one.keys != two.keys) failures += "different result files"
            one.filter { (name, bytes) -> !bytes.contentEquals(two[name]) }.keys.forEach { failures += "$it differs" }
            val deadlines = first.runs.sumOf { run -> run.slots.size }
            val info = listOf("${one.size} result files compared; ${first.runs.size} synthetic nights with $deadlines deadlines.")
            return CheckResult(number = 8, "determinism", failures, info) to first
        } finally {
            deleteRecursively(root)
        }
    }

    /** Check 9: no smart trigger at or after the deadline, none before the window start. */
    fun neverLate(analysis: Analysis): CheckResult {
        val failures = ArrayList<String>()
        val triggers = allAlarms(analysis).filter { it.outcome.status == AlarmStatus.TRIGGER }
        for (alarm in triggers) {
            val t = alarm.outcome.tDecMs ?: Long.MIN_VALUE
            if (t <= alarm.windowStartMs || t >= alarm.slot.deadlineMs) failures += "${alarm.subject} j=${alarm.slot.j}: trigger at $t"
        }
        val rings = randomNightRings(failures)
        val info = listOf("${triggers.size} smart triggers of the full simulation, $rings detector rings of random nights.")
        return CheckResult(number = 9, "never late", failures, info)
    }

    private fun allAlarms(analysis: Analysis): List<Alarm> =
        analysis.runs.flatMap { run ->
            WalchSim.COMBINATIONS.flatMap { (w, method) -> ParamGrid.SIMULATED.indices.flatMap { run.alarms(w, method, it) } }
        }

    private fun randomNightRings(failures: MutableList<String>): Int {
        var rings = 0
        val windowStartMs = DetectorChecks.WINDOW_START * EPOCH_MS
        val deadlineMs = DetectorChecks.EPOCHS * EPOCH_MS
        val spec = SyntheticNightSpec(durationEpochs = DetectorChecks.EPOCHS)
        for (seed in 0L until DetectorChecks.SEEDS) {
            val features = SyntheticNightGenerator(seed).features(spec, DetectorChecks.PARAMS)
            for (method in listOf(WakeMethod.LIGHT_SLEEP, WakeMethod.BOTH)) {
                val ring = DetectorChecks.detect(features, method).decisions.filter { it.action is DetectorAction.Ring }
                rings += ring.size
                val accepted = ring.filter { LateDecisionRule.accept(it.epochEndMs, deadlineMs, OccurrencePhase.TRACKING) }
                val outside = ring.any { it.epochEndMs <= windowStartMs || it.epochEndMs > deadlineMs }
                if (outside) failures += "seed $seed $method: ring outside the window"
                if (accepted.any { it.epochEndMs >= deadlineMs }) failures += "seed $seed $method: accepted ring at the deadline"
            }
        }
        return rings
    }

    private fun handMadeDeadlines(): List<String> {
        val failures = ArrayList<String>()
        val noOnset = Hypnogram(List(TOY_EPOCHS) { if (it % ONSET_RUN == ONSET_RUN - 1) PsgStage.W else PsgStage.N2 })
        if (AlarmPlacement.sleepOnsetMs(noOnset) != null || AlarmPlacement.deadlines(noOnset, Long.MAX_VALUE).isNotEmpty()) {
            failures += "a night without a 20-epoch sleep run has deadlines"
        }
        val sleepToEnd = Hypnogram(List(ONSET_RUN) { PsgStage.W } + List(SLEEP_EPOCHS) { PsgStage.N2 })
        if (AlarmPlacement.finalAwakeningMs(sleepToEnd) != sleepToEnd.endMs) failures += "FA of a night ending in sleep is not its end"
        val toEnd = AlarmPlacement.deadlines(sleepToEnd, Long.MAX_VALUE)
        if (toEnd != listOf(HAND_D0, HAND_D1, HAND_D2)) failures += "deadlines of a night ending in sleep: $toEnd"
        val stages = List(ONSET_RUN) { PsgStage.W } + List(TAIL_SLEEP) { PsgStage.N2 } + List(TAIL_WAKE) { PsgStage.W }
        val tail = Hypnogram(stages + List(TAIL_UNSCORED) { PsgStage.UNSCORED })
        if (AlarmPlacement.deadlines(tail, Long.MAX_VALUE) != listOf(HAND_D0, HAND_D1)) failures += "deadlines with a wake / unscored tail"
        if (AlarmPlacement.deadlines(tail, TAIL_MOTION_END_MS) != listOf(HAND_D0)) failures += "deadlines limited by ME"
        return failures
    }

    /** The toy night: W, N2 from epoch 10 (SO 300 s), N3 at 400-419, N2, W from 590 (FA 17 700 s); 6 h of 25-Hz samples. */
    private fun toyNight(): SubjectData {
        val labels =
            List(TOY_EPOCHS) {
                when {
                    it < TOY_ONSET_EPOCH || it >= TOY_WAKE_FROM -> PsgStage.W
                    it in TOY_N3_FROM until TOY_N3_UNTIL -> PsgStage.N3
                    else -> PsgStage.N2
                }
            }
        val spec =
            SyntheticNightSpec(
                durationEpochs = TOY_SAMPLE_EPOCHS,
                hypnogram = List(TOY_SAMPLE_EPOCHS / EPOCHS_PER_STAGE) { SyntheticStage.LIGHT },
                randomMovement = false,
                bursts = TOY_BURSTS,
                hrNoiseSd = 0.0,
                t0ElapsedNs = 0L,
            )
        return SyntheticSubjects.subject("toy", 0L, spec, labels)
    }

    private fun features(
        seed: Long,
        inG: Boolean,
    ): List<EpochFeatures> {
        val spec = DetectorChecks.still()
        val result = ArrayList<EpochFeatures>()
        val config = ExtractorConfig(t0ElapsedNs = spec.t0ElapsedNs, orderedInput = true)
        val extractor = FeatureExtractor(config, DetectorChecks.PARAMS) { result += it }
        SyntheticNightGenerator(seed).generate(spec, if (inG) InG(extractor) else extractor)
        extractor.finaliseThrough(spec.t0ElapsedNs + spec.durationEpochs * NS_PER_EPOCH)
        return result
    }

    /** The unclamped threshold `exp(c + kMove * s) - eps` lies outside `[0.10, 3.0]` m/s^2. */
    private fun clamped(features: List<EpochFeatures>): Boolean {
        val params = DetectorChecks.PARAMS
        val reference =
            DetectorChecks
                .detect(features)
                .detector.calibration
                ?.movement
        val raw = reference?.let { StrictMath.exp(it.c + params.kMove * it.s) - params.eps }
        return raw != null && (raw < params.thresholdMin || raw > params.thresholdMax)
    }

    private fun files(dir: Path): Map<String, ByteArray> =
        Files.walk(dir).use { paths ->
            paths
                .filter { Files.isRegularFile(it) }
                .toList()
                .associate { dir.relativize(it).toString() to Files.readAllBytes(it) }
        }

    private fun deleteRecursively(root: Path) {
        Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).toList().forEach { Files.deleteIfExists(it) } }
    }

    /** Forwards every event, the accelerometer divided by standard gravity (a night "fed in g"). */
    private class InG(
        private val target: SensorEventSink,
    ) : SensorEventSink by target {
        override fun onAccelerometer(
            timestampNs: Long,
            x: Double,
            y: Double,
            z: Double,
        ) {
            target.onAccelerometer(timestampNs, x / GRAVITY, y / GRAVITY, z / GRAVITY)
        }
    }
}

private const val GRAVITY = 9.80665
private const val ONE_G_TOLERANCE = 1e-9
private const val ACCEL_VALUES = 3
private const val DETERMINISM_SUBJECTS = 4
private const val SUBJECT_ID_BASE = 9000
private const val HOURS = 6
private const val EPOCHS_PER_STAGE = 3
private const val EPOCH_MS = 10_000L
private const val NS_PER_EPOCH = 10_000_000_000L
private const val TOY_EPOCHS = 600
private const val TOY_ONSET_EPOCH = 10
private const val TOY_N3_FROM = 400
private const val TOY_N3_UNTIL = 420
private const val TOY_WAKE_FROM = 590
private const val TOY_SAMPLE_EPOCHS = 2160
private const val TOY_BURST_1 = 1210
private const val TOY_BURST_2 = 1215
private const val TOY_BURST_3 = 1220
private const val TOY_TRIGGER_J = 3
private const val TOY_T_DEC_MS = 12_210_000L
private const val TOY_D0 = 7_500_000L
private const val TOY_D1 = 9_300_000L
private const val TOY_D2 = 11_100_000L
private const val TOY_D3 = 12_900_000L
private const val TOY_D4 = 14_700_000L
private const val TOY_D5 = 16_500_000L
private const val ONSET_RUN = 20
private const val SLEEP_EPOCHS = 400
private const val HAND_D0 = 7_800_000L
private const val HAND_D1 = 9_600_000L
private const val HAND_D2 = 11_400_000L
private const val TAIL_SLEEP = 300
private const val TAIL_WAKE = 10
private const val TAIL_UNSCORED = 5
private const val TAIL_MOTION_END_MS = 9_000_000L
private const val NORMAL_K = 2.5
private const val NORMAL_N = 3
private const val NORMAL_HR = 1.15
