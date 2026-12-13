package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.APIA
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.SEEDS
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.allowed
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.scenario
import io.github.alien2003.cotorra.data.Alarm
import io.github.alien2003.cotorra.data.OccurrenceState
import io.github.alien2003.cotorra.data.WakeMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Random

/** Property tests of ADR 0005 section 8, invariants 1-12 and 19 (200 seeds each, seeded java.util.Random). */
class ScheduleInvariantsTest {
    private fun forEachScenario(check: (seed: Int, scenario: Scenario) -> Unit) {
        for (seed in 0 until SEEDS) check(seed, scenario(Random(seed.toLong())))
    }

    private fun candidateOf(scenario: Scenario): Occurrence? =
        Schedule.candidate(scenario.alarm, scenario.state, scenario.zone, scenario.now)

    private fun next(
        scenario: Scenario,
        alarm: Alarm = scenario.alarm,
        state: OccurrenceState = scenario.state,
        now: Instant = scenario.now,
        zone: ZoneId = scenario.zone,
    ): ScheduleResult = Schedule.next(listOf(alarm), mapOf(alarm.id to state), now, zone, RecomputeReason.APP_START, strict = true)

    /** Invariants 2 and 12: local time `hour:minute`, or the transition instant of a gap of at most 3 h. */
    private fun assertWallClock(
        occurrence: Occurrence,
        alarm: Alarm,
        zone: ZoneId,
        message: String,
    ) {
        val requested = LocalDateTime.of(occurrence.date, LocalTime.of(alarm.hour, alarm.minute))
        if (zone.rules.getValidOffsets(requested).isEmpty()) {
            val transition = requireNotNull(zone.rules.getTransition(requested)) { message }
            assertTrue(transition.duration <= Deadlines.MAX_GAP, "$message: gap longer than 3 h")
            assertEquals(transition.instant, occurrence.deadline, message)
        } else {
            assertEquals(requested, occurrence.deadline.atZone(zone).toLocalDateTime(), message)
        }
    }

    @Test
    fun `1 future - an upcoming candidate is after now and armedSince`() {
        forEachScenario { seed, scenario ->
            val result = next(scenario)
            val state = result.states.getValue(scenario.alarm.id)
            result.upcoming.forEach {
                assertTrue(it.deadline.isAfter(scenario.now), "seed $seed")
                assertTrue(it.deadline.isAfter(Instant.ofEpochMilli(state.armedSince)), "seed $seed")
            }
        }
    }

    @Test
    fun `2 wall clock - deadline has the local time or is the transition of a short gap`() {
        forEachScenario { seed, scenario ->
            candidateOf(scenario)?.let { assertWallClock(it, scenario.alarm, scenario.zone, "seed $seed") }
        }
        var gaps = 0
        for (seed in 0 until SEEDS) {
            val scenario = ScheduleFixtures.transitionScenario(Random(seed.toLong()), gap = true)
            val occurrence = candidateOf(scenario) ?: continue
            assertWallClock(occurrence, scenario.alarm, scenario.zone, "gap seed $seed")
            val requested = LocalDateTime.of(occurrence.date, LocalTime.of(scenario.alarm.hour, scenario.alarm.minute))
            if (scenario.zone.rules
                    .getValidOffsets(requested)
                    .isEmpty()
            ) {
                gaps++
            }
        }
        assertTrue(gaps > 0, "the generator must produce gap cases")
    }

    @Test
    fun `3 overlap - earlier instant unless armed in the second pass, never both`() {
        var overlaps = 0
        for (seed in 0 until SEEDS) {
            val random = Random(seed.toLong())
            val general = scenario(random)
            val targeted = ScheduleFixtures.transitionScenario(random, gap = false)
            if (checkOverlap(general, "seed $seed")) overlaps++
            if (checkOverlap(targeted, "overlap seed $seed")) overlaps++
        }
        assertTrue(overlaps > 0, "the generator must produce overlap cases")
    }

    /** Checks invariant 3 on [scenario]; true if its candidate's local time was ambiguous. */
    private fun checkOverlap(
        scenario: Scenario,
        message: String,
    ): Boolean {
        val occurrence = candidateOf(scenario)
        val requested = occurrence?.let { LocalDateTime.of(it.date, LocalTime.of(scenario.alarm.hour, scenario.alarm.minute)) }
        val instants =
            requested
                ?.let { local ->
                    scenario.zone.rules
                        .getValidOffsets(local)
                        .map { local.toInstant(it) }
                }.orEmpty()
        if (occurrence != null && instants.size == 2) {
            val earlier = instants.min()
            val later = instants.max()
            val armed = scenario.armedSince
            val expected = if (!earlier.isAfter(armed) && later.isAfter(armed)) later else earlier
            assertEquals(expected, occurrence.deadline, message)
            // Never both: after handling this date the next candidate is a later date.
            val following = Schedule.candidate(scenario.alarm, scenario.state.handled(occurrence.date), scenario.zone, scenario.now)
            following?.let { assertTrue(it.date.isAfter(occurrence.date), message) }
        }
        return occurrence != null && instants.size == 2
    }

