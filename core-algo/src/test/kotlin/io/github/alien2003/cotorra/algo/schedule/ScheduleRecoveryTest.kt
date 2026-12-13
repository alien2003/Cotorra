package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.MADRID
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.SEEDS
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.alarm
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.at
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.state
import io.github.alien2003.cotorra.data.ActiveOccurrence
import io.github.alien2003.cotorra.data.Alarm
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.OccurrenceState
import io.github.alien2003.cotorra.data.Settings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Random

/** Recovery after reboots, dead rings, snoozes, re-arming and corrupt state (ADR 0005, sections 2.4, 3.2, 5, 6.1, 6.3). */
class ScheduleRecoveryTest {
    private val tokyo: ZoneId = ZoneId.of("Asia/Tokyo")
    private val day: LocalDate = LocalDate.parse("2026-12-14")
    private val armed: Instant = at("2026-12-13T22:00", MADRID)

    private fun next(
        alarm: Alarm,
        state: OccurrenceState,
        now: Instant,
        zone: ZoneId = MADRID,
        reason: RecomputeReason = RecomputeReason.BOOT,
    ): ScheduleResult = Schedule.next(listOf(alarm), mapOf(alarm.id to state), now, zone, reason, strict = true)

    private fun ringing(started: Instant): OccurrenceState = state(armed).copy(active = Rings.afterRingStart(null, day, started))

    @Test
    fun `a ring killed before the deadline - the deadline is registered again and rings`() {
        val daily = alarm("d", 7, 0)
        val settings = Settings(ringTimeoutMinutes = 30)
        val smart = ringing(at("2026-12-14T06:40", MADRID))
        val result = next(daily, smart, at("2026-12-14T06:45", MADRID))
        assertEquals(at("2026-12-14T07:00", MADRID), result.upcoming.single().deadline)
        val after = result.states.getValue("d")
        assertNull(after.active?.ringStartedAt, "the dead ring no longer blocks a ring entry point")
        assertTrue(Rings.canStartRing(after, day, at("2026-12-14T07:00", MADRID), settings))
    }

    @Test
    fun `a ring past its deadline killed by a reboot - late ring within 60 min, missed after`() {
        val daily = alarm("d", 7, 0)
        val settings = Settings(ringTimeoutMinutes = 30)
        val state = ringing(at("2026-12-14T07:00", MADRID))
        val late = next(daily, state, at("2026-12-14T07:20", MADRID))
        assertEquals(listOf(day), late.lateRings.map { it.date })
        assertTrue(late.activeRings.isEmpty())
        // The late ring goes through the entry point, which must not wait on the dead ring (timeout 30 min not reached).
        assertTrue(Rings.canStartRing(late.states.getValue("d"), day, at("2026-12-14T07:20", MADRID), settings))
        val missed = next(daily, state, at("2026-12-14T08:30", MADRID))
        assertEquals(listOf(day), missed.missed.map { it.date })
        assertEquals(day, missed.states.getValue("d").lastHandledDate)
        assertNull(missed.states.getValue("d").active)
    }

    @Test
    fun `a snooze end is part of the result and rings again after a reboot`() {
        val daily = alarm("d", 7, 0)
        val snoozeEnd = at("2026-12-14T07:15", MADRID)
        val snoozed = state(armed).copy(active = ActiveOccurrence(day, OccurrencePhase.SNOOZED, snoozeEnd.toEpochMilli(), 1))
        val result = next(daily, snoozed, at("2026-12-14T07:05", MADRID))
        assertEquals(listOf(day), result.activeRings.map { it.date })
        assertEquals(listOf(snoozeEnd), result.snoozeRings.map { it.at })
        // A snooze end more than 60 min past is overdue like a deadline: missed, not stuck in SNOOZED.
        val stale = next(daily, snoozed, at("2026-12-14T08:30", MADRID))
        assertEquals(listOf(day), stale.missed.map { it.date })
        assertTrue(stale.snoozeRings.isEmpty() && stale.activeRings.isEmpty())
        assertEquals(day, stale.states.getValue("d").lastHandledDate)
    }

    @Test
    fun `a manual snooze before the deadline replaces the deadline alarm, an auto-snooze does not`() {
        val daily = alarm("d", 7, 0)
        val settings = Settings(snoozeMinutes = 15)
        val ring = Rings.afterRingStart(null, day, at("2026-12-14T06:50", MADRID))
        val manual = state(armed).copy(active = Rings.afterManualSnooze(ring, at("2026-12-14T06:55", MADRID), settings))
        val now = at("2026-12-14T06:56", MADRID)
        val result = next(daily, manual, now, reason = RecomputeReason.OCCURRENCE_HANDLED)
        assertTrue(result.upcoming.isEmpty() && result.deadlineGroups.isEmpty())
        assertEquals(listOf(at("2026-12-14T07:10", MADRID)), result.snoozeRings.map { it.at })
        val autoResult = RingTimeoutResult.AutoSnooze(at("2026-12-14T07:00", MADRID), 0)
        val auto = state(armed).copy(active = Rings.afterAutoSnooze(ring, autoResult))
        val kept = next(daily, auto, now, reason = RecomputeReason.OCCURRENCE_HANDLED)
        assertEquals(at("2026-12-14T07:00", MADRID), kept.upcoming.single().deadline)
        assertEquals(listOf(at("2026-12-14T07:00", MADRID)), kept.snoozeRings.map { it.at })
    }

