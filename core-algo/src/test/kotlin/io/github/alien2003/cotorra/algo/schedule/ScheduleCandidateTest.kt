package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.APIA
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.MADRID
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.NEW_YORK
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.alarm
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.at
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.state
import io.github.alien2003.cotorra.data.ActiveOccurrence
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.WakeMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate

class ScheduleCandidateTest {
    private val weekdays = listOf(1, 2, 3, 4, 5)

    private fun date(text: String): LocalDate = LocalDate.parse(text)

    @Test
    fun `day of week is the deadline's local date - Monday 00-10 tracks from Sunday 22-55`() {
        val armed = at("2026-12-13T12:00", MADRID) // Sunday
        val monday = alarm("m", 0, 10, repeatDays = listOf(DayOfWeek.MONDAY.value), method = WakeMethod.LIGHT_SLEEP)
        val occurrence = requireNotNull(Schedule.candidate(monday, state(armed), MADRID, armed))
        assertEquals(date("2026-12-14"), occurrence.date)
        assertEquals(at("2026-12-14T00:10", MADRID), occurrence.deadline)
        assertEquals(at("2026-12-13T23:40", MADRID), occurrence.windowStart)
        assertEquals(at("2026-12-13T22:55", MADRID), occurrence.trackingStart)
        assertEquals(TrackingPlan.FULL, occurrence.plan)
    }

    @Test
    fun `weekday alarm armed on Friday evening rings on Monday`() {
        val armed = at("2026-12-11T20:00", MADRID) // Friday
        val occurrence = Schedule.candidate(alarm("w", 7, 0, repeatDays = weekdays), state(armed), MADRID, armed)
        assertEquals(at("2026-12-14T07:00", MADRID), occurrence?.deadline)
    }

    @Test
    fun `armed before today's time rings today, after it rings tomorrow`() {
        val daily = alarm("d", 7, 0)
        val early = at("2026-12-14T06:00", MADRID)
        assertEquals(date("2026-12-14"), Schedule.candidate(daily, state(early), MADRID, early)?.date)
        val exactlyAt = at("2026-12-14T07:00", MADRID)
        assertEquals(date("2026-12-15"), Schedule.candidate(daily, state(exactlyAt), MADRID, exactlyAt)?.date)
    }

    @Test
    fun `handled dates and the skip date are never candidates`() {
        val armed = at("2026-12-13T12:00", MADRID)
        val daily = alarm("d", 7, 0)
        assertEquals(date("2026-12-16"), Schedule.candidate(daily, state(armed, date("2026-12-15")), MADRID, armed)?.date)
        val skipping = daily.copy(skipDate = date("2026-12-14"))
        assertEquals(date("2026-12-15"), Schedule.candidate(skipping, state(armed), MADRID, armed)?.date)
    }

    @Test
    fun `EXACT occurrence has window and tracking start at the deadline`() {
        val armed = at("2026-12-13T12:00", MADRID)
        val occurrence = requireNotNull(Schedule.candidate(alarm("e", 7, 0), state(armed), MADRID, armed))
        assertEquals(occurrence.deadline, occurrence.windowStart)
        assertEquals(occurrence.deadline, occurrence.trackingStart)
        assertEquals(TrackingPlan.NONE, occurrence.plan)
        assertNull(occurrence.trackingAlarmAt(armed))
        assertNull(occurrence.gentleAlarmAt)
    }

    @Test
    fun `once-alarm is pinned to the first deadline after now and rings only on that date`() {
        val now = at("2026-12-14T08:00", MADRID)
        val pinned = Schedule.pinnedOnceDate(7, 0, now, MADRID)
        assertEquals(date("2026-12-15"), pinned)
        assertEquals(date("2026-12-14"), Schedule.pinnedOnceDate(9, 0, now, MADRID))
        val once = alarm("o", 7, 0, repeatDays = emptyList(), onceDate = pinned)
        assertEquals(at("2026-12-15T07:00", MADRID), Schedule.candidate(once, state(now), MADRID, now)?.deadline)
        assertNull(Schedule.candidate(once, state(now, pinned), MADRID, now))
        assertNull(Schedule.candidate(once.copy(enabled = false, onceDate = null), state(now), MADRID, now))
        assertNull(Schedule.candidate(once.copy(deleted = true), state(now), MADRID, now))
    }

