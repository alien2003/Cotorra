package io.github.alien2003.cotorra.data.nightlog

import io.github.alien2003.cotorra.data.WakeMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Line formats of `docs/night-log-format.md` sections 2 and 3. */
class NightLogCodecTest {
    // Lines of the format's example (section 3) whose numbers are already in canonical form.
    private val exampleLines =
        listOf(
            """{"t":"ev","at":1797223500000,"k":null,"type":"TRACKING_START","plan":"FULL","actualStartMs":1797223500412}""",
            """{"t":"e","k":0,"n":500,"c":50,"m":0.0312,"z":null,"mv":null,"h":57.0,"ha":null,"H":null,"st":0,"ob":0,"mk":0,""" +
                """"lt":0,"lth":0,"lts":0,"lto":0,"m5":null,"v5":null,"s":"C","f":["CALIB"]}""",
            """{"t":"ev","at":1797226538700,"k":301,"type":"RING_START","reason":"LIGHT_MOVEMENT","decisionEpochEnd":1797226520000}""",
            """{"t":"o","result":"SMART","ringReason":"LIGHT_MOVEMENT","tracked":true,"untrackedReason":null,""" +
                """"decisionEpochEnd":1797226520000,"triggerAtMs":1797226538700,"minutesBeforeDeadline":24.4,""" +
                """"firstRingAtMs":1797226538700,"dismissedAtMs":1797226561000,"snoozes":0,"morningLine":"TRACKED"}""",
            """{"t":"r","rating":"EASY","at":1797226600000}""",
        )

    private fun readWithHeader(lines: List<String>): NightLogReadResult.Read {
        val text = (listOf(NightLogCodec.encode(TestNightLogs.header())) + lines).joinToString("\n")
        return assertInstanceOf(NightLogReadResult.Read::class.java, NightLogReader.read(text))
    }

    @Test
    fun `the format example lines decode and encode back to the same text`() {
        val read = readWithHeader(exampleLines)
        assertEquals(emptyList<Int>(), read.skippedLines)
        val log = read.log
        val encoded =
            listOf(
                NightLogCodec.encode(log.events[0]),
                NightLogCodec.encode(log.epochs.single()),
                NightLogCodec.encode(log.events[1]),
                NightLogCodec.encode(requireNotNull(log.outcome)),
                NightLogCodec.encode(requireNotNull(log.rating)),
            )
        assertEquals(exampleLines, encoded)
        assertEquals(TestNightLogs.outcome(), log.outcome)
    }

    @Test
    fun `the calibration example keeps its values and the header starts with t`() {
        val line =
            """{"t":"ev","at":1797226200000,"k":270,"type":"CALIBRATED","flag":"CALIB_COMBINED",""" +
                """"own":{"c":-3.20,"s":0.42,"hrMed":56.5,"hrLow":54.0,"nMov":268,"nHr":262,"nCal":500,"movValid":true,"hrValid":true},""" +
                """"used":{"c":-3.18,"s":0.40,"T":0.1030,"hrMed":56.8,"hrLow":54.2},"priorCount":{"mov":3,"hr":3}}"""
        val event = readWithHeader(listOf(line)).log.events.single()
        val calibrated = assertInstanceOf(NightEvent.Calibrated::class.java, event)
        assertEquals(UsedCalibration(c = -3.18, s = 0.40, threshold = 0.1030, hrMed = 56.8, hrLow = 54.2), calibrated.used)
        assertEquals(270, calibrated.k)
        assertTrue(calibrated.own.movValid)
        val headerLine = NightLogCodec.encode(TestNightLogs.header())
        assertTrue(headerLine.startsWith("""{"t":"h","schemaVersion":1,"kind":"cotorra-night-log","logId":"""), headerLine)
        assertFalse(headerLine.contains('\n'))
    }

    @Test
    fun `epoch rows are rounded and omit empty flags and no action`() {
        val row =
            EpochRow(
                index = 7,
                samples = 250,
                binChanges = 12,
                movement = 0.41204,
                robustZ = 5.786,
                heartRate = 61.04,
                smoothedHeartRate = 59.55,
                state = "W",
            )
        val line = NightLogCodec.encode(row)
        assertTrue(line.contains(""""m":0.412,"z":5.79,"""), line)
        assertTrue(line.contains(""""h":61.0,"""), line)
        assertTrue(line.contains(""""H":59.6,"""), line)
        assertFalse(line.contains(""""f":"""), line)
        assertFalse(line.contains(""""a":"""), line)
        val withAction = NightLogCodec.encode(row.copy(flags = listOf("L_MV"), action = "RING:LIGHT_MOVEMENT"))
        assertTrue(withAction.endsWith(""""s":"W","f":["L_MV"],"a":"RING:LIGHT_MOVEMENT"}"""), withAction)
    }

