package io.github.alien2003.cotorra.cli.walch

import java.util.Locale

/** A table rendered as Markdown (report) or CSV (result files). Cells never contain commas or pipes. */
class Table(
    private val header: List<String>,
) {
    private val rows = ArrayList<List<String>>()

    /** Number of data rows. */
    val size: Int
        get() = rows.size

    /** Appends one row. */
    fun row(cells: List<String>) {
        require(cells.size == header.size) { "row has ${cells.size} cells, header ${header.size}" }
        rows += cells
    }

    /** The Markdown lines. */
    fun markdown(): List<String> = listOf(line(header), line(header.map { "---" })) + rows.map { line(it) }

    /** CSV text with LF line endings. */
    fun csv(): String = (listOf(header) + rows).joinToString("") { it.joinToString(",") + "\n" }

    private fun line(cells: List<String>): String = cells.joinToString(" | ", "| ", " |")
}

/** Number formatting of the report and result files: `Locale.ROOT`, fixed decimals, never an exponent. */
object Fmt {
    private const val PERCENT = 100.0
    private const val CSV_DECIMALS = 6

    /** A share as a percentage with one decimal, `undefined` for NaN. */
    fun pct(value: Double): String = if (value.isNaN()) "undefined" else String.format(Locale.ROOT, "%.1f %%", value * PERCENT)

    /** A ratio as `num/den (pct)`. */
    fun ratio(ratio: Ratio): String = "${ratio.num}/${ratio.den} (${pct(ratio.value)})"

    /** A number with [decimals] decimals, `-` for null or NaN. */
    fun num(
        value: Double?,
        decimals: Int = 3,
    ): String = if (value == null || value.isNaN()) "-" else String.format(Locale.ROOT, "%.${decimals}f", value)

    /** A percentile interval of shares. */
    fun interval(interval: Interval): String {
        val text = if (interval.low.isNaN()) "undefined" else "${pct(interval.low)} .. ${pct(interval.high)}"
        return if (interval.undefined > 0) "$text (undefined in ${interval.undefined} resamples)" else text
    }

    /** A CSV number (6 decimals), empty for null or NaN. */
    fun csv(value: Double?): String = num(value, CSV_DECIMALS).let { if (it == "-") "" else it }
}
