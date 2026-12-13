package io.github.alien2003.cotorra.cli.walch

import java.io.BufferedReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * One row of `manifest.csv`.
 *
 * @property subject Public subject id.
 * @property status `ok` or `excluded:<reason>`.
 */
data class ManifestRow(
    val subject: String,
    val status: String,
) {
    /** Simulated only when `ok`. */
    val ok: Boolean
        get() = status == STATUS_OK

    /** Status values. */
    companion object {
        /** An included night. */
        const val STATUS_OK: String = "ok"
    }
}

/** Reader of the converted files of `tools/train/README.md`, "Converted file format". */
object WalchReader {
    /** Header of `<id>.accel.csv`. */
    const val ACCEL_HEADER: String = "t_ms,ax,ay,az"

    /** Header of `<id>.hr.csv`. */
    const val HR_HEADER: String = "t_ms,bpm"

    /** Header of `<id>.labels.csv`. */
    const val LABELS_HEADER: String = "t_s,code"

    /** Header of `manifest.csv`. */
    const val MANIFEST_HEADER: String =
        "subject,status,accel_rows,accel_dropped,hr_rows,hr_dropped,label_rows,label_dropped,label_unscored,label_n4"

    /** File name of the manifest. */
    const val MANIFEST: String = "manifest.csv"

    private const val ACCEL_COLUMNS = 4
    private const val INITIAL_CAPACITY = 1 shl 16

    /** The manifest rows in file order (sorted by numeric id by the converter). */
    fun manifest(dir: Path): List<ManifestRow> =
        readCsv(dir.resolve(MANIFEST), MANIFEST_HEADER) { lines ->
            lines
                .map { line ->
                    val fields = line.split(',')
                    require(fields.size >= 2) { "manifest row '$line' has fewer than 2 fields" }
                    ManifestRow(fields[0], fields[1])
                }.toList()
        }

    /** The samples and labels of subject [id] in [dir]. */
    fun subject(
        dir: Path,
        id: String,
    ): SubjectData {
        val accel = accel(dir.resolve("$id.accel.csv"))
        val hrPath = dir.resolve("$id.hr.csv")
        val hr = if (Files.exists(hrPath)) heartRate(hrPath) else null
        return SubjectData(
            id = id,
            accelT = accel.times,
            ax = accel.columns[0],
            ay = accel.columns[1],
            az = accel.columns[2],
            hrT = hr?.times,
            hrBpm = hr?.columns?.get(0),
            hypnogram = labels(dir.resolve("$id.labels.csv")),
        )
    }

    /** Reads an accelerometer file. */
    fun accel(path: Path): TimeSeries = readCsv(path, ACCEL_HEADER) { series(it, ACCEL_COLUMNS - 1) }

    /** Reads a heart-rate file. */
    fun heartRate(path: Path): TimeSeries = readCsv(path, HR_HEADER) { series(it, 1) }

    /** Reads a labels file (rows in file order; row `i` is PSG epoch `i` for an included subject). */
    fun labels(path: Path): Hypnogram =
        readCsv(path, LABELS_HEADER) { lines ->
            Hypnogram(lines.map { line -> PsgStage.fromCode(line.substringAfter(',').toDouble()) }.toList())
        }

    /** Parses data rows `t_ms,v1,...` (sorted by time) into a [TimeSeries] with [valueColumns] value columns. */
    fun series(
        lines: Sequence<String>,
        valueColumns: Int,
    ): TimeSeries {
        val times = GrowingLongs()
        val values = List(valueColumns) { GrowingDoubles() }
        for (line in lines) {
            val fields = line.split(',')
            require(fields.size == valueColumns + 1) { "row '$line' does not have ${valueColumns + 1} fields" }
            val t = fields[0].toLong()
            require(times.size == 0 || t >= times.last()) { "rows are not sorted by time at '$line'" }
            times.add(t)
            for (c in 0 until valueColumns) values[c].add(fields[c + 1].toDouble())
        }
        return TimeSeries(times.toArray(), values.map { it.toArray() })
    }

    private fun <T> readCsv(
        path: Path,
        header: String,
        parse: (Sequence<String>) -> T,
    ): T =
        Files.newBufferedReader(path, StandardCharsets.US_ASCII).use { reader: BufferedReader ->
            val first = reader.readLine()
            require(first == header) { "${path.fileName}: header '$first' is not '$header'" }
            parse(reader.lineSequence().filter { it.isNotEmpty() })
        }

    /** A growable `long` array. */
    class GrowingLongs {
        private var data = LongArray(INITIAL_CAPACITY)

        /** Number of values. */
        var size: Int = 0
            private set

        /** Appends [value]. */
        fun add(value: Long) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = value
        }

        /** The last value. */
        fun last(): Long = data[size - 1]

        /** The values. */
        fun toArray(): LongArray = data.copyOf(size)
    }

    /** A growable `double` array. */
    class GrowingDoubles {
        private var data = DoubleArray(INITIAL_CAPACITY)
        private var size = 0

        /** Appends [value]. */
        fun add(value: Double) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = value
        }

        /** The values. */
        fun toArray(): DoubleArray = data.copyOf(size)
    }
}

/**
 * Columns of one converted file.
 *
 * @property times `t_ms`.
 * @property columns Value columns in file order.
 */
class TimeSeries(
    val times: LongArray,
    val columns: List<DoubleArray>,
)
