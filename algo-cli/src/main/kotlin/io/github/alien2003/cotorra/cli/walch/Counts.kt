package io.github.alien2003.cotorra.cli.walch

/**
 * Counts of one subject (or a pool) for one parameter set over evaluated alarms (protocol section 7).
 *
 * @property n3 Smart triggers whose stage at trigger is N3 (`a_i`).
 * @property scored Smart triggers whose stage at trigger is scored (`b_i`, `nTrig`).
 * @property triggers Evaluated alarms with a smart trigger.
 * @property evaluated Evaluated alarms.
 */
data class Counts(
    val n3: Int = 0,
    val scored: Int = 0,
    val triggers: Int = 0,
    val evaluated: Int = 0,
) {
    /** Sum of two counts. */
    operator fun plus(other: Counts): Counts =
        Counts(n3 + other.n3, scored + other.scored, triggers + other.triggers, evaluated + other.evaluated)

    /** These counts [multiplicity] times (a subject drawn several times in a bootstrap resample). */
    fun times(multiplicity: Int): Counts =
        Counts(n3 * multiplicity, scored * multiplicity, triggers * multiplicity, evaluated * multiplicity)

    /** Counting. */
    companion object {
        /** Counts of [outcomes]: untracked alarms are not evaluated. */
        fun of(outcomes: List<AlarmOutcome>): Counts {
            val evaluated = outcomes.filter { it.status != AlarmStatus.UNTRACKED }
            val triggers = evaluated.filter { it.status == AlarmStatus.TRIGGER }
            return Counts(
                n3 = triggers.count { it.stageAtTrigger == PsgStage.N3 },
                scored = triggers.count { it.stageAtTrigger?.scored == true },
                triggers = triggers.size,
                evaluated = evaluated.size,
            )
        }
    }
}

/** An exact ratio of counts; its value is NaN with a zero denominator. */
data class Ratio(
    val num: Long,
    val den: Long,
) {
    /** The value, NaN when undefined. */
    val value: Double
        get() = if (den > 0) num.toDouble() / den else Double.NaN
}

/**
 * Pooled endpoints over subjects with multiplicities: P1, P2 (section 7) and the per-night co-primary P1w and P2w (each
 * alarm weighted by `1 / evaluated alarms of its night`).
 */
class Pooled {
    /** Pooled counts. */
    var counts: Counts = Counts()
        private set

    private var weightedN3 = 0.0
    private var weightedScored = 0.0
    private var weightedTriggers = 0.0
    private var nights = 0.0

    /** Adds one subject's [subject] counts [multiplicity] times. */
    fun add(
        subject: Counts,
        multiplicity: Int = 1,
    ) {
        counts += subject.times(multiplicity)
        if (subject.evaluated > 0) {
            val weight = multiplicity.toDouble() / subject.evaluated
            weightedN3 += weight * subject.n3
            weightedScored += weight * subject.scored
            weightedTriggers += weight * subject.triggers
            nights += multiplicity
        }
    }

    /** P1 as counts. */
    val p1: Ratio
        get() = Ratio(counts.n3.toLong(), counts.scored.toLong())

    /** P2 as counts. */
    val p2: Ratio
        get() = Ratio(counts.triggers.toLong(), counts.evaluated.toLong())

    /** P1w. */
    val p1w: Double
        get() = if (weightedScored > 0.0) weightedN3 / weightedScored else Double.NaN

    /** P2w. */
    val p2w: Double
        get() = if (nights > 0.0) weightedTriggers / nights else Double.NaN

    /** The four endpoints in the order P1, P2, P1w, P2w. */
    fun endpoints(): DoubleArray = doubleArrayOf(p1.value, p2.value, p1w, p2w)

    /** Pooling. */
    companion object {
        /** Pool of [subjects], each once. */
        fun of(subjects: List<Counts>): Pooled = Pooled().also { pool -> subjects.forEach { pool.add(it) } }
    }
}
