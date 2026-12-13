package io.github.alien2003.cotorra.cli.walch

import io.github.alien2003.cotorra.algo.detector.ALGO_VERSION
import java.util.Locale

/**
 * The aggregate report of protocol sections 7-9 (Markdown and CSV tables). Contains counts, shares, quantiles and
 * public subject ids only, never raw samples, and no local paths.
 */
class WalchReport(
    private val analysis: Analysis,
) {
    /** The whole report as Markdown. */
    fun markdown(): String {
        val lines = ArrayList<String>()
        header(lines)
        nights(lines)
        excludedAlarms(lines)
        primary(lines)
        folds(lines)
        finalParameters(lines)
        SecondaryReport(analysis).appendTo(lines)
        notes(lines)
        return lines.joinToString("\n", postfix = "\n")
    }

    /** Fold choices as CSV. */
    fun foldsCsv(): String = foldTable().csv()

    /** S13 as CSV. */
    fun subjectsCsv(): String = SecondaryReport(analysis).subjectTable().csv()

    /** S14 as CSV. */
    fun gridCsv(): String = SecondaryReport(analysis).gridTable().csv()

    private fun header(lines: MutableList<String>) {
        val base = AlarmSimulator.WALCH_BASE
        lines += "# Walch simulation report"
        lines += ""
        lines += "Produced by `algo-cli walch-sim` (protocol `docs/prereg/walch-protocol.md`, detector ADR 0006). Not a medical device."
        lines += ""
        lines += "- `ALGO_VERSION`: $ALGO_VERSION"
        lines += "- Fixed parameters: ADR 0006 start values with `hrHoldSeconds` = ${base.hrHoldSeconds} (interval-sampled HR)."
        lines += "- `paramsHash` of the start parameters (NORMAL, hold ${base.hrHoldSeconds} s): `${base.paramsHash()}`"
        lines += "- Bootstrap: ${analysis.resamples} resamples of subjects, seed ${Bootstrap.SEED}."
        lines += "- Chance levels (S8): ${Chance.DRAWS_PER_ALARM} draws per alarm, seed ${Chance.SEED}."
        lines += "- Primary: LOSO over the included subjects, morning stratum (last 3 deadlines), window 30 min, `LIGHT_SLEEP`."
        lines += ""
    }

    private fun nights(lines: MutableList<String>) {
        lines += "## 1. Nights"
        lines += ""
        val table = Table(listOf("subject", "status", "deadlines", "morning alarms", "SO (h)", "FA (h)", "ME (h)"))
        val runs = analysis.runs.associateBy { it.id }
        for (row in analysis.manifest) {
            val run = runs[row.subject]
            table.row(
                listOf(
                    row.subject,
                    row.status,
                    run?.slots?.size?.toString() ?: "-",
                    run?.slots?.count { it.morning }?.toString() ?: "-",
                    hours(run?.onsetMs),
                    hours(run?.finalAwakeningMs),
                    hours(run?.motionEndMs),
                ),
            )
        }
        lines += table.markdown()
        val excluded = analysis.manifest.filter { !it.ok }
        lines += ""
        lines += "Excluded nights: ${excluded.size} (reasons in the status column)."
        val noDeadlines = analysis.runs.filter { it.slots.isEmpty() }.map { it.id }
        lines += "Included nights without any deadline (no `SO` or no room before `min(FA, ME)`): ${listText(noDeadlines)}."
        lines += ""
    }

    private fun excludedAlarms(lines: MutableList<String>) {
        lines += "## 2. Excluded alarms (more than 20 % unscored epochs in the window, protocol section 3)"
        lines += ""
        val table = Table(listOf("subject", "j", "window (min)", "deadline (h since PSG start)", "unscored share"))
        for (run in analysis.runs) {
            for (e in run.excludedAlarms) {
                table.row(listOf(run.id, e.j.toString(), e.windowMinutes.toString(), hours(e.deadlineMs), Fmt.pct(e.unscoredShare)))
            }
        }
        lines += if (table.size == 0) listOf("None.") else table.markdown()
        val zero =
            analysis.runs.indices
                .filter { analysis.heldOutCounts[it].evaluated == 0 }
                .map { analysis.runs[it].id }
        lines += ""
        lines += "Subjects with 0 evaluated primary alarms: ${listText(zero)}."
        lines += ""
    }

    private fun primary(lines: MutableList<String>) {
        val pooled = analysis.heldOut
        lines += "## 3. Primary endpoints (LOSO, pooled over the held-out subjects)"
        lines += ""
        val table = Table(listOf("endpoint", "point estimate", "nested 95 % CI", "conditional on the fold choices 95 % CI"))
        val names = listOf("P1 (N3 share of scored smart triggers)", "P2 (early share)", "P1w (per night)", "P2w (per night)")
        val points = listOf(Fmt.ratio(pooled.p1), Fmt.ratio(pooled.p2), Fmt.pct(pooled.p1w), Fmt.pct(pooled.p2w))
        for (i in names.indices) {
            table.row(listOf(names[i], points[i], Fmt.interval(analysis.nested[i]), Fmt.interval(analysis.conditional[i])))
        }
        lines += table.markdown()
        lines += ""
        val verdict = if (analysis.success) "SUCCESS" else "PARTIAL / FAILURE"
        lines += "Protocol section 9 on the point estimates (P1 <= 5 % and P2 >= 60 %): **$verdict**."
        lines += "Success on point estimates is weak evidence; read it with the nested CI and the per-night values."
        lines += ""
    }

    private fun folds(lines: MutableList<String>) {
        lines += "## 4. Fold choices"
        lines += ""
        lines += foldTable().markdown()
        lines += ""
        val frequency = Table(listOf("set", "folds"))
        analysis.folds
            .groupingBy { it.set.label }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .forEach { frequency.row(listOf(it.key, it.value.toString())) }
        lines += frequency.markdown()
        val edges = analysis.folds.count { it.gridEdge }
        lines += ""
        val edgeNote = if (edges > 0) " (optimum may lie outside the grid)" else ""
        lines += "Folds whose choice lies at a grid end in the direction of its optimisation: $edges of ${analysis.folds.size}$edgeNote."
        lines += ""
    }

    private fun foldTable(): Table {
        val table = Table(listOf("subject", "set", "branch", "grid edge"))
        analysis.runs.indices.forEach { s ->
            val choice = analysis.folds[s]
            table.row(listOf(analysis.runs[s].id, choice.set.label, choice.branch.name, choice.gridEdge.toString()))
        }
        return table
    }

    private fun finalParameters(lines: MutableList<String>) {
        val choice = analysis.finalChoice
        val inSample = Pooled.of(analysis.primaryCounts.map { it[choice.index] })
        val low = ParamGrid.low(choice.set)
        val high = ParamGrid.high(choice.set)
        lines += "## 5. Final parameters (rule applied to all included subjects)"
        lines += ""
        val edgeNote = if (choice.gridEdge) "; optimum may lie outside the grid" else ""
        lines += "- NORMAL: ${choice.set.label} (branch ${choice.branch.name})$edgeNote."
        lines += "- In-sample (optimistic): P1 ${Fmt.ratio(inSample.p1)}, P2 ${Fmt.ratio(inSample.p2)}."
        lines += "- In-sample per night (optimistic): P1w ${Fmt.pct(inSample.p1w)}, P2w ${Fmt.pct(inSample.p2w)}."
        lines += "- LOW: ${low.label}${notInGrid(low)}"
        lines += "- HIGH: ${high.label}${notInGrid(high)}"
        lines += ""
    }

    private fun notes(lines: MutableList<String>) {
        lines += "## Notes"
        lines += ""
        lines += "- Stage at an instant `t` = label of the PSG epoch containing `[t - 10 s, t)`."
        lines += "  Used for the trigger, deadline, ring time (S12), gentle start (S9) and pre-movement (S17) stages."
        lines += "- A ring decided on the epoch ending at the deadline is not a smart trigger (late-decision rule, ADR 0006 section 9)."
        lines += "- UB1 clusters are the subjects of the training set, those without evaluated alarms included."
        lines += "- Limitations: protocol section 11."
        lines += ""
    }

    /** Formatting helpers shared with [SecondaryReport]. */
    companion object {
        private const val MS_PER_HOUR_DOUBLE = 3_600_000.0

        /** Hours since PSG start with 2 decimals, `-` for null. */
        fun hours(ms: Long?): String = ms?.let { String.format(Locale.ROOT, "%.2f", it / MS_PER_HOUR_DOUBLE) } ?: "-"

        /** A list of ids, `none` when empty. */
        fun listText(ids: List<String>): String = if (ids.isEmpty()) "none" else ids.joinToString(", ")

        /** ` (not evaluated in-grid)` for an out-of-grid set. */
        fun notInGrid(set: ParamSet): String = if (set.inGrid) "" else " (not evaluated in-grid)"
    }
}
