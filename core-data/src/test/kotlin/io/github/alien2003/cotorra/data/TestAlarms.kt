package io.github.alien2003.cotorra.data

import java.time.LocalDate
import java.util.Random
import java.util.UUID

/** Seeded generators of valid model values for property tests (plain loops, no test library). */
object TestAlarms {
    const val SEEDS: Int = 200

    private val firstDay: Long = LocalDate.of(2020, 1, 1).toEpochDay()
    private val lastDay: Long = LocalDate.of(2035, 12, 31).toEpochDay()
    private const val FIRST_MS = 1_577_836_800_000L // 2020-01-01T00:00:00Z
    private const val LAST_MS = 2_082_758_399_000L // 2035-12-31T23:59:59Z

    fun uuid(random: Random): String = UUID(random.nextLong(), random.nextLong()).toString()

    fun date(random: Random): LocalDate = LocalDate.ofEpochDay(random.nextLong(firstDay, lastDay + 1))

    fun instantMs(random: Random): Long = random.nextLong(FIRST_MS, LAST_MS)

    fun repeatDays(random: Random): List<Int> =
        when (random.nextInt(4)) {
            0 -> emptyList()
            1 -> listOf(1, 2, 3, 4, 5)
            2 -> (1..7).toList()
            else -> (1..7).filter { random.nextBoolean() }
        }

    fun soundUri(random: Random): String? = if (random.nextBoolean()) null else "content://media/audio/${random.nextInt(1000)}"

    fun template(random: Random): AlarmTemplate =
        AlarmTemplate(
            repeatDays = repeatDays(random),
            method = WakeMethod.entries[random.nextInt(WakeMethod.entries.size)],
            windowMinutes = Alarm.WINDOW_CHOICES[random.nextInt(Alarm.WINDOW_CHOICES.size)],
            sound = random.nextBoolean(),
            soundUri = soundUri(random),
        )

    /** A valid alarm with every field random. */
    fun alarm(random: Random): Alarm {
        val template = template(random)
        val once = template.repeatDays.isEmpty()
        val enabled = random.nextBoolean()
        val createdAt = instantMs(random)
        return Alarm(
            id = uuid(random),
            hour = random.nextInt(24),
            minute = random.nextInt(60),
            repeatDays = template.repeatDays,
            method = template.method,
            windowMinutes = template.windowMinutes,
            sound = template.sound,
            soundUri = template.soundUri,
            enabled = enabled,
            onceDate = if (once && enabled) date(random) else null,
            skipDate = if (!once && random.nextBoolean()) date(random) else null,
            createdAt = createdAt,
            lastModifiedAt = createdAt + random.nextInt(1_000_000),
            modifiedBy = DeviceRole.entries[random.nextInt(DeviceRole.entries.size)],
            deleted = random.nextInt(10) == 0,
        )
    }

    fun settings(random: Random): Settings =
        Settings(
            snoozeMinutes = Settings.SNOOZE_CHOICES[random.nextInt(Settings.SNOOZE_CHOICES.size)],
            sensitivity = Sensitivity.entries[random.nextInt(Sensitivity.entries.size)],
            ringTimeoutMinutes = 1 + random.nextInt(30),
            template = template(random),
            lastCreatedAlarmId = if (random.nextBoolean()) uuid(random) else null,
            lastModifiedAt = instantMs(random),
            modifiedBy = DeviceRole.entries[random.nextInt(DeviceRole.entries.size)],
        )

    fun alarmList(random: Random): AlarmList = AlarmList(alarms = List(random.nextInt(6)) { alarm(random) }, settings = settings(random))
}
