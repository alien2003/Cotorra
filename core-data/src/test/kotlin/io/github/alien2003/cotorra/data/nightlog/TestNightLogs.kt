package io.github.alien2003.cotorra.data.nightlog

import io.github.alien2003.cotorra.data.Sensitivity
import io.github.alien2003.cotorra.data.WakeMethod
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Random

/** Synthetic night-log content (no real data, CLAUDE.md hard rule 6). */
object TestNightLogs {
    const val DEADLINE_MS: Long = 1_797_228_000_000L // 2026-12-14T07:00 Europe/Madrid
    const val TRACKING_START_MS: Long = 1_797_223_500_000L

    fun header(): NightLogHeader =
        NightLogHeader(
            logId = "9b2e4c1a-0d3f-4e5a-8b6c-7d8e9f0a1b2c",
            alarmId = "3f0c2b9e-6a41-4d8e-9a7b-2f1d0c9e8b7a",
            occurrenceDate = LocalDate.of(2026, 12, 14),
            method = WakeMethod.BOTH,
            effectiveMethod = WakeMethod.BOTH,
            windowMinutes = 30,
            sensitivity = Sensitivity.NORMAL,
            plan = "FULL",
            deadline = DeadlineInfo.of(Instant.ofEpochMilli(DEADLINE_MS), ZoneId.of("Europe/Madrid")),
            windowStartMs = 1_797_226_200_000L,
            trackingStartMs = TRACKING_START_MS,
            t0Ms = TRACKING_START_MS,
            t0ElapsedNs = 51_234_000_000_000L,
            bootCount = 12,
            app = AppInfo(versionName = "0.1.0", versionCode = 1),
            algoVersion = 1,
            paramsHash = "c1d2e3f4",
            params =
                buildJsonObject {
                    put("lightMovementEpochs", 3)
                    put("kMov", 2.5)
                    put("deep", buildJsonObject { put("minutes", 5) })
                },
            device = DeviceInfo(model = "synthetic", sdkInt = 36),
            sensors =
                SensorsInfo(
                    accel =
                        AccelSensorInfo(
                            name = "accel",
                            vendor = "synthetic",
                            wakeUp = false,
                            requestedHz = 25,
                            fifoReserved = 3000,
                            fifoMax = 3000,
                            latencyMs = 60_000L,
                            wakeLock = false,
                        ),
                    hr = HrSensorInfo(source = "PLATFORM", name = "hr", hrHoldSeconds = 30),
                    stepDetector = true,
                    offBody = true,
                ),
            priorNights = listOf("71aa0000-0000-4000-8000-000000000001", "0c3f0000-0000-4000-8000-000000000002"),
        )

    private fun nullable(
        random: Random,
        value: Double,
        decimals: Int,
    ): Double? = if (random.nextInt(4) == 0) null else NightLogPrecision.round(value, decimals)

    /** An epoch row whose decimals are already at the serialised precision. */
    fun epoch(
        random: Random,
        k: Int,
    ): EpochRow =
        EpochRow(
            index = k,
            samples = 240 + random.nextInt(20),
            binChanges = random.nextInt(51),
            movement = nullable(random, random.nextDouble() * 2, NightLogPrecision.MOVEMENT_DECIMALS),
            robustZ = nullable(random, random.nextGaussian() * 3, NightLogPrecision.ROBUST_Z_DECIMALS),
            movementEpoch = if (random.nextBoolean()) null else random.nextInt(2),
            heartRate = nullable(random, 45 + random.nextDouble() * 40, NightLogPrecision.HEART_RATE_DECIMALS),
            heldAgeSeconds = if (random.nextBoolean()) null else random.nextInt(30),
            smoothedHeartRate = nullable(random, 45 + random.nextDouble() * 40, NightLogPrecision.HEART_RATE_DECIMALS),
            steps = random.nextInt(3),
            offBody = random.nextInt(2),
            maskedBins = random.nextInt(5),
            lateAccel = random.nextInt(2),
            lateHeartRate = random.nextInt(2),
            lateSteps = random.nextInt(2),
            lateOffBody = random.nextInt(2),
            recentMovement = if (random.nextBoolean()) null else random.nextInt(31),
            recentValid = if (random.nextBoolean()) null else random.nextInt(31),
            state = listOf("C", "W", "A", "G", "R", "U")[random.nextInt(6)],
            flags = listOf("L_MV", "L_HR", "DEEP", "STEPS", "MASKED").filter { random.nextInt(4) == 0 },
            action = listOf(null, "START_GENTLE", "PULSE:2", "RING:LIGHT_MOVEMENT", "UNTRACKED:STEPS")[random.nextInt(5)],
        )

