package io.github.alien2003.cotorra.cli.walch

import io.github.alien2003.cotorra.algo.numeric.RobustStats
import java.util.Random

/**
 * A percentile interval.
 *
 * @property low 2.5th percentile.
 * @property high 97.5th percentile.
 * @property undefined Resamples in which the endpoint was undefined (left out of the percentiles).
 */
data class Interval(
    val low: Double,
    val high: Double,
    val undefined: Int,
)

/**
 * The LOSO evaluation of protocol section 8 and its 95 % confidence intervals (percentile method, seed 0, 10 000
 * resamples of subjects with replacement).
 */
object Bootstrap {
    /** Resamples. */
    const val RESAMPLES: Int = 10_000

    /** Seed. */
    const val SEED: Long = 0L

    private const val LOW_PERCENTILE = 2.5
    private const val HIGH_PERCENTILE = 97.5
    private const val ENDPOINTS = 4

    /** LOSO fold choices: one selection per subject of [counts] (`[subject][grid set]`). */
    fun folds(counts: List<List<Counts>>): List<Selection> {
        val pool = LosoPool(counts)
        return counts.indices.map { pool.selectWithout(it, 1) }
    }

    /** The pooled held-out results of the folds [choices]. */
    fun heldOut(
        counts: List<List<Counts>>,
        choices: List<Selection>,
    ): Pooled = Pooled.of(counts.indices.map { counts[it][choices[it].index] })

    /**
     * Nested interval: inside each resample of subjects the full LOSO selection and evaluation is rerun, leaving out
     * all copies of the held-out subject. Intervals of P1, P2, P1w, P2w.
     */
    fun nested(
        counts: List<List<Counts>>,
        resamples: Int = RESAMPLES,
    ): List<Interval> {
        val n = counts.size
        val random = Random(SEED)
        val values = List(ENDPOINTS) { DoubleArray(resamples) }
        for (r in 0 until resamples) {
            val multiplicity = draw(random, n)
            val pool = LosoPool(counts, multiplicity)
            val pooled = Pooled()
            for (s in 0 until n) {
                if (multiplicity[s] > 0) {
                    val choice = pool.selectWithout(s, multiplicity[s])
                    pooled.add(counts[s][choice.index], multiplicity[s])
                }
            }
            store(values, r, pooled)
        }
        return values.map { interval(it) }
    }

    /** Conditional interval: resampling the held-out subjects' results [heldOut] with the fold choices fixed. */
    fun conditional(
        heldOut: List<Counts>,
        resamples: Int = RESAMPLES,
    ): List<Interval> {
        val n = heldOut.size
        val random = Random(SEED)
        val values = List(ENDPOINTS) { DoubleArray(resamples) }
        for (r in 0 until resamples) {
            val multiplicity = draw(random, n)
            val pooled = Pooled()
            for (s in 0 until n) pooled.add(heldOut[s], multiplicity[s])
            store(values, r, pooled)
        }
        return values.map { interval(it) }
    }

    private fun draw(
        random: Random,
        n: Int,
    ): IntArray {
        val multiplicity = IntArray(n)
        repeat(n) { multiplicity[random.nextInt(n)]++ }
        return multiplicity
    }

    private fun store(
        values: List<DoubleArray>,
        r: Int,
        pooled: Pooled,
    ) {
        val endpoints = pooled.endpoints()
        for (i in values.indices) values[i][r] = endpoints[i]
    }

    private fun interval(values: DoubleArray): Interval {
        val defined = values.filter { !it.isNaN() }.toDoubleArray()
        val undefined = values.size - defined.size
        return if (defined.isEmpty()) {
            Interval(Double.NaN, Double.NaN, undefined)
        } else {
            Interval(RobustStats.percentile(defined, LOW_PERCENTILE), RobustStats.percentile(defined, HIGH_PERCENTILE), undefined)
        }
    }
}