    @Test
    fun `alarm set at 01-20 second offset for 01-30 rings at the later 01-30, once`() {
        // America/New_York 2026-11-01: 01:00-02:00 occurs twice. 01:20 EST (second pass) = 06:20Z.
        val armed = Instant.parse("2026-11-01T06:20:00Z")
        val pinned = Schedule.pinnedOnceDate(1, 30, armed, NEW_YORK)
        assertEquals(date("2026-11-01"), pinned)
        val once = alarm("o", 1, 30, repeatDays = emptyList(), onceDate = pinned)
        assertEquals(Instant.parse("2026-11-01T06:30:00Z"), Schedule.candidate(once, state(armed), NEW_YORK, armed)?.deadline)
        val daily = alarm("d", 1, 30)
        val first = requireNotNull(Schedule.candidate(daily, state(armed), NEW_YORK, armed))
        assertEquals(Instant.parse("2026-11-01T06:30:00Z"), first.deadline)
        // After it is handled the next occurrence is the next date; 01:30 never rings twice on 2026-11-01.
        val second = Schedule.candidate(daily, state(armed, first.date), NEW_YORK, armed)
        assertEquals(date("2026-11-02"), second?.date)
    }

    @Test
    fun `Apia skipped day - no ring at 2011-12-31 00-00, the 31st rings at 07-00`() {
        val armed = at("2011-12-29T08:00", APIA)
        val daily = alarm("d", 7, 0)
        val first = requireNotNull(Schedule.candidate(daily, state(armed), APIA, armed))
        assertEquals(date("2011-12-31"), first.date)
        assertEquals(at("2011-12-31T07:00", APIA), first.deadline)
        // A once-alarm pinned to the skipped date moves to the next date.
        val once = alarm("o", 7, 0, repeatDays = emptyList(), onceDate = date("2011-12-30"))
        assertEquals(at("2011-12-31T07:00", APIA), Schedule.candidate(once, state(armed), APIA, armed)?.deadline)
        assertEquals(date("2011-12-31"), Schedule.pinnedOnceDate(7, 0, armed, APIA))
    }

    @Test
    fun `search overrun throws in strict mode`() {
        val armed = at("2026-12-13T12:00", MADRID)
        // Invalid repeat day 8 never matches: a defect, the search overruns.
        val broken = alarm("x", 7, 0, repeatDays = listOf(8))
        assertThrows(ScheduleSearchOverrunException::class.java) { Schedule.candidate(broken, state(armed), MADRID, armed) }
    }

    @Test
    fun `skip once - next candidate, or the active occurrence, and undo before the deadline`() {
        val armed = at("2026-12-13T12:00", MADRID)
        val daily = alarm("d", 7, 0)
        val action = requireNotNull(Schedule.skip(daily, state(armed), MADRID))
        assertEquals(date("2026-12-14"), action.date)
        assertEquals(date("2026-12-14"), action.state.lastHandledDate)
        assertNull(action.previousLastHandledDate)
        val skipped = daily.copy(skipDate = action.date)
        assertEquals(date("2026-12-15"), Schedule.candidate(skipped, action.state, MADRID, armed)?.date)
        // Undo before the deadline restores the previous value; after it, no undo.
        val undone = Schedule.undoSkip(skipped, action.state, at("2026-12-14T06:59", MADRID), MADRID, action)
        assertEquals(state(armed), undone)
        assertNull(Schedule.undoSkip(skipped, action.state, at("2026-12-14T07:00", MADRID), MADRID, action))
        // Without the action the day before skipDate is restored.
        val fallback = Schedule.undoSkip(skipped, action.state, at("2026-12-14T06:00", MADRID), MADRID)
        assertEquals(date("2026-12-13"), fallback?.lastHandledDate)
        // While an occurrence is active, that one is skipped.
        val active = state(armed).copy(active = ActiveOccurrence(date("2026-12-14"), OccurrencePhase.TRACKING))
        val activeSkip = requireNotNull(Schedule.skip(daily, active, MADRID))
        assertEquals(date("2026-12-14"), activeSkip.date)
        assertNull(activeSkip.state.active)
        // Once-alarms have no skip.
        assertNull(Schedule.skip(alarm("o", 7, 0, repeatDays = emptyList(), onceDate = date("2026-12-14")), state(armed), MADRID))
    }

    @Test
    fun `skip date is stale once its deadline has passed`() {
        val skipped = alarm("d", 7, 0).copy(skipDate = date("2026-12-14"))
        assertEquals(false, Schedule.isSkipStale(skipped, at("2026-12-14T06:59", MADRID), MADRID))
        assertEquals(true, Schedule.isSkipStale(skipped, at("2026-12-14T07:00", MADRID), MADRID))
        assertEquals(false, Schedule.isSkipStale(alarm("d", 7, 0), at("2026-12-14T07:00", MADRID), MADRID))
    }
}
