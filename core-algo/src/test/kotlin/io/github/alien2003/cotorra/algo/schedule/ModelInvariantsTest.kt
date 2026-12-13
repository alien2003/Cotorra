package io.github.alien2003.cotorra.algo.schedule

import io.github.alien2003.cotorra.algo.schedule.ScheduleFixtures.SEEDS
import io.github.alien2003.cotorra.data.AlarmList
import io.github.alien2003.cotorra.data.AlarmListCodec
import io.github.alien2003.cotorra.data.AlarmListReadResult
import io.github.alien2003.cotorra.data.AlarmTemplate
import io.github.alien2003.cotorra.data.DeviceRole
import io.github.alien2003.cotorra.data.Sensitivity
import io.github.alien2003.cotorra.data.Settings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.Random
import java.util.UUID

/** Property tests of ADR 0005 section 8, invariants 16 (serialization) and 17 (template), seen from :core-algo. */
class ModelInvariantsTest {
    private fun read(text: String): AlarmListReadResult.Read {
        val result = AlarmListCodec.decode(text)
        assertTrue(result is AlarmListReadResult.Read, "not read: $result")
        return result as AlarmListReadResult.Read
    }

    private fun template(random: Random): AlarmTemplate =
        AlarmTemplate(
            repeatDays = ScheduleFixtures.repeatDays(random),
            method = ScheduleFixtures.method(random),
            windowMinutes = ScheduleFixtures.window(random),
            sound = random.nextBoolean(),
            soundUri = if (random.nextBoolean()) null else "content://media/internal/audio/${random.nextInt(100)}",
        )

    private fun document(random: Random): AlarmList {
        val scenario = ScheduleFixtures.scenario(random)
        val alarms = List(random.nextInt(5)) { ScheduleFixtures.alarm(random, scenario.zone, scenario.armedSince) }
        val settings =
            Settings(
                snoozeMinutes = Settings.SNOOZE_CHOICES[random.nextInt(Settings.SNOOZE_CHOICES.size)],
                sensitivity = Sensitivity.entries[random.nextInt(Sensitivity.entries.size)],
                ringTimeoutMinutes = 1 + random.nextInt(30),
                template = template(random),
                lastCreatedAlarmId = alarms.lastOrNull()?.id,
                lastModifiedAt = scenario.armedSince.toEpochMilli(),
                modifiedBy = if (random.nextBoolean()) DeviceRole.WATCH else DeviceRole.PHONE,
            )
        alarms.forEach { assertTrue(it.validate().isEmpty(), "generator: ${it.validate()}") }
        return AlarmList(alarms = alarms, settings = settings)
    }

    @Test
    fun `16 serialization - round trip, unknown field, one invalid alarm, growing lastModifiedAt`() {
        for (seed in 0 until SEEDS) {
            val random = Random(seed.toLong())
            val list = document(random)
            val encoded = AlarmListCodec.encode(list)
            val decoded = read(encoded)
            assertEquals(list, decoded.list, "seed $seed")
            assertTrue(decoded.invalidAlarms.isEmpty() && decoded.settingsErrors.isEmpty(), "seed $seed")
            val withUnknown = encoded.replaceFirst("{", "{\"futureField\":{\"nested\":[1,2]},")
            assertEquals(list, read(withUnknown).list, "seed $seed: unknown field")
            if (list.alarms.size >= 2) {
                val root = Json.parseToJsonElement(encoded).jsonObject
                val alarms = root.getValue("alarms").jsonArray
                val broken = JsonObject(alarms[0].jsonObject + ("hour" to JsonPrimitive(99)))
                val partial = read(JsonObject(root + ("alarms" to JsonArray(listOf(broken) + alarms.drop(1)))).toString())
                assertEquals(list.alarms.drop(1), partial.list.alarms, "seed $seed: invalid alarm")
                assertEquals(listOf(0), partial.invalidAlarms.map { it.index }, "seed $seed")
            }
            list.alarms.forEach { alarm ->
                val now = alarm.lastModifiedAt + random.nextLong(-1_000_000, 1_000_000)
                val edited = list.editAlarm(alarm.id, now, DeviceRole.PHONE) { it.copy(sound = !it.sound) }
                assertTrue(requireNotNull(edited.alarm(alarm.id)).lastModifiedAt > alarm.lastModifiedAt, "seed $seed")
            }
        }
    }

    @Test
    fun `17 template - a new alarm copies the current template fields of the last created one`() {
        for (seed in 0 until SEEDS) {
            val random = Random(seed.toLong())
            var now = Instant.parse("2026-12-13T12:00:00Z").toEpochMilli() + random.nextInt(1_000_000)
            val date = LocalDate.parse("2026-12-20")
            val firstId = UUID(random.nextLong(), random.nextLong()).toString()
            var list =
                AlarmList(settings = Settings.initial(now, DeviceRole.WATCH))
                    .createAlarm(firstId, random.nextInt(24), random.nextInt(60), now, DeviceRole.WATCH, onceDate = date)
            repeat(random.nextInt(4)) {
                now += 1 + random.nextInt(100_000)
                val fields = template(random)
                list =
                    list.editAlarm(firstId, now, DeviceRole.PHONE) {
                        it.copy(
                            repeatDays = fields.repeatDays,
                            method = fields.method,
                            windowMinutes = fields.windowMinutes,
                            sound = fields.sound,
                            soundUri = fields.soundUri,
                            onceDate = if (fields.repeatDays.isEmpty()) date else null,
                        )
                    }
            }
            val first = requireNotNull(list.alarm(firstId))
            if (random.nextBoolean()) {
                now += 1
                list = list.deleteAlarm(firstId, now, DeviceRole.WATCH)
            }
            now += 1
            val secondId = UUID(random.nextLong(), random.nextLong()).toString()
            val hour = random.nextInt(24)
            val minute = random.nextInt(60)
            val second = requireNotNull(list.createAlarm(secondId, hour, minute, now, DeviceRole.WATCH, onceDate = date).alarm(secondId))
            val message = "seed $seed"
            assertEquals(first.template(), second.template(), message)
            assertEquals(Pair(hour, minute), Pair(second.hour, second.minute), message)
            assertTrue(second.enabled, message)
            assertNull(second.skipDate, message)
            assertFalse(second.deleted, message)
            assertEquals(now, second.createdAt, message)
            assertEquals(now, second.lastModifiedAt, message)
        }
    }
}
