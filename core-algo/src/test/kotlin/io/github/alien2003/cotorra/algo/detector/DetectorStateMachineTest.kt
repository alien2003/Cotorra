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
import io.github.alien2003.cotorra.data.WakeMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class DetectorStateMachineTest {
    @Test
    fun `LIGHT_SLEEP calibrates, watches and rings on the third movement epoch`() {
        val d = detector(WakeMethod.LIGHT_SLEEP)
        val pre = d.calibrateQuietly()
        assertEquals(listOf(StateTransition(DetectorState.IDLE, DetectorState.CALIBRATING, "TRACKING_START")), pre[0].transitions)
        assertTrue(pre.all { it.state == DetectorState.CALIBRATING && it.action == DetectorAction.None })
        assertTrue(pre.all { DecisionFlag.CALIB in it.flags && it.robustZ == null && it.recentValid == null })
        val window = d.feed(WINDOW_START until 300) { quiet(it) }
        assertEquals(listOf(StateTransition(DetectorState.CALIBRATING, DetectorState.WATCHING, "WINDOW_START")), window[0].transitions)
        val calibration = checkNotNull(window[0].calibration)
        assertEquals(CalibrationFlag.CALIB_OWN, calibration.movementFlag)
        assertEquals(0.30, calibration.movement?.s)
        assertEquals(0.10, calibration.movement?.threshold)
        assertEquals(55.0, calibration.hrMed)
        assertNull(window[1].calibration)
        val ring = d.feed(300..302) { moving(it) }
        assertEquals(listOf(DetectorAction.None, DetectorAction.None), ring.take(2).map { it.action })
        assertEquals(DetectorAction.Ring(RingReason.LIGHT_MOVEMENT), ring[2].action)
        assertEquals(DetectorState.RINGING, ring[2].state)
        assertEquals(3, ring[2].recentMovement)
        assertEquals(30, ring[2].recentValid)
        assertEquals(10.76, ring[2].robustZ)
        assertEquals(true, ring[2].movementEpoch)
        assertTrue(DecisionFlag.L_MV in ring[2].flags)
        assertNull(d.onDeadlineRing(), "the deadline alarm during a smart ring is a no-op")
        val after = d.feed(303..310) { moving(it) }
        assertTrue(after.all { it.state == DetectorState.RINGING && it.action == DetectorAction.None })
    }

    @Test
    fun `movement before the window rings at the first window epoch, never before`() {
        val d = detector(WakeMethod.LIGHT_SLEEP)
        val pre = d.feed(0 until WINDOW_START) { if (it >= 260) moving(it) else quiet(it) }
        assertTrue(pre.all { it.action == DetectorAction.None })
        val first = d.onEpoch(quiet(WINDOW_START))
        assertEquals(DetectorAction.Ring(RingReason.LIGHT_MOVEMENT), first.action)
        assertEquals(10, first.recentMovement)
    }

    @Test
    fun `heart rate above hrFactor times the median rings LIGHT_HEART_RATE`() {
        val d = detector(WakeMethod.LIGHT_SLEEP)
        d.calibrateQuietly()
        d.feed(WINDOW_START until 300) { quiet(it, hr = 63.2) }
        assertEquals(DetectorAction.Ring(RingReason.LIGHT_HEART_RATE), d.onEpoch(quiet(300, hr = 63.3)).action)
        val both = detector(WakeMethod.LIGHT_SLEEP)
        both.calibrateQuietly()
        both.feed(WINDOW_START until 300) { quiet(it) }
        both.feed(300..301) { moving(it) }
        assertEquals(DetectorAction.Ring(RingReason.LIGHT_BOTH), both.onEpoch(moving(302, hr = 70.0)).action)
    }

    @Test
    fun `GENTLE waits, plans a deep extension, pulses and never rings`() {
        val d = detector(WakeMethod.GENTLE)
        d.calibrateQuietly()
        val window = d.feed(WINDOW_START until DEADLINE) { quiet(it) }.associateBy { it.index }
        assertEquals(DetectorState.WAITING, window.getValue(WINDOW_START).state)
        val check = window.getValue(350)
        assertEquals(DetectorAction.StartGentle, check.action)
        assertEquals(GentlePlan(startMs(360), startMs(DEADLINE), deep = true, checkEpoch = 350), check.gentlePlan)
        assertTrue(DecisionFlag.DEEP in check.flags)
        assertEquals(listOf(StateTransition(DetectorState.WAITING, DetectorState.GENTLE, "GENTLE_START")), window.getValue(360).transitions)
        val pulses = window.values.filter { it.action is DetectorAction.Pulse }
        assertEquals((360 until DEADLINE step 6).toList(), pulses.map { it.index })
        assertEquals(listOf(1, 1, 1, 2, 2, 2, 3, 3, 3), pulses.take(9).map { (it.action as DetectorAction.Pulse).level })
        assertTrue(window.values.none { it.action is DetectorAction.Ring })
        assertEquals(15, checkNotNull(d.gentlePlan).pulses(params).size)
        assertEquals(StateTransition(DetectorState.GENTLE, DetectorState.RINGING, "DEADLINE"), d.onDeadlineRing())
    }

    @Test
    fun `GENTLE logs responses and light sleep but does not ring`() {
        val d = detector(WakeMethod.GENTLE)
        d.calibrateQuietly()
        d.feed(WINDOW_START until 361) { quiet(it) }
        val moving = d.feed(361..363) { moving(it) }
        assertTrue(moving.all { DecisionFlag.RESPONSE in it.flags })
        assertTrue(DecisionFlag.L_MV in moving[2].flags)
        assertTrue(moving.none { it.action is DetectorAction.Ring })
        assertEquals(DetectorState.GENTLE, d.state)
    }

    @Test
    fun `BOTH rings on a response before the next pulse even with 5 s latency`() {
        val d = detector(WakeMethod.BOTH)
        d.calibrateQuietly()
        d.feed(WINDOW_START until 364) { quiet(it) }
        val response = d.onEpoch(moving(364))
        assertEquals(DetectorAction.Ring(RingReason.GENTLE_RESPONSE), response.action)
        assertTrue(response.epochEndMs + 5_000L < startMs(366), "rings before pulse 1")
    }

    @Test
    fun `BOTH without deep sleep starts gentle at deadline minus G and rings on light sleep while watching`() {
        val d = detector(WakeMethod.BOTH)
        d.calibrateQuietly()
        val window = d.feed(WINDOW_START..350) { quiet(it, hr = 60.0) }
        assertEquals(GentlePlan(startMs(390), startMs(DEADLINE), deep = false, checkEpoch = 350), window.last().gentlePlan)
        assertEquals(DetectorState.WATCHING, d.state)
        d.feed(351..352) { moving(it, hr = 60.0) }
        assertEquals(DetectorAction.Ring(RingReason.LIGHT_MOVEMENT), d.onEpoch(moving(353, hr = 60.0)).action)
    }

    @Test
    fun `a rate change makes the epoch invalid`() {
        val d = detector(WakeMethod.LIGHT_SLEEP)
        d.calibrateQuietly()
        d.feed(WINDOW_START until 300) { quiet(it) }
        val fast = d.feed(300..305) { moving(it).copy(samples = 1_000) }
        assertTrue(fast.all { DecisionFlag.RATE_CHANGE in it.flags && it.robustZ == null && it.movementEpoch == null })
        assertTrue(fast.none { it.action is DetectorAction.Ring })
        assertEquals(24, fast.last().recentValid)
    }

    @Test
    fun `deadline ring, user actions and input checks`() {
        assertThrows<IllegalArgumentException> { Detector(TestEpochs.config(WakeMethod.EXACT), params) }
        val d = detector(WakeMethod.LIGHT_SLEEP)
        assertThrows<IllegalArgumentException> { d.onEpoch(quiet(1)) }
        d.calibrateQuietly()
        d.feed(WINDOW_START until 300) { quiet(it) }
        assertEquals(StateTransition(DetectorState.WATCHING, DetectorState.RINGING, "DEADLINE"), d.onDeadlineRing())
        assertNull(d.onDeadlineRing())
        assertEquals(StateTransition(DetectorState.RINGING, DetectorState.DONE, "DISMISS"), d.onUserAction("DISMISS"))
        assertNull(d.onUserAction("DISMISS"))
    }
}
