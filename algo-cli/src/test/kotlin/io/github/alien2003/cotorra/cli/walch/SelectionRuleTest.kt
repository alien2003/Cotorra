package io.github.alien2003.cotorra.cli.walch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random

/** Synthetic check 10 (protocol section 10): the selection rule on hand-made tables. */
class SelectionRuleTest {
    private fun assertCase(case: SelectionCase) {
        val chosen = SelectionRule.select(case.stats)
        assertEquals(case.expected, chosen.set, case.name)
        assertEquals(case.branch, chosen.branch, case.name)
        assertEquals(case.gridEdge, chosen.gridEdge, case.name)
    }

    @Test
    fun `near-ties in P2 and P1 end at hrFactor off`() {
        assertCase(SelectionFixtures.nearTies())
    }

    @Test
    fun `a winner at the looser grid end is flagged`() {
        assertCase(SelectionFixtures.looseEdge())
    }

    @Test
    fun `without qualifying sets the lowest P1 wins, then the highest P2`() {
        assertCase(SelectionFixtures.noQualifying())
    }

    @Test
    fun `without 30 scored triggers anywhere sets with at least 1 compete`() {
        assertCase(SelectionFixtures.fewTriggers())
    }

    @Test
    fun `without any scored trigger the strictest set is chosen`() {
        assertCase(SelectionFixtures.noTriggers())
    }

    @Test
    fun `qualification needs 30 scored triggers, P1 at most 5 percent and UB1 at most 10 percent`() {
        val set = ParamGrid.GRID.first()
        assertTrue(SelectionRule.qualifies(SetStats(set, 3L, 60L, 60L, 100L, 0.10)))
        assertFalse(SelectionRule.qualifies(SetStats(set, 0L, 29L, 60L, 100L, 0.0)))
        assertFalse(SelectionRule.qualifies(SetStats(set, 4L, 60L, 60L, 100L, 0.09)))
        assertFalse(SelectionRule.qualifies(SetStats(set, 3L, 60L, 60L, 100L, 0.1000001)))
        assertFalse(SelectionRule.qualifies(SetStats(set, 0L, 30L, 60L, 100L, Double.NaN)))
    }

    @Test
    fun `UB1 matches the hand-computed delta-method bound`() {
        val ub1 = SelectionRule.upperBound(ClusterSums.of(SelectionFixtures.UB1_SUBJECTS))
        assertEquals(SelectionFixtures.UB1_EXPECTED, ub1, 1e-12)
        assertTrue(SelectionRule.upperBound(ClusterSums.of(SelectionFixtures.UB1_SUBJECTS.take(1))).isNaN())
        assertTrue(SelectionRule.upperBound(ClusterSums.of(listOf(Counts(), Counts()))).isNaN())
    }

    @Test
    fun `LOW and HIGH follow the hand derivations and differ pairwise for every grid set`() {
        for ((normal, low, high) in SelectionFixtures.LEVELS) {
            assertEquals(low, ParamGrid.low(normal), normal.label)
            assertEquals(high, ParamGrid.high(normal), normal.label)
        }
        for (normal in ParamGrid.GRID) {
            val levels = listOf(ParamGrid.low(normal), normal, ParamGrid.high(normal))
            assertEquals(3, levels.toSet().size, normal.label)
            levels.forEach { assertTrue(it in ParamGrid.SIMULATED, it.label) }
        }
    }

    @Test
    fun `a LOSO fold equals the rule applied to the pool without the held-out subject`() {
        val random = Random(SEED)
        repeat(ROUNDS) {
            val subjects = MIN_SUBJECTS + random.nextInt(EXTRA_SUBJECTS)
            val counts = List(subjects) { List(ParamGrid.GRID.size) { randomCounts(random) } }
            val pool = LosoPool(counts)
            for (heldOut in counts.indices) {
                val rest = counts.filterIndexed { i, _ -> i != heldOut }
                val stats = ParamGrid.GRID.indices.map { k -> ClusterSums.of(rest.map { it[k] }).stats(ParamGrid.GRID[k]) }
                assertEquals(SelectionRule.select(stats), pool.selectWithout(heldOut, 1))
            }
        }
    }

    @Test
    fun `the choice does not depend on the order of subjects, and copies add up`() {
        val random = Random(SEED + 1)
        repeat(ROUNDS) {
            val counts = List(MIN_SUBJECTS + random.nextInt(EXTRA_SUBJECTS)) { List(ParamGrid.GRID.size) { randomCounts(random) } }
            assertEquals(LosoPool(counts).selectAll(), LosoPool(counts.reversed()).selectAll())
            val doubled = LosoPool(counts, IntArray(counts.size) { 2 }).allStats()
            val single = LosoPool(counts).allStats()
            doubled.zip(single).forEach { (d, s) ->
                assertEquals(2 * s.n3, d.n3)
                assertEquals(2 * s.scored, d.scored)
                assertEquals(2 * s.evaluated, d.evaluated)
            }
        }
    }

    private fun randomCounts(random: Random): Counts {
        val evaluated = random.nextInt(MAX_ALARMS)
        val triggers = if (evaluated == 0) 0 else random.nextInt(evaluated + 1)
        val scored = if (triggers == 0) 0 else random.nextInt(triggers + 1)
        val n3 = if (scored == 0) 0 else random.nextInt(minOf(scored, 2) + 1)
        return Counts(n3, scored, triggers, evaluated)
    }

    private companion object {
        const val SEED = 20_260_101L
        const val ROUNDS = 50
        const val MIN_SUBJECTS = 3
        const val EXTRA_SUBJECTS = 10
        const val MAX_ALARMS = 12
    }
}
