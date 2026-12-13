package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.Sensitivity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DetectorParamsTest {
    private val levels = Sensitivity.entries.map { DetectorParams.forSensitivity(it) }

    @Test
    fun `the three sensitivity levels are pairwise different`() {
        for (i in levels.indices) {
            for (j in i + 1 until levels.size) {
                assertNotEquals(levels[i], levels[j])
                assertNotEquals(levels[i].paramsHash(), levels[j].paramsHash())
            }
        }
        val low = DetectorParams.forSensitivity(Sensitivity.LOW)
        val high = DetectorParams.forSensitivity(Sensitivity.HIGH)
        assertEquals(Triple(3.0, 4, 1.20), Triple(low.kMove, low.nLight, low.hrFactor))
        assertEquals(Triple(2.0, 2, 1.10), Triple(high.kMove, high.nLight, high.hrFactor))
        assertEquals(DetectorParams.NORMAL, DetectorParams.forSensitivity(Sensitivity.NORMAL))
        assertTrue(low.kMove > DetectorParams.NORMAL.kMove && DetectorParams.NORMAL.kMove > high.kMove)
    }

    @Test
    fun `defaults are valid and match the ADR start values`() {
        levels.forEach { assertEquals(emptyList<String>(), it.validate()) }
        val p = DetectorParams()
        assertEquals(50, p.binsPerEpoch)
        assertEquals(10_000L, p.epochMs)
        assertEquals(listOf(5, 10, 15), listOf(15, 30, 45).map { p.gentleMinutes(it) })
        assertEquals(listOf(1, 1, 1, 2, 2, 2, 3, 3, 3, 3), (0..9).map { p.pulseLevel(it) })
        assertEquals(1100, p.pattern(3).lengthMs)
        assertEquals(13, p.maxMaskedBins())
        assertEquals(300, p.hrHoldSeconds)
        assertEquals(30, DetectorParams.forSensitivity(Sensitivity.NORMAL, DetectorParams.HR_HOLD_INTERVAL_SECONDS).hrHoldSeconds)
        assertEquals(1, ALGO_VERSION)
    }

    @Test
    fun `invalid parameters are reported`() {
        assertFalse(DetectorParams(nLight = 0).validate().isEmpty())
        assertFalse(DetectorParams(hrFactor = 0.9).validate().isEmpty())
        assertFalse(DetectorParams(spreadMin = 2.0).validate().isEmpty())
        assertFalse(DetectorParams(binMs = 300).validate().isEmpty())
        assertTrue(DetectorParams(hrFactor = null).validate().isEmpty(), "hrFactor off is valid")
    }

    @Test
    fun `params hash is a stable SHA-256 of the canonical JSON`() {
        val p = DetectorParams()
        val hash = p.paramsHash()
        assertEquals(64, hash.length)
        assertTrue(hash.all { it in "0123456789abcdef" })
        assertEquals(hash, DetectorParams().paramsHash())
        assertEquals(hash, DetectorParams.fromJsonObject(p.toJsonObject()).paramsHash())
        assertEquals(p, DetectorParams.fromJsonObject(p.toJsonObject()))
        assertNotEquals(hash, p.copy(eps = 0.02).paramsHash())
        assertNotEquals(hash, p.copy(hrFactor = null).paramsHash())
    }

    @Test
    fun `late decisions are dropped`() {
        val deadline = 1_000_000L
        assertTrue(LateDecisionRule.accept(deadline - 1, deadline, OccurrencePhase.TRACKING))
        assertFalse(LateDecisionRule.accept(deadline, deadline, OccurrencePhase.TRACKING))
        assertFalse(LateDecisionRule.accept(deadline - 1, deadline, OccurrencePhase.RINGING))
        assertFalse(LateDecisionRule.accept(deadline - 1, deadline, OccurrencePhase.SNOOZED))
        assertFalse(LateDecisionRule.accept(deadline - 1, deadline, null))
    }

    @Test
    fun `action codes round-trip`() {
        val actions =
            listOf(DetectorAction.StartGentle, DetectorAction.Pulse(2)) +
                RingReason.entries.map { DetectorAction.Ring(it) } +
                UntrackedReason.entries.map { DetectorAction.Untracked(it) }
        actions.forEach { assertEquals(it, DetectorAction.parse(it.code)) }
        assertEquals(DetectorAction.None, DetectorAction.parse(null))
        assertEquals(DetectorAction.None, DetectorAction.parse("RING:SOMETHING_NEW"))
        assertEquals("RING:LIGHT_MOVEMENT", DetectorAction.Ring(RingReason.LIGHT_MOVEMENT).code)
        assertEquals("PULSE:3", DetectorAction.Pulse(3).code)
        assertEquals(listOf("C", "W", "A", "G", "R", "U"), listOf("C", "W", "A", "G", "R", "U").map { DetectorState.fromCode(it)?.code })
    }
}
