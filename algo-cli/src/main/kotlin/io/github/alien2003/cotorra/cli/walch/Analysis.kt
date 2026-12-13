package io.github.alien2003.cotorra.cli.walch

import io.github.alien2003.cotorra.data.WakeMethod
import java.util.Random

/** Chance levels of S8 (protocol section 7). */
object Chance {
    /** Draws per alarm of (b) and (c). */
    const val DRAWS_PER_ALARM: Int = 100

    /** Seed of (b) and (c). */
    const val SEED: Long = 0L

    /** (a) N3 among all 30-s PSG epochs inside the windows of the evaluated [alarms]. */
    fun epochShare(alarms: List<Alarm>): Ratio {
        var n3 = 0L
        var all = 0L
        for (alarm in alarms.filter { it.evaluated }) {
            val stages = alarm.hypnogram.epochs(alarm.windowStartMs, alarm.slot.deadlineMs)
            n3 += stages.count { it == PsgStage.N3 }
            all += stages.size
        }
        return Ratio(n3, all)
    }

    /** (b) Uniform random trigger over the window's 10-s epoch ends: N3 among scored draws. */
    fun uniform(alarms: List<Alarm>): Ratio {
        val random = Random(SEED)
        var n3 = 0L
        var scored = 0L
        for (alarm in alarms.filter { it.evaluated }) {
            val ends = (alarm.windowMinutes * MS_PER_MINUTE / Hypnogram.DETECTOR_EPOCH_MS).toInt()
            repeat(DRAWS_PER_ALARM) {
                val end = alarm.windowStartMs + (random.nextInt(ends) + 1) * Hypnogram.DETECTOR_EPOCH_MS
                val stage = alarm.hypnogram.before(end)
                if (stage.scored) scored++
                if (stage == PsgStage.N3) n3++
            }
        }
        return Ratio(n3, scored)
    }

    /**
     * (c) Timing-matched random trigger: per draw, no trigger with probability `1 - p2`, else an offset drawn from
     * [offsetsMs] (the pooled `D - tDec` of the same alarms). N3 among scored draws with a trigger.
     */
    fun timingMatched(
        alarms: List<Alarm>,
        p2: Double,
        offsetsMs: List<Long>,
    ): Ratio {
        if (offsetsMs.isEmpty() || p2.isNaN()) return Ratio(0L, 0L)
        val random = Random(SEED)
        var n3 = 0L
        var scored = 0L
        for (alarm in alarms.filter { it.evaluated }) {
            repeat(DRAWS_PER_ALARM) {
                val trigger = random.nextDouble() < p2
                val stage = if (trigger) alarm.hypnogram.before(alarm.slot.deadlineMs - offsetsMs[random.nextInt(offsetsMs.size)]) else null
                if (stage?.scored == true) scored++
                if (stage == PsgStage.N3) n3++
            }
        }
        return Ratio(n3, scored)
    }

    /** (a) and (c) for [alarms] with their own pooled P2 and trigger offsets. */
    fun matched(alarms: List<Alarm>): Pair<Ratio, Ratio> {
        val evaluated = alarms.filter { it.evaluated }
        val p2 = Counts.of(evaluated.map { it.outcome }).let { Ratio(it.triggers.toLong(), it.evaluated.toLong()).value }
        val offsets = evaluated.mapNotNull { it.offsetMs }
        return epochShare(evaluated) to timingMatched(evaluated, p2, offsets)
    }
}

/**
 * Everything of protocol sections 7 and 8 computed from the simulated nights: the per-subject counts of the primary
 * alarms, the LOSO fold choices, the final choice and the held-out alarms.
 *
 * @property manifest All manifest rows.
 * @property runs The simulated (included) nights, in manifest order.
 * @property resamples Bootstrap resamples (10 000 in the protocol).
 */
class Analysis(
    val manifest: List<ManifestRow>,
    val runs: List<SubjectRun>,
    val resamples: Int = Bootstrap.RESAMPLES,
) {
    /** `[subject][grid set]` counts of the primary alarms. */
    val primaryCounts: List<List<Counts>> =
        runs.map { run -> ParamGrid.GRID.indices.map { k -> Counts.of(run.primary(k).map { it.outcome }) } }

    /** LOSO fold choices, one per subject. */
    val folds: List<Selection> = Bootstrap.folds(primaryCounts)

    /** The rule applied to all subjects (final parameters). */
    val finalChoice: Selection = LosoPool(primaryCounts).selectAll()

    /** Pooled held-out primary results. */
    val heldOut: Pooled = Bootstrap.heldOut(primaryCounts, folds)

    /** The held-out subjects' primary counts with their fold choices. */
    val heldOutCounts: List<Counts> = runs.indices.map { primaryCounts[it][folds[it].index] }

    /** Nested intervals of P1, P2, P1w, P2w. */
    val nested: List<Interval> by lazy { Bootstrap.nested(primaryCounts, resamples) }

    /** Conditional intervals of P1, P2, P1w, P2w. */
    val conditional: List<Interval> by lazy { Bootstrap.conditional(heldOutCounts, resamples) }

    /** Alarms of every subject, subject `s` with set `setOf(s)` (default: its fold choice). */
    fun heldOutAlarms(
        windowMinutes: Int,
        method: WakeMethod,
        filter: (AlarmSlot) -> Boolean,
        setOf: (Int) -> Int = { folds[it].index },
    ): List<Alarm> = runs.indices.flatMap { s -> runs[s].alarms(windowMinutes, method, setOf(s), filter) }

    /** Held-out primary alarms (morning, 30 min, `LIGHT_SLEEP`). */
    fun heldOutPrimary(): List<Alarm> = heldOutAlarms(AlarmPlacement.PRIMARY_WINDOW, WakeMethod.LIGHT_SLEEP, { it.morning })

    /** Alarms of every subject with one [set]. */
    fun inSample(
        windowMinutes: Int,
        method: WakeMethod,
        set: Int,
        filter: (AlarmSlot) -> Boolean,
    ): List<Alarm> = runs.flatMap { it.alarms(windowMinutes, method, set, filter) }

    /** Pooled endpoints of [alarms], each subject a cluster (P1w, P2w per night). */
    fun pooled(alarms: List<Alarm>): Pooled =
        Pooled.of(alarms.groupBy { it.subject }.values.map { group -> Counts.of(group.map { it.outcome }) })

    /** Success of protocol section 9 on the LOSO point estimates. */
    val success: Boolean
        get() = heldOut.p1.value <= P1_TARGET && heldOut.p2.value >= P2_TARGET

    /** Targets. */
    companion object {
        /** P1 target. */
        const val P1_TARGET: Double = 0.05

        /** P2 target. */
        const val P2_TARGET: Double = 0.60
    }
}
