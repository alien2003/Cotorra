package io.github.alien2003.cotorra.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.Random

/** ADR 0005 invariant 16 (serialization) and the document rules of section 2. */
class AlarmListCodecTest {
    private val exampleId = "3f0c2b9e-6a41-4d8e-9a7b-2f1d0c9e8b7a"

    // ADR 0005 section 2.6, compact, with a full id.
    private val example =
        """{"schemaVersion":1,"alarms":[{"id":"$exampleId","hour":7,"minute":0,"repeatDays":[1,2,3,4,5],"method":"BOTH",""" +
            """"windowMinutes":30,"sound":false,"soundUri":null,"enabled":true,"onceDate":null,"skipDate":null,""" +
            """"createdAt":1765600000000,"lastModifiedAt":1765600000000,"modifiedBy":"WATCH","deleted":false}],""" +
            """"settings":{"snoozeMinutes":10,"sensitivity":"NORMAL","ringTimeoutMinutes":10,""" +
            """"template":{"repeatDays":[1,2,3,4,5],"method":"BOTH","windowMinutes":30,"sound":false,"soundUri":null},""" +
            """"lastCreatedAlarmId":"$exampleId","lastModifiedAt":1765600000000,"modifiedBy":"WATCH"}}"""

    private fun read(text: String): AlarmListReadResult.Read {
        val result = AlarmListCodec.decode(text)
        return assertInstanceOf(AlarmListReadResult.Read::class.java, result)
    }

    @Test
    fun `the ADR example decodes and encodes back to the same text`() {
        val read = read(example)
        assertEquals(emptyList<InvalidAlarm>(), read.invalidAlarms)
        assertEquals(emptyList<String>(), read.settingsErrors)
        val alarm = read.list.alarms.single()
        assertEquals(exampleId, alarm.id)
        assertEquals(listOf(1, 2, 3, 4, 5), alarm.repeatDays)
        assertEquals(WakeMethod.BOTH, alarm.method)
        assertEquals(DeviceRole.WATCH, read.list.settings.modifiedBy)
        assertEquals(example, AlarmListCodec.encode(read.list))
    }

    @Test
    fun `round trip is identity for random documents`() {
        repeat(TestAlarms.SEEDS) { seed ->
            val list = TestAlarms.alarmList(Random(seed.toLong()))
            list.alarms.forEach { assertEquals(emptyList<String>(), it.validate(), "seed $seed") }
            val read = read(AlarmListCodec.encode(list))
            assertEquals(list, read.list, "seed $seed")
            assertEquals(emptyList<InvalidAlarm>(), read.invalidAlarms, "seed $seed")
            assertEquals(emptyList<String>(), read.settingsErrors, "seed $seed")
        }
    }

