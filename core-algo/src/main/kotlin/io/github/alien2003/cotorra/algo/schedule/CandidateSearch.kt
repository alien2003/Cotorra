package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.Alarm
import io.github.alien2003.cotorra.data.OccurrenceState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Outcome of the date search of one alarm. */
internal sealed interface SearchOutcome {
    /** The candidate date and its deadline. */
    data class Found(
        val date: LocalDate,
        val deadline: Instant,
    ) : SearchOutcome

    /** The alarm has no candidate (disabled, deleted, or a once-alarm whose date is handled or past). */
    data object NotFound : SearchOutcome

    /** A repeating alarm found no candidate within the allowed number of dates (a defect). */
    data object Overrun : SearchOutcome
}

/** The date search of ADR 0005 section 6.1. */
internal object CandidateSearch {
    /** Local dates a once-alarm's pinned date may move forward over dates without an occurrence (section 3.3). */
    private const val ONCE_MOVE_DATES = 3

    /** `s = max(localDate(armedSince) - 1 day, lastHandledDate + 1 day)`. */
    fun startDate(
        state: OccurrenceState,
        zone: ZoneId,
    ): LocalDate {
        val beforeArmed = LocalDate.ofInstant(Instant.ofEpochMilli(state.armedSince), zone).minusDays(1)
        val afterHandled = state.lastHandledDate?.plusDays(1)
        return if (afterHandled != null && afterHandled.isAfter(beforeArmed)) afterHandled else beforeArmed
    }

    fun search(
        alarm: Alarm,
        state: OccurrenceState,
        zone: ZoneId,
        searchDays: Int,
    ): SearchOutcome =
        when {
            !alarm.enabled || alarm.deleted -> SearchOutcome.NotFound
            alarm.isOnce -> searchOnce(alarm, state, zone)
            else -> searchRepeating(alarm, state, zone, searchDays)
        }

    private fun searchOnce(
        alarm: Alarm,
        state: OccurrenceState,
        zone: ZoneId,
    ): SearchOutcome {
        val armedSince = Instant.ofEpochMilli(state.armedSince)
        val last = state.lastHandledDate
        val found = pinnedOnce(alarm, state, zone)
        val eligible = found?.takeIf { (last == null || it.date.isAfter(last)) && it.deadline.isAfter(armedSince) }
        return eligible ?: SearchOutcome.NotFound
    }

    /**
     * The resolved date and deadline of a once-alarm's pinned `onceDate` (moved forward over dates without an
     * occurrence, section 3.3), whether or not it is still a candidate; `null` without `onceDate` or occurrence.
     */
    fun pinnedOnce(
        alarm: Alarm,
        state: OccurrenceState,
        zone: ZoneId,
    ): SearchOutcome.Found? {
        val armedSince = Instant.ofEpochMilli(state.armedSince)
        return alarm.onceDate?.let { pinned ->
            val dates = generateSequence(pinned) { it.plusDays(1) }.take(ONCE_MOVE_DATES)
            dates.firstNotNullOfOrNull { resolve(alarm, it, zone, armedSince) }
        }
    }

    private fun searchRepeating(
        alarm: Alarm,
        state: OccurrenceState,
        zone: ZoneId,
        searchDays: Int,
    ): SearchOutcome {
        val armedSince = Instant.ofEpochMilli(state.armedSince)
        val dates = generateSequence(startDate(state, zone)) { it.plusDays(1) }.take(searchDays)
        val found =
            dates
                .filter { it.dayOfWeek.value in alarm.repeatDays && it != alarm.skipDate }
                .mapNotNull { resolve(alarm, it, zone, armedSince) }
                .firstOrNull { it.deadline.isAfter(armedSince) }
        return found ?: SearchOutcome.Overrun
    }

    private fun resolve(
        alarm: Alarm,
        date: LocalDate,
        zone: ZoneId,
        armedSince: Instant,
    ): SearchOutcome.Found? =
        Deadlines.deadlineInstant(date, alarm.hour, alarm.minute, zone, armedSince)?.let { SearchOutcome.Found(date, it) }
}
