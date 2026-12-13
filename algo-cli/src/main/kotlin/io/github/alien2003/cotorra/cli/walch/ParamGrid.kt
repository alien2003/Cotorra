package io.github.alien2003.cotorra.cli.walch

import io.github.alien2003.cotorra.algo.detector.DetectorParams
import java.util.Locale

/**
 * One point of the parameter grid of protocol section 6, or an out-of-grid LOW / HIGH of section 9.
 *
 * @property kMove Movement threshold in robust z units.
 * @property nLight Movement epochs in 5 min.
 * @property hrFactor Heart-rate factor; `null` = off.
 * @property inGrid Whether the set is one of the 64 grid sets.
 */
data class ParamSet(
    val kMove: Double,
    val nLight: Int,
    val hrFactor: Double?,
    val inGrid: Boolean = true,
) {
    /** `hrFactor` as text (`off` when disabled). */
    val hrLabel: String
        get() = hrFactor?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "off"

    /** Human-readable label, e.g. `kMove=2.5 nLight=3 hrFactor=1.15`. */
    val label: String
        get() = String.format(Locale.ROOT, "kMove=%.1f nLight=%d hrFactor=%s%s", kMove, nLight, hrLabel, if (inGrid) "" else " (off grid)")

    /** Compact id for result files, e.g. `k2.5-n3-h1.15`. */
    val id: String
        get() = String.format(Locale.ROOT, "k%.1f-n%d-h%s", kMove, nLight, hrLabel)

    /** [base] with this set's three tuned parameters. */
    fun params(base: DetectorParams): DetectorParams = base.copy(kMove = kMove, nLight = nLight, hrFactor = hrFactor)
}

/** The pre-registered grid (protocol section 6) and the LOW / HIGH derivation (section 9). */
object ParamGrid {
    /** `kMove` values, ascending (= stricter). */
    val K_MOVES: List<Double> = listOf(K_2_0, K_2_5, K_3_0, K_3_5)

    /** `nLight` values, ascending (= stricter). */
    val N_LIGHTS: List<Int> = listOf(N_2, N_3, N_4, N_5)

    /** `hrFactor` values in strictness order 1.10 < 1.15 < 1.20 < off (`null`). */
    val HR_FACTORS: List<Double?> = listOf(HR_1_10, HR_1_15, HR_1_20, null)

    /** The 64 sets in grid order (`kMove`, then `nLight`, then `hrFactor`, each ascending). */
    val GRID: List<ParamSet> = K_MOVES.flatMap { k -> N_LIGHTS.flatMap { n -> HR_FACTORS.map { h -> ParamSet(k, n, h) } } }

    /** The only possible out-of-grid LOW: NORMAL at the stricter end of all three parameters. */
    val OUT_OF_GRID_LOW: ParamSet = ParamSet(K_3_5 + K_MOVE_STEP, N_5 + 1, null, inGrid = false)

    /** The only possible out-of-grid HIGH: NORMAL at the looser end of all three parameters. */
    val OUT_OF_GRID_HIGH: ParamSet = ParamSet(K_2_0 - K_MOVE_STEP, N_2 - 1, HR_1_10, inGrid = false)

    /** Every simulated set: the grid (indices 0..63), then the two possible out-of-grid sets. */
    val SIMULATED: List<ParamSet> = GRID + listOf(OUT_OF_GRID_LOW, OUT_OF_GRID_HIGH)

    /** Strictness rank of `hrFactor`: 0 for 1.10 .. 3 for off. */
    fun hrRank(set: ParamSet): Int = HR_FACTORS.indexOf(set.hrFactor)

    /** Index of [set] in [SIMULATED]. */
    fun indexOf(set: ParamSet): Int {
        val index = SIMULATED.indexOf(set)
        require(index >= 0) { "${set.label} is not simulated" }
        return index
    }

    /** LOW = one grid step stricter in each parameter, clamped; moved past the grid end if equal to [normal]. */
    fun low(normal: ParamSet): ParamSet = shifted(normal, 1)

    /** HIGH = one grid step looser in each parameter, clamped; moved past the grid end if equal to [normal]. */
    fun high(normal: ParamSet): ParamSet = shifted(normal, -1)

    /** Whether [set] has a parameter at the looser grid end (rule 2 optimises towards it). */
    fun atLooserEnd(set: ParamSet): Boolean =
        set.kMove == K_MOVES.first() || set.nLight == N_LIGHTS.first() || set.hrFactor == HR_FACTORS.first()

    /** Whether [set] has a parameter at the stricter grid end (rule 3 optimises towards it). */
    fun atStricterEnd(set: ParamSet): Boolean = set.kMove == K_MOVES.last() || set.nLight == N_LIGHTS.last() || set.hrFactor == null

    private fun shifted(
        normal: ParamSet,
        direction: Int,
    ): ParamSet {
        require(normal.inGrid) { "LOW / HIGH are derived from a grid set" }
        val k = K_MOVES[(K_MOVES.indexOf(normal.kMove) + direction).coerceIn(0, K_MOVES.lastIndex)]
        val n = N_LIGHTS[(N_LIGHTS.indexOf(normal.nLight) + direction).coerceIn(0, N_LIGHTS.lastIndex)]
        val h = HR_FACTORS[(HR_FACTORS.indexOf(normal.hrFactor) + direction).coerceIn(0, HR_FACTORS.lastIndex)]
        val clamped = ParamSet(k, n, h)
        return if (clamped != normal) {
            clamped
        } else {
            ParamSet(normal.kMove + direction * K_MOVE_STEP, (normal.nLight + direction).coerceAtLeast(1), normal.hrFactor, inGrid = false)
        }
    }
}

private const val K_MOVE_STEP = 0.5
private const val K_2_0 = 2.0
private const val K_2_5 = 2.5
private const val K_3_0 = 3.0
private const val K_3_5 = 3.5
private const val N_2 = 2
private const val N_3 = 3
private const val N_4 = 4
private const val N_5 = 5
private const val HR_1_10 = 1.10
private const val HR_1_15 = 1.15
private const val HR_1_20 = 1.20
