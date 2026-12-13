package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.APIA
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.MADRID
import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.NEW_YORK
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class DeadlinesTest {
    private fun deadline(
        date: String,
        hour: Int,
        minute: Int,
        zone: ZoneId,
        armedSince: Instant? = null,
    ): Instant? = Deadlines.deadlineInstant(LocalDate.parse(date), hour, minute, zone, armedSince)

    @Test
    fun `normal local time resolves to its unique instant`() {
        assertEquals(Instant.parse("2026-12-14T06:00:00Z"), deadline("2026-12-14", 7, 0, MADRID))
        assertEquals(Instant.parse("2026-12-14T07:00:00Z"), deadline("2026-12-14", 7, 0, ZoneId.of("UTC")))
        // Asia/Kathmandu is +05:45.
        assertEquals(Instant.parse("2026-12-14T01:15:00Z"), deadline("2026-12-14", 7, 0, ZoneId.of("Asia/Kathmandu")))
    }

    @Test
    fun `time in a DST gap resolves to the transition instant, not shifted by the gap`() {
        // New York 2026-03-08: 02:00 EST -> 03:00 EDT. 02:30 does not exist; the deadline is 03:00 EDT = 07:00Z.
        assertEquals(Instant.parse("2026-03-08T07:00:00Z"), deadline("2026-03-08", 2, 30, NEW_YORK))
        // ZonedDateTime.of would give 03:30 EDT, later than "not later than 02:30".
        assertEquals(Instant.parse("2026-03-08T07:30:00Z"), LocalDateTime.of(2026, 3, 8, 2, 30).atZone(NEW_YORK).toInstant())
    }

    @Test
    fun `30-minute gap of Lord Howe resolves to the transition`() {
        // Australia/Lord_Howe 2026-10-04: 02:00 +10:30 -> 02:30 +11:00 (transition at 15:30Z the day before).
        val zone = ZoneId.of("Australia/Lord_Howe")
        assertEquals(Instant.parse("2026-10-03T15:30:00Z"), deadline("2026-10-04", 2, 15, zone))
        assertEquals(Instant.parse("2026-10-03T15:29:00Z"), deadline("2026-10-04", 1, 59, zone))
    }

    @Test
    fun `historic midnight DST of Sao Paulo resolves to 01-00 of the same date`() {
        // America/Sao_Paulo 2018-11-04: 00:00 -03 -> 01:00 -02.
        val zone = ZoneId.of("America/Sao_Paulo")
        val resolved = deadline("2018-11-04", 0, 30, zone)
        assertEquals(Instant.parse("2018-11-04T03:00:00Z"), resolved)
        assertEquals(LocalDateTime.of(2018, 11, 4, 1, 0), requireNotNull(resolved).atZone(zone).toLocalDateTime())
    }

    @Test
    fun `Dublin with negative DST in tzdb follows the wall clock`() {
        val zone = ZoneId.of("Europe/Dublin")
        // Gap 2026-03-29 01:00 GMT -> 02:00 IST.
        assertEquals(Instant.parse("2026-03-29T01:00:00Z"), deadline("2026-03-29", 1, 30, zone))
        // Overlap 2026-10-25 01:30 occurs at 00:30Z (IST) and 01:30Z (GMT): the earlier one.
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), deadline("2026-10-25", 1, 30, zone))
    }

    @Test
    fun `time in a DST overlap resolves to the earlier instant`() {
        // New York 2026-11-01: 01:30 occurs at 05:30Z (EDT) and 06:30Z (EST).
        assertEquals(Instant.parse("2026-11-01T05:30:00Z"), deadline("2026-11-01", 1, 30, NEW_YORK))
        // Armed at 01:20 EDT (first pass): still the earlier instant.
        assertEquals(
            Instant.parse("2026-11-01T05:30:00Z"),
            deadline("2026-11-01", 1, 30, NEW_YORK, Instant.parse("2026-11-01T05:20:00Z")),
        )
    }

    @Test
    fun `alarm armed in the second pass of the repeated hour uses the later instant`() {
        // Set at 01:20 EST (06:20Z, second offset) for 01:30: the earlier 01:30 (05:30Z) is already past.
        val armed = Instant.parse("2026-11-01T06:20:00Z")
        assertEquals(Instant.parse("2026-11-01T06:30:00Z"), deadline("2026-11-01", 1, 30, NEW_YORK, armed))
        // Armed exactly at the earlier instant: the earlier instant is <= armedSince, so the later one.
        assertEquals(
            Instant.parse("2026-11-01T06:30:00Z"),
            deadline("2026-11-01", 1, 30, NEW_YORK, Instant.parse("2026-11-01T05:30:00Z")),
        )
        // Armed after both: the earlier one (the date is simply not a candidate then).
        assertEquals(
            Instant.parse("2026-11-01T05:30:00Z"),
            deadline("2026-11-01", 1, 30, NEW_YORK, Instant.parse("2026-11-01T06:30:00Z")),
        )
    }

    @Test
    fun `skipped local day of Apia has no occurrence`() {
        // Pacific/Apia 2011-12-29 24:00 (-10:00) is followed by 2011-12-31 00:00 (+14:00): 2011-12-30 does not exist.
        assertNull(deadline("2011-12-30", 7, 0, APIA))
        assertNull(deadline("2011-12-30", 0, 0, APIA))
        val next = deadline("2011-12-31", 7, 0, APIA)
        assertEquals(Instant.parse("2011-12-30T17:00:00Z"), next)
        assertEquals(ZoneOffset.ofHours(14), APIA.rules.getOffset(requireNotNull(next)))
        assertEquals(Instant.parse("2011-12-30T09:00:00Z"), deadline("2011-12-29", 23, 0, APIA))
    }
}
