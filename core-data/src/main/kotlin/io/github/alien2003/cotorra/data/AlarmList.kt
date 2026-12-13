@file:UseSerializers(LocalDateIsoSerializer::class)

package io.github.alien2003.cotorra.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * The user's alarm document (ADR 0005, section 2.6): stored on the watch and the sync payload. Read and written with
 * [AlarmListCodec]. The editing functions return a new document and apply the rules of sections 2.1, 2.3 and 4:
 * `lastModifiedAt` strictly grows on every change, the template follows the last created alarm, a time or repeat edit
 * clears `skipDate`.
 *
 * @property schemaVersion Format version, [Schema.VERSION].
 * @property alarms All alarms including tombstones.
 * @property settings Installation settings.
 */
@Serializable
public data class AlarmList(
    val schemaVersion: Int = Schema.VERSION,
    val alarms: List<Alarm> = emptyList(),
    val settings: Settings = Settings(),
) {
    /** The alarm with [id] (tombstones included), or `null`. */
    public fun alarm(id: String): Alarm? = alarms.firstOrNull { it.id == id }

    /**
     * Template fields for the next new alarm (section 2.3): the current fields of the alarm `lastCreatedAlarmId` if it
     * exists and is not deleted, else `Settings.template`.
     */
    public fun nextTemplate(): AlarmTemplate {
        val last = settings.lastCreatedAlarmId?.let(::alarm)
        return if (last != null && !last.deleted) last.template() else settings.template
    }

    /**
     * Adds a new alarm with [id], the user's time [hour]:[minute] and the template fields of [nextTemplate];
     * `enabled = true`, no skip, `createdAt = lastModifiedAt = now`. [onceDate] is the pinned date (section 3.2,
     * computed by the schedule) and must be given when the template is a once-alarm; it is ignored otherwise. Updates
     * `Settings.lastCreatedAlarmId` and `Settings.template`.
     *
     * @throws IllegalArgumentException if [id] is already used or the new alarm is invalid.
     */
    public fun createAlarm(
        id: String,
        hour: Int,
        minute: Int,
        now: Long,
        by: DeviceRole,
        onceDate: LocalDate? = null,
    ): AlarmList {
        require(alarm(id) == null) { "alarm id $id already exists" }
        val template = nextTemplate()
        val created =
            Alarm(
                id = id,
                hour = hour,
                minute = minute,
                repeatDays = template.repeatDays,
                method = template.method,
                windowMinutes = template.windowMinutes,
                sound = template.sound,
                soundUri = template.soundUri,
                enabled = true,
                onceDate = if (template.repeatDays.isEmpty()) onceDate else null,
                skipDate = null,
                createdAt = now,
                lastModifiedAt = now,
                modifiedBy = by,
                deleted = false,
            )
        requireValid(created)
        val newSettings =
            settings.copy(
                lastCreatedAlarmId = id,
                template = created.template(),
                lastModifiedAt = SyncRule.nextModifiedAt(settings.lastModifiedAt, now),
                modifiedBy = by,
            )
        return copy(alarms = alarms + created, settings = newSettings)
    }

    /**
     * Applies a user edit [change] to the alarm [id] at [now] from device [by]. The result keeps `id`, `createdAt` and
     * `deleted = false` (deletion goes through [deleteAlarm]),
     * gets `lastModifiedAt = max(now, previous + 1)` and `modifiedBy = by`; a change of `hour`, `minute` or
     * `repeatDays` clears `skipDate` (section 4); `onceDate` is cleared unless the alarm is an enabled once-alarm (the
     * caller pins it, section 3.2). An edit that changes nothing returns this document. An edit of the last created
     * alarm updates `Settings.template` (section 2.3).
     *
     * Pinning: an edit that keeps an enabled once-alarm enabled but changes its `hour` or `minute` must re-pin its
     * date (section 3.2: "saved enabled (created, enabled, or time changed)"): pass [pinnedOnceDate] (the schedule's
     * pinned date for the new time at [now]), or set a different `onceDate` in [change]. Keeping the old date silently
     * could leave a deadline that is already past. Other edits may set `onceDate` in [change]; [pinnedOnceDate], when
     * given, wins for an enabled once-alarm.
     *
     * @throws IllegalArgumentException if the alarm does not exist, is deleted, the edit makes it invalid, or a time
     *   edit of an enabled once-alarm was not re-pinned.
     */
    public fun editAlarm(
        id: String,
        now: Long,
        by: DeviceRole,
        pinnedOnceDate: LocalDate? = null,
        change: (Alarm) -> Alarm,
    ): AlarmList {
        val old = requireNotNull(alarm(id)) { "no alarm with id $id" }
        require(!old.deleted) { "alarm $id is deleted" }
        val changed = pinned(old, change(old).copy(id = old.id, createdAt = old.createdAt, deleted = false), pinnedOnceDate)
        if (changed == old) return this
        val timeChanged = changed.hour != old.hour || changed.minute != old.minute || changed.repeatDays != old.repeatDays
        val edited =
            changed.copy(
                skipDate = if (timeChanged || changed.isOnce) null else changed.skipDate,
                onceDate = if (changed.isOnce && changed.enabled) changed.onceDate else null,
                lastModifiedAt = SyncRule.nextModifiedAt(old.lastModifiedAt, now),
                modifiedBy = by,
            )
        requireValid(edited)
        val tracksTemplate = id == settings.lastCreatedAlarmId && edited.template() != settings.template
        val newSettings =
            if (tracksTemplate) {
                settings.copy(
                    template = edited.template(),
                    lastModifiedAt = SyncRule.nextModifiedAt(settings.lastModifiedAt, now),
                    modifiedBy = by,
                )
            } else {
                settings
            }
        return copy(alarms = alarms.map { if (it.id == id) edited else it }, settings = newSettings)
    }

    /**
     * Deletes the alarm [id] as a tombstone (`deleted = true`, timestamps updated) so that the deletion syncs. The
     * template keeps its last values (section 2.3). Deleting a missing or already deleted alarm returns this document.
     */
    public fun deleteAlarm(
        id: String,
        now: Long,
        by: DeviceRole,
    ): AlarmList {
        val old = alarm(id)
        if (old == null || old.deleted) return this
        val tombstone =
            old.copy(
                deleted = true,
                lastModifiedAt = SyncRule.nextModifiedAt(old.lastModifiedAt, now),
                modifiedBy = by,
            )
        return copy(alarms = alarms.map { if (it.id == id) tombstone else it })
    }

    /**
     * Applies a user change [change] to the settings at [now] from device [by]; `lastModifiedAt` strictly grows. A change
     * that changes nothing returns this document.
     *
     * @throws IllegalArgumentException if the new settings are invalid.
     */
    public fun editSettings(
        now: Long,
        by: DeviceRole,
        change: (Settings) -> Settings,
    ): AlarmList {
        val changed = change(settings)
        if (changed == settings) return this
        val edited = changed.copy(lastModifiedAt = SyncRule.nextModifiedAt(settings.lastModifiedAt, now), modifiedBy = by)
        val errors = edited.validate()
        require(errors.isEmpty()) { "invalid settings: $errors" }
        return copy(settings = edited)
    }

    /** Removes tombstones whose `lastModifiedAt` is at least [Alarm.TOMBSTONE_RETENTION_DAYS] days before [now]. */
    public fun purgeTombstones(now: Long): AlarmList {
        val retentionMs = TimeUnit.DAYS.toMillis(Alarm.TOMBSTONE_RETENTION_DAYS)
        return copy(alarms = alarms.filterNot { it.deleted && now - it.lastModifiedAt >= retentionMs })
    }

    /**
     * [changed] with [pinnedOnceDate] applied to an enabled once-alarm; rejects a time edit of an enabled once-alarm
     * that keeps the date of [old] without an explicit pin (see [editAlarm]).
     */
    private fun pinned(
        old: Alarm,
        changed: Alarm,
        pinnedOnceDate: LocalDate?,
    ): Alarm {
        val enabledOnce = changed.isOnce && changed.enabled
        if (pinnedOnceDate != null) return if (enabledOnce) changed.copy(onceDate = pinnedOnceDate) else changed
        val clockChanged = changed.hour != old.hour || changed.minute != old.minute
        val stayedEnabledOnce = enabledOnce && old.isOnce && old.enabled
        require(!(clockChanged && stayedEnabledOnce && changed.onceDate == old.onceDate)) {
            "alarm ${old.id}: a time edit of an enabled once-alarm must re-pin onceDate"
        }
        return changed
    }

    private fun requireValid(alarm: Alarm) {
        val errors = alarm.validate()
        require(errors.isEmpty()) { "invalid alarm ${alarm.id}: $errors" }
    }
}
