package io.github.alien2003.cotorra.data.nightlog

import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Location and file names of night logs (night-log format, section 1). */
public object NightLogFiles {
    /** Directory inside the app's credential-protected files directory. */
    public const val DIRECTORY: String = "nightlogs"

    /** File extension (JSON Lines). */
    public const val EXTENSION: String = ".jsonl"

    private const val ID_PREFIX_LENGTH = 8

    /** `night-<deadline local date>-<alarm id first 8 hex>-<log id first 8 hex>.jsonl`. */
    public fun fileName(
        occurrenceDate: LocalDate,
        alarmId: String,
        logId: String,
    ): String = "night-${occurrenceDate.format(DateTimeFormatter.ISO_LOCAL_DATE)}-${hexPrefix(alarmId)}-${hexPrefix(logId)}$EXTENSION"

    /** [fileName] of the log with [header]. */
    public fun fileName(header: NightLogHeader): String = fileName(header.occurrenceDate, header.alarmId, header.logId)

    private fun hexPrefix(id: String): String = id.lowercase().filter { it in '0'..'9' || it in 'a'..'f' }.take(ID_PREFIX_LENGTH)
}
