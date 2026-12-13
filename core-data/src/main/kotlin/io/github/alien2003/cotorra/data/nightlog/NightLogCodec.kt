package io.github.alien2003.cotorra.data.nightlog

import io.github.alien2003.cotorra.data.Schema
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * One line of a night log as JSON text (night-log format, sections 1 and 2): compact JSON, the type key `t` first,
 * no line end. Decimal features are rounded to [NightLogPrecision] on encoding.
 */
public object NightLogCodec {
    /** `t` of the header line. */
    public const val TYPE_HEADER: String = "h"

    /** `t` of an epoch row. */
    public const val TYPE_EPOCH: String = "e"

    /** `t` of an event line. */
    public const val TYPE_EVENT: String = "ev"

    /** `t` of the outcome line. */
    public const val TYPE_OUTCOME: String = "o"

    /** `t` of a rating line. */
    public const val TYPE_RATING: String = "r"

    internal const val KEY_T: String = "t"
    internal const val KEY_SCHEMA_VERSION: String = "schemaVersion"
    private const val KEY_AT = "at"
    private const val KEY_K = "k"
    private const val KEY_TYPE = "type"
    private const val KEY_FLAGS = "f"
    private const val KEY_ACTION = "a"

    private val EVENT_DECODERS: Map<String, DeserializationStrategy<NightEvent>> =
        mapOf(
            NightEvent.TrackingStart.TYPE to NightEvent.TrackingStart.serializer(),
            NightEvent.SensorStatus.TYPE to NightEvent.SensorStatus.serializer(),
            NightEvent.Calibrated.TYPE to NightEvent.Calibrated.serializer(),
            NightEvent.StateChange.TYPE to NightEvent.StateChange.serializer(),
            NightEvent.GentlePlan.TYPE to NightEvent.GentlePlan.serializer(),
            NightEvent.Pulse.TYPE to NightEvent.Pulse.serializer(),
            NightEvent.RingStart.TYPE to NightEvent.RingStart.serializer(),
            NightEvent.Snooze.TYPE to NightEvent.Snooze.serializer(),
            NightEvent.Edit.TYPE to NightEvent.Edit.serializer(),
            NightEvent.LateDecisionDropped.TYPE to NightEvent.LateDecisionDropped.serializer(),
            NightEvent.Anchor.TYPE to NightEvent.Anchor.serializer(),
            NightEvent.Untracked.TYPE to NightEvent.Untracked.serializer(),
            NightEvent.ClockChange.TYPE to NightEvent.ClockChange.serializer(),
            NightEvent.ServiceRestart.TYPE to NightEvent.ServiceRestart.serializer(),
            NightEvent.TrackingStop.TYPE to NightEvent.TrackingStop.serializer(),
        )

    private val USER_ACTIONS: Map<String, UserActionType> = UserActionType.entries.associateBy { it.name }

    /** The header line. */
    public fun encode(header: NightLogHeader): String = line(TYPE_HEADER, fieldsOf(NightLogHeader.serializer(), header))

    /** An epoch row, rounded ([EpochRow.rounded]); `f` is omitted when empty and `a` when `null`. */
    public fun encode(row: EpochRow): String {
        val fields = fieldsOf(EpochRow.serializer(), row.rounded())
        val kept =
            fields.filterNot { (key, value) ->
                (key == KEY_FLAGS && row.flags.isEmpty()) || (key == KEY_ACTION && value == JsonNull)
            }
        return line(TYPE_EPOCH, kept)
    }

    /** An event line: `t`, `at`, `k`, `type`, then the type-specific keys. */
    public fun encode(event: NightEvent): String {
        val fields = LinkedHashMap<String, JsonElement>()
        fields[KEY_AT] = JsonPrimitive(event.at)
        fields[KEY_K] = JsonPrimitive(event.k)
        fields[KEY_TYPE] = JsonPrimitive(event.type)
        fields.putAll(event.extraFields())
        return line(TYPE_EVENT, fields)
    }

    /** The outcome line; `minutesBeforeDeadline` is rounded to [NightLogPrecision.MINUTES_DECIMALS]. */
    public fun encode(outcome: NightOutcome): String {
        val rounded =
            outcome.copy(
                minutesBeforeDeadline = NightLogPrecision.roundOrNull(outcome.minutesBeforeDeadline, NightLogPrecision.MINUTES_DECIMALS),
            )
        return line(TYPE_OUTCOME, fieldsOf(NightOutcome.serializer(), rounded))
    }

    /** A rating line. */
    public fun encode(rating: RatingLine): String = line(TYPE_RATING, fieldsOf(RatingLine.serializer(), rating))

    /** The line as a JSON object, or `null` if it is not valid JSON or not an object. */
    internal fun parseObject(line: String): JsonObject? =
        try {
            Schema.json.parseToJsonElement(line) as? JsonObject
        } catch (ignored: SerializationException) {
            // A line that is not JSON (typically a truncated last line) is skipped and counted by the reader.
            null
        }

    /** The `t` key of [obj], or `null`. */
    internal fun typeOf(obj: JsonObject): String? = obj.stringOrNull(KEY_T)

    /** Decodes [obj] with [deserializer], or `null` if it does not match. */
    internal fun <T> decodeOrNull(
        deserializer: DeserializationStrategy<T>,
        obj: JsonObject,
    ): T? =
        try {
            Schema.json.decodeFromJsonElement(deserializer, obj)
        } catch (ignored: IllegalArgumentException) {
            // SerializationException is an IllegalArgumentException: missing key, wrong type, unknown enum value.
            null
        }

    /** Decodes an `ev` object; an unknown `type` gives [NightEvent.Unknown]; `null` if it does not match. */
    internal fun decodeEvent(obj: JsonObject): NightEvent? {
        val type = obj.stringOrNull(KEY_TYPE) ?: return null
        val action = USER_ACTIONS[type]
        val decoder = EVENT_DECODERS[type]
        return when {
            decoder != null -> decodeOrNull(decoder, obj)
            action != null -> obj.longOrNull(KEY_AT)?.let { NightEvent.UserAction(it, obj.intOrNull(KEY_K), action) }
            else -> obj.longOrNull(KEY_AT)?.let { at -> NightEvent.Unknown(at, obj.intOrNull(KEY_K), type, unknownFields(obj)) }
        }
    }

    private fun unknownFields(obj: JsonObject): JsonObject = JsonObject(obj.filterKeys { it !in setOf(KEY_T, KEY_AT, KEY_K, KEY_TYPE) })

    private fun <T> fieldsOf(
        serializer: SerializationStrategy<T>,
        value: T,
    ): Map<String, JsonElement> = Schema.json.encodeToJsonElement(serializer, value).jsonObject

    private fun line(
        type: String,
        fields: Map<String, JsonElement>,
    ): String {
        val ordered = LinkedHashMap<String, JsonElement>()
        ordered[KEY_T] = JsonPrimitive(type)
        ordered.putAll(fields.filterKeys { it != KEY_T })
        return Schema.json.encodeToString(JsonObject.serializer(), JsonObject(ordered))
    }

    private fun JsonObject.stringOrNull(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.longOrNull(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

    private fun JsonObject.intOrNull(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
}
