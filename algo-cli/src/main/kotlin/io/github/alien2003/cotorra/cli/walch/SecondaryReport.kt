package io.github.alien2003.cotorra.cli.walch

import io.github.alien2003.cotorra.algo.detector.RingReason
import io.github.alien2003.cotorra.algo.detector.UntrackedReason
import io.github.alien2003.cotorra.algo.numeric.RobustStats
import io.github.alien2003.cotorra.data.WakeMethod
import kotlin.math.abs

/** Secondary results S1-S17 of protocol section 7. LOSO results use each held-out subject's fold choice. */
class SecondaryReport(
    private val analysis: Analysis,
) {
    private val primary: List<Alarm> by lazy { analysis.heldOutPrimary() }
    private val evaluated: List<Alarm> by lazy { primary.filter { it.evaluated } }
    private val triggers: List<Alarm> by lazy { evaluated.filter { it.outcome.status == AlarmStatus.TRIGGER } }

    /** Appends S1-S17 to [lines]. */
    fun appendTo(lines: MutableList<String>) {
        stageSections(lines)
        windowsAndSensitivity(lines)
        reasonsAndUntracked(lines)
        chance(lines)
        gentle(lines)
        calibration(lines)
        latency(lines)
        section(lines, "S13 Per subject (LOSO)", subjectTable().markdown())
        section(lines, "S14 All 64 grid sets on all subjects (in-sample)", gridTable().markdown())
        strata(lines)
        influence(lines)
        preMovement(lines)
    }

    /** S13: per-subject table. */
    fun subjectTable(): Table {
        val table = Table(listOf("subject", "fold set", "morning alarms", "excluded (30 min)", "evaluated", "triggers", "N3", "early"))
        for ((s, run) in analysis.runs.withIndex()) {
            val counts = analysis.heldOutCounts[s]
            val excluded = run.excludedAlarms.count { it.windowMinutes == AlarmPlacement.PRIMARY_WINDOW && run.slots[it.j].morning }
            table.row(
                listOf(
                    run.id,
                    analysis.folds[s].set.label,
                    run.slots.count { it.morning }.toString(),
                    excluded.toString(),
                    counts.evaluated.toString(),
                    counts.triggers.toString(),
                    counts.n3.toString(),
                    Fmt.pct(Ratio(counts.triggers.toLong(), counts.evaluated.toLong()).value),
                ),
            )
        }
        return table
    }

    /** S14: in-sample table of the 64 grid sets. */
    fun gridTable(): Table {
        val table = Table(listOf("set", "scored triggers", "N3", "P1", "UB1", "P2", "qualifies", "S2 median (min)", "S2 IQR (min)"))
        for ((k, stats) in LosoPool(analysis.primaryCounts).allStats().withIndex()) {
            val minutes = minutesBefore(analysis.inSample(AlarmPlacement.PRIMARY_WINDOW, WakeMethod.LIGHT_SLEEP, k) { it.morning })
            table.row(
                listOf(
                    stats.set.label,
                    stats.scored.toString(),
                    stats.n3.toString(),
                    Fmt.pct(stats.p1.value),
                    Fmt.pct(stats.ub1),
                    Fmt.ratio(stats.p2),
                    SelectionRule.qualifies(stats).toString(),
                    Fmt.num(quantile(minutes, MEDIAN), 1),
                    iqr(minutes),
                ),
            )
        }
        return table
    }

    private fun stageSections(lines: MutableList<String>) {
        section(lines, "S1 Smart triggers per stage", stageTable("stage at trigger", triggers) { it.outcome.stageAtTrigger }.markdown())
        val minutes = minutesBefore(triggers)
        val s2 = "Over ${minutes.size} smart triggers: median ${Fmt.num(quantile(minutes, MEDIAN), 1)}, IQR ${iqr(minutes)}."
        section(lines, "S2 Minutes before the deadline", listOf(s2))
        val atDeadline = evaluated.filter { it.outcome.status == AlarmStatus.DEADLINE }
        val s3 = stageTable("stage at deadline", atDeadline) { it.outcome.stageAtDeadline }
        section(lines, "S3 Stage at the deadline (alarms without a smart trigger)", s3.markdown())
    }

    private fun windowsAndSensitivity(lines: MutableList<String>) {
        val window = AlarmPlacement.PRIMARY_WINDOW
        val light = WakeMethod.LIGHT_SLEEP
        val s4 = Table(listOf("window (min)", "LOSO P1", "LOSO P2", "LOSO P1w", "LOSO P2w", "in-sample P1", "in-sample P2"))
        for (w in AlarmPlacement.WINDOWS.filter { it != window }) {
            val loso = analysis.pooled(analysis.heldOutAlarms(w, light, { it.morning }))
            val inSample = analysis.pooled(analysis.inSample(w, light, analysis.finalChoice.index) { it.morning })
            s4.row(listOf(w.toString()) + endpoints(loso) + listOf(Fmt.ratio(inSample.p1), Fmt.ratio(inSample.p2)))
        }
        section(lines, "S4 Windows 15 and 45 min (30-min fold choices; in-sample values optimistic)", s4.markdown())
        val s5 = Table(listOf("level", "LOSO P1", "LOSO P2", "LOSO P1w", "LOSO P2w", "in-sample set", "P1", "P2", "off-grid"))
        val levels = listOf<Pair<String, (ParamSet) -> ParamSet>>("LOW" to ParamGrid::low, "HIGH" to ParamGrid::high)
        for ((name, derive) in levels) {
            val setOf = { s: Int -> ParamGrid.indexOf(derive(analysis.folds[s].set)) }
            val loso = analysis.pooled(analysis.heldOutAlarms(window, light, { it.morning }, setOf))
            val finalSet = derive(analysis.finalChoice.set)
            val inSample = analysis.pooled(analysis.inSample(window, light, ParamGrid.indexOf(finalSet)) { it.morning })
            val offGrid = analysis.folds.count { !derive(it.set).inGrid }
            val inSampleCells = listOf(finalSet.label, Fmt.ratio(inSample.p1), Fmt.ratio(inSample.p2), "$offGrid folds")
            s5.row(listOf(name) + endpoints(loso) + inSampleCells)
        }
        section(lines, "S5 LOW and HIGH from each fold's choice (off-grid sets are not evaluated in-grid)", s5.markdown())
    }

    private fun reasonsAndUntracked(lines: MutableList<String>) {
        val s6 = Table(listOf("reason", "triggers", "share"))
        for (reason in listOf(RingReason.LIGHT_MOVEMENT, RingReason.LIGHT_HEART_RATE, RingReason.LIGHT_BOTH)) {
            val count = triggers.count { it.outcome.reason == reason.name }
            s6.row(listOf(reason.name, count.toString(), share(count, triggers.size)))
        }
        section(lines, "S6 Trigger reasons", s6.markdown())
        val untracked = primary.filter { !it.evaluated }
        val s7 = Table(listOf("untracked reason", "alarms"))
        for (reason in UntrackedReason.entries) s7.row(listOf(reason.name, untracked.count { it.outcome.reason == reason.name }.toString()))
        val p2 = Ratio(triggers.size.toLong(), primary.size.toLong())
        section(lines, "S7 P2 with untracked alarms counted as not early", listOf("P2 = ${Fmt.ratio(p2)}.", "") + s7.markdown())
    }

    private fun chance(lines: MutableList<String>) {
        val (losoA, losoC) = Chance.matched(primary)
        val header = listOf("set", "P1", "(a) N3 among window epochs", "(b) uniform trigger", "(c) timing-matched trigger")
        val loso = Table(header)
        val losoB = Chance.uniform(primary)
        loso.row(listOf("LOSO (fold choices)", Fmt.ratio(analysis.heldOut.p1), Fmt.ratio(losoA), Fmt.ratio(losoB), Fmt.ratio(losoC)))
        val table = Table(header)
        val selected = analysis.finalChoice.index
        val order = listOf(selected) + ParamGrid.GRID.indices.filter { it != selected }
        for (k in order) {
            val alarms = analysis.inSample(AlarmPlacement.PRIMARY_WINDOW, WakeMethod.LIGHT_SLEEP, k) { it.morning }
            val (a, c) = Chance.matched(alarms)
            val p1 = Pooled.of(analysis.primaryCounts.map { it[k] }).p1
            val label = ParamGrid.GRID[k].label + if (k == selected) " (selected)" else ""
            table.row(listOf(label, Fmt.ratio(p1), Fmt.ratio(a), Fmt.ratio(Chance.uniform(alarms)), Fmt.ratio(c)))
        }
        section(lines, "S8 Chance levels (LOSO, then each grid set in-sample, selected first)", loso.markdown() + "" + table.markdown())
    }

    private fun gentle(lines: MutableList<String>) {
        val window = AlarmPlacement.PRIMARY_WINDOW
        val both = analysis.heldOutAlarms(window, WakeMethod.BOTH, { it.morning }).filter { it.evaluated }
        // GENTLE_RESPONSE rings answer pulses that are never delivered in walch-sim: not smart triggers, reported apart.
        val bothRings = both.filter { it.outcome.status == AlarmStatus.TRIGGER }
        val bothTriggers = bothRings.filter { it.outcome.reason != RingReason.GENTLE_RESPONSE.name }
        val responses = bothRings.size - bothTriggers.size
        val beforeGentle = bothTriggers.count { !reachedGentle(it) }
        val reached = both.filter { reachedGentle(it) }
        val gentleAlarms = analysis.heldOutAlarms(window, WakeMethod.GENTLE, { it.morning }).filter { it.evaluated }
        val planned = gentleAlarms.filter { it.outcome.gentleStartMs != null }
        val gentleMs = AlarmSimulator.WALCH_BASE.gentleMinutes(window) * MS_PER_MINUTE
        val table = Table(listOf("stage", "BOTH at gentle start", "GENTLE at gentle start (with extension)", "GENTLE at D - G (without)"))
        for (stage in PsgStage.entries) {
            val bothStage = reached.count { atGentleStart(it) == stage }
            val withExtension = planned.count { atGentleStart(it) == stage }
            val without = planned.count { it.hypnogram.before(it.slot.deadlineMs - gentleMs) == stage }
            table.row(listOf(stage.name, bothStage.toString(), withExtension.toString(), without.toString()))
        }
        val summary =
            listOf(
                "BOTH: ${bothTriggers.size} smart triggers over ${both.size} evaluated alarms, $beforeGentle before the gentle start.",
                "BOTH: $responses GENTLE_RESPONSE rings, not interpretable (no pulses are simulated) and not counted above.",
                "GENTLE: ${planned.count { it.outcome.deep == true }} of ${planned.size} planned alarms had the deep extension.",
                "",
            )
        section(lines, "S9 BOTH and GENTLE (the response to pulses is not simulated)", summary + table.markdown())
        val deep = gentleAlarms.fold(DeepCounts()) { acc, a -> acc + a.outcome.deepCounts }
        val s10 =
            listOf(
                "Over ${deep.scored} scored window epochs of ${gentleAlarms.size} GENTLE alarms:",
                "- precision ${Fmt.ratio(Ratio(deep.flaggedN3.toLong(), deep.flagged.toLong()))}",
                "- recall ${Fmt.ratio(Ratio(deep.flaggedN3.toLong(), deep.n3.toLong()))}",
                "- share flagged ${Fmt.ratio(Ratio(deep.flagged.toLong(), deep.scored.toLong()))}",
            )
        section(lines, "S10 Deep rule against PSG N3", s10)
    }

    /** BOTH: the alarm reached its gentle start without a smart trigger before it. */
    private fun reachedGentle(alarm: Alarm): Boolean {
        val start = alarm.outcome.gentleStartMs
        val tDec = alarm.outcome.tDecMs
        return start != null && (tDec == null || tDec > start)
    }

    private fun atGentleStart(alarm: Alarm): PsgStage? = alarm.outcome.gentleStartMs?.let { alarm.hypnogram.before(it) }

    private fun calibration(lines: MutableList<String>) {
        val calibrated = primary.mapNotNull { it.outcome.calibration }
        val withReference = calibrated.filter { it.c != null }
        val table = Table(listOf("quantity", "n", "P10", "median", "P90"))
        val quantities =
            listOf<Pair<String, (CalibrationDiagnostics) -> Double?>>(
                "c" to { d -> d.c },
                "s (clamped)" to { d -> d.s },
                "own s" to { d -> d.ownSpread },
                "T (m/s^2)" to { d -> d.threshold },
            )
        for ((name, value) in quantities) {
            val values = withReference.mapNotNull(value).toDoubleArray()
            table.row(listOf(name, values.size.toString()) + listOf(P10, MEDIAN, P90).map { Fmt.num(quantile(values, it)) })
        }
        val flags =
            calibrated
                .groupingBy { it.flag }
                .eachCount()
                .toSortedMap()
                .entries
                .joinToString(", ") { "${it.key} ${it.value}" }
        val summary =
            listOf(
                "Calibration flags: ${flags.ifEmpty { "none" }}.",
                "Spread clamp hit: ${withReference.count { it.spreadClamped }} of ${withReference.size}.",
                "Threshold clamp hit: ${withReference.count { it.thresholdClamped }} of ${withReference.size}.",
                "",
            )
        val movement = Table(listOf("stage", "epochs", "P10", "P25", "median", "P75", "P90"))
        for (stage in PsgStage.entries) {
            val values = analysis.runs.map { it.movementByStage[stage] ?: DoubleArray(0) }.fold(DoubleArray(0)) { acc, v -> acc + v }
            val quantiles = listOf(P10, P25, MEDIAN, P75, P90).map { Fmt.num(quantile(values, it), DECIMALS_M) }
            movement.row(listOf(stage.name, values.size.toString()) + quantiles)
        }
        val movementTitle = listOf("", "`M_k` (m/s^2) per PSG stage over all epochs of the morning 30-min alarms:", "")
        val body = summary + table.markdown() + movementTitle + movement.markdown()
        section(lines, "S11 Calibration diagnostics (LOSO primary alarms)", body)
    }

    private fun latency(lines: MutableList<String>) {
        val early = triggers.filter { (it.outcome.tDecMs ?: 0L) + AlarmSimulator.RING_LATENCY_MS < it.slot.deadlineMs }
        val p2 = Ratio(early.size.toLong(), evaluated.size.toLong())
        val n3 = early.count { it.outcome.stageAtRing == PsgStage.N3 }
        val p1 = Ratio(n3.toLong(), early.count { it.outcome.stageAtRing?.scored == true }.toLong())
        val text =
            listOf(
                "P2 (a trigger is early only if tDec + 90 s < D) = ${Fmt.ratio(p2)}.",
                "P1 with the stage at ring time `[tDec + 80 s, tDec + 90 s)` = ${Fmt.ratio(p1)}.",
            )
        section(lines, "S12 Latency sensitivity", text)
    }

    private fun strata(lines: MutableList<String>) {
        val all = analysis.heldOutAlarms(AlarmPlacement.PRIMARY_WINDOW, WakeMethod.LIGHT_SLEEP, { true })
        val groups =
            buildList<Pair<String, List<Alarm>>> {
                add("all-night" to all)
                AlarmSlot.STRATA.forEach { label -> add(label to all.filter { it.slot.stratum == label }) }
                add("closest to FA" to all.filter { it.slot.closestToFinalAwakening })
                add("morning (primary)" to all.filter { it.slot.morning })
            }
        val table = Table(listOf("alarms", "evaluated", "P1", "P2", "(a) N3 among window epochs", "(c) timing-matched trigger"))
        for ((label, alarms) in groups) {
            val pooled = analysis.pooled(alarms)
            val (a, c) = Chance.matched(alarms)
            val evaluatedCount = pooled.counts.evaluated.toString()
            table.row(listOf(label, evaluatedCount, Fmt.ratio(pooled.p1), Fmt.ratio(pooled.p2), Fmt.ratio(a), Fmt.ratio(c)))
        }
        section(lines, "S15 All-night alarms and time strata (hours since SO of the deadline; fold choices)", table.markdown())
    }

    private fun influence(lines: MutableList<String>) {
        val counts = analysis.heldOutCounts
        val p1s = counts.filter { it.scored > 0 }.map { it.n3.toDouble() / it.scored }
        val p2s = counts.filter { it.evaluated > 0 }.map { it.triggers.toDouble() / it.evaluated }
        val full = analysis.heldOut
        var p1Change = Change()
        var p2Change = Change()
        for (s in counts.indices) {
            val without = Pooled.of(counts.filterIndexed { i, _ -> i != s })
            p1Change = p1Change.max(without.p1.value - full.p1.value, analysis.runs[s].id)
            p2Change = p2Change.max(without.p2.value - full.p2.value, analysis.runs[s].id)
        }
        val zero =
            analysis.runs.indices
                .filter { counts[it].evaluated == 0 }
                .map { analysis.runs[it].id }
        val text =
            listOf(
                "Mean per-subject P1 over ${p1s.size} subjects with a scored trigger: ${Fmt.pct(p1s.average())}.",
                "Mean per-subject P2 over ${p2s.size} subjects with an evaluated alarm: ${Fmt.pct(p2s.average())}.",
                "Largest change of LOSO P1 when one subject is dropped: ${p1Change.text()}.",
                "Largest change of LOSO P2 when one subject is dropped: ${p2Change.text()}.",
                "Subjects with 0 evaluated alarms: ${WalchReport.listText(zero)}.",
            )
        section(lines, "S16 Subject influence", text)
    }

    private fun preMovement(lines: MutableList<String>) {
        val table = stageTable("pre-movement stage", triggers) { it.outcome.preMovementStage }
        val n3 = triggers.count { it.outcome.preMovementStage == PsgStage.N3 }
        val ratio = Ratio(n3.toLong(), triggers.count { it.outcome.preMovementStage?.scored == true }.toLong())
        val body = listOf("N3 among scored: ${Fmt.ratio(ratio)}.", "") + table.markdown()
        section(lines, "S17 Pre-movement stage (60 s before the first counted movement)", body)
    }

    private fun stageTable(
        title: String,
        alarms: List<Alarm>,
        stageOf: (Alarm) -> PsgStage?,
    ): Table {
        val table = Table(listOf(title, "alarms", "share"))
        for (stage in PsgStage.entries) {
            val count = alarms.count { stageOf(it) == stage }
            table.row(listOf(stage.name, count.toString(), share(count, alarms.size)))
        }
        return table
    }

    private fun endpoints(pooled: Pooled): List<String> =
        listOf(Fmt.ratio(pooled.p1), Fmt.ratio(pooled.p2), Fmt.pct(pooled.p1w), Fmt.pct(pooled.p2w))

    private fun share(
        count: Int,
        total: Int,
    ): String = Fmt.pct(Ratio(count.toLong(), total.toLong()).value)

    private fun iqr(minutes: DoubleArray): String = "${Fmt.num(quantile(minutes, P25), 1)} .. ${Fmt.num(quantile(minutes, P75), 1)}"

    private fun minutesBefore(alarms: List<Alarm>): DoubleArray =
        alarms
            .filter { it.evaluated }
            .mapNotNull { it.offsetMs }
            .map { it / MS_PER_MINUTE_DOUBLE }
            .toDoubleArray()

    private fun quantile(
        values: DoubleArray,
        p: Double,
    ): Double = if (values.isEmpty()) Double.NaN else RobustStats.percentile(values, p)

    private fun section(
        lines: MutableList<String>,
        title: String,
        body: List<String>,
    ) {
        lines += "## $title"
        lines += ""
        lines += body
        lines += ""
    }

    /**
     * The largest absolute change and the subject that caused it.
     *
     * @property delta Signed change of the largest magnitude so far.
     * @property subject Its subject, `null` before the first defined change.
     */
    private class Change(
        val delta: Double = 0.0,
        val subject: String? = null,
    ) {
        fun max(
            candidate: Double,
            id: String,
        ): Change {
            val larger = subject == null || abs(candidate) > abs(delta)
            return if (!candidate.isNaN() && larger) Change(candidate, id) else this
        }

        fun text(): String = if (subject == null) "undefined" else "${Fmt.pct(delta)} points (subject $subject)"
    }

    private companion object {
        const val P10 = 10.0
        const val P25 = 25.0
        const val MEDIAN = 50.0
        const val P75 = 75.0
        const val P90 = 90.0
        const val DECIMALS_M = 4
        const val MS_PER_MINUTE_DOUBLE = 60_000.0
    }
}
