package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.LONDON
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.LOS_ANGELES
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.MADRID
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.alarm
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.at
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.state
import io.github.alien2003.cotorra.data.ActiveOccurrence
import io.github.alien2003.cotorra.data.Alarm
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.OccurrenceState
import io.github.alien2003.cotorra.data.WakeMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class ScheduleNextTest {
    private fun date(text: String): LocalDate = LocalDate.parse(text)

    private fun next(
        alarm: Alarm,
        state: OccurrenceState,
        now: Instant,
        zone: ZoneId,
        reason: RecomputeReason = RecomputeReason.APP_START,
        previous: Map<String, Occurrence> = emptyMap(),
    ): ScheduleResult = Schedule.next(listOf(alarm), mapOf(alarm.id to state), now, zone, reason, previous, strict = true)

    @Test
    fun `upcoming occurrence carries its registrations`() {
        val now = at("2026-12-13T22:00", MADRID)
        val both = alarm("b", 7, 0, method = WakeMethod.BOTH, windowMinutes = 30)
        val result = next(both, state(now), now, MADRID)
        val occurrence = result.upcoming.single()
        assertEquals(at("2026-12-14T07:00", MADRID), occurrence.deadline)
        assertEquals(at("2026-12-14T05:45", MADRID), occurrence.trackingAlarmAt(now))
        assertEquals(at("2026-12-14T06:50", MADRID), occurrence.gentleAlarmAt)
        assertEquals(listOf(DeadlineGroup(occurrence.deadline, listOf(occurrence))), result.deadlineGroups)
        assertTrue(result.lateRings.isEmpty() && result.missed.isEmpty())
    }

    @Test
    fun `saved shortly before the deadline - SHORT_CALIBRATION starts tracking now, NONE does not track`() {
        val light = alarm("l", 7, 0, method = WakeMethod.LIGHT_SLEEP, windowMinutes = 30)
        val shortNow = at("2026-12-14T06:00", MADRID)
        val short = next(light, state(shortNow), shortNow, MADRID).upcoming.single()
        assertEquals(TrackingPlan.SHORT_CALIBRATION, short.plan)
        assertEquals(shortNow, short.trackingAlarmAt(shortNow))
        val noneNow = at("2026-12-14T06:25", MADRID)
        val none = next(light, state(noneNow), noneNow, MADRID).upcoming.single()
        assertEquals(PlanChoice(TrackingPlan.NONE, WakeMethod.EXACT), PlanChoice(none.plan, none.effectiveMethod))
        assertNull(none.trackingAlarmAt(noneNow))
        // The next occurrence of the repeating alarm is normal.
        val after = next(light, state(noneNow, none.date), noneNow, MADRID).upcoming.single()
        assertEquals(TrackingPlan.FULL, after.plan)
    }

    @Test
    fun `plan stays fixed while the occurrence is unchanged`() {
        val light = alarm("l", 7, 0, method = WakeMethod.LIGHT_SLEEP, windowMinutes = 30)
        val saved = at("2026-12-13T22:00", MADRID)
        val planned = next(light, state(saved), saved, MADRID).upcoming.single()
        assertEquals(TrackingPlan.FULL, planned.plan)
        // The tracking alarm is delivered 2 s late: L is now below W + 45, but the plan stays FULL.
        val late = planned.trackingStart.plusSeconds(2)
        val tracking = state(saved).copy(active = ActiveOccurrence(planned.date, OccurrencePhase.TRACKING))
        val result = next(light, tracking, late, MADRID, previous = mapOf(light.id to planned))
        assertEquals(planned, result.upcoming.single())
        assertTrue(result.trackingChanges.isEmpty())
    }

    @Test
    fun `overdue at boot up to 60 min rings now, later is missed`() {
        val daily = alarm("d", 7, 0, method = WakeMethod.LIGHT_SLEEP)
        val armed = at("2026-12-13T22:00", MADRID)
        for (late in listOf("07:01", "07:30", "08:00")) {
            val result = next(daily, state(armed), at("2026-12-14T$late", MADRID), MADRID, RecomputeReason.BOOT)
            val ring = result.lateRings.single()
            assertEquals(date("2026-12-14"), ring.date)
            assertEquals(WakeMethod.EXACT, ring.effectiveMethod)
            assertNull(result.states.getValue("d").lastHandledDate, "a late ring is handled by its dismiss")
            assertTrue(result.upcoming.isEmpty())
        }
        val missed = next(daily, state(armed), at("2026-12-14T08:00", MADRID).plusMillis(1), MADRID, RecomputeReason.BOOT)
        assertEquals(date("2026-12-14"), missed.missed.single().date)
        assertTrue(missed.lateRings.isEmpty())
        assertEquals(date("2026-12-14"), missed.states.getValue("d").lastHandledDate)
        assertEquals(date("2026-12-15"), missed.upcoming.single().date)
    }

    @Test
    fun `manual forward clock jump of 3 h - missed, not rung`() {
        val daily = alarm("d", 7, 0)
        val armed = at("2026-12-13T22:00", MADRID)
        val before = at("2026-12-14T06:30", MADRID)
        assertEquals(date("2026-12-14"), next(daily, state(armed), before, MADRID).upcoming.single().date)
        val jumped = next(daily, state(armed), before.plusSeconds(3 * 3600), MADRID, RecomputeReason.TIME_SET)
        assertEquals(date("2026-12-14"), jumped.missed.single().date)
        assertTrue(jumped.lateRings.isEmpty())
        // A 1-hour jump to 07:30 is a late ring.
        val small = next(daily, state(armed), before.plusSeconds(3600), MADRID, RecomputeReason.TIME_SET)
        assertEquals(date("2026-12-14"), small.lateRings.single().date)
    }

    @Test
    fun `eastward flight Los Angeles to London - the 07-00 occurrence is 6 h past and missed`() {
        val daily = alarm("d", 7, 0)
        val armed = at("2026-12-13T20:00", LOS_ANGELES)
        assertEquals(at("2026-12-14T07:00", LOS_ANGELES), next(daily, state(armed), armed, LOS_ANGELES).upcoming.single().deadline)
        // Landing 13:00 London on 2026-12-14; the zone changed.
        val landed = at("2026-12-14T13:00", LONDON)
        val result = next(daily, state(armed), landed, LONDON, RecomputeReason.TIMEZONE_CHANGED)
        assertEquals(at("2026-12-14T07:00", LONDON), result.missed.single().deadline)
        assertTrue(result.lateRings.isEmpty())
        assertEquals(at("2026-12-15T07:00", LONDON), result.upcoming.single().deadline)
    }

    @Test
    fun `several overdue dates - all handled, one notice or ring per alarm`() {
        val daily = alarm("d", 7, 0)
        val armed = at("2026-12-10T22:00", MADRID)
        val offForDays = next(daily, state(armed), at("2026-12-14T12:00", MADRID), MADRID, RecomputeReason.BOOT)
        assertEquals(date("2026-12-14"), offForDays.missed.single().date)
        assertEquals(listOf("2026-12-11", "2026-12-12", "2026-12-13").map(::date), offForDays.silentlyMissed.map { it.date })
        assertEquals(date("2026-12-14"), offForDays.states.getValue("d").lastHandledDate)
        assertEquals(date("2026-12-15"), offForDays.upcoming.single().date)
        val nearDeadline = next(daily, state(armed), at("2026-12-14T07:20", MADRID), MADRID, RecomputeReason.BOOT)
        assertEquals(date("2026-12-14"), nearDeadline.lateRings.single().date)
        assertTrue(nearDeadline.missed.isEmpty())
        assertEquals(3, nearDeadline.silentlyMissed.size)
        assertEquals(date("2026-12-13"), nearDeadline.states.getValue("d").lastHandledDate)
    }

    @Test
    fun `clock set back after an occurrence was handled - it does not ring again`() {
        val daily = alarm("d", 7, 0)
        val armed = at("2026-12-13T22:00", MADRID)
        val handled = state(armed, date("2026-12-14"))
        val back = at("2026-12-14T05:00", MADRID)
        val result = next(daily, handled.afterClockCheck(back.toEpochMilli()), back, MADRID, RecomputeReason.TIME_SET)
        assertEquals(date("2026-12-15"), result.upcoming.single().date)
    }

    @Test
    fun `an occurrence that is already ringing past its deadline is not rung again`() {
        val daily = alarm("d", 7, 0)
        val armed = at("2026-12-13T22:00", MADRID)
        val ringing = state(armed).copy(active = ActiveOccurrence(date("2026-12-14"), OccurrencePhase.RINGING))
        // Same process (no process start since the ring began): the ring is live.
        val result = next(daily, ringing, at("2026-12-14T07:05", MADRID), MADRID, RecomputeReason.TIME_SET)
        assertEquals(date("2026-12-14"), result.activeRings.single().date)
        assertTrue(result.lateRings.isEmpty() && result.missed.isEmpty() && result.upcoming.isEmpty())
    }

    @Test
    fun `missed once-alarm is disabled, stale skip dates are cleared`() {
        val armed = at("2026-12-13T22:00", MADRID)
        val once = alarm("o", 7, 0, repeatDays = emptyList(), onceDate = date("2026-12-14"))
        val skipped = alarm("s", 7, 0).copy(skipDate = date("2026-12-14"))
        val now = at("2026-12-14T12:00", MADRID)
        val states = mapOf("o" to state(armed), "s" to state(armed, date("2026-12-14")))
        val result = Schedule.next(listOf(once, skipped), states, now, MADRID, RecomputeReason.APP_START, strict = true)
        assertEquals(listOf("o"), result.disableOnceAlarms)
        assertEquals(listOf("s"), result.clearSkipDates)
        assertEquals(listOf("s"), result.upcoming.map { it.alarmId })
    }

    @Test
    fun `equal deadlines merge and order by createdAt then id`() {
        val now = at("2026-12-13T22:00", MADRID)
        val a = alarm("a", 7, 0, createdAt = 3)
        val b = alarm("b", 7, 0, createdAt = 1)
        val c = alarm("c", 6, 30, createdAt = 9)
        val states = listOf(a, b, c).associate { it.id to state(now) }
        val result = Schedule.next(listOf(a, b, c), states, now, MADRID, RecomputeReason.APP_START, strict = true)
        assertEquals(listOf("c", "b", "a"), result.upcoming.map { it.alarmId })
        assertEquals(listOf(listOf("c"), listOf("b", "a")), result.deadlineGroups.map { group -> group.occurrences.map { it.alarmId } })
    }

    @Test
    fun `production mode - an overrun of one alarm never stops the others`() {
        val now = at("2026-12-13T22:00", MADRID)
        val broken = alarm("x", 7, 0, repeatDays = listOf(8))
        val good = alarm("g", 8, 0)
        val states = mapOf("x" to state(now), "g" to state(now))
        val result = Schedule.next(listOf(broken, good), states, now, MADRID, RecomputeReason.APP_START)
        assertEquals(listOf("g"), result.upcoming.map { it.alarmId })
        assertEquals(listOf(ScheduleIssue(ScheduleIssueKind.UNSCHEDULABLE, "x", 7, 0)), result.issues)
    }
}
