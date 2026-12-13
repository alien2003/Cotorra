package io.github.alien2003.cotorra.data.nightlog

import java.io.Flushable

/**
 * Append-only destination of night-log lines. The platform side implements it over its file API; `:core-data` does
 * not depend on one.
 */
public fun interface LineSink {
    /**
     * Appends [line] followed by `\n` and flushes, so that a crash loses at most the line being written (night-log
     * format, section 1). [line] never contains a line end.
     */
    public fun writeLine(line: String)
}

/** A [LineSink] that appends to this [Appendable] and flushes it after every line if it is [Flushable]. */
public fun Appendable.asLineSink(): LineSink =
    LineSink { line ->
        append(line).append('\n')
        (this as? Flushable)?.flush()
    }
