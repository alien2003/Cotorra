package io.github.alien2003.cotorra.cli.walch

/** PSG stage of one 30-s epoch after the mapping of protocol section 4 (0 W, 1 N1, 2 N2, 3 and 4 N3, 5 REM). */
enum class PsgStage {
    W,
    N1,
    N2,
    N3,
    REM,

    /** -1, 6, any other code and non-integer codes; also every time outside the label rows. */
    UNSCORED,
    ;

    /** Whether the epoch has a sleep stage or wake. */
    val scored: Boolean
        get() = this != UNSCORED

    /** Scored and not wake. */
    val sleep: Boolean
        get() = scored && this != W

    /** Mapping of the label codes. */
    companion object {
        private const val CODE_W = 0
        private const val CODE_N1 = 1
        private const val CODE_N2 = 2
        private const val CODE_N3 = 3
        private const val CODE_N4 = 4
        private const val CODE_REM = 5

        /** The stage of a label [code] as written in `<id>.labels.csv`. */
        fun fromCode(code: Double): PsgStage {
            val integral = code.isFinite() && code == Math.rint(code)
            return if (integral) fromInt(code.toInt()) else UNSCORED
        }

        private fun fromInt(code: Int): PsgStage =
            when (code) {
                CODE_W -> W
                CODE_N1 -> N1
                CODE_N2 -> N2
                CODE_N3, CODE_N4 -> N3
                CODE_REM -> REM
                else -> UNSCORED
            }
    }
}

/**
 * The labels of one night: PSG epoch `i` covers `[30 i, 30 (i + 1))` s since PSG start (protocol section 4).
 *
 * @property stages One stage per label row, row `i` at `t = 30 i` s.
 */
class Hypnogram(
    val stages: List<PsgStage>,
) {
    /** End of the last label row, ms since PSG start. */
    val endMs: Long
        get() = stages.size * PSG_EPOCH_MS

    /** Stage of PSG epoch [index]; [PsgStage.UNSCORED] outside the label rows. */
    fun stage(index: Long): PsgStage = if (index >= 0 && index < stages.size) stages[index.toInt()] else PsgStage.UNSCORED

    /** Stage of the PSG epoch containing the instant [tMs]. */
    fun containing(tMs: Long): PsgStage = stage(Math.floorDiv(tMs, PSG_EPOCH_MS))

    /**
     * Stage "at" [tMs] in the sense of protocol section 5: the PSG epoch containing the 10-s epoch `[t - 10 s, t)` that
     * ends at [tMs] (stage at trigger, at deadline, at ring time).
     */
    fun before(tMs: Long): PsgStage = containing(tMs - DETECTOR_EPOCH_MS)

    /** Stages of the PSG epochs lying inside `[fromMs, toMs)`. */
    fun epochs(
        fromMs: Long,
        toMs: Long,
    ): List<PsgStage> {
        val first = Math.floorDiv(fromMs + PSG_EPOCH_MS - 1, PSG_EPOCH_MS)
        val end = Math.floorDiv(toMs, PSG_EPOCH_MS)
        return (first until end).map { stage(it) }
    }

    /** Share of unscored PSG epochs inside `[fromMs, toMs)` (alarm exclusion, protocol section 3). */
    fun unscoredShare(
        fromMs: Long,
        toMs: Long,
    ): Double {
        val epochs = epochs(fromMs, toMs)
        return if (epochs.isEmpty()) 1.0 else epochs.count { !it.scored }.toDouble() / epochs.size
    }

    /** Time constants. */
    companion object {
        /** PSG epoch, ms. */
        const val PSG_EPOCH_MS: Long = 30_000L

        /** Detector epoch, ms. */
        const val DETECTOR_EPOCH_MS: Long = 10_000L
    }
}
