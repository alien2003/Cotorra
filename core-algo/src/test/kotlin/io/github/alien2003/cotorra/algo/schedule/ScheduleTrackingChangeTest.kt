package io.github.alien2003.cotorra.algo.schedule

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
import java.time.ZoneId

/** Edits during tracking (ADR 0005, section 5) and clock / zone changes of an active occurrence (section 6.3). */
class ScheduleTrackingChangeTest {
    private val saved = at("2026-12-13T22:00", MADRID)
    private val light = alarm("l", 7, 0, method = WakeMethod.LIGHT_SLEEP, windowMinutes = 30)
    private val planned: Occurrence =
        Schedule
            .next(listOf(light), mapOf("l" to state(saved)), saved, MADRID, RecomputeReason.EDIT)
            .upcoming
            .single()
    private val tracking: OccurrenceState =
        state(saved).copy(active = ActiveOccurrence(planned.date, OccurrencePhase.TRACKING))

    private fun recompute(
        alarm: Alarm,
        now: Instant,
        reason: RecomputeReason,
        zone: ZoneId = MADRID,
        state: OccurrenceState = tracking,
    ): ScheduleResult {
        val previous = mapOf(alarm.id to planned)
        return Schedule.next(listOf(alarm), mapOf(alarm.id to state), now, zone, reason, previous, strict = true)
    }

    @Test
    fun `sound edit during tracking changes nothing`() {
        val now = at("2026-12-14T06:10", MADRID)
        val result = recompute(light.copy(sound = true), now, RecomputeReason.EDIT)
        assertTrue(result.trackingChanges.isEmpty())
        assertEquals(planned, result.upcoming.single())
    }

    @Test
    fun `method edit during tracking keeps the deadline and re-plans with L = deadline - now`() {
        val now = at("2026-12-14T06:10", MADRID)
        val result = recompute(light.copy(method = WakeMethod.BOTH), now, RecomputeReason.EDIT)
        val change = result.trackingChanges.single()
        assertEquals(TrackingChangeKind.RESCHEDULE, change.kind)
        val replanned = requireNotNull(change.occurrence)
        assertEquals(planned.deadline, replanned.deadline)
        // L = 50 min, W = 30: SHORT_CALIBRATION.
        assertEquals(TrackingPlan.SHORT_CALIBRATION, replanned.plan)
        assertEquals(WakeMethod.BOTH, replanned.effectiveMethod)
    }

    @Test
    fun `time edit during tracking re-arms and replaces the deadline`() {
        val now = at("2026-12-14T06:10", MADRID)
        val edited = light.copy(minute = 30)
        val rearmed = Schedule.rearm(edited, tracking, now, MADRID)
        assertEquals(tracking.active, rearmed.active)
        val result = recompute(edited, now, RecomputeReason.EDIT, state = rearmed)
        val change = result.trackingChanges.single()
        assertEquals(TrackingChangeKind.RESCHEDULE, change.kind)
        assertEquals(at("2026-12-14T07:30", MADRID), change.occurrence?.deadline)
    }

    @Test
    fun `zone change during tracking with the new tracking start ahead restarts tracking`() {
        // Madrid -> Lisbon: 07:00 local is one hour later in real time; now (05:50 Madrid) is before the new tracking start.
        val now = at("2026-12-14T05:50", MADRID)
        val result = recompute(light, now, RecomputeReason.TIMEZONE_CHANGED, ZoneId.of("Europe/Lisbon"))
        val change = result.trackingChanges.single()
        assertEquals(TrackingChangeKind.RESCHEDULE, change.kind)
        assertEquals(planned.deadline.plusSeconds(3600), change.occurrence?.deadline)
        assertEquals(planned.date, change.occurrence?.date)
    }

    @Test
    fun `zone change during tracking with the new tracking start passed continues tracking`() {
        val now = at("2026-12-14T06:50", MADRID)
        val result = recompute(light, now, RecomputeReason.TIMEZONE_CHANGED, ZoneId.of("Europe/Lisbon"))
        val change = result.trackingChanges.single()
        assertEquals(TrackingChangeKind.MOVE, change.kind)
        assertEquals(planned, change.previous)
        // L = 70 min after the move, W = 30: the moved occurrence is re-planned as SHORT_CALIBRATION.
        assertEquals(TrackingPlan.SHORT_CALIBRATION, change.occurrence?.plan)
    }

    @Test
    fun `zone change that makes the active occurrence overdue ends it through the overdue rules`() {
        // Madrid -> Helsinki: 07:00 local is one hour earlier; now 06:30 Madrid = 07:30 Helsinki.
        val now = at("2026-12-14T06:30", MADRID)
        val result = recompute(light, now, RecomputeReason.TIMEZONE_CHANGED, ZoneId.of("Europe/Helsinki"))
        assertEquals(planned.date, result.lateRings.single().date)
        assertTrue(result.trackingChanges.isEmpty())
        assertNull(result.upcoming.firstOrNull())
    }
}
