package io.github.alien2003.cotorra.data

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * An alarm of a document that could not be read (ADR 0005, section 2.1: never crash, never drop silently).
 *
 * @property index Position in the document's `alarms` array.
 * @property id The alarm's `id` if it could be read, else `null`.
 * @property errors Why the alarm was rejected (decoding or validation errors).
 * @property raw The alarm as found in the document, for logging.
 */
public data class InvalidAlarm(
    val index: Int,
    val id: String?,
    val errors: List<String>,
    val raw: JsonElement,
)

/** Result of [AlarmListCodec.decode]. */
public sealed interface AlarmListReadResult {
    /**
     * The document was read. Invalid alarms are left out of [list] and reported in [invalidAlarms]; unreadable or
     * invalid settings are replaced by defaults and reported in [settingsErrors].
     *
     * @property list The valid part of the document.
     * @property invalidAlarms Alarms that could not be read (shown as "1 alarm could not be read").
     * @property settingsErrors Why the settings were replaced by defaults; empty when they were read.
     */
    public data class Read(
        val list: AlarmList,
        val invalidAlarms: List<InvalidAlarm>,
        val settingsErrors: List<String>,
    ) : AlarmListReadResult

    /**
     * The document was written by a newer format version; it is not read (and must not be overwritten).
     *
     * @property schemaVersion The document's version, greater than [Schema.VERSION].
     */
    public data class NewerVersion(
        val schemaVersion: Int,
    ) : AlarmListReadResult

    /**
     * The document is not an alarm document at all (not JSON, not an object, no `schemaVersion`, `alarms` not an array).
     *
     * @property reason What is wrong.
     */
    public data class Unreadable(
        val reason: String,
    ) : AlarmListReadResult
}

/** Encoding and tolerant decoding of [AlarmList] documents (ADR 0005, sections 2 and 2.6) with [Schema.json]. */
public object AlarmListCodec {
    private const val KEY_SCHEMA_VERSION = "schemaVersion"
    private const val KEY_ALARMS = "alarms"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_ID = "id"

    /** The document as compact JSON (defaults and nulls written). */
    public fun encode(list: AlarmList): String = Schema.json.encodeToString(AlarmList.serializer(), list)

    /**
     * Reads a document. Unknown keys are ignored. Each alarm is decoded and validated on its own: an alarm that fails
     * (missing field, unknown enum value, [Alarm.validate] errors, or an id already used earlier in the document) is
     * reported in [AlarmListReadResult.Read.invalidAlarms] and the other alarms are kept. Missing, unreadable or
     * invalid settings become [Settings] defaults and are reported. A document with a newer `schemaVersion` is not read.
     */
    public fun decode(text: String): AlarmListReadResult {
        val root =
            try {
                Schema.json.parseToJsonElement(text) as? JsonObject
            } catch (e: SerializationException) {
                return AlarmListReadResult.Unreadable("not JSON: ${e.message}")
            }
        val version = (root?.get(KEY_SCHEMA_VERSION) as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        val alarmsElement = root?.get(KEY_ALARMS)
        return when {
            root == null -> AlarmListReadResult.Unreadable("not a JSON object")
            version == null -> AlarmListReadResult.Unreadable("no integer $KEY_SCHEMA_VERSION")
            version > Schema.VERSION -> AlarmListReadResult.NewerVersion(version)
            alarmsElement != null && alarmsElement !is JsonArray -> AlarmListReadResult.Unreadable("$KEY_ALARMS is not an array")
            else -> readDocument(version, (alarmsElement as? JsonArray).orEmpty(), root[KEY_SETTINGS])
        }
    }

    private fun readDocument(
        version: Int,
        alarmElements: List<JsonElement>,
        settingsElement: JsonElement?,
    ): AlarmListReadResult.Read {
        val alarms = mutableListOf<Alarm>()
        val invalid = mutableListOf<InvalidAlarm>()
        val seenIds = HashSet<String>()
        alarmElements.forEachIndexed { index, element ->
            val errors = mutableListOf<String>()
            val alarm = decodeAlarm(element, errors)
            if (alarm != null && !seenIds.add(alarm.id)) errors += "duplicate id ${alarm.id}"
            if (alarm != null && errors.isEmpty()) {
                alarms += alarm
            } else {
                invalid += InvalidAlarm(index, idOf(element), errors, element)
            }
        }
        val settingsErrors = mutableListOf<String>()
        val settings = decodeSettings(settingsElement, settingsErrors)
        return AlarmListReadResult.Read(
            list = AlarmList(schemaVersion = version, alarms = alarms, settings = settings),
            invalidAlarms = invalid,
            settingsErrors = settingsErrors,
        )
    }

    private fun decodeAlarm(
        element: JsonElement,
        errors: MutableList<String>,
    ): Alarm? {
        val alarm =
            try {
                Schema.json.decodeFromJsonElement(Alarm.serializer(), element)
            } catch (e: IllegalArgumentException) {
                // SerializationException is an IllegalArgumentException.
                errors += "cannot decode: ${e.message}"
                null
            }
        alarm?.let { errors += it.validate() }
        return alarm
    }

    private fun decodeSettings(
        element: JsonElement?,
        errors: MutableList<String>,
    ): Settings {
        if (element == null) {
            errors += "settings missing, defaults used"
            return Settings()
        }
        val decoded =
            try {
                Schema.json.decodeFromJsonElement(Settings.serializer(), element)
            } catch (e: IllegalArgumentException) {
                errors += "cannot decode settings, defaults used: ${e.message}"
                null
            }
        val validation = decoded?.validate().orEmpty()
        if (validation.isNotEmpty()) errors += validation.map { "invalid settings, defaults used: $it" }
        return decoded?.takeIf { validation.isEmpty() } ?: Settings()
    }

    private fun idOf(element: JsonElement): String? = ((element as? JsonObject)?.get(KEY_ID) as? JsonPrimitive)?.contentOrNull
}