    private val eventMakers: List<(Random, Long, Int?) -> NightEvent> =
        listOf(
            { r, at, k -> NightEvent.TrackingStart(at, k, plan = "FULL", actualStartMs = at + r.nextInt(1000)) },
            { _, at, k -> NightEvent.SensorStatus(at, k, sensor = "HR", status = "REGISTERED") },
            { r, at, k ->
                NightEvent.Calibrated(
                    at = at,
                    k = k,
                    flag = "CALIB_COMBINED",
                    own = OwnCalibration(-3.2, 0.42, 56.5, null, 268, 262, 500, movValid = r.nextBoolean(), hrValid = r.nextBoolean()),
                    // Full double precision must survive.
                    used = UsedCalibration(c = -3.18 + r.nextDouble() / 3, s = 0.4, threshold = r.nextDouble() / 7, hrMed = 56.8),
                    priorCount = PriorCount(mov = 3, hr = 2),
                )
            },
            { _, at, k -> NightEvent.StateChange(at, k, from = "W", to = "A", reason = "DEEP") },
            { r, at, k -> NightEvent.GentlePlan(at, k, gentleStartMs = at, deep = r.nextBoolean(), checkEpoch = k, decidedAtMs = at) },
            { r, at, k -> NightEvent.Pulse(at, k, i = r.nextInt(15), level = 1 + r.nextInt(3), startMs = at, endMs = at + 150) },
            { _, at, k -> NightEvent.RingStart(at, k, reason = "DEADLINE", decisionEpochEnd = null) },
            { r, at, k -> NightEvent.Snooze(at, k, untilMs = at + 600_000, auto = r.nextBoolean()) },
            { r, at, k -> NightEvent.UserAction(at, k, UserActionType.entries[r.nextInt(UserActionType.entries.size)]) },
            { _, at, k -> NightEvent.Edit(at, k, fields = listOf("method", "windowMinutes")) },
            { _, at, k -> NightEvent.LateDecisionDropped(at, k, action = "RING:LIGHT_BOTH", decisionEpochEnd = at - 90_000, phase = "W") },
            { r, at, k -> NightEvent.Anchor(at, k, bootCount = 13, t0ElapsedNs = r.nextLong()) },
            { _, at, k -> NightEvent.Untracked(at, k, reason = "DATA_LOSS") },
            { _, at, k -> NightEvent.ClockChange(at, k, oldDeadlineMs = DEADLINE_MS, newDeadlineMs = at + 3_600_000, zone = "UTC") },
            { r, at, k -> NightEvent.ServiceRestart(at, k, gapEpochs = r.nextInt(100)) },
            { _, at, k -> NightEvent.TrackingStop(at, k, reason = "DONE") },
            { _, at, k -> NightEvent.Unknown(at, k, "FUTURE_EVENT", buildJsonObject { put("x", JsonPrimitive(1.5)) }) },
        )

    /** Number of distinct event kinds [event] produces. */
    val eventKinds: Int = eventMakers.size

    fun event(
        random: Random,
        kind: Int,
        k: Int?,
    ): NightEvent = eventMakers[kind](random, TRACKING_START_MS + (k ?: 0) * 10_000L, k)

    fun outcome(): NightOutcome =
        NightOutcome(
            result = OutcomeResult.SMART,
            ringReason = "LIGHT_MOVEMENT",
            tracked = true,
            decisionEpochEnd = 1_797_226_520_000L,
            triggerAtMs = 1_797_226_538_700L,
            minutesBeforeDeadline = NightLogPrecision.minutesBeforeDeadline(DEADLINE_MS, 1_797_226_538_700L),
            firstRingAtMs = 1_797_226_538_700L,
            dismissedAtMs = 1_797_226_561_000L,
            snoozes = 0,
            morningLine = MorningLine.TRACKED,
        )
}
