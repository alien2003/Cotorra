package io.github.alien2003.cotorra.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate
import java.util.Random
import java.util.concurrent.TimeUnit

/** ADR 0005 invariants 16 (`lastModifiedAt`) and 17 (template), validation and editing rules of sections 2 and 4. */
class AlarmListEditTest {
    private val t0 = 1_800_000_000_000L
    private val date = LocalDate.of(2027, 1, 15)

    private fun alarm(
        repeatDays: List<Int> = listOf(1, 2, 3, 4, 5),
        onceDate: LocalDate? = null,
    ): Alarm =
        Alarm(
            id = "a",
            hour = 7,
            minute = 0,
            repeatDays = repeatDays,
            onceDate = onceDate,
            createdAt = t0,
            lastModifiedAt = t0,
            modifiedBy = DeviceRole.WATCH,
        )

    @Test
    fun `validation rules of section 2_1`() {
        assertEquals(emptyList<String>(), alarm().validate())
        assertEquals(emptyList<String>(), alarm(emptyList(), date).validate())
        assertEquals(emptyList<String>(), alarm(emptyList()).copy(enabled = false).validate())
        val invalid =
            listOf(
                alarm().copy(id = " "),
                alarm().copy(hour = 24),
                alarm().copy(hour = -1),
                alarm().copy(minute = 60),
                alarm().copy(repeatDays = listOf(0, 1)),
                alarm().copy(repeatDays = listOf(8)),
                alarm().copy(repeatDays = listOf(2, 1)),
                alarm().copy(repeatDays = listOf(1, 1)),
                alarm().copy(windowMinutes = 20),
                alarm().copy(onceDate = date),
                alarm(emptyList()),
                alarm(emptyList(), date).copy(enabled = false),
                alarm(emptyList(), date).copy(skipDate = date),
            )
        invalid.forEach { assertEquals(1, it.validate().size, it.toString()) }
        assertEquals(emptyList<String>(), alarm().copy(skipDate = date, windowMinutes = 45, enabled = false).validate())
    }

    @Test
    fun `lastModifiedAt strictly grows on every edit even when the clock goes back`() {
        repeat(TestAlarms.SEEDS) { seed ->
            val random = Random(seed.toLong())
            var now = TestAlarms.instantMs(random)
            val everyDay = AlarmTemplate(repeatDays = (1..7).toList())
            var list = AlarmList(settings = Settings.initial(now, DeviceRole.WATCH).copy(template = everyDay))
            val ids = List(3) { TestAlarms.uuid(random) }
            ids.forEach { list = list.createAlarm(it, random.nextInt(24), random.nextInt(60), now, DeviceRole.WATCH) }
            repeat(30) {
                // The clock jumps forward or back by up to a day, or stands still.
                now += random.nextLong(-86_400_000L, 86_400_001L) * random.nextInt(2)
                val by = DeviceRole.entries[random.nextInt(2)]
                val id = ids[random.nextInt(ids.size)]
                val before = list
                list =
                    when (random.nextInt(3)) {
                        0 -> list.editAlarm(id, now, by) { a -> a.copy(minute = (a.minute + 1) % 60) }
                        1 -> list.editAlarm(id, now, by) { a -> a.copy(sound = !a.sound) }
                        else -> list.editSettings(now, by) { s -> s.copy(snoozeMinutes = if (s.snoozeMinutes == 5) 10 else 5) }
                    }
                val changedAlarms = list.alarms.zip(before.alarms).filter { (a, b) -> a != b }
                changedAlarms.forEach { (a, b) ->
                    assertTrue(a.lastModifiedAt > b.lastModifiedAt, "seed $seed")
                    assertTrue(a.lastModifiedAt >= now, "seed $seed")
                    assertEquals(by, a.modifiedBy)
                }
                if (list.settings != before.settings) {
                    assertTrue(list.settings.lastModifiedAt > before.settings.lastModifiedAt, "seed $seed")
                }
                assertTrue(changedAlarms.isNotEmpty() || list.settings != before.settings, "seed $seed: an edit changed nothing")
            }
        }
    }

    @Test
    fun `nextModifiedAt is max of now and previous plus one`() {
        assertEquals(t0 + 1, SyncRule.nextModifiedAt(t0, t0 - 5_000))
        assertEquals(t0 + 1, SyncRule.nextModifiedAt(t0, t0))
        assertEquals(t0 + 9, SyncRule.nextModifiedAt(t0, t0 + 9))
    }

