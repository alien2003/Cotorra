package io.github.alien2003.cotorra.data

/** A record synced as a whole between watch and phone with last-writer-wins (ADR 0005, section 2.5). */
public interface SyncRecord {
    /** Epoch ms of the last user change; strictly grows on one device (see [SyncRule.nextModifiedAt]). */
    public val lastModifiedAt: Long

    /** Device of the last change. */
    public val modifiedBy: DeviceRole
}

/** Timestamp and merge rules of synced records (ADR 0005, sections 2.1 and 2.5). */
public object SyncRule {
    /**
     * `lastModifiedAt` of a change made at [now] to a record last modified at [previous]: `max(now, previous + 1)`,
     * so it strictly grows on one device even if the clock went back.
     */
    public fun nextModifiedAt(
        previous: Long,
        now: Long,
    ): Long = maxOf(now, previous + 1)

    /**
     * The winning version of one record: the larger `lastModifiedAt` wins; on equal values the [DeviceRole.WATCH] version
     * wins (the watch is the product); if both are equal in both fields, [a] is kept.
     */
    public fun <T : SyncRecord> winner(
        a: T,
        b: T,
    ): T =
        when {
            a.lastModifiedAt > b.lastModifiedAt -> a
            b.lastModifiedAt > a.lastModifiedAt -> b
            b.modifiedBy == DeviceRole.WATCH && a.modifiedBy != DeviceRole.WATCH -> b
            else -> a
        }

    /**
     * Merges two alarm lists record by record with [winner] (tombstones take part like any record). The result keeps
     * the order of [local], followed by alarms only present in [remote].
     */
    public fun mergeAlarms(
        local: List<Alarm>,
        remote: List<Alarm>,
    ): List<Alarm> {
        val remoteById = remote.associateBy { it.id }
        val localIds = local.mapTo(HashSet()) { it.id }
        val merged = local.map { mine -> remoteById[mine.id]?.let { winner(mine, it) } ?: mine }
        return merged + remote.filter { it.id !in localIds }
    }
}
