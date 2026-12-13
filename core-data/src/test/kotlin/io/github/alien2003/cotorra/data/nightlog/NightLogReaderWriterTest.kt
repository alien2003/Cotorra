package io.github.alien2003.cotorra.data.nightlog

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Random

/** Append-only writer and tolerant reader (`docs/night-log-format.md` sections 1 and 5). */
class NightLogReaderWriterTest {
    private fun read(text: String): NightLogReadResult.Read =
        assertInstanceOf(NightLogReadResult.Read::class.java, NightLogReader.read(text))

    /** A random complete log written line by line; returns the log as the writer was given it and the file text. */
    private fun writeRandomLog(
        random: Random,
        withOutcome: Boolean = true,
    ): Pair<NightLog, String> {
        val text = StringBuilder()
        val writer = NightLogWriter(text.asLineSink())
        val header = TestNightLogs.header()
        writer.writeHeader(header)
        val epochs = mutableListOf<EpochRow>()
        val events = mutableListOf<NightEvent>()
        var k = random.nextInt(3)
        repeat(1 + random.nextInt(40)) {
            if (random.nextInt(3) == 0) {
                val event = TestNightLogs.event(random, random.nextInt(TestNightLogs.eventKinds), if (random.nextBoolean()) k else null)
                writer.writeEvent(event)
                events += event
            } else {
                val row = TestNightLogs.epoch(random, k)
                writer.writeEpoch(row)
                epochs += row
                k += 1 + random.nextInt(2)
            }
        }
        var outcome: NightOutcome? = null
        var rating: RatingLine? = null
        if (withOutcome) {
            outcome = TestNightLogs.outcome().copy(snoozes = random.nextInt(4))
            writer.writeOutcome(outcome)
            repeat(random.nextInt(3)) {
                rating = RatingLine(MorningRating.entries[random.nextInt(MorningRating.entries.size)], TestNightLogs.DEADLINE_MS + it)
                writer.writeRating(requireNotNull(rating))
            }
        }
        return NightLog(header, epochs, events, outcome, rating) to text.toString()
    }

    @Test
    fun `round trip of random logs is identity`() {
        repeat(200) { seed ->
            val (log, text) = writeRandomLog(Random(seed.toLong()), withOutcome = seed % 4 != 0)
            assertTrue(text.endsWith("\n") && !text.contains("\n\n"), "seed $seed: one object per line, no blank lines")
            val read = read(text)
            assertEquals(log, read.log, "seed $seed")
            assertEquals(emptyList<Int>(), read.skippedLines, "seed $seed")
            assertEquals(log.outcome == null, read.log.incomplete, "seed $seed")
            // The reader also accepts the lines without the file around them.
            assertEquals(read, NightLogReader.read(text.trimEnd('\n').split('\n').asSequence()), "seed $seed")
        }
    }

    @Test
    fun `a truncated last line is skipped and counted, the rest is read`() {
        repeat(200) { seed ->
            val random = Random(seed.toLong())
            val (log, text) = writeRandomLog(random, withOutcome = false)
            val lines = text.trimEnd('\n').split('\n')
            if (lines.size < 2) return@repeat
            val last = lines.last()
            // Cut the last line somewhere inside (a crash while writing it).
            val cut = text.dropLast(1 + 1 + random.nextInt(last.length - 1))
            val read = read(cut)
            assertEquals(listOf(lines.size), read.skippedLines, "seed $seed")
            val lastRemoved =
                if (log.epochs.isNotEmpty() && NightLogCodec.encode(log.epochs.last()) == last) {
                    log.copy(epochs = log.epochs.dropLast(1))
                } else {
                    log.copy(events = log.events.dropLast(1))
                }
            assertEquals(lastRemoved, read.log, "seed $seed")
            assertTrue(read.log.incomplete)
        }
    }

    @Test
    fun `resume after a crash continues the file with intact lines`() {
        val (_, text) = writeRandomLog(Random(42), withOutcome = false)
        val cut = text.dropLast(5)
        val before = read(cut)
        val file = StringBuilder(cut)
        val writer = NightLogWriter.resume(file.asLineSink(), before.log, lastLineTerminated = cut.endsWith("\n"))
        val epochsBefore = before.log.epochs
        val nextK = (epochsBefore.lastOrNull()?.index ?: 0) + 1
        writer.writeEpoch(TestNightLogs.epoch(Random(1), nextK))
        writer.writeEvent(NightEvent.ServiceRestart(at = TestNightLogs.DEADLINE_MS, k = nextK, gapEpochs = 3))
        writer.writeOutcome(TestNightLogs.outcome())
        assertThrows<IllegalStateException> { writer.writeEpoch(TestNightLogs.epoch(Random(1), nextK)) }
        val after = read(file.toString())
        assertEquals(before.skippedLines, after.skippedLines)
        assertEquals(epochsBefore.size + 1, after.log.epochs.size)
        assertEquals(NightEvent.ServiceRestart(at = TestNightLogs.DEADLINE_MS, k = nextK, gapEpochs = 3), after.log.events.last())
        assertEquals(TestNightLogs.outcome(), after.log.outcome)
    }

