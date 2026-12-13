package io.github.alien2003.cotorra.spike

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.time.OffsetDateTime

private const val TAG = "CotorraSpike"
private const val DIRECTORY = "spike"
private const val HEX_RADIX = 16
private const val UNICODE_ESCAPE_WIDTH = 4

/**
 * Append-only logs of the spike in `filesDir/spike/` (the export list is in docs/research/x3-spike.md, "Export").
 * Every JSON line carries the local wall time with offset, `elapsedRealtime` and `uptimeMillis`; the difference of the
 * two clocks shows how long the CPU was suspended.
 */
object SpikeLog {
    /** Service lifecycle, alarms, ringing path, vibration and permission events. */
    const val EVENTS = "events.jsonl"

    /** Night test: one aggregate row per minute. */
    const val NIGHT = "night.csv"

    /** Heart-rate A/B: one line per sample plus a summary per phase. */
    const val HR_AB = "hr_ab.jsonl"

    /** Baseline night: battery level every 30 minutes. */
    const val BASELINE = "baseline.csv"

    /** Data Layer probe results. */
    const val DATA_LAYER = "datalayer.jsonl"

    fun directory(context: Context): File = File(context.filesDir, DIRECTORY).apply { mkdirs() }

    fun event(
        context: Context,
        type: String,
        fields: Map<String, Any?> = emptyMap(),
    ) {
        json(context, EVENTS, type, fields)
    }

    @Synchronized
    fun json(
        context: Context,
        file: String,
        type: String,
        fields: Map<String, Any?> = emptyMap(),
    ) {
        val line =
            buildString {
                append("{\"wall\":").append(quote(OffsetDateTime.now().toString()))
                append(",\"elapsed_ms\":").append(SystemClock.elapsedRealtime())
                append(",\"uptime_ms\":").append(SystemClock.uptimeMillis())
                append(",\"type\":").append(quote(type))
                fields.forEach { (key, value) -> append(',').append(quote(key)).append(':').append(encode(value)) }
                append('}')
            }
        Log.i(TAG, line)
        File(directory(context), file).appendText(line + "\n")
    }

    @Synchronized
    fun csv(
        context: Context,
        file: String,
        header: List<String>,
        values: List<Any?>,
    ) {
        val target = File(directory(context), file)
        if (!target.exists()) {
            target.appendText(header.joinToString(",") + "\n")
        }
        val row = values.joinToString(",") { it?.toString().orEmpty() }
        Log.i(TAG, "$file: $row")
        target.appendText(row + "\n")
    }

    /** Local wall time with offset, used as the first CSV column. */
    fun wallNow(): String = OffsetDateTime.now().toString()

    private fun encode(value: Any?): String =
        when (value) {
            null -> "null"
            is Double -> if (value.isFinite()) value.toString() else "null"
            is Float -> if (value.isFinite()) value.toString() else "null"
            is Number, is Boolean -> value.toString()
            else -> quote(value.toString())
        }

    private fun quote(text: String): String =
        buildString {
            append('"')
            text.forEach { ch ->
                when {
                    ch == '"' -> append("\\\"")
                    ch == '\\' -> append("\\\\")
                    ch < ' ' -> append("\\u").append(ch.code.toString(HEX_RADIX).padStart(UNICODE_ESCAPE_WIDTH, '0'))
                    else -> append(ch)
                }
            }
            append('"')
        }
}
