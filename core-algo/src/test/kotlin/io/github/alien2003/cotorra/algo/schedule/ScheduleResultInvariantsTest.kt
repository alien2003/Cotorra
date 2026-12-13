package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.SEEDS
import io.github.alien2003.cotorra.data.Alarm
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.OccurrenceState
import io.github.alien2003.cotorra.data.Settings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.Random
import java.util.TimeZone

/** Property tests of ADR 0005 section 8, invariants 13, 14, 15 and 18 (200 seeds each). */
class ScheduleResultInvariantsTest {
    /** Several alarms in one zone, some with equal times, and the result of [Schedule.next] for them. */
    private fun multiAlarmResult(seed: Int): ScheduleResult {
        val random = Random(seed.toLong())
        val base = ScheduleFixtures.scenario(random)
        val alarms = mutableListOf(base.alarm)
        repeat(1 + random.nextInt(5)) {
            val other = ScheduleFixtures.alarm(random, base.zone, base.armedSince)
            alarms += if (random.nextBoolean()) other.copy(hour = base.alarm.hour, minute = base.alarm.minute) else other
        }
        val states: Map<String, OccurrenceState> = alarms.associate { it.id to base.state }
        return Schedule.next(alarms, states, base.now, base.zone, RecomputeReason.APP_START, strict = true)
    }