    @Test
    fun `unknown line types and keys are ignored, broken known lines are skipped`() {
        val header = NightLogCodec.encode(TestNightLogs.header())
        val text =
            listOf(
                header.dropLast(1) + ""","futureHeaderKey":{"a":[1,2]}}""",
                """{"t":"e","k":0,"n":250,"c":3,"s":"C","future":true}""",
                """{"t":"zz","anything":1}""",
                """{"t":"e","n":250}""",
                """not json""",
                "",
                """{"t":"h","schemaVersion":1}""",
                """{"no":"type"}""",
                """{"t":"ev","at":5,"k":null,"type":"FUTURE_EVENT","x":[1]}""",
                """{"t":"ev","at":6,"k":1,"type":"DISMISS"}""",
                """{"t":"ev","k":1,"type":"DISMISS"}""",
                """{"t":"o","result":"NEW_RESULT","tracked":true}""",
            ).joinToString("\n")
        val read = read(text)
        assertEquals(listOf(4, 5, 6, 7, 8, 11, 12), read.skippedLines)
        assertEquals(1, read.ignoredLines)
        assertEquals(listOf(EpochRow(index = 0, samples = 250, binChanges = 3, state = "C")), read.log.epochs)
        assertEquals(2, read.log.events.size)
        assertEquals("FUTURE_EVENT", read.log.events[0].type)
        assertEquals(NightEvent.UserAction(at = 6, k = 1, action = UserActionType.DISMISS), read.log.events[1])
        assertEquals("""{"t":"ev","at":5,"k":null,"type":"FUTURE_EVENT","x":[1]}""", NightLogCodec.encode(read.log.events[0]))
        assertNull(read.log.outcome)
    }

    @Test
    fun `a newer header is skipped and reported, a file without a header is unreadable`() {
        val newer = NightLogCodec.encode(TestNightLogs.header()).replace(""""schemaVersion":1,""", """"schemaVersion":2,""")
        assertEquals(NightLogReadResult.NewerVersion(2), NightLogReader.read(newer + "\n" + """{"t":"e","k":0}"""))
        val unreadable =
            listOf(
                "",
                "\n",
                """{"t":"e","k":0,"n":1,"c":0,"s":"C"}""",
                NightLogCodec.encode(TestNightLogs.header()).dropLast(3),
                NightLogCodec.encode(TestNightLogs.header().copy(kind = "something-else")),
                """{"t":"h","schemaVersion":1,"kind":"cotorra-night-log"}""",
            )
        unreadable.forEach { assertInstanceOf(NightLogReadResult.Unreadable::class.java, NightLogReader.read(it), it) }
    }

    @Test
    fun `the writer enforces the line order`() {
        val header = TestNightLogs.header()
        val sink = StringBuilder()
        val writer = NightLogWriter(sink.asLineSink())
        assertThrows<IllegalStateException> { writer.writeEpoch(TestNightLogs.epoch(Random(1), 0)) }
        assertThrows<IllegalStateException> { writer.writeOutcome(TestNightLogs.outcome()) }
        assertThrows<IllegalArgumentException> { writer.writeHeader(header.copy(schemaVersion = 2)) }
        writer.writeHeader(header)
        assertThrows<IllegalStateException> { writer.writeHeader(header) }
        assertThrows<IllegalStateException> { writer.writeRating(RatingLine(MorningRating.EASY, 1)) }
        writer.writeEpoch(TestNightLogs.epoch(Random(1), 5))
        assertThrows<IllegalStateException> { writer.writeEpoch(TestNightLogs.epoch(Random(1), 5)) }
        assertThrows<IllegalStateException> { writer.writeEpoch(TestNightLogs.epoch(Random(1), 4)) }
        writer.writeOutcome(TestNightLogs.outcome())
        assertThrows<IllegalStateException> { writer.writeOutcome(TestNightLogs.outcome()) }
        assertThrows<IllegalStateException> { writer.writeEvent(NightEvent.TrackingStop(at = 1, reason = "DONE")) }
        writer.writeRating(RatingLine(MorningRating.HARD, 1))
        writer.writeRating(RatingLine(MorningRating.EASY, 2))
        val read = read(sink.toString())
        assertEquals(RatingLine(MorningRating.EASY, 2), read.log.rating)
        assertEquals(5, sink.lines().count { it.isNotEmpty() })
    }

    private fun calibrated(
        mov: Boolean,
        hr: Boolean,
    ): NightEvent.Calibrated =
        NightEvent.Calibrated(
            at = 1,
            k = 270,
            flag = "CALIB_OWN",
            own = OwnCalibration(nMov = 268, nHr = 262, nCal = 500, movValid = mov, hrValid = hr),
            used = UsedCalibration(c = -3.0, s = 0.4, threshold = 0.1),
            priorCount = PriorCount(mov = 0, hr = 0),
        )

    @Test
    fun `anchors, calibration and prior-night qualification`() {
        val base = NightLog(TestNightLogs.header())
        assertEquals(TestNightLogs.header().t0ElapsedNs, base.t0ElapsedNs())
        assertFalse(base.qualifiesAsPriorNight(forHeartRate = false))
        val anchored = base.copy(events = listOf(NightEvent.Anchor(at = 1, t0ElapsedNs = -5), NightEvent.Anchor(at = 2, t0ElapsedNs = 7)))
        assertEquals(7L, anchored.t0ElapsedNs())
        val movOnly = base.copy(events = listOf(calibrated(true, false)))
        assertTrue(movOnly.qualifiesAsPriorNight(forHeartRate = false))
        assertFalse(movOnly.qualifiesAsPriorNight(forHeartRate = true))
        assertTrue(base.copy(events = listOf(calibrated(true, true))).qualifiesAsPriorNight(forHeartRate = true))
        assertFalse(base.copy(events = listOf(calibrated(false, true))).qualifiesAsPriorNight(forHeartRate = false))
    }
}
