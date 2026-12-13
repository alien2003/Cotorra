package io.github.alien2003.cotorra.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.time.LocalDate

/** ADR 0005 section 2.4. */
class OccurrenceStateTest {
    private val armed = 1_800_000_000_000L
    private val day = LocalDate.of(2027, 1, 15)

    @Test
    fun `clock moved back before armedSince resets it and keeps lastHandledDate`() {
        val state = OccurrenceState(armedSince = armed, lastHandledDate = day)
        val back = state.afterClockCheck(armed - 2 * 86_400_000L)
        assertEquals(armed - 2 * 86_400_000L, back.armedSince)
        assertEquals(day, back.lastHandledDate)
        assertSame(state, state.afterClockCheck(armed))
        assertSame(state, state.afterClockCheck(armed + 1))
    }

    @Test
    fun `handling advances lastHandledDate, never backwards, and ends the active occurrence of that date`() {
        val active = ActiveOccurrence(date = day, phase = OccurrencePhase.RINGING)
        val state = OccurrenceState(armedSince = armed, lastHandledDate = day.minusDays(1), active = active)
        val handled = state.handled(day)
        assertEquals(day, handled.lastHandledDate)
        assertNull(handled.active)
        assertEquals(day, handled.handled(day.minusDays(3)).lastHandledDate)
        val other = state.handled(day.minusDays(2))
        assertEquals(day.minusDays(1), other.lastHandledDate)
        assertEquals(active, other.active)
        assertEquals(armed + 5, state.armed(armed + 5).armedSince)
    }
}
