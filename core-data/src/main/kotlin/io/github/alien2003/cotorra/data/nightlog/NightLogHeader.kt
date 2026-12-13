@file:UseSerializers(LocalDateIsoSerializer::class)

package io.github.alien2003.cotorra.data.nightlog

import io.github.alien2003.cotorra.data.LocalDateIsoSerializer
import io.github.alien2003.cotorra.data.Schema
import io.github.alien2003.cotorra.data.Sensitivity
import io.github.alien2003.cotorra.data.WakeMethod
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Header line `h` of a night log (night-log format, section 2.1): exactly one, the first line.
 *
 * @property schemaVersion Format version, [Schema.VERSION].
 * @property kind Always [KIND].
 * @property logId UUID v4 of this log.
 * @property alarmId `Alarm.id` of the occurrence.
 * @property occurrenceDate Local date of the deadline.
 * @property method The alarm's method.
 * @property effectiveMethod The method actually used for this occurrence.
 * @property windowMinutes Window length (15, 30 or 45).
 * @property sensitivity Detector sensitivity.
 * @property plan Tracking plan: `FULL`, `SHORT_CALIBRATION` or `NONE` (ADR 0005, section 6.2).
 * @property deadline The deadline instant with its local representation.
 * @property windowStartMs Planned window start, epoch ms.
 * @property trackingStartMs Planned tracking start, epoch ms.
 * @property t0Ms Grid origin as a wall instant (epoch ms); `null` for `EXACT`.
 * @property t0ElapsedNs Grid origin in the `elapsedRealtimeNanos` base of the boot in which tracking started; `null`
 *   for `EXACT`. A later `ANCHOR` event replaces it.
 * @property bootCount `Settings.Global.BOOT_COUNT` at tracking start, `null` if unavailable.
 * @property epochSeconds Epoch length in seconds, [EPOCH_SECONDS].
 * @property binMs Bin length in ms, [BIN_MS].
 * @property app App version.
 * @property algoVersion `ALGO_VERSION` of the detector.
 * @property paramsHash SHA-256 of the canonical parameters JSON.
 * @property params The full `DetectorParams` as JSON (owned by `:core-algo`).
 * @property device Device model and SDK level; no serial, no Android id.
 * @property sensors Sensor set-up.
 * @property priorNights Log ids whose calibration values were combined (ADR 0006, 4.2).
 */
@Serializable
public data class NightLogHeader(
    val schemaVersion: Int = Schema.VERSION,
    val kind: String = KIND,
    val logId: String,
    val alarmId: String,
    val occurrenceDate: LocalDate,
    val method: WakeMethod,
    val effectiveMethod: WakeMethod,
    val windowMinutes: Int,
    val sensitivity: Sensitivity,
    val plan: String,
    val deadline: DeadlineInfo,
    val windowStartMs: Long,
    val trackingStartMs: Long,
    val t0Ms: Long? = null,
    val t0ElapsedNs: Long? = null,
    val bootCount: Int? = null,
    val epochSeconds: Int = EPOCH_SECONDS,
    val binMs: Int = BIN_MS,
    val app: AppInfo,
    val algoVersion: Int,
    val paramsHash: String,
    val params: JsonObject = JsonObject(emptyMap()),
    val device: DeviceInfo,
    val sensors: SensorsInfo = SensorsInfo(),
    val priorNights: List<String> = emptyList(),
) {
    /** Fixed header values. */
    public companion object {
        /** Value of [kind]. */
        public const val KIND: String = "cotorra-night-log"

        /** Epoch length, seconds. */
        public const val EPOCH_SECONDS: Int = 10

        /** Bin length, ms. */
        public const val BIN_MS: Int = 200
    }
}

/**
 * The deadline of the occurrence: `{"ms": ..., "local": "2026-12-14T07:00", "zone": "Europe/Madrid", "offset": "+01:00"}`.
 *
 * @property ms Epoch ms.
 * @property local Local date-time at minute precision, `yyyy-MM-ddTHH:mm`.
 * @property zone Time-zone id.
 * @property offset UTC offset at the deadline, `+hh:mm`.
 */
@Serializable
public data class DeadlineInfo(
    val ms: Long,
    val local: String,
    val zone: String,
    val offset: String,
) {
    /** Construction from an instant. */
    public companion object {
        private val LOCAL_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm")
        private val OFFSET_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("xxx")

        /** The deadline [instant] described in [zone]. */
        public fun of(
            instant: Instant,
            zone: ZoneId,
        ): DeadlineInfo {
            val zoned = instant.atZone(zone)
            return DeadlineInfo(
                ms = instant.toEpochMilli(),
                local = zoned.format(LOCAL_FORMAT),
                zone = zone.id,
                offset = zoned.format(OFFSET_FORMAT),
            )
        }
    }
}

/**
 * App version of the writer.
 *
 * @property versionName `versionName`, e.g. "0.1.0".
 * @property versionCode `versionCode`.
 */
@Serializable
public data class AppInfo(
    val versionName: String,
    val versionCode: Long,
)

/**
 * Device description: model and SDK level only.
 *
 * @property model `Build.MODEL`.
 * @property sdkInt `Build.VERSION.SDK_INT`.
 */
@Serializable
public data class DeviceInfo(
    val model: String,
    val sdkInt: Int,
)

/**
 * Sensor set-up of the night (ADR 0006, section 12).
 *
 * @property accel Accelerometer, `null` if none was registered.
 * @property hr Heart-rate source, `null` if none.
 * @property stepDetector Whether a step detector was registered.
 * @property offBody Whether an off-body sensor was registered.
 */
@Serializable
public data class SensorsInfo(
    val accel: AccelSensorInfo? = null,
    val hr: HrSensorInfo? = null,
    val stepDetector: Boolean = false,
    val offBody: Boolean = false,
)

/**
 * Accelerometer delivery set-up (ADR 0006, section 12, sensor delivery).
 *
 * @property name Sensor name.
 * @property vendor Sensor vendor.
 * @property wakeUp Whether the wake-up variant is used.
 * @property requestedHz Requested sampling rate.
 * @property fifoReserved Reserved FIFO events.
 * @property fifoMax Maximum FIFO events.
 * @property latencyMs `maxReportLatency`, ms.
 * @property wakeLock Whether a partial wake lock is held.
 */
@Serializable
public data class AccelSensorInfo(
    val name: String,
    val vendor: String,
    val wakeUp: Boolean,
    val requestedHz: Int,
    val fifoReserved: Int,
    val fifoMax: Int,
    val latencyMs: Long,
    val wakeLock: Boolean,
)

/**
 * Heart-rate source.
 *
 * @property source Where heart rate comes from (e.g. the platform sensor).
 * @property name Sensor name, if any.
 * @property hrHoldSeconds Sample-and-hold length, seconds (ADR 0006, section 3.3).
 */
@Serializable
public data class HrSensorInfo(
    val source: String,
    val name: String? = null,
    val hrHoldSeconds: Int,
)
