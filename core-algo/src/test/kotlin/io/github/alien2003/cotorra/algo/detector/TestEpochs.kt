package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.algo.features.EpochFeatures
import io.github.alien2003.cotorra.data.WakeMethod

/**
 * Hand-made epoch features. Calibrating on [quiet] epochs gives `c = ln(0.04)`, `s = 0.30` (floor) and `T = 0.10`
 * (floor), `hrMed = hrLow = 55`; [moving] epochs (`M = 1.0`) are movement epochs.
 */
object TestEpochs {
    const val T0_MS: Long = 1_797_223_500_000L
    const val WINDOW_START: Int = 270
    const val DEADLINE: Int = 450
    val params = DetectorParams()

    fun config(
        method: WakeMethod,
        windowMinutes: Int = 30,
        offBodySensor: Boolean = true,
    ) = DetectorConfig(method, windowMinutes, T0_MS, WINDOW_START, offBodySensor, "accel", "synthetic")

    fun detector(
        method: WakeMethod,
        offBodySensor: Boolean = true,
    ) = Detector(config(method, offBodySensor = offBodySensor), params)

    fun quiet(
        k: Int,
        hr: Double? = 55.0,
    ) = EpochFeatures(index = k, samples = 250, binChanges = 49, movement = 0.03, heartRate = hr, smoothedHeartRate = hr)

    fun moving(
        k: Int,
        hr: Double? = 55.0,
    ) = quiet(k, hr).copy(movement = 1.0)

    /** Epoch start of [k], ms. */
    fun startMs(k: Int): Long = T0_MS + k * 10_000L

    fun Detector.feed(
        range: IntRange,
        epoch: (Int) -> EpochFeatures,
    ): List<EpochDecision> = range.map { onEpoch(epoch(it)) }

    /** Feeds quiet epochs through the calibration segment. */
    fun Detector.calibrateQuietly(): List<EpochDecision> = feed(0 until WINDOW_START) { quiet(it) }
}