    @Test
    fun `local dates are ISO strings`() {
        val alarm = TestAlarms.alarm(Random(1)).copy(repeatDays = emptyList(), enabled = true, onceDate = LocalDate.of(2026, 3, 9))
        val json = Schema.json.encodeToString(Alarm.serializer(), alarm.copy(skipDate = null))
        assertTrue(json.contains(""""onceDate":"2026-03-09""""), json)
    }

    @Test
    fun `unknown fields at every level are ignored`() {
        repeat(TestAlarms.SEEDS) { seed ->
            val list = TestAlarms.alarmList(Random(seed.toLong()))
            val root = Schema.json.parseToJsonElement(AlarmListCodec.encode(list)).jsonObject
            val alarms = JsonArray(root.getValue("alarms").jsonArray.map { JsonObject(it.jsonObject + ("label" to JsonPrimitive("x"))) })
            val settings = JsonObject(root.getValue("settings").jsonObject + ("theme" to buildJsonObject { put("a", 1) }))
            val withFuture = JsonObject(root + mapOf("future" to JsonPrimitive(seed), "alarms" to alarms, "settings" to settings))
            val read = read(withFuture.toString())
            assertEquals(list, read.list, "seed $seed")
        }
    }

    @Test
    fun `an invalid alarm is reported and the others are kept`() {
        val random = Random(7)
        val good = List(3) { TestAlarms.alarm(random).copy(deleted = false) }
        val goodJson = good.map { Schema.json.encodeToJsonElement(Alarm.serializer(), it).jsonObject }
        val badHour = JsonObject(goodJson[0] + mapOf("id" to JsonPrimitive("bad-hour"), "hour" to JsonPrimitive(24)))
        val unknownMethod = JsonObject(goodJson[1] + mapOf("id" to JsonPrimitive("bad-method"), "method" to JsonPrimitive("TELEPATHY")))
        val missingField = JsonObject(goodJson[2].filterKeys { it != "createdAt" } + ("id" to JsonPrimitive("no-created")))
        val badDate = JsonObject(goodJson[0] + mapOf("id" to JsonPrimitive("bad-date"), "skipDate" to JsonPrimitive("2026-02-30")))
        val duplicate = goodJson[1]
        val alarms = listOf(goodJson[0], badHour, goodJson[1], unknownMethod, missingField, goodJson[2], badDate, duplicate)
        val doc =
            buildJsonObject {
                put("schemaVersion", 1)
                put("alarms", JsonArray(alarms))
                put("settings", Schema.json.encodeToJsonElement(Settings.serializer(), Settings()))
            }
        val read = read(doc.toString())
        assertEquals(good, read.list.alarms)
        assertEquals(listOf(1, 3, 4, 6, 7), read.invalidAlarms.map { it.index })
        assertEquals(listOf("bad-hour", "bad-method", "no-created", "bad-date", good[1].id), read.invalidAlarms.map { it.id })
        read.invalidAlarms.forEach { assertTrue(it.errors.isNotEmpty(), it.toString()) }
        val duplicateErrors = read.invalidAlarms.last().errors
        assertTrue(duplicateErrors.single().startsWith("duplicate id"), duplicateErrors.toString())
    }

    @Test
    fun `invalid or missing settings fall back to defaults and are reported`() {
        val invalid = read("""{"schemaVersion":1,"alarms":[],"settings":{"snoozeMinutes":7}}""")
        assertEquals(Settings(), invalid.list.settings)
        assertEquals(1, invalid.settingsErrors.size)
        val missing = read("""{"schemaVersion":1}""")
        assertEquals(AlarmList(), missing.list)
        assertEquals(1, missing.settingsErrors.size)
        val broken = read("""{"schemaVersion":1,"settings":{"sensitivity":"EXTREME"}}""")
        assertEquals(Settings(), broken.list.settings)
        assertEquals(1, broken.settingsErrors.size)
    }

    @Test
    fun `a newer document is not read and garbage is unreadable`() {
        assertEquals(AlarmListReadResult.NewerVersion(2), AlarmListCodec.decode("""{"schemaVersion":2,"alarms":"whatever"}"""))
        assertInstanceOf(AlarmListReadResult.Unreadable::class.java, AlarmListCodec.decode("""{"schemaVersion":1,"alarms":{}}"""))
        assertInstanceOf(AlarmListReadResult.Unreadable::class.java, AlarmListCodec.decode("""{"alarms":[]}"""))
        assertInstanceOf(AlarmListReadResult.Unreadable::class.java, AlarmListCodec.decode("""{"schemaVersion":"1"}"""))
        assertInstanceOf(AlarmListReadResult.Unreadable::class.java, AlarmListCodec.decode("""[1,2]"""))
        assertInstanceOf(AlarmListReadResult.Unreadable::class.java, AlarmListCodec.decode("""{"schemaVersion":1,"alarms":[{"""))
        assertInstanceOf(AlarmListReadResult.Unreadable::class.java, AlarmListCodec.decode(""))
    }

    @Test
    fun `runtime state round trip`() {
        repeat(TestAlarms.SEEDS) { seed ->
            val random = Random(seed.toLong())
            val states =
                List(random.nextInt(4)) {
                    val active =
                        if (random.nextBoolean()) {
                            null
                        } else {
                            ActiveOccurrence(
                                date = TestAlarms.date(random),
                                phase = OccurrencePhase.entries[random.nextInt(OccurrencePhase.entries.size)],
                                snoozeUntil = if (random.nextBoolean()) TestAlarms.instantMs(random) else null,
                                autoSnoozes = random.nextInt(4),
                                ringStartedAt = if (random.nextBoolean()) TestAlarms.instantMs(random) else null,
                                manualSnooze = random.nextBoolean(),
                            )
                        }
                    TestAlarms.uuid(random) to
                        OccurrenceState(
                            armedSince = TestAlarms.instantMs(random),
                            lastHandledDate = if (random.nextBoolean()) TestAlarms.date(random) else null,
                            active = active,
                        )
                }.toMap()
            val state = RuntimeState(states = states)
            val text = Schema.json.encodeToString(RuntimeState.serializer(), state)
            assertEquals(state, Schema.json.decodeFromString(RuntimeState.serializer(), text), "seed $seed")
        }
    }
}
