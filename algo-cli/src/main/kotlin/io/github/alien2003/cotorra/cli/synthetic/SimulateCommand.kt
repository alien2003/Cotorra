package io.github.alien2003.cotorra.cli.synthetic

import io.github.alien2003.cotorra.cli.walch.ClusterSums
import io.github.alien2003.cotorra.cli.walch.ParamGrid
import io.github.alien2003.cotorra.cli.walch.SelectionFixtures
import io.github.alien2003.cotorra.cli.walch.SelectionRule
import java.io.PrintStream
import kotlin.math.abs

/** `algo-cli simulate`: the synthetic sanity checks 1-10 of protocol section 10; exit code 1 if any fails. */
object SimulateCommand {
    private const val UB1_TOLERANCE = 1e-12
    private const val MAX_LISTED_FAILURES = 20

    /** Runs every check, prints a result table to [out] and returns the exit code. */
    fun run(out: PrintStream): Int {
        val results = checks()
        out.println("| Check | Name | Result |")
        out.println("|---|---|---|")
        results.forEach { out.println("| ${it.number} | ${it.name} | ${if (it.passed) "pass" else "FAIL (${it.failures.size})"} |") }
        for (result in results) {
            result.info.forEach { out.println("check ${result.number}: $it") }
            result.failures.take(MAX_LISTED_FAILURES).forEach { out.println("check ${result.number} FAILED: $it") }
        }
        val failed = results.count { !it.passed }
        out.println(if (failed == 0) "all synthetic checks passed" else "$failed synthetic check(s) failed")
        return if (failed == 0) 0 else 1
    }

    /** Checks 1-10 in order. */
    fun checks(): List<CheckResult> {
        val (determinism, analysis) = PipelineChecks.determinism()
        return listOf(
            DetectorChecks.stillNight(),
            DetectorChecks.injectedBursts(),
            DetectorChecks.heartRateStep(),
            RateChecks.sampleRates(),
            PipelineChecks.units(),
            DetectorChecks.gaps(),
            PipelineChecks.alignment(),
            determinism,
            PipelineChecks.neverLate(analysis),
            selection(),
        )
    }

    /** Check 10: the selection rule on hand-made tables, LOW / HIGH derivations and the UB1 formula. */
    fun selection(): CheckResult {
        val failures = ArrayList<String>()
        for (case in SelectionFixtures.CASES) {
            val chosen = SelectionRule.select(case.stats)
            val ok = chosen.set == case.expected && chosen.branch == case.branch && chosen.gridEdge == case.gridEdge
            if (!ok) failures += "${case.name}: chose ${chosen.set.label} ${chosen.branch} edge=${chosen.gridEdge}"
        }
        for ((normal, low, high) in SelectionFixtures.LEVELS) {
            val (gotLow, gotHigh) = ParamGrid.low(normal) to ParamGrid.high(normal)
            if (gotLow != low || gotHigh != high) failures += "${normal.label}: LOW ${gotLow.label}, HIGH ${gotHigh.label}"
            if (gotLow == normal || gotHigh == normal || gotLow == gotHigh) failures += "${normal.label}: levels not pairwise different"
        }
        val ub1 = SelectionRule.upperBound(ClusterSums.of(SelectionFixtures.UB1_SUBJECTS))
        if (abs(ub1 - SelectionFixtures.UB1_EXPECTED) > UB1_TOLERANCE) failures += "UB1 $ub1, expected ${SelectionFixtures.UB1_EXPECTED}"
        return CheckResult(number = 10, "selection rule", failures, listOf("${SelectionFixtures.CASES.size} hand-made tables"))
    }
}
