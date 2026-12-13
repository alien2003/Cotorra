package io.github.alien2003.cotorra.cli.walch

/**
 * A hand-made results table with the hand-computed choice (protocol section 10, check 10).
 *
 * @property name What the table exercises.
 * @property stats One entry per grid set, in grid order.
 * @property expected The hand-computed choice.
 * @property branch The expected rule branch.
 * @property gridEdge The expected grid-edge flag.
 */
data class SelectionCase(
    val name: String,
    val stats: List<SetStats>,
    val expected: ParamSet,
    val branch: SelectionBranch,
    val gridEdge: Boolean,
)

/**
 * The hand-made tables of check 10. Sets not listed have no trigger in 100 evaluated alarms. Every expected choice is
 * computed by hand in the comments, on exact ratios.
 */
object SelectionFixtures {
    private const val NO_UB = Double.NaN
    private const val UB_LOW = 0.06
    private const val UB_OK = 0.09
    private const val UB_HIGH = 0.11
    private const val UB_FAR = 0.20

    /** Per-subject `(a_i, b_i)` = (1, 10), (0, 10), (2, 20): P1 = 3/40, UB1 = 0.075 + 1.645 * sqrt(0.0008203125). */
    val UB1_SUBJECTS: List<Counts> = listOf(Counts(n3 = 1, scored = 10), Counts(n3 = 0, scored = 10), Counts(n3 = 2, scored = 20))

    /** The hand-computed UB1 of [UB1_SUBJECTS]. */
    const val UB1_EXPECTED: Double = 0.12211460636376473

    /** All cases. */
    val CASES: List<SelectionCase>
        get() = listOf(nearTies(), looseEdge(), noQualifying(), fewTriggers(), noTriggers())

    /**
     * Qualifying sets with near-ties in P2 and P1, a set with 0 triggers, one with 3 scored triggers and 0 N3, one excluded by
     * UB1, and `hrFactor` off deciding the final tie.
     *
     * Qualifying: (2.0,3,1.15) P2 62 % = P2max; (3.0,4,1.20) 61.6 %; (3.0,4,off) 61.8 %; (2.5,3,off) 61.5 % (exactly on
     * the margin); (3.5,2,1.10) 61.45 % (within 0.5 pp of 61.8 % but not of P2max: outside the tie set). Tie set P1:
     * 5 %, 2.5 %, 2.5 %, 2.5 %; kMove 3.0, 3.0 > 2.5; nLight 4 = 4; hrFactor off > 1.20: (3.0,4,off). No grid edge
     * (rule 2 optimises towards the looser end; none of 3.0, 4, off is there).
     */
    fun nearTies(): SelectionCase =
        SelectionCase(
            "qualifying near-ties, 0 and 3 triggers, UB1 > 10 %, hrFactor off",
            table(
                SetStats(set(K2_0, N3, H1_15), n3 = 2, scored = 40, triggers = 62, evaluated = 100, ub1 = UB_OK),
                SetStats(set(K3_0, N4, H1_20), n3 = 1, scored = 40, triggers = 616, evaluated = 1000, ub1 = UB_LOW),
                SetStats(set(K3_0, N4, null), n3 = 1, scored = 40, triggers = 618, evaluated = 1000, ub1 = UB_LOW),
                SetStats(set(K2_5, N3, null), n3 = 1, scored = 40, triggers = 615, evaluated = 1000, ub1 = UB_LOW),
                SetStats(set(K3_5, N2, H1_10), n3 = 0, scored = 35, triggers = 1229, evaluated = 2000, ub1 = 0.0),
                SetStats(set(K2_5, N5, H1_15), n3 = 0, scored = 3, triggers = 90, evaluated = 100, ub1 = 0.0),
                SetStats(set(K3_5, N5, H1_20), n3 = 2, scored = 40, triggers = 70, evaluated = 100, ub1 = UB_HIGH),
            ),
            set(K3_0, N4, null),
            SelectionBranch.QUALIFYING,
            false,
        )

    /** A single qualifying set at the looser `kMove` end: chosen, grid edge flagged. */
    fun looseEdge(): SelectionCase =
        SelectionCase(
            "grid-edge winner of rule 2",
            table(SetStats(set(K2_0, N4, H1_15), n3 = 1, scored = 40, triggers = 65, evaluated = 100, ub1 = UB_LOW)),
            set(K2_0, N4, H1_15),
            SelectionBranch.QUALIFYING,
            true,
        )

