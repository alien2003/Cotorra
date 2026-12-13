package io.github.alien2003.cotorra.data.nightlog

import io.github.alien2003.cotorra.data.Schema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Result of [NightLogReader.read]. */
public sealed interface NightLogReadResult {
    /**
     * The log was read.
     *
     * @property log The log.
     * @property skippedLines 1-based numbers of lines that were skipped: not valid JSON (typically a truncated last
     *   line), a known line type that does not match its format, or a line out of place (a second header).
     * @property ignoredLines Number of lines of an unknown type `t`, ignored.
     */
    public data class Read(
        val log: NightLog,
        val skippedLines: List<Int>,
        val ignoredLines: Int,
    ) : NightLogReadResult

    /**
     * The header has a `schemaVersion` greater than this reader supports; the file is skipped, never half-read.
     *
     * @property schemaVersion The file's version.
     */
    public data class NewerVersion(
        val schemaVersion: Int,
    ) : NightLogReadResult

    /**
     * The file has no readable header as its first line (or is empty, or is not a Cotorra night log).
     *
     * @property reason What is wrong.
     */
    public data class Unreadable(
        val reason: String,
    ) : NightLogReadResult
}

/**
 * Tolerant night-log reader (night-log format, section 5). Input is the file's lines without line ends; it does not
 * depend on a file API.
 */
public object NightLogReader {
    /** Reads the log from its full [text] (`\n` line ends; a final line end is optional). */
    public fun read(text: String): NightLogReadResult {
        val lines = text.split('\n')
        return read((if (lines.last().isEmpty()) lines.dropLast(1) else lines).asSequence())
    }

    /** Reads the log from its [lines] (without line ends). */
    public fun read(lines: Sequence<String>): NightLogReadResult {
        val iterator = lines.iterator()
        val first = if (iterator.hasNext()) iterator.next() else null
        val start = readHeader(first)
        if (start !is NightLogReadResult.Read) return start
        val collector = BodyCollector(start.log.header)
        var lineNumber = 1
        while (iterator.hasNext()) {
            lineNumber += 1
            collector.add(lineNumber, iterator.next())
        }
        return collector.result()
    }

    /** A [NightLogReadResult.Read] with only the header, or the failure result. */
    private fun readHeader(line: String?): NightLogReadResult {
        val obj = line?.let(NightLogCodec::parseObject)
        val version = (obj?.get(NightLogCodec.KEY_SCHEMA_VERSION) as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        val isHeader = obj != null && NightLogCodec.typeOf(obj) == NightLogCodec.TYPE_HEADER
        val header = obj?.takeIf { version == Schema.VERSION }?.let { NightLogCodec.decodeOrNull(NightLogHeader.serializer(), it) }
        return when {
            line == null -> NightLogReadResult.Unreadable("empty file")
            !isHeader -> NightLogReadResult.Unreadable("first line is not a header")
            version == null -> NightLogReadResult.Unreadable("header has no integer schemaVersion")
            version > Schema.VERSION -> NightLogReadResult.NewerVersion(version)
            header == null -> NightLogReadResult.Unreadable("header does not match format version $version")
            header.kind != NightLogHeader.KIND -> NightLogReadResult.Unreadable("not a night log: kind '${header.kind}'")
            else -> NightLogReadResult.Read(NightLog(header), skippedLines = emptyList(), ignoredLines = 0)
        }
    }

    private class BodyCollector(
        private val header: NightLogHeader,
    ) {
        private val epochs = mutableListOf<EpochRow>()
        private val events = mutableListOf<NightEvent>()
        private val skipped = mutableListOf<Int>()
        private var ignored = 0
        private var outcome: NightOutcome? = null
        private var rating: RatingLine? = null

        fun add(
            lineNumber: Int,
            line: String,
        ) {
            val obj = NightLogCodec.parseObject(line)
            val accepted = obj != null && accept(obj)
            if (!accepted) skipped += lineNumber
        }

        /** True if [obj] was taken or ignored as an unknown type; false if it must be counted as skipped. */
        private fun accept(obj: JsonObject): Boolean =
            when (NightLogCodec.typeOf(obj)) {
                NightLogCodec.TYPE_EPOCH -> NightLogCodec.decodeOrNull(EpochRow.serializer(), obj)?.also { epochs += it } != null
                NightLogCodec.TYPE_EVENT -> NightLogCodec.decodeEvent(obj)?.also { events += it } != null
                NightLogCodec.TYPE_OUTCOME -> NightLogCodec.decodeOrNull(NightOutcome.serializer(), obj)?.also { outcome = it } != null
                NightLogCodec.TYPE_RATING -> NightLogCodec.decodeOrNull(RatingLine.serializer(), obj)?.also { rating = it } != null
                NightLogCodec.TYPE_HEADER, null -> false
                else -> true.also { ignored += 1 }
            }

        fun result(): NightLogReadResult.Read =
            NightLogReadResult.Read(
                log = NightLog(header, epochs.toList(), events.toList(), outcome, rating),
                skippedLines = skipped.toList(),
                ignoredLines = ignored,
            )
    }
}
