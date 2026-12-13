package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.algo.features.EpochFeatures
import io.github.alien2003.cotorra.data.OccurrencePhase
import io.github.alien2003.cotorra.data.nightlog.EpochRow
import io.github.alien2003.cotorra.data.nightlog.NightEvent

/** Conversion between detector inputs / outputs and night-log epoch rows (night-log format 2.2). */
public object EpochRows {
    /**
     * The epoch row of [features] and their [decision]. `m` is `null` when the epoch is not movement-valid, also for a
     * `RATE_CHANGE` epoch (3.2).
     */
    public fun toRow(
        features: EpochFeatures,
        decision: EpochDecision,
    ): EpochRow {
        require(features.index == decision.index) { "features ${features.index} and decision ${decision.index} differ" }
        return EpochRow(
            index = features.index,
            samples = features.samples,
            binChanges = features.binChanges,
            movement = if (DecisionFlag.RATE_CHANGE in decision.flags) null else features.movement,
            robustZ = decision.robustZ,
            movementEpoch = decision.movementEpoch?.let { if (it) 1 else 0 },
            heartRate = features.heartRate,
            heldAgeSeconds = features.heldAgeSeconds,
            smoothedHeartRate = features.smoothedHeartRate,
            steps = features.steps,
            offBody = if (features.offBody) 1 else 0,
            maskedBins = features.maskedBins,
            lateAccel = features.lateAccel,
            lateHeartRate = features.lateHeartRate,
            lateSteps = features.lateSteps,
            lateOffBody = features.lateOffBody,
            recentMovement = decision.recentMovement,
            recentValid = decision.recentValid,
            state = decision.state.code,
            flags = decision.flagNames,
            action = decision.action.code,
        )
    }

    /** The detector inputs recorded in [row] (offline replay, restart). */
    public fun toFeatures(row: EpochRow): EpochFeatures =
        EpochFeatures(
            index = row.index,
            samples = row.samples,
            binChanges = row.binChanges,
            movement = row.movement,
            heartRate = row.heartRate,
            heldAgeSeconds = row.heldAgeSeconds,
            smoothedHeartRate = row.smoothedHeartRate,
            steps = row.steps,
            offBody = row.offBody != 0,
            maskedBins = row.maskedBins,
            lateAccel = row.lateAccel,
            lateHeartRate = row.lateHeartRate,
            lateSteps = row.lateSteps,
            lateOffBody = row.lateOffBody,
        )
}

/**
 * The late-decision rule of ADR 0006 section 9 (ADR 0005 invariant 15): a detector action (`RING`, `START_GENTLE`,
 * `PULSE`) is acted on only if its wall time is before the deadline and the occurrence phase is `TRACKING`; otherwise
 * it is dropped and logged as `LATE_DECISION_DROPPED`.
 */
public object LateDecisionRule {
    /** Whether an action decided at wall time [actionAtMs] may be acted on, with the occurrence in [phase]. */
    public fun accept(
        actionAtMs: Long,
        deadlineMs: Long,
        phase: OccurrencePhase?,
    ): Boolean = actionAtMs < deadlineMs && phase == OccurrencePhase.TRACKING

    /** The `LATE_DECISION_DROPPED` event for [decision] dropped at wall time [at] in [phase] (`null`: handled). */
    public fun droppedEvent(
        decision: EpochDecision,
        at: Long,
        phase: OccurrencePhase?,
    ): NightEvent.LateDecisionDropped =
        NightEvent.LateDecisionDropped(
            at = at,
            k = decision.index,
            action = decision.action.code ?: "NONE",
            decisionEpochEnd = decision.epochEndMs,
            phase = phase?.name ?: "HANDLED",
        )
}