    /**
     * No qualifying set; rule 3 among sets with >= 30 scored triggers. P1: (3.5,5,off) 3/30 = 10 %; (3.5,4,off) 4/39 =
     * 10.26 % (within 0.5 pp); (3.0,5,off) 4/38 = 10.53 % (outside, despite P2 50 %). Tie set by P2: (3.5,4,off) 35 % >
     * 30 %. Stricter end (kMove 3.5, off): grid edge.
     */
    fun noQualifying(): SelectionCase =
        SelectionCase(
            "no qualifying set, rule 3",
            table(
                SetStats(set(K3_5, N5, null), n3 = 3, scored = 30, triggers = 30, evaluated = 100, ub1 = UB_FAR),
                SetStats(set(K3_5, N4, null), n3 = 4, scored = 39, triggers = 35, evaluated = 100, ub1 = UB_FAR),
                SetStats(set(K3_0, N5, null), n3 = 4, scored = 38, triggers = 50, evaluated = 100, ub1 = UB_FAR),
                SetStats(set(K2_0, N2, H1_10), n3 = 0, scored = 5, triggers = 50, evaluated = 100, ub1 = 0.0),
            ),
            set(K3_5, N4, null),
            SelectionBranch.LOWEST_P1,
            true,
        )

    /**
     * No set reaches 30 scored triggers: rule 3 among sets with >= 1. P1 0/3 and 0/5 tie at 0, 1/4 is outside; by P2
     * (2.5,2,1.10) 12 % > (2.0,2,1.10) 10 %. Not at the stricter end.
     */
    fun fewTriggers(): SelectionCase =
        SelectionCase(
            "fewer than 30 triggers everywhere",
            table(
                SetStats(set(K2_0, N2, H1_10), n3 = 0, scored = 3, triggers = 10, evaluated = 100, ub1 = 0.0),
                SetStats(set(K2_5, N2, H1_10), n3 = 0, scored = 5, triggers = 12, evaluated = 100, ub1 = 0.0),
                SetStats(set(K3_0, N3, H1_15), n3 = 1, scored = 4, triggers = 40, evaluated = 100, ub1 = UB_FAR),
            ),
            set(K2_5, N2, H1_10),
            SelectionBranch.LOWEST_P1_FEW_TRIGGERS,
            false,
        )

    /** No scored trigger at all: every P2 is 0, so the strictest set (3.5,5,off) is chosen, at the stricter end. */
    fun noTriggers(): SelectionCase =
        SelectionCase("no trigger at all", table(), set(K3_5, N5, null), SelectionBranch.NO_TRIGGERS, true)

    /** LOW / HIGH derivations `normal -> (low, high)` computed by hand (protocol section 9). */
    val LEVELS: List<Triple<ParamSet, ParamSet, ParamSet>>
        get() =
            listOf(
                Triple(set(K2_5, N3, H1_15), set(K3_0, N4, H1_20), set(K2_0, N2, H1_10)),
                Triple(set(K3_5, N5, null), ParamSet(K3_5 + STEP, N5 + 1, null, inGrid = false), set(K3_0, N4, H1_20)),
                Triple(set(K2_0, N2, H1_10), set(K2_5, N3, H1_15), ParamSet(K2_0 - STEP, N2 - 1, H1_10, inGrid = false)),
                Triple(set(K3_5, N2, H1_10), set(K3_5, N3, H1_15), set(K3_0, N2, H1_10)),
            )

    private fun set(
        kMove: Double,
        nLight: Int,
        hrFactor: Double?,
    ): ParamSet = ParamSet(kMove, nLight, hrFactor)

    private fun table(vararg entries: SetStats): List<SetStats> {
        val bySet = entries.associateBy { it.set }
        return ParamGrid.GRID.map { bySet[it] ?: SetStats(it, 0L, 0L, 0L, DEFAULT_EVALUATED, NO_UB) }
    }

    private const val DEFAULT_EVALUATED = 100L
    private const val STEP = 0.5
    private const val K2_0 = 2.0
    private const val K2_5 = 2.5
    private const val K3_0 = 3.0
    private const val K3_5 = 3.5
    private const val N2 = 2
    private const val N3 = 3
    private const val N4 = 4
    private const val N5 = 5
    private const val H1_10 = 1.10
    private const val H1_15 = 1.15
    private const val H1_20 = 1.20
}
