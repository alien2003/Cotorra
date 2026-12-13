package io.github.alien2003.cotorra.cli.walch

import kotlin.math.sqrt

/**
 * Pooled results of one grid set on a set of subjects, as the selection rule sees them (protocol section 8, step 0).
 *
 * @property set The parameter set.
 * @property n3 N3 smart triggers.
 * @property scored Scored smart triggers (`nTrig`).
 * @property triggers Evaluated alarms with a smart trigger.
 * @property evaluated Evaluated alarms.
 * @property ub1 One-sided 95 % upper bound of P1 (subject-clustered delta method); NaN when P1 is undefined.
 */
data class SetStats(
    val set: ParamSet,
    val n3: Long,
    val scored: Long,
    val triggers: Long,
    val evaluated: Long,
    val ub1: Double,
) {
    /** P1. */
    val p1: Ratio
        get() = Ratio(n3, scored)

    /** P2. */
    val p2: Ratio
        get() = Ratio(triggers, evaluated)
}

/** Which branch of the selection rule chose the set. */
enum class SelectionBranch {
    /** Rule 2: the best P2 among qualifying sets. */
    QUALIFYING,

    /** Rule 3 among sets with at least 30 scored triggers. */
    LOWEST_P1,

    /** Rule 3 among sets with at least 1 scored trigger (no set has 30). */
    LOWEST_P1_FEW_TRIGGERS,

    /** No set has a scored trigger: highest P2, then the strictest (not specified by the protocol; hypothesis). */
    NO_TRIGGERS,
}

/**
 * The chosen set.
 *
 * @property index Index in [ParamGrid.GRID].
 * @property branch The rule branch.
 * @property gridEdge The chosen set has a parameter at the grid end in the direction of its optimisation (rule 4).
 */
data class Selection(
    val index: Int,
    val branch: SelectionBranch,
    val gridEdge: Boolean,
) {
    /** The chosen set. */
    val set: ParamSet
        get() = ParamGrid.GRID[index]
}

/** The selection rule of protocol section 8 as an algorithm; ties compared on exact rational values. */
object SelectionRule {
    /** A set qualifies only with at least 30 scored smart triggers. */
    const val MIN_SCORED_TRIGGERS: Long = 30L

    /** One-sided 95 % normal quantile of the upper bound. */
    const val Z_ONE_SIDED_95: Double = 1.645

    /** `UB1 <= 10 %`. */
    const val UB1_LIMIT: Double = 0.10

    /** `P1 <= 5 %` is `20 * n3 <= scored`. */
    private const val P1_TARGET_INVERSE = 20L

    /** The 0.5-pp tie margin is `1 / 200`. */
    private const val TIE_MARGIN_INVERSE = 200L

    /** Applies the rule to [stats], one entry per grid set in grid order. */
    fun select(stats: List<SetStats>): Selection {
        val qualifying = stats.indices.filter { qualifies(stats[it]) }
        return if (qualifying.isNotEmpty()) byP2(stats, qualifying) else byP1(stats)
    }

    /** Rule 1: `nTrig >= 30`, P1 <= 5 % and UB1 <= 10 %. */
    fun qualifies(stats: SetStats): Boolean =
        stats.scored >= MIN_SCORED_TRIGGERS && P1_TARGET_INVERSE * stats.n3 <= stats.scored && stats.ub1 <= UB1_LIMIT

    /**
     * `UB1 = P1 + 1.645 * sqrt(V)`, `V = n / (n - 1) * sum_i (a_i - P1 * b_i)^2 / (sum_i b_i)^2`, from the sums
     * `a = sum a_i`, `b = sum b_i`, `saa = sum a_i^2`, `sab = sum a_i b_i`, `sbb = sum b_i^2` over the [subjects]
     * clusters. NaN when P1 is undefined or there are fewer than 2 subjects.
     */
    fun upperBound(sums: ClusterSums): Double {
        val (a, b) = sums.n3 to sums.scored
        val n = sums.subjects
        return if (b <= 0L || n < 2) {
            Double.NaN
        } else {
            val p = a.toDouble() / b
            val squares = (sums.saa - 2 * p * sums.sab + p * p * sums.sbb).coerceAtLeast(0.0)
            val v = n.toDouble() / (n - 1) * squares / (b.toDouble() * b)
            p + Z_ONE_SIDED_95 * sqrt(v)
        }
    }

    private fun byP2(
        stats: List<SetStats>,
        candidates: List<Int>,
    ): Selection {
        val best = candidates.maxWith(p2Order(stats))
        val (tBest, eBest) = fraction(stats[best].triggers, stats[best].evaluated)
        val ties =
            candidates.filter {
                val (t, e) = fraction(stats[it].triggers, stats[it].evaluated)
                TIE_MARGIN_INVERSE * t * eBest >= TIE_MARGIN_INVERSE * tBest * e - e * eBest
            }
        val chosen = ties.sortedWith(p1Order(stats).then(strictnessDescending(stats))).first()
        return Selection(chosen, SelectionBranch.QUALIFYING, ParamGrid.atLooserEnd(stats[chosen].set))
    }

