package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.Alarm
import io.github.alien2003.cotorra.data.DeviceRole
import io.github.alien2003.cotorra.data.OccurrenceState
import io.github.alien2003.cotorra.data.WakeMethod
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.zone.ZoneOffsetTransition
import java.util.Random
import java.util.UUID

/** One generated situation: an alarm, its runtime state, a zone and a clock reading. */
data class Scenario(
    val zone: ZoneId,
    val now: Instant,
    val alarm: Alarm,
    val state: OccurrenceState,
) {
    val armedSince: Instant
        get() = Instant.ofEpochMilli(state.armedSince)
}

/** Fixed examples and seeded generators for the schedule tests (plain loops over java.util.Random, no library). */
object ScheduleFixtures {
    const val SEEDS: Int = 200

    /** Zones of ADR 0005 section 8. */
    val ZONES: List<ZoneId> =
        listOf(
            "UTC",
            "Europe/Madrid",
            "America/New_York",
            "America/Argentina/Buenos_Aires",
            "America/Sao_Paulo",
            "Australia/Lord_Howe",
            "Asia/Kathmandu",
            "Europe/Dublin",
            "Pacific/Apia",
        ).map { ZoneId.of(it) }

    val APIA: ZoneId = ZoneId.of("Pacific/Apia")
    val NEW_YORK: ZoneId = ZoneId.of("America/New_York")
    val MADRID: ZoneId = ZoneId.of("Europe/Madrid")
    val LONDON: ZoneId = ZoneId.of("Europe/London")
    val LOS_ANGELES: ZoneId = ZoneId.of("America/Los_Angeles")

    private val FIRST: Instant = Instant.parse("2020-01-01T00:00:00Z")
    private val LAST: Instant = Instant.parse("2035-12-31T23:59:59Z")

    /** Transitions searched for targeted `now` values (from 2010 so that Apia 2011 is included). */
    private val TRANSITIONS_FROM: Instant = Instant.parse("2010-01-01T00:00:00Z")
    private val TRANSITIONS_TO: Instant = Instant.parse("2036-01-01T00:00:00Z")
    private val TWO_DAYS_MS: Long = Duration.ofDays(2).toMillis()
    private val THREE_DAYS_MS: Long = Duration.ofDays(3).toMillis()

    private val transitionCache = HashMap<ZoneId, List<ZoneOffsetTransition>>()

    fun transitions(zone: ZoneId): List<ZoneOffsetTransition> =
        transitionCache.getOrPut(zone) {
            val result = mutableListOf<ZoneOffsetTransition>()
            var next = zone.rules.nextTransition(TRANSITIONS_FROM)
            while (next != null && next.instant.isBefore(TRANSITIONS_TO)) {
                result += next
                next = zone.rules.nextTransition(next.instant)
            }
            result
        }

    fun zone(random: Random): ZoneId = ZONES[random.nextInt(ZONES.size)]

    /** A random `now`: uniform in 2020..2035, or within +-2 days of a transition of [zone]. */
    fun now(
        random: Random,
        zone: ZoneId,
    ): Instant {
        val transitions = transitions(zone)
        return if (transitions.isEmpty() || random.nextBoolean()) {
            Instant.ofEpochMilli(random.nextLong(FIRST.toEpochMilli(), LAST.toEpochMilli()))
        } else {
            val transition = transitions[random.nextInt(transitions.size)]
            transition.instant.plusMillis(random.nextLong(-TWO_DAYS_MS, TWO_DAYS_MS))
        }
    }

    /** A local time: random, or (half the time) inside a gap / overlap or right next to a transition near [near]. */
    fun localTime(
        random: Random,
        zone: ZoneId,
        near: Instant,
    ): LocalTime {
        val transition =
            transitions(zone)
                .minByOrNull { Duration.between(it.instant, near).abs() }
                ?.takeIf { Duration.between(it.instant, near).abs() <= Duration.ofDays(3) }
        if (transition == null || random.nextBoolean()) return LocalTime.of(random.nextInt(24), random.nextInt(60))
        val base = if (transition.isGap) transition.dateTimeBefore else transition.dateTimeAfter
        val spanMinutes =
            transition.duration
                .abs()
                .toMinutes()
                .coerceAtLeast(1)
        return base.plusMinutes(random.nextLong(-30, spanMinutes + 30)).toLocalTime()
    }

    fun repeatDays(random: Random): List<Int> =
        when (random.nextInt(4)) {
            0 -> emptyList()
            1 -> listOf(1, 2, 3, 4, 5)
            2 -> (1..7).toList()
            else -> (1..7).filter { random.nextBoolean() }.ifEmpty { listOf(1 + random.nextInt(7)) }
        }

    fun method(random: Random): WakeMethod = WakeMethod.entries[random.nextInt(WakeMethod.entries.size)]