    @Test
    fun `a new alarm copies the current template fields of the last created alarm`() {
        repeat(TestAlarms.SEEDS) { seed ->
            val random = Random(seed.toLong())
            var now = TestAlarms.instantMs(random)
            var list = AlarmList(settings = Settings.initial(now, DeviceRole.WATCH))
            val first = TestAlarms.uuid(random)
            list = list.createAlarm(first, 6, 30, now, DeviceRole.WATCH, onceDate = date)
            assertEquals(AlarmTemplate.FRESH, list.alarm(first)?.template(), "fresh installation template")
            // Edit the last created alarm (template fields change) and another alarm (must not touch the template).
            now += 1_000
            val edited = TestAlarms.template(random)
            list =
                list.editAlarm(first, now, DeviceRole.PHONE) {
                    it.copy(
                        repeatDays = edited.repeatDays,
                        method = edited.method,
                        windowMinutes = edited.windowMinutes,
                        sound = edited.sound,
                        soundUri = edited.soundUri,
                        onceDate = date,
                    )
                }
            assertEquals(edited, list.settings.template, "seed $seed")
            val other = TestAlarms.uuid(random)
            list = list.createAlarm(other, 8, 0, now, DeviceRole.WATCH, onceDate = date)
            val created = list.alarm(other)
            val source = list.alarms.first { it.id == first }
            assertEquals(source.template(), created?.template(), "seed $seed")
            assertEquals(
                source.copy(id = other, hour = 8, minute = 0, createdAt = now, lastModifiedAt = now, modifiedBy = DeviceRole.WATCH),
                created?.copy(onceDate = source.onceDate, skipDate = source.skipDate, enabled = source.enabled),
                "seed $seed: differs only in id, time and timestamps",
            )
            // Now `other` is the last created alarm; editing `first` leaves the template alone.
            now += 1_000
            val templateBefore = list.settings.template
            list = list.editAlarm(first, now, DeviceRole.WATCH) { it.copy(sound = !it.sound) }
            assertEquals(templateBefore, list.settings.template, "seed $seed")
            // Deleting the last created alarm keeps the template.
            list = list.deleteAlarm(other, now, DeviceRole.WATCH)
            assertEquals(templateBefore, list.nextTemplate(), "seed $seed")
            val third = TestAlarms.uuid(random)
            list = list.createAlarm(third, 5, 15, now, DeviceRole.WATCH, onceDate = date)
            assertEquals(templateBefore, list.alarm(third)?.template(), "seed $seed")
        }
    }

    @Test
    fun `the template lookup guards against a template that was not kept in step`() {
        val list = AlarmList(alarms = listOf(alarm().copy(method = WakeMethod.GENTLE)), settings = Settings(lastCreatedAlarmId = "a"))
        assertEquals(WakeMethod.GENTLE, list.nextTemplate().method)
        assertEquals(AlarmTemplate.FRESH, list.copy(settings = Settings()).nextTemplate())
    }