    @Test
    fun `13 purity - identical under other JVM default zones and locales and across repeated calls`() {
        val originalZone = TimeZone.getDefault()
        val originalLocale = Locale.getDefault()
        val defaults =
            listOf(
                "Pacific/Kiritimati" to Locale.forLanguageTag("th-TH-u-nu-thai"),
                "America/Los_Angeles" to Locale.forLanguageTag("ar-EG"),
                "UTC" to Locale.ROOT,
            )
        try {
            for (seed in 0 until SEEDS) {
                val results =
                    defaults.map { (zone, locale) ->
                        TimeZone.setDefault(TimeZone.getTimeZone(zone))
                        Locale.setDefault(locale)
                        multiAlarmResult(seed)
                    }
                results.forEach { assertEquals(results.first(), it, "seed $seed") }
                assertEquals(results.first(), multiAlarmResult(seed), "seed $seed: repeated call")
            }
        } finally {
            TimeZone.setDefault(originalZone)
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `14 overlap ordering - sorted by deadline, createdAt, id and equal deadlines merge`() {
        for (seed in 0 until SEEDS) {
            val result = multiAlarmResult(seed)
            val upcoming = result.upcoming
            upcoming.zipWithNext().forEach { (a, b) -> assertTrue(inOrder(a, b), "seed $seed") }
            assertEquals(upcoming, result.deadlineGroups.flatMap { it.occurrences }, "seed $seed")
            result.deadlineGroups.forEach { group -> assertTrue(group.occurrences.all { it.deadline == group.deadline }, "seed $seed") }
            result.deadlineGroups.zipWithNext().forEach { (a, b) -> assertTrue(a.deadline.isBefore(b.deadline), "seed $seed") }
        }
    }

    private fun inOrder(
        a: Occurrence,
        b: Occurrence,
    ): Boolean =
        when {
            a.deadline != b.deadline -> a.deadline.isBefore(b.deadline)
            a.createdAt != b.createdAt -> a.createdAt < b.createdAt
            else -> a.alarmId <= b.alarmId
        }

    @Test
    fun `15 smart never late - acted-on detector actions precede the deadline, the deadline ring always exists`() {
        var checked = 0
        for (seed in 0 until SEEDS) {
            val random = Random(seed.toLong())
            val result = multiAlarmResult(seed)
            result.upcoming.forEach { occurrence ->
                assertTrue(result.deadlineGroups.any { occurrence in it.occurrences && it.deadline == occurrence.deadline }, "seed $seed")
            }
            result.upcoming.filter { it.tracked }.forEach { occurrence ->
                checked++
                checkDecisions(occurrence, random, "seed $seed")
            }
        }
        assertTrue(checked > 0, "the generator must produce tracked occurrences")
    }

    /** Random decision instants inside the window, delivered 0-120 s late, acted on through the late-decision gate. */
    private fun checkDecisions(
        occurrence: Occurrence,
        random: Random,
        message: String,
    ) {
        val windowMs = Duration.between(occurrence.windowStart, occurrence.deadline).toMillis()
        val generated =
            List(20) {
                val decidedAt = occurrence.windowStart.plusMillis(random.nextLong(0, windowMs))
                val lateness = Duration.ofMillis(random.nextLong(0, Duration.ofSeconds(120).toMillis() + 1))
                Pair(decidedAt.plus(lateness), random.nextInt(3) == 0)
            }
        val actions = generated.sortedBy { it.first }
        var phase: OccurrencePhase = OccurrencePhase.TRACKING
        for ((actionAt, isRing) in actions) {
            val accepted = Rings.acceptsDetectorAction(actionAt, occurrence.deadline, phase)
            if (accepted) {
                assertTrue(actionAt.isBefore(occurrence.deadline), message)
                if (isRing) phase = OccurrencePhase.RINGING
            }
            if (!actionAt.isBefore(occurrence.deadline)) assertFalse(accepted, message)
        }
    }

    @Test
    fun `18 always rings at the deadline - unattended sequences ring at the deadline before UNANSWERED`() {
        for (seed in 0 until SEEDS) {
            val random = Random(seed.toLong())
            val settings =
                Settings(
                    snoozeMinutes = Settings.SNOOZE_CHOICES[random.nextInt(Settings.SNOOZE_CHOICES.size)],
                    ringTimeoutMinutes = 1 + random.nextInt(30),
                )
            val window = Duration.ofMinutes(Alarm.WINDOW_CHOICES[random.nextInt(Alarm.WINDOW_CHOICES.size)].toLong())
            val deadline = Instant.parse("2026-12-14T07:00:00Z")
            val firstRing =
                when (random.nextInt(3)) {
                    // Smart ring or a snooze end inside the window, or nothing (the deadline ring).
                    0, 1 -> deadline.minus(window).plusMillis(random.nextLong(0, window.toMillis()))

                    else -> deadline
                }
            val (rings, unansweredAt) = simulateUnattended(firstRing, deadline, settings)
            val message = "seed $seed"
            assertTrue(rings.any { (start, end) -> !start.isAfter(deadline) && deadline.isBefore(end) }, message)
            assertTrue(unansweredAt.isAfter(deadline), message)
            assertEquals(Settings.AUTO_SNOOZE_LIMIT + 1, rings.count { !it.first.isBefore(deadline) }, message)
        }
    }

    /** Rings of an unattended occurrence: each ring times out, auto-snoozes, and the deadline alarm fires at the deadline. */
    private fun simulateUnattended(
        firstRing: Instant,
        deadline: Instant,
        settings: Settings,
    ): Pair<List<Pair<Instant, Instant>>, Instant> {
        val rings = mutableListOf<Pair<Instant, Instant>>()
        var start = firstRing
        var autoSnoozes = 0
        while (rings.size < MAX_RINGS) {
            val end = Rings.ringTimeoutAt(start, settings)
            rings += start to end
            when (val result = Rings.onRingTimeout(start, end, deadline, autoSnoozes, settings)) {
                RingTimeoutResult.Unanswered -> {
                    return rings to end
                }

                is RingTimeoutResult.AutoSnooze -> {
                    // The deadline alarm stays registered: it fires during a snooze that would pass over it.
                    val deadlineDuringSnooze = deadline.isAfter(end) && deadline.isBefore(result.until)
                    start = if (deadlineDuringSnooze) deadline else result.until
                    autoSnoozes = result.autoSnoozes
                }
            }
        }
        error("no UNANSWERED after $MAX_RINGS rings")
    }

    private companion object {
        const val MAX_RINGS = 100
    }
}
