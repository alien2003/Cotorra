package io.github.alien2003.cotorra.cli.walch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Deadlines, sleep onset and final awakening of protocol section 5 on hand-made hypnograms. */
class AlarmPlacementTest {
    private fun night(vararg runs: Pair<PsgStage, Int>): Hypnogram = Hypnogram(runs.flatMap { (stage, n) -> List(n) { stage } })

    @Test
    fun `deadlines start 2 h after onset, every 30 min, up to the final awakening`() {
        val h = night(PsgStage.W to 10, PsgStage.N2 to 390, PsgStage.N3 to 20, PsgStage.N2 to 170, PsgStage.W to 10)
        assertEquals(300_000L, AlarmPlacement.sleepOnsetMs(h))
        assertEquals(17_700_000L, AlarmPlacement.finalAwakeningMs(h))
        val deadlines = AlarmPlacement.deadlines(h, Long.MAX_VALUE)
        assertEquals(listOf(7_500_000L, 9_300_000L, 11_100_000L, 12_900_000L, 14_700_000L, 16_500_000L), deadlines)
        assertEquals(listOf(false, false, false, true, true, true), deadlines.indices.map { AlarmPlacement.isMorning(it, deadlines.size) })
    }

    @Test
    fun `the end of accelerometer data limits deadlines`() {
        val h = night(PsgStage.W to 20, PsgStage.N2 to 400)
        assertEquals(listOf(7_800_000L, 9_600_000L, 11_400_000L), AlarmPlacement.deadlines(h, Long.MAX_VALUE))
        assertEquals(listOf(7_800_000L), AlarmPlacement.deadlines(h, 9_599_999L))
        assertEquals(listOf(7_800_000L, 9_600_000L), AlarmPlacement.deadlines(h, 9_600_000L))
    }

    @Test
    fun `a night without 20 consecutive sleep epochs has no deadlines`() {
        val h = Hypnogram(List(600) { if (it % 20 == 19) PsgStage.W else PsgStage.N1 })
        assertNull(AlarmPlacement.sleepOnsetMs(h))
        assertEquals(emptyList<Long>(), AlarmPlacement.deadlines(h, Long.MAX_VALUE))
    }

    @Test
    fun `final awakening starts the last wake or unscored run, or is the end of a night ending in sleep`() {
        assertEquals(12_600_000L, AlarmPlacement.finalAwakeningMs(night(PsgStage.W to 20, PsgStage.N2 to 400)))
        val tail = night(PsgStage.W to 20, PsgStage.N2 to 300, PsgStage.W to 10, PsgStage.UNSCORED to 5)
        assertEquals(9_600_000L, AlarmPlacement.finalAwakeningMs(tail))
        val unscoredInside = night(PsgStage.N2 to 20, PsgStage.UNSCORED to 4, PsgStage.REM to 10)
        assertEquals(1_020_000L, AlarmPlacement.finalAwakeningMs(unscoredInside))
    }

    @Test
    fun `stage codes, the stage at an instant and the unscored share`() {
        val codes = listOf(0.0, 1.0, 2.0, 3.0, 4.0, 5.0, -1.0, 6.0, 2.5, Double.NaN)
        val stages = listOf(PsgStage.W, PsgStage.N1, PsgStage.N2, PsgStage.N3, PsgStage.N3, PsgStage.REM)
        assertEquals(stages + List(4) { PsgStage.UNSCORED }, codes.map { PsgStage.fromCode(it) })
        val h = night(PsgStage.N2 to 2, PsgStage.N3 to 1, PsgStage.UNSCORED to 1)
        assertEquals(PsgStage.N2, h.before(60_000L))
        assertEquals(PsgStage.N3, h.before(90_000L))
        assertEquals(0.25, h.unscoredShare(0L, 120_000L), 1e-12)
    }
}
