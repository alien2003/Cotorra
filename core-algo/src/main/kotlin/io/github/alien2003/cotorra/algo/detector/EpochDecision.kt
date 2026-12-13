package io.github.alien2003.cotorra.algo.detector

import io.github.alien2003.cotorra.algo.calibration.CalibrationResult

/**
 * The detector's output for one epoch (ADR 0006 section 11), everything the epoch row and the events need.
 *
 * @property index Epoch index `k`.
 * @property epochEndMs End of the epoch, epoch ms (`decisionEpochEnd` of an action on it).
 * @property state State after this epoch.
 * @property flags Decision flags of this epoch.
 * @property action Action of this epoch.
 * @property robustZ Robust z of `M_k` (2 decimals); `null` before calibration or if not movement-valid.
 * @property movementEpoch Whether it is a movement epoch; `null` before calibration or if not movement-valid.
 * @property recentMovement `m5`, movement epochs among the last 30; `null` before calibration.
 * @property recentValid `v5`, movement-valid epochs among the last 30; `null` before calibration.
 * @property transitions State changes during this epoch, in order (one `STATE` event each).
 * @property calibration The calibration, on the epoch where it was computed or loaded (one `CALIBRATED` event).
 * @property gentlePlan The gentle plan, on the epoch where it was fixed or changed (one `GENTLE_PLAN` event).
 */
public data class EpochDecision(
    val index: Int,
    val epochEndMs: Long,
    val state: DetectorState,
    val flags: Set<DecisionFlag>,
    val action: DetectorAction,
    val robustZ: Double? = null,
    val movementEpoch: Boolean? = null,
    val recentMovement: Int? = null,
    val recentValid: Int? = null,
    val transitions: List<StateTransition> = emptyList(),
    val calibration: CalibrationResult? = null,
    val gentlePlan: GentlePlan? = null,
) {
    /** Flag names in the order of [DecisionFlag] (epoch row `f`). */
    public val flagNames: List<String>
        get() = DecisionFlag.entries.filter { it in flags }.map { it.name }
}
