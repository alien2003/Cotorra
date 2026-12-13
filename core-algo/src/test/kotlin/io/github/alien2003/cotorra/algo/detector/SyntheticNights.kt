package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.algo.calibration.PriorNight
import io.github.alien2003.cotorra.algo.features.EpochFeatures
import io.github.alien2003.cotorra.algo.synthetic.RateChange
import io.github.alien2003.cotorra.algo.synthetic.SyntheticNightGenerator
import io.github.alien2003.cotorra.algo.synthetic.SyntheticNightSpec
import io.github.alien2003.cotorra.data.Sensitivity
import io.github.alien2003.cotorra.data.WakeMethod
import io.github.alien2003.cotorra.data.nightlog.AccelSensorInfo
import io.github.alien2003.cotorra.data.nightlog.AppInfo
import io.github.alien2003.cotorra.data.nightlog.DeadlineInfo
import io.github.alien2003.cotorra.data.nightlog.DeviceInfo
import io.github.alien2003.cotorra.data.nightlog.HrSensorInfo
import io.github.alien2003.cotorra.data.nightlog.NightLogHeader
import io.github.alien2003.cotorra.data.nightlog.NightLogWriter
import io.github.alien2003.cotorra.data.nightlog.OwnCalibration
import io.github.alien2003.cotorra.data.nightlog.SensorsInfo
import io.github.alien2003.cotorra.data.nightlog.asLineSink
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Random

/** Random synthetic nights for the property tests (synthetic data only, CLAUDE.md hard rule 6). */
object SyntheticNights {
    const val T0_MS: Long = 1_797_223_500_000L
    const val WINDOW_START: Int = 270
    private const val DAY_MS = 86_400_000L
    private val methods = listOf(WakeMethod.LIGHT_SLEEP, WakeMethod.GENTLE, WakeMethod.BOTH)

    class Night(
        val seed: Long,
        val method: WakeMethod,
        val windowMinutes: Int,
        val params: DetectorParams,
        val features: List<EpochFeatures>,
        val priors: List<PriorNight>,
    ) {
        val config = DetectorConfig(method, windowMinutes, T0_MS, WINDOW_START, true, "accel", "synthetic")
        val deadlineEpoch = config.deadlineEpoch(params)
        val deadlineMs = config.deadlineMs(params)
        val windowStartMs = config.windowStartMs(params)

        fun detector(): Detector = Detector(config, params, priors)
    }

    /** One random night of [seed]: method, window, sensitivity, events and prior nights all drawn from the seed. */
    fun night(seed: Long): Night {
        val r = Random(seed)
        val method = methods[r.nextInt(methods.size)]
        val windowMinutes = listOf(15, 30, 45)[r.nextInt(3)]
        val params = DetectorParams.forSensitivity(Sensitivity.entries[r.nextInt(3)])
        val windowEpochs = windowMinutes * 6
        val spec =
            SyntheticNightSpec(
                durationEpochs = WINDOW_START + windowEpochs,
                accelHz = 10.0,
                bursts = List(r.nextInt(5)) { WINDOW_START + r.nextInt(windowEpochs) },
                hrOnChange = r.nextInt(4) == 0,
                steps = maybeRange(r, 10, windowEpochs, 3),
                offBody = maybeRange(r, 10, windowEpochs, 5),
                accelGaps = maybeRange(r, 8, windowEpochs, 80),
                rateChanges = if (r.nextInt(20) == 0) listOf(RateChange(WINDOW_START + r.nextInt(windowEpochs), 25.0)) else emptyList(),
            )
        val features = SyntheticNightGenerator(seed).features(spec, params)
        val deadlineMs = T0_MS + (WINDOW_START + windowEpochs) * 10_000L
        val priors =
            if (r.nextInt(3) == 0) {
                List(2 + r.nextInt(4)) { i -> prior(i, deadlineMs - (i + 1) * DAY_MS, r) }
            } else {
                emptyList()
            }
        return Night(seed, method, windowMinutes, params, features, priors)
    }

    private fun maybeRange(
        r: Random,
        oneIn: Int,
        windowEpochs: Int,
        maxLength: Int,
    ): List<IntRange> {
        val start = WINDOW_START - 30 + r.nextInt(windowEpochs + 30)
        val length = 1 + r.nextInt(maxLength)
        return if (r.nextInt(oneIn) == 0) listOf(start until start + length) else emptyList()
    }

    private fun prior(
        i: Int,
        deadlineMs: Long,
        r: Random,
    ) =
        PriorNight(
            logId = "prior-$i",
            deadlineMs = deadlineMs,
            accelName = "accel",
            accelVendor = "synthetic",
            own =
                OwnCalibration(
                    c = -2.7 + r.nextGaussian() * 0.2,
                    s = 0.3 + r.nextDouble() * 0.3,
                    hrMed = 58.0 + r.nextGaussian(),
                    hrLow = 54.0 + r.nextGaussian(),
                    nMov = 250,
                    nHr = 250,
                    nCal = 100,
                    movValid = true,
                    hrValid = true,
                ),
        )

    /** The night log a live run of [night] with [decisions] writes (header, events, rows). */
    fun log(
        night: Night,
        decisions: List<EpochDecision>,
    ): String {
        val text = StringBuilder()
        val writer = NightLogWriter(text.asLineSink())
        writer.writeHeader(header(night, decisions))
        for ((f, d) in night.features.zip(decisions)) {
            d.transitions.forEach { writer.writeEvent(it.toEvent(d.epochEndMs, d.index)) }
            d.calibration?.let { writer.writeEvent(it.toEvent(d.epochEndMs, d.index)) }
            d.gentlePlan?.let { writer.writeEvent(it.toEvent(d.epochEndMs, d.index, d.epochEndMs, night.params)) }
            writer.writeEpoch(EpochRows.toRow(f, d))
        }
        return text.toString()
    }

    private fun header(
        night: Night,
        decisions: List<EpochDecision>,
    ) =
        NightLogHeader(
            logId = "log-${night.seed}",
            alarmId = "alarm",
            occurrenceDate = LocalDate.of(2026, 12, 14),
            method = night.method,
            effectiveMethod = night.method,
            windowMinutes = night.windowMinutes,
            sensitivity = Sensitivity.NORMAL,
            plan = "FULL",
            deadline = DeadlineInfo.of(Instant.ofEpochMilli(night.deadlineMs), ZoneId.of("UTC")),
            windowStartMs = night.windowStartMs,
            trackingStartMs = T0_MS,
            t0Ms = T0_MS,
            t0ElapsedNs = SyntheticNightSpec.DEFAULT_T0_ELAPSED_NS,
            app = AppInfo(versionName = "0.1.0", versionCode = 1),
            algoVersion = ALGO_VERSION,
            paramsHash = night.params.paramsHash(),
            params = night.params.toJsonObject(),
            device = DeviceInfo(model = "synthetic", sdkInt = 36),
            sensors =
                SensorsInfo(
                    accel = AccelSensorInfo("accel", "synthetic", false, 10, 0, 0, 60_000L, true),
                    hr = HrSensorInfo(source = "SYNTHETIC", hrHoldSeconds = night.params.hrHoldSeconds),
                    stepDetector = true,
                    offBody = true,
                ),
            priorNights = decisions.firstNotNullOfOrNull { it.calibration }?.priorNightIds ?: emptyList(),
        )
}