    private fun byP1(stats: List<SetStats>): Selection {
        val enough = stats.indices.filter { stats[it].scored >= MIN_SCORED_TRIGGERS }
        val some = stats.indices.filter { stats[it].scored >= 1L }
        val (candidates, branch) =
            when {
                enough.isNotEmpty() -> enough to SelectionBranch.LOWEST_P1
                some.isNotEmpty() -> some to SelectionBranch.LOWEST_P1_FEW_TRIGGERS
                else -> stats.indices.toList() to SelectionBranch.NO_TRIGGERS
            }
        val order = p2Order(stats).reversed().then(strictnessDescending(stats))
        val chosen =
            if (branch == SelectionBranch.NO_TRIGGERS) {
                candidates.sortedWith(order).first()
            } else {
                val best = candidates.minWith(p1Order(stats))
                val (aBest, bBest) = stats[best].n3 to stats[best].scored
                val ties =
                    candidates.filter {
                        val (a, b) = stats[it].n3 to stats[it].scored
                        TIE_MARGIN_INVERSE * a * bBest <= TIE_MARGIN_INVERSE * aBest * b + b * bBest
                    }
                ties.sortedWith(order).first()
            }
        return Selection(chosen, branch, ParamGrid.atStricterEnd(stats[chosen].set))
    }

    /** P2 ascending (an undefined P2 counts as 0). */
    private fun p2Order(stats: List<SetStats>): Comparator<Int> =
        Comparator { x, y ->
            val (tx, ex) = fraction(stats[x].triggers, stats[x].evaluated)
            val (ty, ey) = fraction(stats[y].triggers, stats[y].evaluated)
            (tx * ey).compareTo(ty * ex)
        }

    /** P1 ascending (only used on sets with scored triggers). */
    private fun p1Order(stats: List<SetStats>): Comparator<Int> =
        Comparator { x, y ->
            (stats[x].n3 * stats[y].scored).compareTo(stats[y].n3 * stats[x].scored)
        }

    /** `kMove` descending, `nLight` descending, `hrFactor` rank descending. */
    private fun strictnessDescending(stats: List<SetStats>): Comparator<Int> =
        compareByDescending<Int> { stats[it].set.kMove }
            .thenByDescending { stats[it].set.nLight }
            .thenByDescending { ParamGrid.hrRank(stats[it].set) }

    private fun fraction(
        num: Long,
        den: Long,
    ): Pair<Long, Long> = if (den > 0L) num to den else 0L to 1L
}

/**
 * Sums over subject clusters (with multiplicities) for one set: counts and the second moments of `UB1`.
 *
 * @property n3 `sum a_i`.
 * @property scored `sum b_i`.
 * @property triggers Smart triggers.
 * @property evaluated Evaluated alarms.
 * @property saa `sum a_i^2`.
 * @property sab `sum a_i b_i`.
 * @property sbb `sum b_i^2`.
 * @property subjects Number of subject clusters `n`.
 */
data class ClusterSums(
    val n3: Long = 0L,
    val scored: Long = 0L,
    val triggers: Long = 0L,
    val evaluated: Long = 0L,
    val saa: Double = 0.0,
    val sab: Double = 0.0,
    val sbb: Double = 0.0,
    val subjects: Int = 0,
) {
    /** These sums plus (sign 1) or minus (sign -1) one subject's [counts] taken [multiplicity] times. */
    fun with(
        counts: Counts,
        multiplicity: Int,
        sign: Int = 1,
    ): ClusterSums {
        val m = (multiplicity * sign).toLong()
        val a = counts.n3.toDouble()
        val b = counts.scored.toDouble()
        return ClusterSums(
            n3 = n3 + m * counts.n3,
            scored = scored + m * counts.scored,
            triggers = triggers + m * counts.triggers,
            evaluated = evaluated + m * counts.evaluated,
            saa = saa + m * a * a,
            sab = sab + m * a * b,
            sbb = sbb + m * b * b,
            subjects = subjects + multiplicity * sign,
        )
    }

    /** The selection view of these sums for [set]. */
    fun stats(set: ParamSet): SetStats = SetStats(set, n3, scored, triggers, evaluated, SelectionRule.upperBound(this))

    /** Sums over lists. */
    companion object {
        /** Sums over [subjects], each once. */
        fun of(subjects: List<Counts>): ClusterSums = subjects.fold(ClusterSums()) { sums, counts -> sums.with(counts, 1) }
    }
}

/**
 * Leave-one-subject-out over per-subject counts `[subject][grid set]` with multiplicities (protocol section 8). The
 * held-out subject is left out with all its copies.
 */
class LosoPool(
    private val counts: List<List<Counts>>,
    multiplicity: IntArray = IntArray(counts.size) { 1 },
) {
    private val totals: List<ClusterSums> =
        ParamGrid.GRID.indices.map { k ->
            counts.indices.fold(ClusterSums()) { sums, s ->
                if (multiplicity[s] > 0) sums.with(counts[s][k], multiplicity[s]) else sums
            }
        }

    /** The rule applied to every subject of the pool (final parameters). */
    fun selectAll(): Selection = SelectionRule.select(ParamGrid.GRID.indices.map { totals[it].stats(ParamGrid.GRID[it]) })

    /** The rule applied to the pool without all [copies] copies of subject [heldOut] (one LOSO fold). */
    fun selectWithout(
        heldOut: Int,
        copies: Int,
    ): Selection =
        SelectionRule.select(
            ParamGrid.GRID.indices.map { k -> totals[k].with(counts[heldOut][k], copies, -1).stats(ParamGrid.GRID[k]) },
        )

    /** Per-set selection views of the whole pool (S14). */
    fun allStats(): List<SetStats> = ParamGrid.GRID.indices.map { totals[it].stats(ParamGrid.GRID[it]) }
}
