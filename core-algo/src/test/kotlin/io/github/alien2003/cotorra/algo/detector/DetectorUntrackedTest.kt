package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.algo.detector.TestEpochs.DEADLINE
import io.github.alien2003.cotorra.algo.detector.TestEpochs.WINDOW_START
import io.github.alien2003.cotorra.algo.detector.TestEpochs.calibrateQuietly
import io.github.alien2003.cotorra.algo.detector.TestEpochs.detector
import io.github.alien2003.cotorra.algo.detector.TestEpochs.feed
import io.github.alien2003.cotorra.algo.detector.TestEpochs.moving
import io.github.alien2003.cotorra.algo.detector.TestEpochs.params
import io.github.alien2003.cotorra.algo.detector.TestEpochs.quiet
import io.github.alien2003.cotorra.algo.detector.TestEpochs.startMs
import io.github.alien2003.cotorra.algo.features.EpochFeatures
import io.github.alien2003.cotorra.data.WakeMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DetectorUntrackedTest {
    private fun untracked(reason: UntrackedReason) = DetectorAction.Untracked(reason)

    @Test
    fun `steps in the window make the alarm plain and it never rings early`() {
        val d = detector(WakeMethod.LIGHT_SLEEP)
        d.calibrateQuietly()
        d.feed(WINDOW_START until 300) { quiet(it) }
        val steps = d.onEpoch(quiet(300).copy(steps = 5))
        assertEquals(untracked(UntrackedReason.STEPS), steps.action)
        assertEquals(DetectorState.UNTRACKED, steps.state)
        val later = d.feed(301 until DEADLINE) { moving(it) }
        assertTrue(later.none { it.action != DetectorAction.None })
        assertEquals(UntrackedReason.STEPS, d.untrackedReason)
    }

    @Test
    fun `steps during calibration exclude the epoch and the next three`() {
        val d = detector(WakeMethod.LIGHT_SLEEP)
        val pre = d.feed(0 until WINDOW_START) { if (it == 100) quiet(it).copy(steps = 9) else quiet(it) }
        val excluded = pre.filter { DecisionFlag.CALIB !in it.flags }.map { it.index }
        assertEquals(listOf(100, 101, 102, 103), excluded)
        assertTrue(pre.none { it.action != DetectorAction.None })
        val first = d.onEpoch(quiet(WINDOW_START))
        assertEquals(WINDOW_START - 4, checkNotNull(first.calibration).own.nMov)
        assertEquals(DetectorState.WATCHING, first.state)
    }

    @Test
    fun `off body for 30 s stops the gentle pulses`() {
        val d = detector(WakeMethod.GENTLE)
        d.calibrateQuietly()
        d.feed(WINDOW_START until 370) { quiet(it) }
        assertEquals(DetectorState.GENTLE, d.state)
        val off = d.feed(370..372) { quiet(it).copy(offBody = true) }
        assertEquals(listOf(DetectorAction.None, DetectorAction.None, untracked(UntrackedReason.OFF_BODY)), off.map { it.action })
        assertNull(d.gentlePlan, "plain: no pulses")
    }

    @Test
    fun `without an off-body sensor no contact must last 3 min`() {
        val d = detector(WakeMethod.LIGHT_SLEEP, offBodySensor = false)
        d.calibrateQuietly()
        val off = d.feed(WINDOW_START until 300) { quiet(it).copy(offBody = true) }
        assertEquals(287, off.first { it.action != DetectorAction.None }.index)
        assertEquals(untracked(UntrackedReason.OFF_BODY), off.single { it.action != DetectorAction.None }.action)
    }

    @Test
    fun `ten minutes without valid movement is data loss and keeps the sensorless gentle phase`() {
        val d = detector(WakeMethod.BOTH)
        d.calibrateQuietly()
        d.feed(WINDOW_START until 300) { quiet(it) }
        val gap = d.feed(300 until 360) { EpochFeatures.missing(it) }
        assertTrue(gap.dropLast(1).none { it.action is DetectorAction.Untracked })
        assertEquals(untracked(UntrackedReason.DATA_LOSS), gap.last().action)
        assertTrue(gap.all { DecisionFlag.DATA_GAP in it.flags })
        assertEquals(GentlePlan(startMs(390), startMs(DEADLINE), deep = null, checkEpoch = null), d.gentlePlan)
        val later = d.feed(360 until DEADLINE) { moving(it) }
        assertTrue(later.none { it.action is DetectorAction.Ring })
    }

    @Test
    fun `no calibration at the window start is untracked, and a sensorless gentle phase still pulses`() {
        val d = detector(WakeMethod.GENTLE)
        d.feed(0 until WINDOW_START) { EpochFeatures.missing(it) }
        val first = d.onEpoch(moving(WINDOW_START))
        assertEquals(untracked(UntrackedReason.NO_CALIBRATION), first.action)
        assertEquals(CalibrationFlag.NO_CALIBRATION, checkNotNull(first.calibration).movementFlag)
        val plan = checkNotNull(d.gentlePlan)
        assertEquals(startMs(DEADLINE) - 10 * 60_000L, plan.gentleStartMs)
        assertEquals(10, plan.pulses(params).size)
        assertNull(plan.deep)
    }

    @Test
    fun `external reasons make the occurrence untracked before any epoch`() {
        val both = detector(WakeMethod.BOTH)
        val transitions = both.markUntracked(UntrackedReason.TOO_LATE_TO_TRACK)
        assertEquals(listOf(StateTransition(DetectorState.IDLE, DetectorState.UNTRACKED, "TOO_LATE_TO_TRACK")), transitions)
        assertEquals(startMs(DEADLINE) - 10 * 60_000L, checkNotNull(both.gentlePlan).gentleStartMs)
        assertTrue(both.markUntracked(UntrackedReason.SENSOR_UNAVAILABLE).isEmpty())
        val light = detector(WakeMethod.LIGHT_SLEEP)
        light.markUntracked(UntrackedReason.SENSOR_UNAVAILABLE)
        assertNull(light.gentlePlan, "LIGHT_SLEEP rings plain at the deadline")
        assertFalse(light.state.tracking)
    }
}