    @Test
    fun `4 repeat - the deadline's local day is allowed, a once-alarm uses its pinned date`() {
        forEachScenario { seed, scenario ->
            val occurrence = candidateOf(scenario) ?: return@forEachScenario
            val alarm = scenario.alarm
            assertEquals(occurrence.date, occurrence.deadline.atZone(scenario.zone).toLocalDate(), "seed $seed")
            if (alarm.isOnce) {
                val pinned = requireNotNull(alarm.onceDate)
                val moved = Deadlines.deadlineInstant(pinned, alarm.hour, alarm.minute, scenario.zone) == null
                assertTrue(occurrence.date == pinned || (moved && occurrence.date.isAfter(pinned)), "seed $seed")
            } else {
                assertTrue(occurrence.date.dayOfWeek.value in alarm.repeatDays, "seed $seed")
            }
        }
    }

    @Test
    fun `5 minimality - no allowed unhandled date has an earlier deadline after armedSince`() {
        forEachScenario { seed, scenario ->
            val occurrence = candidateOf(scenario) ?: return@forEachScenario
            val alarm = scenario.alarm
            val last = scenario.state.lastHandledDate
            var date = Schedule.searchStart(scenario.state, scenario.zone).minusDays(2)
            while (date.isBefore(occurrence.date)) {
                val eligible = allowed(alarm, date) && (last == null || date.isAfter(last)) && date != alarm.skipDate
                val deadline = Deadlines.deadlineInstant(date, alarm.hour, alarm.minute, scenario.zone, scenario.armedSince)
                if (eligible && deadline != null) {
                    val between = deadline.isAfter(scenario.armedSince) && deadline.isBefore(occurrence.deadline)
                    assertFalse(between, "seed $seed: $date")
                }
                date = date.plusDays(1)
            }
        }
    }

    @Test
    fun `6 bound - a repeating candidate lies within 8 local days of s (9 in Apia)`() {
        forEachScenario { seed, scenario ->
            val alarm = scenario.alarm.copy(skipDate = null)
            if (alarm.isOnce) return@forEachScenario
            val occurrence = requireNotNull(Schedule.candidate(alarm, scenario.state, scenario.zone, scenario.now)) { "seed $seed" }
            val start = Schedule.searchStart(scenario.state, scenario.zone)
            val bound = if (scenario.zone == APIA) 9L else 8L
            assertTrue(ChronoUnit.DAYS.between(start, occurrence.date) <= bound, "seed $seed")
        }
    }

    @Test
    fun `7 window - full window and calibration as durations`() {
        forEachScenario { seed, scenario ->
            val occurrence = candidateOf(scenario) ?: return@forEachScenario
            if (scenario.alarm.method == WakeMethod.EXACT) {
                assertEquals(occurrence.deadline, occurrence.windowStart, "seed $seed")
                assertEquals(occurrence.deadline, occurrence.trackingStart, "seed $seed")
            } else {
                assertEquals(Duration.ofMinutes(scenario.alarm.windowMinutes.toLong()), occurrence.window, "seed $seed")
                assertEquals(Duration.ofMinutes(45), Duration.between(occurrence.trackingStart, occurrence.windowStart), "seed $seed")
                assertTrue(occurrence.trackingStart.isBefore(occurrence.windowStart), "seed $seed")
                assertTrue(occurrence.windowStart.isBefore(occurrence.deadline), "seed $seed")
            }
        }
    }

    @Test
    fun `8 plan - exact at the W + 45 and W + 10 boundaries`() {
        forEachScenario { seed, scenario ->
            val alarm = scenario.alarm
            val occurrence = candidateOf(scenario) ?: return@forEachScenario
            val window = Duration.ofMinutes(alarm.windowMinutes.toLong())
            val fullAt = occurrence.deadline.minus(window).minus(Duration.ofMinutes(45))
            val shortAt = occurrence.deadline.minus(window).minus(Duration.ofMinutes(10))

            fun planAt(plannedAt: Instant) = Schedule.candidate(alarm, scenario.state, scenario.zone, plannedAt)?.plan
            val smart = alarm.method != WakeMethod.EXACT
            assertEquals(if (smart) TrackingPlan.FULL else TrackingPlan.NONE, planAt(fullAt), "seed $seed")
            assertEquals(if (smart) TrackingPlan.SHORT_CALIBRATION else TrackingPlan.NONE, planAt(fullAt.plusMillis(1)), "seed $seed")
            assertEquals(if (smart) TrackingPlan.SHORT_CALIBRATION else TrackingPlan.NONE, planAt(shortAt), "seed $seed")
            assertEquals(TrackingPlan.NONE, planAt(shortAt.plusMillis(1)), "seed $seed")
        }
    }

