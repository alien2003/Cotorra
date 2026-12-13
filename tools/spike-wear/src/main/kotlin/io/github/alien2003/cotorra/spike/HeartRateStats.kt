package io.github.alien2003.cotorra.spike

/** Sample count, intervals and median of one heart-rate source (heart-rate A/B and the night test). */
class HeartRateStats(
    private val source: String,
) {
    private val bpm = mutableListOf<Double>()
    private val intervalsMs = mutableListOf<Long>()
    private var lastSampleMs = -1L
    private var unreliable = 0

    /** [sampleMs] is boot-relative (sensor timestamp or Health Services duration from boot). */
    fun add(
        sampleMs: Long,
        value: Double,
        reliable: Boolean,
    ) {
        if (lastSampleMs >= 0L) {
            intervalsMs += sampleMs - lastSampleMs
        }
        lastSampleMs = sampleMs
        if (reliable) {
            bpm.add(value)
        } else {
            unreliable++
        }
    }

    val count: Int
        get() = bpm.size + unreliable

    fun medianBpm(): Double? = median(bpm)

    fun reset() {
        bpm.clear()
        intervalsMs.clear()
        unreliable = 0
    }

    fun summary(): Map<String, Any?> =
        mapOf(
            "source" to source,
            "samples" to count,
            "unreliable" to unreliable,
            "median_bpm" to medianBpm(),
            "median_interval_ms" to median(intervalsMs.map { it.toDouble() }),
            "max_interval_ms" to intervalsMs.maxOrNull(),
        )

    private fun median(values: List<Double>): Double? {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return when {
            sorted.isEmpty() -> null
            sorted.size % 2 == 1 -> sorted[mid]
            else -> (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }
}
