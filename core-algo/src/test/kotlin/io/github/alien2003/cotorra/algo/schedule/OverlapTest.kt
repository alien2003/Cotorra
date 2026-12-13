package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.WakeMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

class OverlapTest {
    private val plannedAt = Instant.parse("2026-12-13T20:00:00Z")
    private val date = LocalDate.parse("2026-12-14")

    private fun t(hhmm: String): Instant = Instant.parse("2026-12-14T$hhmm:00Z")

    private fun occurrence(
        id: String,
        deadline: String,
        method: WakeMethod = WakeMethod.LIGHT_SLEEP,
        window: Int = 30,
        createdAt: Long = 0L,
    ): Occurrence {
        val alarm = ScheduleFixtures.alarm(id, 0, 0, method = method, windowMinutes = window, createdAt = createdAt)
        return Schedule.occurrence(alarm, date, t(deadline), plannedAt)
    }

    @Test
    fun `occurrences sort by deadline, createdAt, id and equal deadlines merge`() {
        val a = occurrence("a", "07:00", createdAt = 5)
        val b = occurrence("b", "07:00", createdAt = 1)
        val c = occurrence("c", "06:45")
        val d = occurrence("d", "07:00", createdAt = 1)
        val groups = Overlap.deadlineGroups(listOf(a, b, c, d))
        assertEquals(listOf(DeadlineGroup(t("06:45"), listOf(c)), DeadlineGroup(t("07:00"), listOf(b, d, a))), groups)
    }

    @Test
    fun `one tracking session starts at the earliest tracking start`() {
        val early = occurrence("a", "06:30", window = 45)
        val late = occurrence("b", "07:00")
        val exact = occurrence("c", "05:00", method = WakeMethod.EXACT)
        assertEquals(t("05:00"), Overlap.sessionTrackingStart(listOf(late, early, exact)))
        assertNull(Overlap.sessionTrackingStart(listOf(exact)))
    }

    @Test
    fun `occurrences inside their window while another rings behave as EXACT`() {
        // b: window 06:30-07:00. a rings from 06:40.
        val b = occurrence("b", "07:00")
        assertTrue(Overlap.behavesAsExact(b, t("06:40"), null))
        // Dismissed at 06:45 while b was already in its window: b stays EXACT.
        assertTrue(Overlap.behavesAsExact(b, t("06:40"), t("06:45")))
        // b's window starts after the dismiss at 06:20: tracked normally.
        assertFalse(Overlap.behavesAsExact(b, t("06:10"), t("06:20")))
        // b enters its window (06:30) while a is snoozed (06:10 .. 06:35): EXACT.
        assertTrue(Overlap.behavesAsExact(b, t("06:10"), t("06:35")))
        // b's deadline was before the other ring: not affected.
        assertFalse(Overlap.behavesAsExact(b, t("07:05"), null))
    }

    @Test
    fun `a deadline inside a ring joins it`() {
        val b = occurrence("b", "07:00")
        assertTrue(Overlap.joinsRing(b, t("06:55"), null))
        assertTrue(Overlap.joinsRing(b, t("06:55"), t("07:05")))
        assertFalse(Overlap.joinsRing(b, t("06:40"), t("06:50")))
        assertFalse(Overlap.joinsRing(b, t("07:01"), null))
    }

    @Test
    fun `the earliest deadline owns the gentle pulses`() {
        val light = occurrence("a", "06:30")
        val gentleLate = occurrence("b", "07:15", method = WakeMethod.GENTLE)
        val bothEarly = occurrence("c", "07:00", method = WakeMethod.BOTH)
        assertEquals(bothEarly, Overlap.gentleOwner(listOf(light, gentleLate, bothEarly)))
        assertEquals(gentleLate, Overlap.gentleOwner(listOf(light, gentleLate)))
        assertNull(Overlap.gentleOwner(listOf(light)))
    }
}
