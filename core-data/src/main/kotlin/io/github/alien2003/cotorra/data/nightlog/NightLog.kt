package io.github.alien2003.cotorra.data.nightlog

/**
 * A night log as read (night-log format, section 5).
 *
 * @property header The header line.
 * @property epochs Epoch rows in file order.
 * @property events Events in file order.
 * @property outcome The outcome, `null` if the file has none (read as incomplete).
 * @property rating The last rating line, or `null`.
 */
public data class NightLog(
    val header: NightLogHeader,
    val epochs: List<EpochRow> = emptyList(),
    val events: List<NightEvent> = emptyList(),
    val outcome: NightOutcome? = null,
    val rating: RatingLine? = null,
) {
    /** True when the log has no outcome line (`INCOMPLETE`: the night was interrupted or is still running). */
    public val incomplete: Boolean
        get() = outcome == null

    /** The latest `ANCHOR` event, or `null`. */
    public fun latestAnchor(): NightEvent.Anchor? = events.filterIsInstance<NightEvent.Anchor>().lastOrNull()

    /** Time base for sensor timestamps: the latest anchor's `t0ElapsedNs`, else the header's (section 5). */
    public fun t0ElapsedNs(): Long? = latestAnchor()?.t0ElapsedNs ?: header.t0ElapsedNs

    /** The `CALIBRATED` event, or `null` (the last one if several). */
    public fun calibration(): NightEvent.Calibrated? = events.filterIsInstance<NightEvent.Calibrated>().lastOrNull()

    /**
     * Whether this log is a qualifying prior night (section 5, ADR 0006 4.2): its `CALIBRATED` event has `own.movValid`,
     * and for heart rate ([forHeartRate]) also `own.hrValid`.
     */
    public fun qualifiesAsPriorNight(forHeartRate: Boolean): Boolean {
        val own = calibration()?.own ?: return false
        return own.movValid && (!forHeartRate || own.hrValid)
    }
}
