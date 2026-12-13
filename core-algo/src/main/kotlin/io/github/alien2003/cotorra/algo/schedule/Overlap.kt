package io.github.alien2003.cotorra.algo.schedule

import java.time.Instant

/** Rules for several occurrences whose windows overlap (ADR 0005, section 6.4). */
public object Overlap {
    /** [occurrences] sorted by [Occurrence.ORDER] and grouped by equal deadline instants (one ring per group). */
    public fun deadlineGroups(occurrences: List<Occurrence>): List<DeadlineGroup> =
        occurrences
            .sortedWith(Occurrence.ORDER)
            .groupBy { it.deadline }
            .map { (deadline, group) -> DeadlineGroup(deadline, group) }

    /** Start of the one shared tracking session: the earliest tracking start of the tracked occurrences, or `null`. */
    public fun sessionTrackingStart(occurrences: List<Occurrence>): Instant? =
        occurrences.filter { it.tracked }.minOfOrNull { it.trackingStart }

    /**
     * True if [occurrence] (another occurrence than the ringing one) behaves as `EXACT` for the rest of its window
     * (reason `USER_AWAKE`): a ring of another occurrence started at [awakeFrom] and stayed `RINGING` / `SNOOZED` until
     * its dismiss at [awakeUntil] (`null` = still ringing or snoozed), and [occurrence] was inside its window during that
     * time or entered it before the dismiss. An occurrence whose window starts after the dismiss is tracked normally.
     */
    public fun behavesAsExact(
        occurrence: Occurrence,
        awakeFrom: Instant,
        awakeUntil: Instant?,
    ): Boolean {
        val windowStartedInTime = awakeUntil == null || !occurrence.windowStart.isAfter(awakeUntil)
        return occurrence.tracked && occurrence.deadline.isAfter(awakeFrom) && windowStartedInTime
    }

    /**
     * True if the deadline of [occurrence] falls inside a ring running from [ringStart] to [ringEnd] (exclusive;
     * `null` = still ringing): it joins that ring, and its dismiss handles every occurrence in it.
     */
    public fun joinsRing(
        occurrence: Occurrence,
        ringStart: Instant,
        ringEnd: Instant?,
    ): Boolean = !occurrence.deadline.isBefore(ringStart) && (ringEnd == null || occurrence.deadline.isBefore(ringEnd))

    /**
     * The occurrence that owns the single gentle-pulse sequence: among the unhandled [occurrences] with a gentle phase,
     * the first in [Occurrence.ORDER] (earliest deadline). Another occurrence's gentle phase starts when it is handled.
     */
    public fun gentleOwner(occurrences: List<Occurrence>): Occurrence? =
        occurrences
            .filter { TrackingPlans.hasGentlePhase(it.effectiveMethod) }
            .minWithOrNull(Occurrence.ORDER)
}
