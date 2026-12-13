package io.github.alien2003.cotorra.algo.synthetic

import io.github.alien2003.cotorra.algo.detector.CalibrationFlag
import io.github.alien2003.cotorra.algo.detector.DecisionFlag
import io.github.alien2003.cotorra.algo.detector.Detector
import io.github.alien2003.cotorra.algo.detector.DetectorAction
import io.github.alien2003.cotorra.algo.detector.DetectorConfig
import io.github.alien2003.cotorra.algo.detector.DetectorParams
import io.github.alien2003.cotorra.algo.detector.EpochDecision
import io.github.alien2003.cotorra.algo.detector.RingReason
import io.github.alien2003.cotorra.algo.detector.UntrackedReason
import io.github.alien2003.cotorra.algo.features.HeartRateAccuracy
import io.github.alien2003.cotorra.algo.features.SensorEventSink
import io.github.alien2003.cotorra.data.WakeMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random

class SyntheticNightGeneratorTest {
    private val params = DetectorParams()
    private val windowStart = 270
    private val epochs = 450
    private val lightNight = List(epochs / 3) { SyntheticStage.LIGHT }

    private fun still(
        accelHz: Double = 25.0,
        bursts: List<Int> = emptyList(),
    ) =
        SyntheticNightSpec(
            durationEpochs = epochs,
            accelHz = accelHz,
            hypnogram = lightNight,
            randomMovement = false,
            bursts = bursts,
            hrNoiseSd = 0.0,
        )

    private fun run(
        spec: SyntheticNightSpec,
        method: WakeMethod = WakeMethod.LIGHT_SLEEP,
        seed: Long = 1L,
    ): List<EpochDecision> {
        val config = DetectorConfig(method, 30, 0L, windowStart)
        return Detector(config, params).replay(SyntheticNightGenerator(seed).features(spec, params))
    }

    private class Recorder : SensorEventSink {
        val events = mutableListOf<String>()

        override fun onAccelerometer(
            timestampNs: Long,
            x: Double,
            y: Double,
            z: Double,
        ) {
            events += "a $timestampNs $x $y $z"
        }

        override fun onHeartRate(
            timestampNs: Long,
            bpm: Double,
            accuracy: HeartRateAccuracy,
        ) {
            events += "h $timestampNs $bpm $accuracy"
        }

        override fun onHeartRateAccuracy(
            timestampNs: Long,
            accuracy: HeartRateAccuracy,
        ) {
            events += "c $timestampNs $accuracy"
        }

        override fun onStep(timestampNs: Long) {
            events += "s $timestampNs"
        }

        override fun onOffBody(
            timestampNs: Long,
            onBody: Boolean,
        ) {
            events += "o $timestampNs $onBody"
        }
    }

    private fun record(
        seed: Long,
        spec: SyntheticNightSpec,
    ): List<String> = Recorder().also { SyntheticNightGenerator(seed).generate(spec, it) }.events

    @Test
    fun `the same seed gives the same night, in time order`() {
        val spec =
            SyntheticNightSpec(durationEpochs = 60, steps = listOf(10..12), offBody = listOf(20..25), accelGaps = listOf(30..32))
        val first = record(7L, spec)
        assertEquals(first, record(7L, spec))
        assertNotEquals(first, record(8L, spec))
        val times = first.map { it.split(' ')[1].toLong() }
        assertEquals(times.sorted(), times)
        assertEquals(60 * 250 - 3 * 250, first.count { it.startsWith("a ") })
        assertEquals(3 * 20, first.count { it.startsWith("s ") })
        val offBody = listOf("o ${spec.t0ElapsedNs + 200_000_000_000L} false", "o ${spec.t0ElapsedNs + 260_000_000_000L} true")
        assertEquals(offBody, first.filter { it.startsWith("o ") })
    }

    @Test
    fun `a still night has no movement epochs and rings only at the deadline`() {
        val decisions = run(still())
        val window = decisions.filter { it.index >= windowStart }
        assertTrue(window.all { it.movementEpoch == false })
        assertTrue(decisions.all { it.action == DetectorAction.None })
        val calibration = checkNotNull(decisions[windowStart].calibration)
        assertEquals(CalibrationFlag.CALIB_OWN, calibration.movementFlag)
        assertEquals(CalibrationFlag.CALIB_OWN, calibration.hrFlag)
        assertEquals(60.0, calibration.hrMed)
    }

