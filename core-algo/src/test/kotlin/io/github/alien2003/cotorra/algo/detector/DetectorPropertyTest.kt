package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.algo.calibration.CalibrationResult
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.WakeMethod
import io.github.alien2003.cotorra.data.nightlog.NightLogReadResult
import io.github.alien2003.cotorra.data.nightlog.NightLogReader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random

/** Property tests over 200 seeded synthetic nights (ADR 0006 section 14). */
class DetectorPropertyTest {
    class Run(
        val night: SyntheticNights.Night,
        val decisions: List<EpochDecision>,
    )

    @Test
    fun `the detector never acts before the window and never rings at or after the deadline`() {
        val lateness = Random(LATENESS_SEED)
        for (run in runs) {
            val night = run.night
            val label = "seed ${night.seed}"
            assertTrue(run.decisions.filter { it.index < SyntheticNights.WINDOW_START }.all { it.action == DetectorAction.None }, label)
            val rings = run.decisions.filter { it.action is DetectorAction.Ring }
            assertTrue(rings.size <= 1, label)
            assertTrue(rings.all { it.index in SyntheticNights.WINDOW_START until night.deadlineEpoch }, label)
            if (night.method == WakeMethod.GENTLE) assertTrue(rings.isEmpty(), "$label: GENTLE never rings before the deadline")
            val untrackedAt = run.decisions.firstOrNull { it.action is DetectorAction.Untracked }?.index
            if (untrackedAt != null) assertTrue(rings.none { it.index > untrackedAt }, "$label: untracked never rings early")
            for (d in run.decisions.filter { it.action != DetectorAction.None }) {
                val actionAt = d.epochEndMs + lateness.nextInt(LATENESS_MS + 1)
                if (LateDecisionRule.accept(actionAt, night.deadlineMs, OccurrencePhase.TRACKING)) {
                    assertTrue(actionAt < night.deadlineMs && actionAt > night.windowStartMs, label)
                }
            }
        }
    }

    @Test
    fun `a fold over the parsed night log reproduces every logged row`() {
        for (run in runs) {
            val read = NightLogReader.read(SyntheticNights.log(run.night, run.decisions))
            val log = (read as NightLogReadResult.Read).log
            assertTrue(read.skippedLines.isEmpty())
            val params = DetectorParams.fromJsonObject(log.header.params)
            assertEquals(log.header.paramsHash, params.paramsHash())
            val config = checkNotNull(DetectorConfig.fromHeader(log.header, params))
            val loaded = log.calibration()?.let { CalibrationResult.fromEvent(it) }
            val features = log.epochs.map { EpochRows.toFeatures(it) }
            val replayed = Detector(config, params, emptyList(), loaded).replay(features)
            val rows = features.zip(replayed).map { (f, d) -> EpochRows.toRow(f, d) }
            assertEquals(log.epochs, rows, "seed ${run.night.seed}")
        }
    }

    @Test
    fun `a restart that replays the log and loads the calibration continues identically`() {
        val cut = Random(RESTART_SEED)
        for (run in runs) {
            val night = run.night
            val log = (NightLogReader.read(SyntheticNights.log(night, run.decisions)) as NightLogReadResult.Read).log
            val r = 1 + cut.nextInt(night.features.size - 1)
            val loaded = if (r > SyntheticNights.WINDOW_START) log.calibration()?.let { CalibrationResult.fromEvent(it) } else null
            val restarted = Detector(night.config, night.params, night.priors, loaded)
            restarted.replay(log.epochs.take(r).map { EpochRows.toFeatures(it) })
            val continued = night.features.drop(r).map { restarted.onEpoch(it) }
            assertEquals(run.decisions.drop(r), continued, "seed ${night.seed}, restart at $r")
        }
    }

    @Test
    fun `nights and decisions are deterministic per seed`() {
        for (seed in 0L until DETERMINISM_NIGHTS) {
            val first = SyntheticNights.night(seed)
            val second = SyntheticNights.night(seed)
            assertEquals(first.features, second.features)
            assertEquals(first.detector().replay(first.features), second.detector().replay(second.features))
            assertEquals(runs[seed.toInt()].decisions, first.detector().replay(first.features))
        }
    }

    @Test
    fun `every method is exercised`() {
        val actions = runs.flatMap { run -> run.decisions.map { it.action::class } }.toSet()
        assertTrue(DetectorAction.Ring::class in actions)
        assertTrue(DetectorAction.StartGentle::class in actions)
        assertTrue(DetectorAction.Pulse::class in actions)
        assertTrue(DetectorAction.Untracked::class in actions)
        assertEquals(WakeMethod.entries.toSet() - WakeMethod.EXACT, runs.map { it.night.method }.toSet())
    }

    private companion object {
        /** Computed once for all tests of the class (JUnit creates one instance per test). */
        val runs: List<Run> by lazy {
            (0L until NIGHTS).map { seed ->
                val night = SyntheticNights.night(seed)
                Run(night, night.detector().replay(night.features))
            }
        }

        const val NIGHTS = 200L
        const val DETERMINISM_NIGHTS = 10L
        const val LATENESS_MS = 120_000
        const val LATENESS_SEED = 15L
        const val RESTART_SEED = 10L
    }
}
