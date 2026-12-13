package io.github.alien2003.cotorra.cli.walch

import io.github.alien2003.cotorra.data.WakeMethod
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * `algo-cli walch-sim <converted dir> <out dir>`: protocol sections 5-8 on the converted Walch files. Writes the
 * aggregate report to `<out>/report/` (the only part CI uploads) and the per-alarm result files to `<out>/alarms/`.
 */
object WalchSim {
    /** Folder of the aggregate report inside the output directory. */
    const val REPORT_DIR: String = "report"

    /** Folder of the per-alarm result files inside the output directory. */
    const val ALARMS_DIR: String = "alarms"

    private const val EXIT_INPUT = 2

    /** Result files: (window, method) of every simulated combination. */
    val COMBINATIONS: List<Pair<Int, WakeMethod>> =
        buildList {
            AlarmPlacement.WINDOWS.forEach { add(it to WakeMethod.LIGHT_SLEEP) }
            SubjectRun.SECONDARY_METHODS.forEach { add(AlarmPlacement.PRIMARY_WINDOW to it) }
        }

    /** Runs the command; returns the exit code. */
    fun run(
        inputDir: Path,
        outDir: Path,
        log: PrintStream,
    ): Int {
        if (!Files.isRegularFile(inputDir.resolve(WalchReader.MANIFEST))) {
            log.println("walch-sim: no ${WalchReader.MANIFEST} in the input directory")
            return EXIT_INPUT
        }
        val analysis = simulate(inputDir, log, Bootstrap.RESAMPLES)
        write(analysis, outDir)
        log.println("walch-sim: ${analysis.runs.size} nights simulated; report in $REPORT_DIR/, per-alarm results in $ALARMS_DIR/")
        return 0
    }

    /** Reads and simulates every included night of [inputDir]. */
    fun simulate(
        inputDir: Path,
        log: PrintStream,
        resamples: Int,
    ): Analysis {
        val manifest = WalchReader.manifest(inputDir)
        val simulator = AlarmSimulator()
        val runs =
            manifest.filter { it.ok }.map { row ->
                log.println("walch-sim: simulating subject ${row.subject}")
                SubjectRun.simulate(WalchReader.subject(inputDir, row.subject), simulator)
            }
        return Analysis(manifest, runs, resamples)
    }

    /** Writes the report and the result files of [analysis] into [outDir]. */
    fun write(
        analysis: Analysis,
        outDir: Path,
    ) {
        val reportDir = Files.createDirectories(outDir.resolve(REPORT_DIR))
        val report = WalchReport(analysis)
        writeText(reportDir.resolve("report.md"), report.markdown())
        writeText(reportDir.resolve("folds.csv"), report.foldsCsv())
        writeText(reportDir.resolve("s13-subjects.csv"), report.subjectsCsv())
        writeText(reportDir.resolve("s14-grid.csv"), report.gridCsv())
        val alarmsDir = Files.createDirectories(outDir.resolve(ALARMS_DIR))
        for ((w, method) in COMBINATIONS) {
            writeText(alarmsDir.resolve("alarms-${method.name}-w$w.csv"), alarmTable(analysis.runs, w, method).csv())
        }
    }

    /** One row per simulated or excluded alarm and parameter set. */
    fun alarmTable(
        runs: List<SubjectRun>,
        windowMinutes: Int,
        method: WakeMethod,
    ): Table {
        val table = Table(ALARM_COLUMNS)
        for (run in runs) {
            val excluded =
                run.excludedAlarms
                    .filter { it.windowMinutes == windowMinutes }
                    .map { it.j }
                    .toSet()
            for ((index, set) in ParamGrid.SIMULATED.withIndex()) {
                for (alarm in run.alarms(windowMinutes, method, index)) table.row(alarmRow(alarm, set))
                for (slot in run.slots.filter { it.j in excluded }) table.row(excludedRow(run.id, slot, set))
            }
        }
        return table
    }

    private val ALARM_COLUMNS =
        listOf(
            "subject",
            "j",
            "deadline_ms",
            "morning",
            "set",
            "status",
            "reason",
            "t_dec_ms",
            "minutes_before",
            "stage_trigger",
            "stage_ring",
            "stage_premove",
            "stage_deadline",
            "calib_flag",
            "c",
            "s",
            "T",
            "gentle_start_ms",
            "deep",
        )

    private fun alarmRow(
        alarm: Alarm,
        set: ParamSet,
    ): List<String> {
        val o = alarm.outcome
        val calibration = o.calibration
        return listOf(
            alarm.subject,
            alarm.slot.j.toString(),
            alarm.slot.deadlineMs.toString(),
            alarm.slot.morning.toString(),
            set.id,
            o.status.name,
            o.reason.orEmpty(),
            o.tDecMs?.toString().orEmpty(),
            Fmt.csv(alarm.offsetMs?.let { it / MS_PER_MINUTE.toDouble() }),
            o.stageAtTrigger?.name.orEmpty(),
            o.stageAtRing?.name.orEmpty(),
            o.preMovementStage?.name.orEmpty(),
            o.stageAtDeadline.name,
            calibration?.flag.orEmpty(),
            Fmt.csv(calibration?.c),
            Fmt.csv(calibration?.s),
            Fmt.csv(calibration?.threshold),
            o.gentleStartMs?.toString().orEmpty(),
            o.deep?.toString().orEmpty(),
        )
    }

    private fun excludedRow(
        subject: String,
        slot: AlarmSlot,
        set: ParamSet,
    ): List<String> {
        val filled = listOf(subject, slot.j.toString(), slot.deadlineMs.toString(), slot.morning.toString(), set.id, "EXCLUDED")
        return filled + List(ALARM_COLUMNS.size - filled.size) { "" }
    }

    private fun writeText(
        path: Path,
        text: String,
    ) {
        Files.writeString(path, text, StandardCharsets.UTF_8)
    }
}
