package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.ActiveOccurrence
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.OccurrenceState
import io.github.alien2003.cotorra.data.Settings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

class RingsTest {
    private val deadline = Instant.parse("2026-12-14T07:00:00Z")
    private val date = LocalDate.parse("2026-12-14")

    private fun t(hhmm: String): Instant = Instant.parse("2026-12-14T$hhmm:00Z")

    @Test
    fun `ADR example - window 45, snooze 5, timeout 10, smart ring at 06-15 unattended`() {
        val settings = Settings(snoozeMinutes = 5, ringTimeoutMinutes = 10)
        val rings = mutableListOf<Pair<Instant, Instant>>()
        var start = t("06:15")
        var autoSnoozes = 0
        var unansweredAt: Instant? = null
        while (unansweredAt == null) {
            val end = Rings.ringTimeoutAt(start, settings)
            rings += start to end
            when (val result = Rings.onRingTimeout(start, end, deadline, autoSnoozes, settings)) {
                RingTimeoutResult.Unanswered -> unansweredAt = end

                is RingTimeoutResult.AutoSnooze -> {
                    start = result.until
                    autoSnoozes = result.autoSnoozes
                }
            }
        }
        val expected =
            listOf("06:15", "06:30", "06:45", "07:00", "07:15", "07:30", "07:45").map { t(it) to Rings.ringTimeoutAt(t(it), settings) }
        assertEquals(expected, rings)
        assertEquals(t("07:55"), unansweredAt)
    }

    @Test
    fun `auto-snooze never passes over the deadline, manual snooze may`() {
        val settings = Settings(snoozeMinutes = 20)
        assertEquals(deadline, Rings.autoSnoozeUntil(t("06:50"), deadline, settings))
        assertEquals(t("06:35"), Rings.autoSnoozeUntil(t("06:15"), deadline, settings))
        // At the deadline itself the next ring is the deadline ring, now.
        assertEquals(deadline, Rings.autoSnoozeUntil(deadline, deadline, settings))
        // After the deadline the full snooze length.
        assertEquals(t("07:25"), Rings.autoSnoozeUntil(t("07:05"), deadline, settings))
        assertEquals(t("07:10"), Rings.manualSnoozeUntil(t("06:50"), settings))
    }

    @Test
    fun `a ring that started before the deadline is not counted`() {
        val settings = Settings(snoozeMinutes = 5, ringTimeoutMinutes = 10)
        // Smart ring 06:55 covers the deadline; its timeout at 07:05 is not counted.
        val result = Rings.onRingTimeout(t("06:55"), t("07:05"), deadline, 0, settings)
        assertEquals(RingTimeoutResult.AutoSnooze(t("07:10"), 0), result)
        // Rings at or after the deadline count; the fourth timeout is UNANSWERED.
        assertEquals(RingTimeoutResult.AutoSnooze(t("07:15"), 1), Rings.onRingTimeout(deadline, t("07:10"), deadline, 0, settings))
        val limit = Settings.AUTO_SNOOZE_LIMIT
        assertEquals(RingTimeoutResult.Unanswered, Rings.onRingTimeout(t("07:45"), t("07:55"), deadline, limit, settings))
        // Even a long run of pre-deadline auto-snoozes never ends UNANSWERED.
        assertTrue(Rings.onRingTimeout(t("06:00"), t("06:10"), deadline, 99, settings) is RingTimeoutResult.AutoSnooze)
    }

    @Test
    fun `manual snooze restarts the auto-snooze counter`() {
        val settings = Settings(snoozeMinutes = 10)
        val active = ActiveOccurrence(date, OccurrencePhase.RINGING, null, 2)
        val snoozed = Rings.afterManualSnooze(active, t("07:20"), settings)
        assertEquals(ActiveOccurrence(date, OccurrencePhase.SNOOZED, t("07:30").toEpochMilli(), 0), snoozed)
    }

    @Test
    fun `ring entry check - handled or already ringing occurrences never ring again`() {
        val armed = t("00:00").toEpochMilli()
        assertTrue(Rings.canStartRing(OccurrenceState(armed), date))
        assertFalse(Rings.canStartRing(OccurrenceState(armed, lastHandledDate = date), date))
        assertFalse(Rings.canStartRing(OccurrenceState(armed, lastHandledDate = date.plusDays(1)), date))
        val ringing = OccurrenceState(armed, active = ActiveOccurrence(date, OccurrencePhase.RINGING))
        // The deadline alarm firing during a smart ring is a no-op.
        assertFalse(Rings.canStartRing(ringing, date))
        val snoozed = OccurrenceState(armed, active = ActiveOccurrence(date, OccurrencePhase.SNOOZED, t("07:05").toEpochMilli()))
        assertTrue(Rings.canStartRing(snoozed, date))
        val tracking = OccurrenceState(armed, active = ActiveOccurrence(date, OccurrencePhase.TRACKING))
        assertTrue(Rings.canStartRing(tracking, date))
    }

    @Test
    fun `late detector decisions are dropped`() {
        assertTrue(Rings.acceptsDetectorAction(deadline.minusMillis(1), deadline, OccurrencePhase.TRACKING))
        assertFalse(Rings.acceptsDetectorAction(deadline, deadline, OccurrencePhase.TRACKING))
        assertFalse(Rings.acceptsDetectorAction(t("06:50"), deadline, OccurrencePhase.RINGING))
        assertFalse(Rings.acceptsDetectorAction(t("06:50"), deadline, null))
    }
}
