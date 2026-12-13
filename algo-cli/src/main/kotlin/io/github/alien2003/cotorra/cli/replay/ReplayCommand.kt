package io.github.alien2003.cotorra.cli.replay

import io.github.alien2003.cotorra.algo.calibration.CalibrationResult
import io.github.alien2003.cotorra.algo.detector.ALGO_VERSION
import io.github.alien2003.cotorra.algo.detector.Detector
import io.github.alien2003.cotorra.algo.detector.DetectorConfig
import io.github.alien2003.cotorra.algo.detector.DetectorParams
import io.github.alien2003.cotorra.algo.detector.EpochRows
import io.github.alien2003.cotorra.data.nightlog.EpochRow
import io.github.alien2003.cotorra.data.nightlog.NightLog
import io.github.alien2003.cotorra.data.nightlog.NightLogReadResult
import io.github.alien2003.cotorra.data.nightlog.NightLogReader
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * One epoch whose re-derived decision differs from the logged one.
 *
 * @property index Epoch index.
 * @property fields `name: logged -> replayed` of every differing field.
 */
data class RowMismatch(
    val index: Int,
    val fields: List<String>,
)

/**
 * Result of a replay.
 *
 * @property rows Logged epoch rows compared.
 * @property mismatches Rows whose decisions differ.
 * @property notes Header checks (parameter hash, algorithm version) and other remarks.
 */
data class ReplayResult(
    val rows: Int,
    val mismatches: List<RowMismatch>,
    val notes: List<String>,
)

/**
 * `algo-cli replay <night log>`: re-derives the detector decisions of a night log from its logged epoch features and
 * compares them with the logged rows (ADR 0006 sections 3.6 and 10: the fold over the quantised features is
 * deterministic; the calibration is loaded from `CALIBRATED.used` as after a restart).
 */
object ReplayCommand {
    private const val EXIT_MISMATCH = 1
    private const val EXIT_UNREADABLE = 2
    private const val SHOWN_MISMATCHES = 20

    /** Runs the command on the file [path]; returns the exit code. */
    fun run(
        path: Path,
        out: PrintStream,
    ): Int {
        if (!Files.isRegularFile(path)) {
            out.println("replay: no such file")
            return EXIT_UNREADABLE
        }
        val read = NightLogReader.read(Files.readString(path, StandardCharsets.UTF_8))
        return when (read) {
            is NightLogReadResult.Read -> {
                report(replay(read.log), read.skippedLines.size, out)
            }

            is NightLogReadResult.NewerVersion -> {
                out.println("replay: schema version ${read.schemaVersion} is newer than this algo-cli")
                EXIT_UNREADABLE
            }

            is NightLogReadResult.Unreadable -> {
                out.println("replay: unreadable night log: ${read.reason}")
                EXIT_UNREADABLE
            }
        }
    }

    /** Re-derives the decisions of [log] and compares them with its epoch rows. */
    fun replay(log: NightLog): ReplayResult {
        val header = log.header
        val params = DetectorParams.fromJsonObject(header.params)
        val config = DetectorConfig.fromHeader(header, params)
        val notes = ArrayList<String>()
        if (params.paramsHash() != header.paramsHash) notes += "paramsHash of the header params differs from the logged paramsHash"
        if (header.algoVersion != ALGO_VERSION) notes += "logged ALGO_VERSION ${header.algoVersion}, this detector $ALGO_VERSION"
        if (config == null) {
            notes += "no epoch grid (EXACT): nothing to replay"
            return ReplayResult(0, emptyList(), notes)
        }
        val loaded = log.calibration()?.let { CalibrationResult.fromEvent(it) }
        val rows = log.epochs.sortedBy { it.index }
        val features = rows.map { EpochRows.toFeatures(it) }
        val decisions = Detector(config, params, emptyList(), loaded).replay(features).associateBy { it.index }
        val mismatches =
            rows.zip(features).mapNotNull { (row, f) ->
                val decision = decisions.getValue(row.index)
                val fields = differences(row, EpochRows.toRow(f, decision))
                if (fields.isEmpty()) null else RowMismatch(row.index, fields)
            }
        return ReplayResult(rows.size, mismatches, notes)
    }

    /** Fields of the decision part of an epoch row that differ between [logged] and [replayed]. */
    fun differences(
        logged: EpochRow,
        replayed: EpochRow,
    ): List<String> {
        val pairs =
            listOf(
                "m" to (logged.movement to replayed.movement),
                "z" to (logged.robustZ to replayed.robustZ),
                "mv" to (logged.movementEpoch to replayed.movementEpoch),
                "m5" to (logged.recentMovement to replayed.recentMovement),
                "v5" to (logged.recentValid to replayed.recentValid),
                "s" to (logged.state to replayed.state),
                "f" to (logged.flags to replayed.flags),
                "a" to (logged.action to replayed.action),
            )
        return pairs
            .filter { (_, values) -> values.first != values.second }
            .map { (name, values) -> "$name: ${values.first} -> ${values.second}" }
    }

    private fun report(
        result: ReplayResult,
        skippedLines: Int,
        out: PrintStream,
    ): Int {
        result.notes.forEach { out.println("replay: note: $it") }
        if (skippedLines > 0) out.println("replay: note: $skippedLines malformed lines skipped by the reader")
        out.println("replay: ${result.rows} epoch rows, ${result.mismatches.size} with different decisions")
        result.mismatches.take(SHOWN_MISMATCHES).forEach { out.println("  k=${it.index}: ${it.fields.joinToString("; ")}") }
        return if (result.mismatches.isEmpty()) 0 else EXIT_MISMATCH
    }
}
