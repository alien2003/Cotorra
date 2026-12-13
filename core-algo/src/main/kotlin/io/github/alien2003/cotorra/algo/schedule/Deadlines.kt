package io.github.alien2003.cotorra.algo.schedule

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Resolution of a local wall-clock deadline to an instant (ADR 0005, section 3.3). Pure: only the given [ZoneId] is
 * used, never the JVM default zone or the system clock.
 */
public object Deadlines {
    /** [MAX_GAP] in hours **[decision]**. */
    public const val MAX_GAP_HOURS: Long = 3

    /**
     * Longest DST gap whose deadline resolves to the transition instant **[decision]**; a local time inside a longer
     * gap (a skipped local day, e.g. `Pacific/Apia` 2011-12-30) has no occurrence.
     */
    public val MAX_GAP: Duration = Duration.ofHours(MAX_GAP_HOURS)

    /**
     * The deadline instant of the local time [hour]:[minute] on [date] in [zone], or `null` if that date has no
     * occurrence (the time lies in a gap longer than [MAX_GAP]).
     *
     * - normal: the unique instant with that local time;
     * - DST overlap: the earlier instant, except when the earlier instant is `<= armedSince` and the later one is
     *   `> armedSince`, then the later instant (the alarm was armed during the second pass of the repeated hour);
     * - DST gap of at most [MAX_GAP]: the instant of the transition (the first instant after the gap), which is the
     *   latest instant whose wall clock is not later than the requested time.
     *
     * @param armedSince The alarm's `armedSince` for the overlap exception; `null` = always the earlier instant.
     */
    public fun deadlineInstant(
        date: LocalDate,
        hour: Int,
        minute: Int,
        zone: ZoneId,
        armedSince: Instant? = null,
    ): Instant? {
        val local = LocalDateTime.of(date, LocalTime.of(hour, minute))
        val rules = zone.rules
        val offsets = rules.getValidOffsets(local)
        return when (offsets.size) {
            0 -> rules.getTransition(local)?.takeIf { !it.duration.isNegative && it.duration <= MAX_GAP }?.instant
            1 -> local.toInstant(offsets.single())
            else -> overlapInstant(local, offsets, armedSince)
        }
    }

    private fun overlapInstant(
        local: LocalDateTime,
        offsets: List<ZoneOffset>,
        armedSince: Instant?,
    ): Instant {
        val instants = offsets.map { local.toInstant(it) }
        val earlier = instants.min()
        val later = instants.max()
        val armedInRepeatedHour = armedSince != null && !earlier.isAfter(armedSince) && later.isAfter(armedSince)
        return if (armedInRepeatedHour) later else earlier
    }
}
