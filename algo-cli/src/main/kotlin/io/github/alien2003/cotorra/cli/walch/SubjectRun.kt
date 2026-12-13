package io.github.alien2003.cotorra.cli.walch

import io.github.alien2003.cotorra.algo.features.EpochFeatures
import io.github.alien2003.cotorra.data.WakeMethod

/**
 * Key of one simulated alarm of a night.
 *
 * @property j Deadline index.
 * @property windowMinutes Window.
 * @property method Method.
 * @property set Index in [ParamGrid.SIMULATED].
 */
data class RunKey(
    val j: Int,
    val windowMinutes: Int,
    val method: WakeMethod,
    val set: Int,
)

/**
 * An alarm excluded before simulation (protocol section 3: more than 20 % unscored epochs in its window).
 *
 * @property j Deadline index.
 * @property deadlineMs Deadline.
 * @property windowMinutes Window.
 * @property unscoredShare Share of unscored PSG epochs in `[windowStart, D)`.
 */
data class ExcludedAlarm(
    val j: Int,
    val deadlineMs: Long,
    val windowMinutes: Int,
    val unscoredShare: Double,
)

/**
 * One simulated alarm with its night.
 *
 * @property subject Subject id.
 * @property hypnogram Labels of the night.
 * @property slot The deadline.
 * @property windowMinutes Window.
 * @property outcome Result.
 */
data class Alarm(
    val subject: String,
    val hypnogram: Hypnogram,
    val slot: AlarmSlot,
    val windowMinutes: Int,
    val outcome: AlarmOutcome,
) {
    /** Not untracked (protocol section 7). */
    val evaluated: Boolean
        get() = outcome.status != AlarmStatus.UNTRACKED

    /** Window start. */
    val windowStartMs: Long
        get() = AlarmPlacement.windowStartMs(slot.deadlineMs, windowMinutes)

    /** `D - tDec` of a smart trigger, ms. */
    val offsetMs: Long?
        get() = outcome.tDecMs?.let { slot.deadlineMs - it }
}

/**
 * Every simulated alarm of one included night. A flat record built in one place ([simulate]), hence the long constructor.
 *
 * @property id Subject id.
 * @property hypnogram Labels.
 * @property onsetMs `SO`, or `null`.
 * @property finalAwakeningMs `FA`.
 * @property motionEndMs `ME`.
 * @property slots Deadlines.
 * @property excludedAlarms Alarms excluded for unscored epochs.
 * @property movementByStage `M_k` of the morning 30-min alarms per PSG stage (S11).
 */
@Suppress("LongParameterList")
class SubjectRun(
    val id: String,
    val hypnogram: Hypnogram,
    val onsetMs: Long?,
    val finalAwakeningMs: Long,
    val motionEndMs: Long,
    val slots: List<AlarmSlot>,
    val excludedAlarms: List<ExcludedAlarm>,
    private val outcomes: Map<RunKey, AlarmOutcome>,
    val movementByStage: Map<PsgStage, DoubleArray>,
) {
    /** The simulated (not excluded) alarms of [slots] matching [filter] with [windowMinutes], [method] and [set]. */
    fun alarms(
        windowMinutes: Int,
        method: WakeMethod,
        set: Int,
        filter: (AlarmSlot) -> Boolean = { true },
    ): List<Alarm> =
        slots.filter(filter).mapNotNull { slot ->
            outcomes[RunKey(slot.j, windowMinutes, method, set)]?.let { Alarm(id, hypnogram, slot, windowMinutes, it) }
        }

    /** The primary alarms (morning stratum, 30 min, `LIGHT_SLEEP`) of [set], untracked included. */
    fun primary(set: Int): List<Alarm> = alarms(AlarmPlacement.PRIMARY_WINDOW, WakeMethod.LIGHT_SLEEP, set) { it.morning }

    /** Simulation of one night. */
    companion object {
        /** Methods simulated for the morning 30-min alarms; other alarms run `LIGHT_SLEEP` only. */
        val SECONDARY_METHODS: List<WakeMethod> = listOf(WakeMethod.GENTLE, WakeMethod.BOTH)

        /** Simulates every alarm of [subject] with every set of [ParamGrid.SIMULATED]. */
        fun simulate(
            subject: SubjectData,
            simulator: AlarmSimulator,
        ): SubjectRun {
            val hypnogram = subject.hypnogram
            val onset = AlarmPlacement.sleepOnsetMs(hypnogram)
            val deadlines = AlarmPlacement.deadlines(hypnogram, subject.motionEndMs)
            val slots = deadlines.mapIndexed { j, d -> AlarmSlot(j, d, onset ?: 0L, deadlines.size) }
            val night = NightSimulation(subject, simulator)
            for (slot in slots) {
                for (w in AlarmPlacement.WINDOWS) {
                    if (w == AlarmPlacement.PRIMARY_WINDOW || slot.morning) night.simulate(slot, w)
                }
            }
            return SubjectRun(
                id = subject.id,
                hypnogram = hypnogram,
                onsetMs = onset,
                finalAwakeningMs = AlarmPlacement.finalAwakeningMs(hypnogram),
                motionEndMs = subject.motionEndMs,
                slots = slots,
                excludedAlarms = night.excluded,
                outcomes = night.outcomes,
                movementByStage = night.movement.mapValues { (_, values) -> values.toDoubleArray() },
            )
        }
    }
}

/** Accumulates the simulated alarms of one night. */
private class NightSimulation(
    private val subject: SubjectData,
    private val simulator: AlarmSimulator,
) {
    val outcomes = HashMap<RunKey, AlarmOutcome>()
    val excluded = ArrayList<ExcludedAlarm>()
    val movement: Map<PsgStage, MutableList<Double>> = PsgStage.entries.associateWith { ArrayList<Double>() }

    fun simulate(
        slot: AlarmSlot,
        w: Int,
    ) {
        val hypnogram = subject.hypnogram
        val share = hypnogram.unscoredShare(AlarmPlacement.windowStartMs(slot.deadlineMs, w), slot.deadlineMs)
        if (share > AlarmPlacement.MAX_UNSCORED_SHARE) {
            excluded += ExcludedAlarm(slot.j, slot.deadlineMs, w, share)
            return
        }
        val features = simulator.features(subject, slot.deadlineMs, w)
        val primary = w == AlarmPlacement.PRIMARY_WINDOW && slot.morning
        val methods = if (primary) listOf(WakeMethod.LIGHT_SLEEP) + SubjectRun.SECONDARY_METHODS else listOf(WakeMethod.LIGHT_SLEEP)
        for (method in methods) {
            val spec = AlarmSpec(slot.deadlineMs, w, method)
            for ((index, set) in ParamGrid.SIMULATED.withIndex()) {
                outcomes[RunKey(slot.j, w, method, index)] = simulator.run(features, hypnogram, spec, set)
            }
        }
        if (primary) collectMovement(features, AlarmPlacement.trackingStartMs(slot.deadlineMs, w))
    }

    private fun collectMovement(
        features: List<EpochFeatures>,
        t0Ms: Long,
    ) {
        for (f in features) {
            val m = f.movement
            if (m != null) movement.getValue(subject.hypnogram.containing(t0Ms + f.index * Hypnogram.DETECTOR_EPOCH_MS)).add(m)
        }
    }
}