    @Test
    fun `a once-alarm re-enabled on the day it was dismissed rings at its new time`() {
        val dismissedAt = at("2026-12-14T07:00", MADRID)
        val handled = state(armed, day)
        val now = dismissedAt.plusSeconds(5 * 60)
        val pinned = Schedule.pinnedOnceDate(7, 30, now, MADRID)
        assertEquals(day, pinned)
        val once = alarm("o", 7, 30, repeatDays = emptyList(), onceDate = pinned)
        // Without re-arming the handled date blocks it (the defect); with rearm it is a candidate again.
        val rearmed = Schedule.rearm(once, handled, now, MADRID)
        assertEquals(now.toEpochMilli(), rearmed.armedSince)
        val result = next(once, rearmed, now, reason = RecomputeReason.EDIT)
        assertEquals(at("2026-12-14T07:30", MADRID), result.upcoming.single().deadline)
        assertTrue(result.disableOnceAlarms.isEmpty())
        // A date whose deadline has passed stays handled.
        val early = Schedule.rearm(once.copy(hour = 6, onceDate = day.plusDays(1)), handled, now, MADRID)
        assertEquals(day, early.lastHandledDate)
    }

    @Test
    fun `rearm - every once-alarm pinned at now has its candidate`() {
        for (seed in 0 until SEEDS) {
            val random = Random(seed.toLong())
            val scenario = ScheduleFixtures.scenario(random)
            val zone = scenario.zone
            val now = scenario.now
            val hour = random.nextInt(24)
            val minute = random.nextInt(60)
            val pinned = Schedule.pinnedOnceDate(hour, minute, now, zone)
            val once = scenario.alarm.copy(hour = hour, minute = minute, repeatDays = emptyList(), onceDate = pinned, skipDate = null)
            val handled = scenario.state.copy(lastHandledDate = pinned.plusDays(random.nextLong(-2, 3)))
            val rearmed = Schedule.rearm(once, handled, now, zone)
            val candidate = Schedule.candidate(once, rearmed, zone, now)
            assertNotNull(candidate, "seed $seed")
            assertTrue(requireNotNull(candidate).deadline.isAfter(now), "seed $seed")
            assertEquals(rearmed, Schedule.rearm(once, rearmed, now, zone), "seed $seed: rearm is idempotent")
        }
    }

    @Test
    fun `an enabled once-alarm whose pinned deadline fell before armedSince after a zone change is missed and disabled`() {
        val setAt = at("2026-12-14T06:30", MADRID)
        val once = alarm("o", 7, 0, repeatDays = emptyList(), onceDate = Schedule.pinnedOnceDate(7, 0, setAt, MADRID))
        assertEquals(day, once.onceDate)
        val now = setAt.plusSeconds(5 * 60)
        val result = next(once, state(setAt), now, tokyo, RecomputeReason.TIMEZONE_CHANGED)
        assertEquals(listOf("o"), result.disableOnceAlarms)
        assertEquals(at("2026-12-14T07:00", tokyo), result.missed.single().deadline)
        assertTrue(result.upcoming.isEmpty() && result.lateRings.isEmpty())
        assertEquals(day, result.states.getValue("o").lastHandledDate)
    }

    @Test
    fun `an enabled once-alarm whose pinned date is already handled is disabled without notice`() {
        val once = alarm("o", 7, 0, repeatDays = emptyList(), onceDate = day)
        val result = next(once, state(armed, day), at("2026-12-14T07:01", MADRID), reason = RecomputeReason.OCCURRENCE_HANDLED)
        assertEquals(listOf("o"), result.disableOnceAlarms)
        assertTrue(result.missed.isEmpty() && result.issues.isEmpty() && result.upcoming.isEmpty())
    }

    @Test
    fun `production mode - a corrupt state of one alarm never stops the others`() {
        val now = at("2026-12-13T22:00", MADRID)
        val broken = alarm("x", 7, 0)
        val good = alarm("g", 8, 0)
        val corrupt = state(now, LocalDate.MAX)
        val states = mapOf("x" to corrupt, "g" to state(now))
        val result = Schedule.next(listOf(broken, good), states, now, MADRID, RecomputeReason.APP_START)
        assertEquals(listOf("g"), result.upcoming.map { it.alarmId })
        assertEquals(listOf(ScheduleIssue(ScheduleIssueKind.UNSCHEDULABLE, "x", 7, 0)), result.issues)
        assertEquals(corrupt, result.states.getValue("x"))
        assertTrue(Duration.between(now, result.upcoming.single().deadline) > Duration.ZERO)
    }
}