    fun window(random: Random): Int = Alarm.WINDOW_CHOICES[random.nextInt(Alarm.WINDOW_CHOICES.size)]

    /** A valid, enabled alarm armed at [armedSince] in [zone]. */
    fun alarm(
        random: Random,
        zone: ZoneId,
        armedSince: Instant,
        repeatDays: List<Int> = repeatDays(random),
    ): Alarm {
        val time = localTime(random, zone, armedSince)
        val once = repeatDays.isEmpty()
        val armedDate = LocalDate.ofInstant(armedSince, zone)
        val onceDate =
            if (random.nextInt(4) == 0) {
                armedDate.plusDays(random.nextLong(-1, 3))
            } else {
                Schedule.pinnedOnceDate(time.hour, time.minute, armedSince, zone)
            }
        val createdAt = armedSince.toEpochMilli() - random.nextLong(0, THREE_DAYS_MS)
        return Alarm(
            id = UUID(random.nextLong(), random.nextLong()).toString(),
            hour = time.hour,
            minute = time.minute,
            repeatDays = repeatDays,
            method = method(random),
            windowMinutes = window(random),
            sound = random.nextBoolean(),
            soundUri = null,
            enabled = true,
            onceDate = if (once) onceDate else null,
            skipDate = if (!once && random.nextInt(3) == 0) armedDate.plusDays(random.nextLong(-1, 8)) else null,
            createdAt = createdAt,
            lastModifiedAt = createdAt,
            modifiedBy = DeviceRole.WATCH,
        )
    }

    fun scenario(random: Random): Scenario {
        val zone = zone(random)
        val now = now(random, zone)
        val armedSince = if (random.nextInt(4) == 0) now else now.minusMillis(random.nextLong(0, THREE_DAYS_MS))
        val alarm = alarm(random, zone, armedSince)
        val armedDate = LocalDate.ofInstant(armedSince, zone)
        val lastHandled = if (random.nextBoolean()) null else armedDate.plusDays(random.nextLong(-4, 2))
        return Scenario(zone, now, alarm, OccurrenceState(armedSince = armedSince.toEpochMilli(), lastHandledDate = lastHandled))
    }

    /**
     * A daily alarm whose local time lies inside a DST gap ([gap] = true) or overlap of a zone of [ZONES], armed between
     * one day before the transition and its end, so that the candidate is usually the transition date.
     */
    fun transitionScenario(
        random: Random,
        gap: Boolean,
    ): Scenario {
        val choices = ZONES.flatMap { zone -> transitions(zone).filter { it.isGap == gap }.map { zone to it } }
        val (zone, transition) = choices[random.nextInt(choices.size)]
        val spanMinutes = transition.duration.abs().toMinutes()
        val start = if (gap) transition.dateTimeBefore else transition.dateTimeAfter
        val time = start.plusMinutes(random.nextLong(0, spanMinutes)).toLocalTime()
        val armedRangeMs = Duration.ofDays(1).plusMinutes(2 * spanMinutes).toMillis()
        val armedSince = transition.instant.minus(Duration.ofDays(1)).plusMillis(random.nextLong(0, armedRangeMs))
        val alarm = alarm(random, zone, armedSince, (1..7).toList()).copy(hour = time.hour, minute = time.minute, skipDate = null)
        return Scenario(zone, armedSince, alarm, OccurrenceState(armedSince = armedSince.toEpochMilli()))
    }

    /** A fixed alarm for the named examples. */
    fun alarm(
        id: String,
        hour: Int,
        minute: Int,
        repeatDays: List<Int> = (1..7).toList(),
        method: WakeMethod = WakeMethod.EXACT,
        windowMinutes: Int = 30,
        onceDate: LocalDate? = null,
        createdAt: Long = 0L,
    ): Alarm =
        Alarm(
            id = id,
            hour = hour,
            minute = minute,
            repeatDays = repeatDays,
            method = method,
            windowMinutes = windowMinutes,
            onceDate = onceDate,
            createdAt = createdAt,
            lastModifiedAt = createdAt,
            modifiedBy = DeviceRole.WATCH,
        )

    fun at(
        local: String,
        zone: ZoneId,
    ): Instant = ZonedDateTime.of(LocalDateTime.parse(local), zone).toInstant()

    fun state(
        armedSince: Instant,
        lastHandledDate: LocalDate? = null,
    ): OccurrenceState = OccurrenceState(armedSince = armedSince.toEpochMilli(), lastHandledDate = lastHandledDate)

    /** True if [date] is allowed by the alarm's repeat days (or is its pinned date for a once-alarm). */
    fun allowed(
        alarm: Alarm,
        date: LocalDate,
    ): Boolean = if (alarm.isOnce) date == alarm.onceDate else date.dayOfWeek.value in alarm.repeatDays
}
