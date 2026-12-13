package io.github.alien2003.cotorra.algo.features

import io.github.alien2003.cotorra.algo.detector.DetectorParams
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FeatureExtractorTest {
    private val params = DetectorParams()
    private val t0 = 1_000_000_000_000L

    private fun ms(value: Long): Long = t0 + value * 1_000_000L

    /** Middle of bin [b] (bins are 200 ms). */
    private fun binMid(b: Int): Long = ms(b * 200L + 100L)

    private fun ordered(
        heartRate: Boolean = false,
        steps: Boolean = false,
        offBody: Boolean = false,
    ) = ExtractorConfig(t0, heartRate = heartRate, stepDetector = steps, offBody = offBody, orderedInput = true)

    private fun extractor(
        config: ExtractorConfig,
        out: MutableList<EpochFeatures>,
    ) = FeatureExtractor(config, params) { out += it }

    @Test
    fun `M_k is the largest change of consecutive bin means`() {
        val out = mutableListOf<EpochFeatures>()
        val x = extractor(ordered(), out)
        // One sample per bin; bin 10 is shifted by 0.5 m/s^2 on y: d_10 = d_11 = 0.5, every other change 0.
        for (b in 0 until 100) x.onAccelerometer(binMid(b), 0.0, if (b == 10) 0.5 else 0.0, 9.8)
        x.finaliseThrough(ms(20_000))
        assertEquals(2, out.size)
        assertEquals(50, out[0].samples)
        assertEquals(49, out[0].binChanges, "bin 0 has no previous bin")
        assertEquals(0.5, out[0].movement)
        assertEquals(50, out[1].binChanges, "bin 50 uses the last bin mean of epoch 0")
        assertEquals(0.0, out[1].movement)
    }

    @Test
    fun `samples on a bin boundary belong to the later bin`() {
        val out = mutableListOf<EpochFeatures>()
        val x = extractor(ordered(), out)
        x.onAccelerometer(ms(0), 0.0, 0.0, 9.0)
        x.onAccelerometer(t0 + 199_999_999L, 0.0, 0.0, 10.0)
        x.onAccelerometer(t0 + 200_000_000L, 0.0, 0.0, 11.0)
        x.onAccelerometer(ms(300), 0.0, 0.0, 11.0)
        for (b in 2 until 50) x.onAccelerometer(binMid(b), 0.0, 0.0, 9.5)
        x.finaliseThrough(ms(10_000))
        // Bin 0 mean 9.5, bin 1 mean 11, then 9.5: M = 1.5 (with the boundary sample in bin 1 it would be 1.667).
        assertEquals(49, out[0].binChanges)
        assertEquals(1.5, out[0].movement)
        assertEquals(4 + 48, out[0].samples)
    }

    @Test
    fun `missing bins leave changes undefined`() {
        assertEquals(0 to null, firstEpoch((0 until 50).filter { it % 2 == 0 }))
        assertEquals(25 to 0.0, firstEpoch((0..25).toList()), "C_k = 25 is movement-valid")
        assertEquals(24 to null, firstEpoch((0..24).toList()), "C_k = 24 is not")
    }

    private fun firstEpoch(bins: List<Int>): Pair<Int, Double?> {
        val out = mutableListOf<EpochFeatures>()
        val x = extractor(ordered(), out)
        bins.forEach { x.onAccelerometer(binMid(it), 0.0, 0.0, 9.8) }
        x.finaliseThrough(ms(10_000))
        return out[0].binChanges to out[0].movement
    }

    @Test
    fun `a level-3 pulse masks 13 bins and the epoch stays valid`() {
        assertEquals(13, params.maxMaskedBins())
        val out = mutableListOf<EpochFeatures>()
        val x = extractor(ordered(), out)
        // Pulse 1100 ms from 11.150 s: mask [10.950 s, 13.250 s] = bins 54..66 (13 bins, unaligned start).
        x.onVibration(ms(11_150), ms(11_150 + 1_100))
        for (b in 0 until 100) x.onAccelerometer(binMid(b), 0.0, if (b in 55..60) 5.0 else 0.0, 9.8)
        x.finaliseThrough(ms(20_000))
        assertEquals(0, out[0].maskedBins)
        assertEquals(13, out[1].maskedBins)
        assertEquals(50 - 14, out[1].binChanges, "13 masked bins leave 14 changes undefined")
        assertEquals(0.0, out[1].movement, "the vibration inside the mask is not movement")
    }

    @Test
    fun `late accelerometer samples are dropped and counted`() {
        val out = mutableListOf<EpochFeatures>()
        val x = extractor(ExtractorConfig(t0, heartRate = false, stepDetector = false, offBody = false), out)
        for (b in 0 until 51) x.onAccelerometer(binMid(b), 0.0, 0.0, 9.8)
        assertEquals(0, out.size, "10.1 s is not 200 ms past the epoch end")
        x.onAccelerometer(binMid(51), 0.0, 0.0, 9.8)
        assertEquals(1, out.size)
        x.onAccelerometer(binMid(20), 0.0, 5.0, 9.8)
        for (b in 52 until 100) x.onAccelerometer(binMid(b), 0.0, 0.0, 9.8)
        x.onAccelerometer(binMid(101), 0.0, 0.0, 9.8)
        assertEquals(2, out.size)
        assertEquals(0, out[0].lateAccel)
        assertEquals(1, out[1].lateAccel)
        assertEquals(50, out[1].samples)
        assertEquals(0.0, out[1].movement)
    }

    @Test
    fun `an epoch waits for every stream or the 90-s timeout`() {
        val out = mutableListOf<EpochFeatures>()
        val x = extractor(ExtractorConfig(t0, heartRate = true, stepDetector = false, offBody = false), out)
        for (b in 0 until 75) x.onAccelerometer(binMid(b), 0.0, 0.0, 9.8)
        assertEquals(0, out.size, "no heart-rate watermark yet")
        x.onFlushCompleted(SensorStream.HEART_RATE, ms(10_000))
        assertEquals(1, out.size)
        x.advanceTo(ms(109_999))
        assertEquals(1, out.size)
        x.advanceTo(ms(110_000))
        assertEquals(2, out.size, "epoch 1 ends at 20 s; finalised at 110 s")
        assertEquals(25, out[1].samples)
    }

    @Test
    fun `a constant on-change heart rate holds for 300 s`() {
        val out = mutableListOf<EpochFeatures>()
        val x = extractor(ordered(heartRate = true), out)
        x.onHeartRate(ms(1_000), 60.0, HeartRateAccuracy.HIGH)
        x.onHeartRate(ms(2_000), 250.0, HeartRateAccuracy.HIGH)
        x.finaliseThrough(ms(400_000))
        assertEquals(60.0, out[0].heartRate)
        assertNull(out[0].heldAgeSeconds)
        assertNull(out[0].smoothedHeartRate)
        assertEquals(60.0, out[1].heartRate)
        assertEquals(19, out[1].heldAgeSeconds)
        assertEquals(60.0, out[2].smoothedHeartRate)
        assertEquals(60.0, out[29].heartRate)
        assertEquals(299, out[29].heldAgeSeconds)
        assertEquals(60.0, out[29].smoothedHeartRate)
        assertNull(out[30].heartRate, "older than the 300-s hold")
        assertNull(out[30].heldAgeSeconds)
    }

    @Test
    fun `no contact ends the hold`() {
        val out = mutableListOf<EpochFeatures>()
        val x = extractor(ordered(heartRate = true), out)
        x.onHeartRate(ms(1_000), 60.0, HeartRateAccuracy.HIGH)
        x.onHeartRate(ms(3_000), 62.0, HeartRateAccuracy.MEDIUM)
        x.onHeartRateAccuracy(ms(15_000), HeartRateAccuracy.NO_CONTACT)
        x.finaliseThrough(ms(30_000))
        assertEquals(61.0, out[0].heartRate)
        assertNull(out[1].heartRate)
        assertNull(out[2].heartRate)
    }

    @Test
    fun `steps and off-body per epoch`() {
        val out = mutableListOf<EpochFeatures>()
        val x = extractor(ordered(steps = true, offBody = true), out)
        x.onStep(ms(500))
        x.onStep(ms(1_000))
        x.onOffBody(ms(12_000), false)
        x.onOffBody(ms(35_000), true)
        x.finaliseThrough(ms(50_000))
        assertEquals(listOf(2, 0, 0, 0, 0), out.map { it.steps })
        assertEquals(listOf(false, true, true, true, false), out.map { it.offBody })
    }

    @Test
    fun `without an off-body sensor a whole epoch without heart-rate contact counts as off body`() {
        val out = mutableListOf<EpochFeatures>()
        val x = extractor(ordered(heartRate = true), out)
        x.onHeartRate(ms(5_000), 0.0, HeartRateAccuracy.NO_CONTACT)
        x.onHeartRate(ms(25_000), 60.0, HeartRateAccuracy.HIGH)
        x.finaliseThrough(ms(40_000))
        assertEquals(listOf(false, true, false, false), out.map { it.offBody })
    }
}
