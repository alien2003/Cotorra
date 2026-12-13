package io.github.alien2003.cotorra.cli.walch

/** How a simulated alarm ended. */
enum class AlarmStatus {
    /** A smart trigger inside the window (decided on an epoch ending before the deadline). */
    TRIGGER,

    /** No smart trigger: the alarm rings at the deadline. */
    DEADLINE,

    /** The detector marked the occurrence untracked (outside the primary denominators, protocol section 3). */
    UNTRACKED,
}

/**
 * Calibration diagnostics of one alarm (S11).
 *
 * @property flag Movement calibration flag.
 * @property c Centre `c` used, or `null` without calibration.
 * @property s Spread `s` used (clamped).
 * @property threshold Threshold `T` used (clamped), m/s^2.
 * @property ownSpread Tonight's own spread before the clamp.
 * @property spreadClamped The spread clamp `[0.30, 1.50]` was hit.
 * @property thresholdClamped The threshold clamp `[0.10, 3.0]` m/s^2 was hit.
 * @property hrMed Heart-rate median used, or `null` (heart-rate rules off).
 */
data class CalibrationDiagnostics(
    val flag: String,
    val c: Double?,
    val s: Double?,
    val threshold: Double?,
    val ownSpread: Double?,
    val spreadClamped: Boolean,
    val thresholdClamped: Boolean,
    val hrMed: Double?,
)

/**
 * Deep rule (ADR 0006 section 7) against PSG N3 over the scored window epochs of one alarm (S10).
 *
 * @property flagged Epochs flagged `DEEP`.
 * @property flaggedN3 Flagged epochs inside N3.
 * @property n3 Epochs inside N3.
 * @property scored Scored epochs evaluated.
 */
data class DeepCounts(
    val flagged: Int = 0,
    val flaggedN3: Int = 0,
    val n3: Int = 0,
    val scored: Int = 0,
) {
    /** Sum. */
    operator fun plus(other: DeepCounts): DeepCounts =
        DeepCounts(flagged + other.flagged, flaggedN3 + other.flaggedN3, n3 + other.n3, scored + other.scored)
}

/**
 * Result of one simulated alarm (one deadline, window, method and parameter set).
 *
 * @property status How it ended.
 * @property reason Ring reason of the smart trigger or the untracked reason.
 * @property tDecMs End of the epoch the trigger was decided on (`decisionEpochEnd`), ms since PSG start.
 * @property stageAtTrigger Stage of `[tDec - 10 s, tDec)`.
 * @property stageAtRing Stage of `[tDec + 80 s, tDec + 90 s)` (S12).
 * @property preMovementStage Pre-movement stage of S17.
 * @property stageAtDeadline Stage of `[D - 10 s, D)`.
 * @property calibration Calibration diagnostics; `null` if the run ended before the window start.
 * @property gentleStartMs Gentle start of the plan (`GENTLE`, `BOTH`), or `null`.
 * @property deep Result of the deep check, or `null`.
 * @property deepCounts Deep rule against N3 over the window epochs (meaningful for `GENTLE`).
 */
data class AlarmOutcome(
    val status: AlarmStatus,
    val reason: String?,
    val tDecMs: Long?,
    val stageAtTrigger: PsgStage?,
    val stageAtRing: PsgStage?,
    val preMovementStage: PsgStage?,
    val stageAtDeadline: PsgStage,
    val calibration: CalibrationDiagnostics?,
    val gentleStartMs: Long?,
    val deep: Boolean?,
    val deepCounts: DeepCounts,
)
