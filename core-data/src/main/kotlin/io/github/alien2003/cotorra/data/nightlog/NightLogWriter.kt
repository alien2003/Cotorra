package io.github.alien2003.cotorra.data.nightlog

import io.github.alien2003.cotorra.data.Schema

/**
 * Append-only night-log writer (night-log format, section 1). Every line is written to the [LineSink] as soon as it
 * is produced. Enforces the line order: the header first and once; then epoch rows (strictly increasing `k`) and
 * events; the outcome once; ratings only after the outcome. A call out of order throws [IllegalStateException] and
 * writes nothing.
 */
public class NightLogWriter private constructor(
    private val sink: LineSink,
    private var stage: Stage,
    private var lastEpochIndex: Int?,
) {
    /** A writer for a new, empty file. */
    public constructor(sink: LineSink) : this(sink, Stage.EMPTY, null)

    private enum class Stage { EMPTY, RUNNING, FINISHED }

    /** Writes the header line; it must be the first line. */
    public fun writeHeader(header: NightLogHeader) {
        check(stage == Stage.EMPTY) { "the header must be the first line" }
        require(header.schemaVersion == Schema.VERSION && header.kind == NightLogHeader.KIND) { "header of another format" }
        sink.writeLine(NightLogCodec.encode(header))
        stage = Stage.RUNNING
    }

    /** Writes an epoch row (rounded to [NightLogPrecision]); its index must be greater than the previous row's. */
    public fun writeEpoch(row: EpochRow) {
        checkRunning()
        val last = lastEpochIndex
        check(last == null || row.index > last) { "epoch ${row.index} after epoch $last" }
        sink.writeLine(NightLogCodec.encode(row))
        lastEpochIndex = row.index
    }

    /** Writes an event line. */
    public fun writeEvent(event: NightEvent) {
        checkRunning()
        sink.writeLine(NightLogCodec.encode(event))
    }

    /** Writes the outcome line; after it only ratings may follow. */
    public fun writeOutcome(outcome: NightOutcome) {
        checkRunning()
        sink.writeLine(NightLogCodec.encode(outcome))
        stage = Stage.FINISHED
    }

    /** Appends a rating line; only after the outcome. A later rating replaces an earlier one for readers. */
    public fun writeRating(rating: RatingLine) {
        check(stage == Stage.FINISHED) { "a rating needs the outcome first" }
        sink.writeLine(NightLogCodec.encode(rating))
    }

    private fun checkRunning() {
        check(stage == Stage.RUNNING) { if (stage == Stage.EMPTY) "the header must come first" else "the outcome was written" }
    }

    /** Resuming a log after a restart. */
    public companion object {
        /**
         * A writer that continues the existing [log] (as read by [NightLogReader]) through [sink], for example after a
         * service restart (ADR 0006, section 10). If the file's last line was cut off by a crash
         * ([lastLineTerminated] false), a line end is written first so that the cut line stays a separate (skipped)
         * line and new lines are intact.
         */
        public fun resume(
            sink: LineSink,
            log: NightLog,
            lastLineTerminated: Boolean,
        ): NightLogWriter {
            if (!lastLineTerminated) sink.writeLine("")
            val stage = if (log.outcome == null) Stage.RUNNING else Stage.FINISHED
            return NightLogWriter(sink, stage, log.epochs.lastOrNull()?.index)
        }
    }
}