    @Test
    fun `a constant on-change heart rate stays valid through the hold`() {
        val features = SyntheticNightGenerator(1L).features(still().copy(hrOnChange = true, durationEpochs = 40), params)
        // One event at 0.5 s, then silence: h is held until 300 s, H valid from the third epoch.
        assertTrue(features.take(30).all { it.heartRate == 60.0 })
        assertTrue(features.subList(2, 30).all { it.smoothedHeartRate == 60.0 })
        assertEquals(null, features[30].heartRate)
    }

    @Test
    fun `injected bursts trigger at the end of the nLight-th burst epoch`() {
        val decisions = run(still(bursts = listOf(300, 305, 310)))
        assertEquals(listOf(300, 305, 310), decisions.filter { it.movementEpoch == true }.map { it.index })
        val ring = decisions.single { it.action is DetectorAction.Ring }
        assertEquals(310, ring.index)
        assertEquals(DetectorAction.Ring(RingReason.LIGHT_MOVEMENT), ring.action)
    }

    @Test
    fun `a heart-rate step rings LIGHT_HEART_RATE within 6 epochs`() {
        val decisions = run(still().copy(hrSteps = listOf(HeartRateStep(300, 1.25))))
        val ring = decisions.single { it.action is DetectorAction.Ring }
        assertEquals(DetectorAction.Ring(RingReason.LIGHT_HEART_RATE), ring.action)
        assertTrue(ring.index in 300..305, "rang at ${ring.index}")
    }

    @Test
    fun `movement flags agree across sampling rates`() {
        val random = Random(3L)
        val bursts = List(12) { windowStart + random.nextInt(epochs - windowStart) }
        val flags = listOf(10.0, 25.0, 50.0, 66.0).map { hz -> run(still(hz, bursts)).drop(windowStart).map { it.movementEpoch } }
        for (i in flags.indices) {
            for (j in i + 1 until flags.size) {
                val agree = flags[i].zip(flags[j]).count { (a, b) -> a == b }
                assertTrue(agree >= 0.95 * flags[i].size, "rates $i and $j agree on $agree epochs")
            }
        }
        assertTrue(flags.all { rate -> rate.count { it == true } == bursts.toSet().size })
    }

    @Test
    fun `a rate switch at the window start is flagged and ends in data loss`() {
        val decisions = run(still().copy(rateChanges = listOf(RateChange(windowStart, 100.0))))
        val window = decisions.filter { it.index >= windowStart }
        assertTrue(window.takeWhile { it.index < 330 }.all { DecisionFlag.RATE_CHANGE in it.flags && it.movementEpoch == null })
        val untracked = decisions.single { it.action is DetectorAction.Untracked }
        assertEquals(DetectorAction.Untracked(UntrackedReason.DATA_LOSS), untracked.action)
        assertEquals(windowStart + 59, untracked.index)
    }

    @Test
    fun `gaps end in data loss or no calibration`() {
        val gap = run(still().copy(accelGaps = listOf(300 until 372)))
        val loss = gap.single { it.action is DetectorAction.Untracked }
        assertEquals(DetectorAction.Untracked(UntrackedReason.DATA_LOSS), loss.action)
        assertEquals(359, loss.index)
        val short = run(still().copy(accelGaps = listOf(0 until 220)))
        assertEquals(DetectorAction.Untracked(UntrackedReason.NO_CALIBRATION), short[windowStart].action)
        assertNotNull(short[windowStart].calibration)
    }

    @Test
    fun `steps and off-body in the window make the alarm untracked`() {
        val steps = run(still().copy(steps = listOf(300..301)), WakeMethod.BOTH)
        assertEquals(DetectorAction.Untracked(UntrackedReason.STEPS), steps.single { it.action is DetectorAction.Untracked }.action)
        val offBody = run(still().copy(offBody = listOf(300..310)), WakeMethod.GENTLE)
        val untracked = offBody.single { it.action is DetectorAction.Untracked }
        assertEquals(DetectorAction.Untracked(UntrackedReason.OFF_BODY), untracked.action)
        assertEquals(302, untracked.index)
    }

    @Test
    fun `random hypnograms are deterministic and use every stage`() {
        val first = SyntheticNightGenerator(5L).hypnogram(2_000)
        assertEquals(first, SyntheticNightGenerator(5L).hypnogram(2_000))
        assertEquals(SyntheticStage.entries.toSet(), first.toSet())
    }
}