    @Test
    fun `9 skip - skipping d equals handling d`() {
        forEachScenario { seed, scenario ->
            val alarm = scenario.alarm.copy(skipDate = null)
            if (alarm.isOnce) return@forEachScenario
            val occurrence = requireNotNull(Schedule.candidate(alarm, scenario.state, scenario.zone, scenario.now)) { "seed $seed" }
            val skipped = Schedule.candidate(alarm.copy(skipDate = occurrence.date), scenario.state, scenario.zone, scenario.now)
            val handled = Schedule.candidate(alarm, scenario.state.copy(lastHandledDate = occurrence.date), scenario.zone, scenario.now)
            assertEquals(handled, skipped, "seed $seed")
            val action = requireNotNull(Schedule.skip(alarm, scenario.state, scenario.zone)) { "seed $seed" }
            assertEquals(occurrence.date, action.date, "seed $seed")
            assertEquals(handled, Schedule.candidate(alarm.copy(skipDate = action.date), action.state, scenario.zone, scenario.now))
        }
    }

    @Test
    fun `10 at most once - a handled occurrence never returns under clock and zone changes`() {
        forEachScenario { seed, scenario ->
            val occurrence = candidateOf(scenario) ?: return@forEachScenario
            val random = Random(seed.toLong() + SEEDS)
            var state = scenario.state.handled(occurrence.date)
            var now = scenario.now
            repeat(6) {
                now = now.plus(Duration.ofHours(random.nextLong(-72, 72)))
                val zone = ScheduleFixtures.zone(random)
                state = state.afterClockCheck(now.toEpochMilli())
                val result = next(scenario, state = state, now = now, zone = zone)
                val returned = result.upcoming + result.lateRings + result.missed + result.silentlyMissed + result.activeRings
                assertTrue(returned.none { it.key == occurrence.key }, "seed $seed")
                state = result.states.getValue(scenario.alarm.id)
            }
        }
    }

    @Test
    fun `11 monotonic - deadline independent of now, handling yields a later deadline`() {
        forEachScenario { seed, scenario ->
            val occurrence = candidateOf(scenario) ?: return@forEachScenario
            val other = Schedule.candidate(scenario.alarm, scenario.state, scenario.zone, scenario.now.plus(Duration.ofDays(5)))
            assertEquals(occurrence.deadline, other?.deadline, "seed $seed")
            assertEquals(occurrence.date, other?.date, "seed $seed")
            val following = Schedule.candidate(scenario.alarm, scenario.state.handled(occurrence.date), scenario.zone, scenario.now)
            if (scenario.alarm.isOnce) {
                assertNull(following, "seed $seed")
            } else {
                assertTrue(requireNotNull(following).deadline.isAfter(occurrence.deadline), "seed $seed")
            }
        }
    }

    @Test
    fun `12 zone change - the candidate in the new zone has the wall-clock time there`() {
        forEachScenario { seed, scenario ->
            val newZone = ScheduleFixtures.zone(Random(seed.toLong() + 2 * SEEDS))
            Schedule.candidate(scenario.alarm, scenario.state, newZone, scenario.now)?.let {
                assertWallClock(it, scenario.alarm, newZone, "seed $seed")
            }
        }
    }

    @Test
    fun `19 clock back - the next allowed date after lastHandledDate still rings`() {
        forEachScenario { seed, scenario ->
            val back = scenario.armedSince.minus(Duration.ofDays(2))
            val state = scenario.state.afterClockCheck(back.toEpochMilli())
            assertEquals(back.toEpochMilli(), state.armedSince, "seed $seed")
            val result = next(scenario, state = state, now = back)
            val alarm = scenario.alarm
            val last = state.lastHandledDate
            val expected =
                generateSequence(LocalDate.ofInstant(back, scenario.zone).minusDays(1)) { it.plusDays(1) }
                    .take(Schedule.SEARCH_DAYS)
                    .filter { allowed(alarm, it) }
                    .filter { (last == null || it.isAfter(last)) && it != alarm.skipDate }
                    .firstOrNull { Deadlines.deadlineInstant(it, alarm.hour, alarm.minute, scenario.zone, back)?.isAfter(back) == true }
            val actual = result.upcoming.firstOrNull()
            assertTrue(result.lateRings.isEmpty(), "seed $seed")
            // Nothing rings late. A generated once-alarm pinned to a date whose deadline lies before the moved-back clock
            // (not a real pin, the generator also picks arbitrary dates) is reported missed; nothing else is.
            result.missed.forEach { missed ->
                assertTrue(alarm.isOnce && !missed.deadline.isAfter(back), "seed $seed")
                assertTrue(last == null || missed.date.isAfter(last), "seed $seed")
            }
            actual?.let { assertTrue(last == null || it.date.isAfter(last), "seed $seed") }
            if (alarm.isOnce) {
                actual?.let { assertFalse(it.date.isBefore(requireNotNull(alarm.onceDate)), "seed $seed") }
            } else {
                assertEquals(expected, actual?.date, "seed $seed")
            }
        }
    }
}