    @Test
    fun `a time or repeat edit clears skipDate, a method edit keeps it`() {
        val list = AlarmList(alarms = listOf(alarm().copy(skipDate = date)))
        val methodEdit = list.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(method = WakeMethod.BOTH) }
        assertEquals(date, methodEdit.alarm("a")?.skipDate)
        val timeEdit = list.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(hour = 6) }
        assertNull(timeEdit.alarm("a")?.skipDate)
        val repeatEdit = list.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(repeatDays = listOf(6, 7)) }
        assertNull(repeatEdit.alarm("a")?.skipDate)
    }

    @Test
    fun `onceDate is cleared when an alarm stops being an enabled once-alarm`() {
        val list = AlarmList(alarms = listOf(alarm(emptyList(), date)))
        assertNull(list.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(enabled = false) }.alarm("a")?.onceDate)
        assertNull(list.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(repeatDays = listOf(3)) }.alarm("a")?.onceDate)
        // Becoming a once-alarm needs a pinned date from the schedule.
        val repeating = AlarmList(alarms = listOf(alarm()))
        assertThrows<IllegalArgumentException> { repeating.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(repeatDays = emptyList()) } }
        val pinned = repeating.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(repeatDays = emptyList(), onceDate = date) }
        assertEquals(date, pinned.alarm("a")?.onceDate)
    }

    @Test
    fun `a time edit of an enabled once-alarm must re-pin its date`() {
        val list = AlarmList(alarms = listOf(alarm(emptyList(), date)))
        assertThrows<IllegalArgumentException> { list.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(hour = 6) } }
        val explicit = list.editAlarm("a", t0, DeviceRole.WATCH, pinnedOnceDate = date) { it.copy(hour = 6) }
        assertEquals(date, explicit.alarm("a")?.onceDate)
        assertEquals(6, explicit.alarm("a")?.hour)
        val moved = list.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(hour = 6, onceDate = date.plusDays(1)) }
        assertEquals(date.plusDays(1), moved.alarm("a")?.onceDate)
        // Edits that do not change the time keep the date; a disabled once-alarm needs no pin.
        assertEquals(date, list.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(sound = !it.sound) }.alarm("a")?.onceDate)
        assertNull(list.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(hour = 6, enabled = false) }.alarm("a")?.onceDate)
    }

    @Test
    fun `edits keep id and createdAt and reject invalid values`() {
        val list = AlarmList(alarms = listOf(alarm()))
        val edited = list.editAlarm("a", t0 + 5, DeviceRole.PHONE) { it.copy(id = "b", createdAt = 1, hour = 9) }
        assertEquals("a", edited.alarms.single().id)
        assertEquals(t0, edited.alarms.single().createdAt)
        assertSame(list, list.editAlarm("a", t0 + 5, DeviceRole.PHONE) { it })
        assertThrows<IllegalArgumentException> { list.editAlarm("a", t0, DeviceRole.WATCH) { it.copy(windowMinutes = 10) } }
        assertThrows<IllegalArgumentException> { list.editAlarm("missing", t0, DeviceRole.WATCH) { it } }
        assertThrows<IllegalArgumentException> { list.createAlarm("a", 7, 0, t0, DeviceRole.WATCH) }
        assertThrows<IllegalArgumentException> { list.editSettings(t0, DeviceRole.WATCH) { it.copy(snoozeMinutes = 3) } }
    }

    @Test
    fun `delete makes a tombstone that is purged after the retention`() {
        val list = AlarmList(alarms = listOf(alarm())).deleteAlarm("a", t0 + 10, DeviceRole.PHONE)
        val tombstone = list.alarms.single()
        assertTrue(tombstone.deleted)
        assertEquals(t0 + 10, tombstone.lastModifiedAt)
        assertEquals(DeviceRole.PHONE, tombstone.modifiedBy)
        assertSame(list, list.deleteAlarm("a", t0 + 20, DeviceRole.WATCH))
        assertThrows<IllegalArgumentException> { list.editAlarm("a", t0 + 30, DeviceRole.WATCH) { it.copy(hour = 1) } }
        val retention = TimeUnit.DAYS.toMillis(Alarm.TOMBSTONE_RETENTION_DAYS)
        assertEquals(1, list.purgeTombstones(t0 + 10 + retention - 1).alarms.size)
        assertEquals(0, list.purgeTombstones(t0 + 10 + retention).alarms.size)
        assertEquals(1, AlarmList(alarms = listOf(alarm())).purgeTombstones(t0 + 10 * retention).alarms.size)
    }

    @Test
    fun `sync - last writer wins, the watch wins ties`() {
        val watch = alarm().copy(lastModifiedAt = t0 + 1, modifiedBy = DeviceRole.WATCH, hour = 6)
        val phone = alarm().copy(lastModifiedAt = t0 + 2, modifiedBy = DeviceRole.PHONE, hour = 8)
        assertSame(phone, SyncRule.winner(watch, phone))
        assertSame(phone, SyncRule.winner(phone, watch))
        val tiePhone = phone.copy(lastModifiedAt = t0 + 1)
        assertSame(watch, SyncRule.winner(watch, tiePhone))
        assertSame(watch, SyncRule.winner(tiePhone, watch))
        val onlyRemote = alarm().copy(id = "r")
        val merged = SyncRule.mergeAlarms(listOf(watch), listOf(phone, onlyRemote))
        assertEquals(listOf(phone, onlyRemote), merged)
        assertTrue(SyncRule.mergeAlarms(listOf(watch.copy(deleted = true, lastModifiedAt = t0 + 3)), listOf(phone)).single().deleted)
    }
}
