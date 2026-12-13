package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.data.WakeMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class TrackingPlansTest {
    private val deadline = Instant.parse("2026-12-14T06:00:00Z")

    private fun planAt(
        method: WakeMethod,
        window: Int,
        lead: Duration,
    ): PlanChoice = TrackingPlans.plan(method, window, deadline, deadline.minus(lead))

    private fun minutes(value: Long): Duration = Duration.ofMinutes(value)

    @Test
    fun `gentle length is one third of the window`() {
        assertEquals(minutes(5), TrackingPlans.gentleLength(15))
        assertEquals(minutes(10), TrackingPlans.gentleLength(30))
        assertEquals(minutes(15), TrackingPlans.gentleLength(45))
    }

    @Test
    fun `row FULL - saved at least window plus 45 min before the deadline`() {
        assertEquals(PlanChoice(TrackingPlan.FULL, WakeMethod.LIGHT_SLEEP), planAt(WakeMethod.LIGHT_SLEEP, 30, minutes(75)))
        assertEquals(PlanChoice(TrackingPlan.FULL, WakeMethod.BOTH), planAt(WakeMethod.BOTH, 45, minutes(600)))
    }

    @Test
    fun `row SHORT_CALIBRATION - between window plus 10 and window plus 45 min`() {
        val justShort = minutes(75).minusMillis(1)
        assertEquals(PlanChoice(TrackingPlan.SHORT_CALIBRATION, WakeMethod.LIGHT_SLEEP), planAt(WakeMethod.LIGHT_SLEEP, 30, justShort))
        assertEquals(PlanChoice(TrackingPlan.SHORT_CALIBRATION, WakeMethod.GENTLE), planAt(WakeMethod.GENTLE, 30, minutes(40)))
        assertEquals(PlanChoice(TrackingPlan.SHORT_CALIBRATION, WakeMethod.BOTH), planAt(WakeMethod.BOTH, 15, minutes(25)))
    }

    @Test
    fun `row NONE - LIGHT_SLEEP behaves as EXACT`() {
        assertEquals(PlanChoice(TrackingPlan.NONE, WakeMethod.EXACT), planAt(WakeMethod.LIGHT_SLEEP, 30, minutes(40).minusMillis(1)))
        assertEquals(PlanChoice(TrackingPlan.NONE, WakeMethod.EXACT), planAt(WakeMethod.LIGHT_SLEEP, 30, minutes(1)))
    }

    @Test
    fun `row NONE - GENTLE and BOTH keep the pulses while L is at least G, else EXACT`() {
        assertEquals(PlanChoice(TrackingPlan.NONE, WakeMethod.GENTLE), planAt(WakeMethod.GENTLE, 30, minutes(39)))
        assertEquals(PlanChoice(TrackingPlan.NONE, WakeMethod.GENTLE), planAt(WakeMethod.BOTH, 30, minutes(10)))
        assertEquals(PlanChoice(TrackingPlan.NONE, WakeMethod.EXACT), planAt(WakeMethod.BOTH, 30, minutes(10).minusMillis(1)))
        assertEquals(PlanChoice(TrackingPlan.NONE, WakeMethod.GENTLE), planAt(WakeMethod.GENTLE, 15, minutes(5)))
        assertEquals(PlanChoice(TrackingPlan.NONE, WakeMethod.EXACT), planAt(WakeMethod.GENTLE, 15, minutes(4)))
    }

    @Test
    fun `EXACT alarms are never tracked`() {
        assertEquals(PlanChoice(TrackingPlan.NONE, WakeMethod.EXACT), planAt(WakeMethod.EXACT, 30, minutes(600)))
        assertEquals(PlanChoice(TrackingPlan.NONE, WakeMethod.EXACT), planAt(WakeMethod.EXACT, 30, minutes(0)))
    }

    @Test
    fun `boundaries are exact - W plus 45 is FULL and W plus 10 is SHORT_CALIBRATION`() {
        for (window in listOf(15, 30, 45)) {
            val full = minutes(window + 45L)
            val short = minutes(window + 10L)
            assertEquals(TrackingPlan.FULL, planAt(WakeMethod.LIGHT_SLEEP, window, full).plan)
            assertEquals(TrackingPlan.SHORT_CALIBRATION, planAt(WakeMethod.LIGHT_SLEEP, window, full.minusNanos(1)).plan)
            assertEquals(TrackingPlan.SHORT_CALIBRATION, planAt(WakeMethod.LIGHT_SLEEP, window, short).plan)
            assertEquals(TrackingPlan.NONE, planAt(WakeMethod.LIGHT_SLEEP, window, short.minusNanos(1)).plan)
        }
    }
}
