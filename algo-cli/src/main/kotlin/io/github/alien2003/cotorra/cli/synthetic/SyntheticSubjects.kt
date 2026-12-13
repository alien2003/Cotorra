package io.github.alien2003.cotorra.cli.synthetic

import io.github.alien2003.cotorra.algo.features.HeartRateAccuracy
import io.github.alien2003.cotorra.algo.features.SensorEventSink
import io.github.alien2003.cotorra.algo.synthetic.SyntheticNightGenerator
import io.github.alien2003.cotorra.algo.synthetic.SyntheticNightSpec
import io.github.alien2003.cotorra.algo.synthetic.SyntheticStage
import io.github.alien2003.cotorra.cli.walch.Hypnogram
import io.github.alien2003.cotorra.cli.walch.ManifestRow
import io.github.alien2003.cotorra.cli.walch.PsgStage
import io.github.alien2003.cotorra.cli.walch.SubjectData
import io.github.alien2003.cotorra.cli.walch.WalchReader
import java.io.BufferedWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/** Synthetic nights in the shape of converted Walch subjects (synthetic data only, CLAUDE.md hard rule 6). */
object SyntheticSubjects {
    private const val NS_PER_MS = 1_000_000L
    private const val CODE_W = 0
    private const val CODE_N1 = 1
    private const val CODE_N2 = 2
    private const val CODE_N3 = 3
    private const val CODE_REM = 5
    private const val CODE_UNSCORED = -1
    private const val PSG_EPOCH_SECONDS = 30
    private const val EPOCHS_PER_STAGE = 3

    /**
     * The samples of [spec] rendered with [seed] (its `t0ElapsedNs` must be 0, so that sample times are ms since PSG
     * start) and the labels [labels].
     */
    fun subject(
        id: String,
        seed: Long,
        spec: SyntheticNightSpec,
        labels: List<PsgStage>,
    ): SubjectData {
        require(spec.t0ElapsedNs == 0L) { "synthetic subjects start at PSG time 0" }
        val recorder = Recorder()
        SyntheticNightGenerator(seed).generate(spec, recorder)
        return recorder.subject(id, Hypnogram(labels))
    }

    /** A random night of [hours] hours with the generator's random hypnogram of [seed] as PSG labels. */
    fun randomNight(
        id: String,
        seed: Long,
        hours: Int,
    ): SubjectData {
        val epochs = hours * SECONDS_PER_HOUR / PSG_EPOCH_SECONDS * EPOCHS_PER_STAGE
        val stages = SyntheticNightGenerator(seed).hypnogram(epochs / EPOCHS_PER_STAGE)
        val spec = SyntheticNightSpec(durationEpochs = epochs, hypnogram = stages, t0ElapsedNs = 0L)
        return subject(id, seed, spec, stages.map { psgStage(it) })
    }

    /** The PSG label of a synthetic stage (LIGHT is labelled N2). */
    fun psgStage(stage: SyntheticStage): PsgStage =
        when (stage) {
            SyntheticStage.WAKE -> PsgStage.W
            SyntheticStage.LIGHT -> PsgStage.N2
            SyntheticStage.DEEP -> PsgStage.N3
            SyntheticStage.REM -> PsgStage.REM
        }

    /** Writes [subjects] as converted files (format of `tools/train/README.md`) with an all-`ok` manifest into [dir]. */
    fun writeConverted(
        dir: Path,
        subjects: List<SubjectData>,
    ) {
        Files.createDirectories(dir)
        writeFile(dir.resolve(WalchReader.MANIFEST), WalchReader.MANIFEST_HEADER) { out ->
            subjects.forEach { out.line("${it.id},${ManifestRow.STATUS_OK},0,0,0,0,0,0,0,0") }
        }
        subjects.forEach { writeSubject(dir, it) }
    }

    private fun writeSubject(
        dir: Path,
        s: SubjectData,
    ) {
        writeFile(dir.resolve("${s.id}.accel.csv"), WalchReader.ACCEL_HEADER) { out ->
            for (i in s.accelT.indices) out.line("${s.accelT[i]},${fixed(s.ax[i])},${fixed(s.ay[i])},${fixed(s.az[i])}")
        }
        val hrT = s.hrT
        val hrBpm = s.hrBpm
        if (hrT != null && hrBpm != null) {
            writeFile(dir.resolve("${s.id}.hr.csv"), WalchReader.HR_HEADER) { out ->
                for (i in hrT.indices) out.line("${hrT[i]},${fixed(hrBpm[i])}")
            }
        }
        writeFile(dir.resolve("${s.id}.labels.csv"), WalchReader.LABELS_HEADER) { out ->
            s.hypnogram.stages.forEachIndexed { i, stage -> out.line("${i * PSG_EPOCH_SECONDS},${code(stage)}") }
        }
    }

    private fun code(stage: PsgStage): Int =
        when (stage) {
            PsgStage.W -> CODE_W
            PsgStage.N1 -> CODE_N1
            PsgStage.N2 -> CODE_N2
            PsgStage.N3 -> CODE_N3
            PsgStage.REM -> CODE_REM
            PsgStage.UNSCORED -> CODE_UNSCORED
        }

    private fun fixed(value: Double): String = String.format(Locale.ROOT, "%.6f", value)

    private fun writeFile(
        path: Path,
        header: String,
        body: (BufferedWriter) -> Unit,
    ) {
        Files.newBufferedWriter(path, StandardCharsets.US_ASCII).use { out ->
            out.line(header)
            body(out)
        }
    }

    private fun BufferedWriter.line(text: String) {
        write(text)
        write("\n")
    }

    private const val SECONDS_PER_HOUR = 3600

    /** Records accelerometer and heart-rate events; times are converted from ns to ms. */
    private class Recorder : SensorEventSink {
        private val accelT = WalchReader.GrowingLongs()
        private val ax = WalchReader.GrowingDoubles()
        private val ay = WalchReader.GrowingDoubles()
        private val az = WalchReader.GrowingDoubles()
        private val hrT = WalchReader.GrowingLongs()
        private val hrBpm = WalchReader.GrowingDoubles()

        override fun onAccelerometer(
            timestampNs: Long,
            x: Double,
            y: Double,
            z: Double,
        ) {
            accelT.add(timestampNs / NS_PER_MS)
            ax.add(x)
            ay.add(y)
            az.add(z)
        }

        override fun onHeartRate(
            timestampNs: Long,
            bpm: Double,
            accuracy: HeartRateAccuracy,
        ) {
            if (accuracy.reliable) {
                hrT.add(timestampNs / NS_PER_MS)
                hrBpm.add(bpm)
            }
        }

        override fun onHeartRateAccuracy(
            timestampNs: Long,
            accuracy: HeartRateAccuracy,
        ) = Unit

        override fun onStep(timestampNs: Long) = Unit

        override fun onOffBody(
            timestampNs: Long,
            onBody: Boolean,
        ) = Unit

        fun subject(
            id: String,
            hypnogram: Hypnogram,
        ): SubjectData {
            val hasHeartRate = hrT.size > 0
            return SubjectData(
                id = id,
                accelT = accelT.toArray(),
                ax = ax.toArray(),
                ay = ay.toArray(),
                az = az.toArray(),
                hrT = if (hasHeartRate) hrT.toArray() else null,
                hrBpm = if (hasHeartRate) hrBpm.toArray() else null,
                hypnogram = hypnogram,
            )
        }
    }
}