    @Test
    fun `rounding is half away from zero on the decimal value`() {
        assertEquals(0.0313, NightLogPrecision.round(0.03125, 4), 0.0)
        assertEquals(0.0312, NightLogPrecision.round(0.0312, 4), 0.0)
        assertEquals(-0.0001, NightLogPrecision.round(-0.00005, 4), 0.0)
        assertEquals(2.5, NightLogPrecision.round(2.45, 1), 0.0)
        assertTrue(NightLogPrecision.round(Double.NaN, 1).isNaN())
        assertNull(NightLogPrecision.roundOrNull(null, 1))
        assertEquals(24.4, NightLogPrecision.minutesBeforeDeadline(TestNightLogs.DEADLINE_MS, 1_797_226_538_700L), 0.0)
        assertEquals(0.0, NightLogPrecision.minutesBeforeDeadline(TestNightLogs.DEADLINE_MS, TestNightLogs.DEADLINE_MS), 0.0)
    }

    @Test
    fun `deadline info gives local time, zone and offset`() {
        val madrid = DeadlineInfo.of(Instant.ofEpochMilli(TestNightLogs.DEADLINE_MS), ZoneId.of("Europe/Madrid"))
        assertEquals(DeadlineInfo(TestNightLogs.DEADLINE_MS, "2026-12-14T07:00", "Europe/Madrid", "+01:00"), madrid)
        val utc = DeadlineInfo.of(Instant.parse("2026-06-01T05:30:00Z"), ZoneId.of("UTC"))
        assertEquals("2026-06-01T05:30", utc.local)
        assertEquals("+00:00", utc.offset)
        assertEquals("+05:45", DeadlineInfo.of(Instant.parse("2026-06-01T00:00:00Z"), ZoneId.of("Asia/Kathmandu")).offset)
    }

    @Test
    fun `morning line follows the table of section 2_4`() {
        val smart = WakeMethod.LIGHT_SLEEP
        assertNull(MorningLine.forOutcome(WakeMethod.EXACT, "NONE", OutcomeResult.DEADLINE, tracked = false))
        assertEquals(MorningLine.TRACKED, MorningLine.forOutcome(smart, "FULL", OutcomeResult.SMART, tracked = true))
        assertEquals(MorningLine.TRACKED, MorningLine.forOutcome(WakeMethod.BOTH, "FULL", OutcomeResult.GENTLE_RESPONSE, tracked = true))
        assertEquals(MorningLine.TRACKED, MorningLine.forOutcome(smart, "FULL", OutcomeResult.DEADLINE, tracked = true))
        assertEquals(MorningLine.TRACKED, MorningLine.forOutcome(smart, "FULL", OutcomeResult.UNANSWERED, tracked = true))
        assertEquals(MorningLine.NOT_TRACKED, MorningLine.forOutcome(smart, "FULL", OutcomeResult.DEADLINE, tracked = false))
        assertEquals(MorningLine.NOT_TRACKED, MorningLine.forOutcome(smart, "NONE", OutcomeResult.DEADLINE, tracked = false))
        assertEquals(MorningLine.NOT_TRACKED, MorningLine.forOutcome(smart, "FULL", OutcomeResult.LATE_RING, tracked = false))
        assertEquals(MorningLine.TRACKED, MorningLine.forOutcome(WakeMethod.GENTLE, "FULL", OutcomeResult.USER_AWAKE, tracked = true))
        assertEquals(MorningLine.NOT_TRACKED, MorningLine.forOutcome(WakeMethod.GENTLE, "FULL", OutcomeResult.USER_AWAKE, tracked = false))
        val noScreen = listOf(OutcomeResult.SKIPPED, OutcomeResult.MISSED, OutcomeResult.CANCELLED, OutcomeResult.RESCHEDULED)
        noScreen.forEach { assertNull(MorningLine.forOutcome(smart, "FULL", it, tracked = true), it.name) }
    }

    @Test
    fun `file name uses the date and the first 8 hex digits of both ids`() {
        val expected = "night-2026-12-14-3f0c2b9e-9b2e4c1a.jsonl"
        val alarmId = "3F0C2B9E-6a41-4d8e-9a7b-2f1d0c9e8b7a"
        assertEquals(expected, NightLogFiles.fileName(LocalDate.of(2026, 12, 14), alarmId, "9b2e4c1a-0d3f-4e5a-8b6c-7d8e9f0a1b2c"))
        assertEquals(expected, NightLogFiles.fileName(TestNightLogs.header()))
    }
}
