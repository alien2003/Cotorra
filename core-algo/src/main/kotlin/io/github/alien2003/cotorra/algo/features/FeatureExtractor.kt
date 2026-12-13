package io.github.alien2003.cotorra.algo.features

import io.github.alien2003.cotorra.algo.detector.DetectorParams
import io.github.alien2003.cotorra.algo.numeric.RobustStats
import io.github.alien2003.cotorra.data.nightlog.NightLogPrecision
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Configuration of one [FeatureExtractor].
 *
 * @property t0ElapsedNs Grid origin `t0` in the `elapsedRealtimeNanos` base (ADR 0006 3.1; after a reboot the latest
 *   `ANCHOR`).
 * @property firstEpoch First epoch to produce: 0 for a new night; after a service restart the epoch after the last
 *   logged row, so the gap is produced as empty epochs (section 10).
 * @property heartRate Whether a heart-rate stream is registered (its watermark gates finalisation).
 * @property stepDetector Whether a step-detector stream is registered.
 * @property offBody Whether an off-body stream is registered; without it, `offBody` of an epoch means "no heart-rate
 *   contact during the whole epoch" (section 10, HR-contact substitute).
 * @property orderedInput All events arrive in one global time order (offline: Walch, synthetic nights). Every event
 *   then is a watermark of every stream, so an epoch is finalised as soon as an event at or past its end is passed.
 */
public data class ExtractorConfig(
    val t0ElapsedNs: Long,
    val firstEpoch: Int = 0,
    val heartRate: Boolean = true,
    val stepDetector: Boolean = true,
    val offBody: Boolean = true,
    val orderedInput: Boolean = false,
)

/** Receives each finalised epoch, in index order without gaps. */
public fun interface EpochListener {
    /** Called once per finalised epoch. */
    public fun onEpoch(features: EpochFeatures)
}

/**
 * Feature extraction of ADR 0006 section 3: 200-ms bins, `M_k`, heart-rate sample-and-hold and 60-s median, steps,
 * off-body, the vibration mask and the multi-stream finalisation with lateness (3.6). O(1) work per sample and O(1)
 * memory: the current bin sums, the last bin mean, a bounded ring of open epochs (at most the finalisation timeout
 * plus a margin) and the 6 last `h` values. No raw sample is kept beyond the current bin.
 *
 * Not thread-safe: feed it from one thread (the sensor callback thread).
 */
public class FeatureExtractor(
    private val config: ExtractorConfig,
    private val params: DetectorParams,
    private val listener: EpochListener,
) : SensorEventSink {
    private val epochNs = params.epochMs * NS_PER_MS
    private val binNs = params.binMs * NS_PER_MS
    private val binsPerEpoch = params.binsPerEpoch
    private val holdNs = params.hrHoldSeconds * NS_PER_SECOND
    private val timeoutNs = params.finaliseTimeoutSeconds * NS_PER_SECOND
    private val accelMarginNs = params.accelWatermarkMs * NS_PER_MS
    private val maxMagnitudeSquared = params.maxAccelMagnitude * params.maxAccelMagnitude
    private val maskBeforeNs = params.maskBeforeMs * NS_PER_MS
    private val maskAfterNs = params.maskAfterMs * NS_PER_MS
    private val capacity = (timeoutNs / epochNs).toInt() + OPEN_EPOCH_MARGIN
    private val open = Array(capacity) { OpenEpoch() }
    private var next = config.firstEpoch

    private var currentBin = NO_BIN
    private var binSumX = 0.0
    private var binSumY = 0.0
    private var binSumZ = 0.0
    private var binCount = 0
    private var lastValidBin = NO_BIN
    private var lastMeanX = 0.0
    private var lastMeanY = 0.0
    private var lastMeanZ = 0.0

    private var now = NO_TIME
    private var orderedMark = NO_TIME
    private var accelMark = NO_TIME
    private var heartRateMark = NO_TIME
    private var stepMark = NO_TIME
    private var offBodyMark = NO_TIME

    private var holdBpm = 0.0
    private var holdAt = NO_TIME
    private var offBodyNow = false
    private var noContactNow = false
    private val recentHeartRates = DoubleArray(params.hrSmoothingEpochs) { Double.NaN }
    private val masks = ArrayList<Mask>()

    init {
        require(config.firstEpoch >= 0) { "firstEpoch ${config.firstEpoch} is negative" }
        for (i in 0 until capacity) open[(next + i) % capacity].reset(next + i)
    }

    /** Index of the next epoch to be finalised. */
    public val nextEpoch: Int
        get() = next

    override fun onAccelerometer(
        timestampNs: Long,
        x: Double,
        y: Double,
        z: Double,
    ) {
        val r = timestampNs - config.t0ElapsedNs
        observe(SensorStream.ACCEL, r)
        val accepted = x.isFinite() && y.isFinite() && z.isFinite() && x * x + y * y + z * z <= maxMagnitudeSquared
        if (r >= 0 && accepted) addAccel(r, x, y, z)
    }

    override fun onHeartRate(
        timestampNs: Long,
        bpm: Double,
        accuracy: HeartRateAccuracy,
    ) {
        val r = timestampNs - config.t0ElapsedNs
        observe(SensorStream.HEART_RATE, r)
        if (r < 0) return
        val k = epochOf(r)
        if (k < next) {
            oldest().lateHeartRate++
        } else {
            val e = slot(k)
            e.recordAccuracy(r, accuracy)
            val inRange = bpm.isFinite() && bpm >= params.hrMinBpm && bpm <= params.hrMaxBpm
            if (accuracy.reliable && inRange) {
                e.addHeartRate(r, bpm)
            } else if (!accuracy.reliable) {
                e.breakHold(r)
            }
        }
    }

    override fun onHeartRateAccuracy(
        timestampNs: Long,
        accuracy: HeartRateAccuracy,
    ) {
        val r = timestampNs - config.t0ElapsedNs
        observe(null, r)
        if (r < 0) return
        val k = epochOf(r)
        if (k < next) {
            oldest().lateHeartRate++
        } else {
            val e = slot(k)
            e.recordAccuracy(r, accuracy)
            if (!accuracy.reliable) e.breakHold(r)
        }
    }

    override fun onStep(timestampNs: Long) {
        val r = timestampNs - config.t0ElapsedNs
        observe(SensorStream.STEP, r)
        if (r < 0) return
        val k = epochOf(r)
        if (k < next) oldest().lateSteps++ else slot(k).steps++
    }

    override fun onOffBody(
        timestampNs: Long,
        onBody: Boolean,
    ) {
        val r = timestampNs - config.t0ElapsedNs
        observe(SensorStream.OFF_BODY, r)
        if (r < 0) return
        val k = epochOf(r)
        if (k < next) oldest().lateOffBody++ else slot(k).recordOffBody(r, onBody)
    }

    /**
     * One own vibration from [startNs] to [endNs] (`elapsedRealtimeNanos` right after `vibrate()` returns, plus the
     * pattern length). Every bin overlapping `[start - maskBefore, end + maskAfter]` is masked (3.5). Bins already
     * closed when the mask arrives stay unmasked.
     */
    public fun onVibration(
        startNs: Long,
        endNs: Long,
    ) {
        masks += Mask(startNs - config.t0ElapsedNs - maskBeforeNs, endNs - config.t0ElapsedNs + maskAfterNs)
    }

    /**
     * `onFlushCompleted` for [stream] after a `flush` issued at [flushRequestedNs]: every event of that stream up to
     * that instant has been delivered, so it is the stream's watermark (3.6).
     */
    public fun onFlushCompleted(
        stream: SensorStream,
        flushRequestedNs: Long,
    ) {
        val r = flushRequestedNs - config.t0ElapsedNs
        when (stream) {
            SensorStream.ACCEL -> accelMark = max(accelMark, r)
            SensorStream.HEART_RATE -> heartRateMark = max(heartRateMark, r)
            SensorStream.STEP -> stepMark = max(stepMark, r)
            SensorStream.OFF_BODY -> offBodyMark = max(offBodyMark, r)
        }
        tryFinalise()
    }

    /**
     * The elapsed clock (`SystemClock.elapsedRealtimeNanos()`) is at [nowNs]: finalises every epoch whose end lies at
     * least the finalisation timeout in the past (3.6). Call at every batch arrival and on the watchdog alarm.
     */
    public fun advanceTo(nowNs: Long) {
        observe(null, nowNs - config.t0ElapsedNs)
    }

    /** Finalises every epoch that ends at or before [endNs], whatever the watermarks (end of offline input). */
    public fun finaliseThrough(endNs: Long) {
        val r = endNs - config.t0ElapsedNs
        while ((next + 1L) * epochNs <= r) finalise(next)
    }

    private fun observe(
        stream: SensorStream?,
        r: Long,
    ) {
        if (r > now) now = r
        if (config.orderedInput) {
            orderedMark = max(orderedMark, r)
        } else {
            when (stream) {
                SensorStream.ACCEL -> accelMark = max(accelMark, r)
                SensorStream.HEART_RATE -> heartRateMark = max(heartRateMark, r)
                SensorStream.STEP -> stepMark = max(stepMark, r)
                SensorStream.OFF_BODY -> offBodyMark = max(offBodyMark, r)
                null -> Unit
            }
        }
        tryFinalise()
    }

    private fun addAccel(
        r: Long,
        x: Double,
        y: Double,
        z: Double,
    ) {
        val bin = r / binNs
        val k = (bin / binsPerEpoch).toInt()
        if (k < next || (currentBin != NO_BIN && bin < currentBin)) {
            oldest().lateAccel++
        } else {
            if (bin != currentBin) {
                closeBin()
                currentBin = bin
            }
            binSumX += x
            binSumY += y
            binSumZ += z
            binCount++
            slot(k).samples++
        }
    }

    private fun closeBin() {
        val bin = currentBin
        if (bin != NO_BIN && binCount > 0 && !isMasked(bin)) {
            val mx = binSumX / binCount
            val my = binSumY / binCount
            val mz = binSumZ / binCount
            if (lastValidBin != NO_BIN && lastValidBin == bin - 1) {
                val dx = mx - lastMeanX
                val dy = my - lastMeanY
                val dz = mz - lastMeanZ
                slot((bin / binsPerEpoch).toInt()).addChange(sqrt(dx * dx + dy * dy + dz * dz))
            }
            lastValidBin = bin
            lastMeanX = mx
            lastMeanY = my
            lastMeanZ = mz
        }
        currentBin = NO_BIN
        binCount = 0
        binSumX = 0.0
        binSumY = 0.0
        binSumZ = 0.0
    }

    private fun isMasked(bin: Long): Boolean {
        val start = bin * binNs
        val end = start + binNs
        return masks.any { start <= it.end && end > it.start }
    }

    private fun tryFinalise() {
        while (canFinalise(next)) finalise(next)
    }

    private fun canFinalise(k: Int): Boolean {
        val end = (k + 1L) * epochNs
        return when {
            now != NO_TIME && now >= end + timeoutNs -> true
            config.orderedInput -> orderedMark >= end
            else -> accelMark >= end + accelMarginNs && otherStreamsPast(end)
        }
    }

    private fun otherStreamsPast(end: Long): Boolean {
        val heartRateOk = !config.heartRate || heartRateMark >= end
        val stepOk = !config.stepDetector || stepMark >= end
        val offBodyOk = !config.offBody || offBodyMark >= end
        return heartRateOk && stepOk && offBodyOk
    }

    private fun finalise(k: Int) {
        val e = open[k % capacity]
        check(e.index == k) { "open epoch ${e.index} is not $k" }
        if (currentBin != NO_BIN && currentBin / binsPerEpoch == k.toLong()) closeBin()
        val end = (k + 1L) * epochNs
        val movement =
            if (e.changes >= params.minBinChanges) {
                NightLogPrecision.round(e.maxChange, NightLogPrecision.MOVEMENT_DECIMALS)
            } else {
                null
            }
        val heartRate = heartRateOf(e, end)
        val features =
            EpochFeatures(
                index = k,
                samples = e.samples,
                binChanges = e.changes,
                movement = movement,
                heartRate = heartRate.bpm,
                heldAgeSeconds = heartRate.heldAgeSeconds,
                smoothedHeartRate = smoothed(k, heartRate.bpm),
                steps = e.steps,
                offBody = offBodyOf(e),
                maskedBins = maskedBins(k),
                lateAccel = e.lateAccel,
                lateHeartRate = e.lateHeartRate,
                lateSteps = e.lateSteps,
                lateOffBody = e.lateOffBody,
            )
        e.reset(k + capacity)
        next = k + 1
        masks.removeAll { it.end < end }
        listener.onEpoch(features)
    }

    private fun heartRateOf(
        e: OpenEpoch,
        end: Long,
    ): EpochHeartRate {
        if (e.lastHeartRateAt != NO_TIME && e.lastHeartRateAt > e.lastBreakAt) {
            holdBpm = e.lastHeartRateBpm
            holdAt = e.lastHeartRateAt
        } else if (e.lastBreakAt != NO_TIME) {
            holdAt = NO_TIME
        }
        val result =
            when {
                e.heartRateCount > 0 -> {
                    EpochHeartRate(NightLogPrecision.round(e.heartRateSum / e.heartRateCount, NightLogPrecision.HEART_RATE_DECIMALS), null)
                }

                holdAt != NO_TIME && end - holdAt <= holdNs -> {
                    EpochHeartRate(
                        NightLogPrecision.round(holdBpm, NightLogPrecision.HEART_RATE_DECIMALS),
                        ((end - holdAt) / NS_PER_SECOND).toInt(),
                    )
                }

                else -> {
                    EpochHeartRate(null, null)
                }
            }
        if (holdAt != NO_TIME && end - holdAt > holdNs) holdAt = NO_TIME
        return result
    }

    private fun smoothed(
        k: Int,
        h: Double?,
    ): Double? {
        recentHeartRates[k % recentHeartRates.size] = h ?: Double.NaN
        val values = recentHeartRates.filter { !it.isNaN() }
        return if (values.size >= params.hrSmoothingMinValues) {
            NightLogPrecision.round(RobustStats.median(values.toDoubleArray()), NightLogPrecision.HEART_RATE_DECIMALS)
        } else {
            null
        }
    }

    private fun offBodyOf(e: OpenEpoch): Boolean =
        when {
            config.offBody -> {
                val off = offBodyNow || e.offEvent
                if (e.lastOffBodyAt != NO_TIME) offBodyNow = !e.lastOnBody
                off
            }

            config.heartRate -> {
                val noContact = noContactNow && !e.contactSeen
                if (e.lastAccuracyAt != NO_TIME) noContactNow = e.lastAccuracy == HeartRateAccuracy.NO_CONTACT
                noContact
            }

            else -> {
                false
            }
        }

    private fun maskedBins(k: Int): Int {
        if (masks.isEmpty()) return 0
        val first = k.toLong() * binsPerEpoch
        var count = 0
        for (b in 0 until binsPerEpoch) {
            if (isMasked(first + b)) count++
        }
        return count
    }

    private fun epochOf(r: Long): Int = (r / epochNs).toInt()

    private fun oldest(): OpenEpoch = open[next % capacity]

    private fun slot(k: Int): OpenEpoch {
        while (k >= next + capacity) finalise(next)
        val e = open[k % capacity]
        check(e.index == k) { "open epoch ${e.index} is not $k" }
        return e
    }

    private class Mask(
        val start: Long,
        val end: Long,
    )

    private class EpochHeartRate(
        val bpm: Double?,
        val heldAgeSeconds: Int?,
    )

    private class OpenEpoch {
        var index = 0
        var samples = 0
        var changes = 0
        var maxChange = 0.0
        var heartRateSum = 0.0
        var heartRateCount = 0
        var lastHeartRateAt = NO_TIME
        var lastHeartRateBpm = 0.0
        var lastBreakAt = NO_TIME
        var steps = 0
        var offEvent = false
        var lastOffBodyAt = NO_TIME
        var lastOnBody = true
        var contactSeen = false
        var lastAccuracyAt = NO_TIME
        var lastAccuracy = HeartRateAccuracy.HIGH
        var lateAccel = 0
        var lateHeartRate = 0
        var lateSteps = 0
        var lateOffBody = 0

        fun reset(newIndex: Int) {
            index = newIndex
            samples = 0
            changes = 0
            maxChange = 0.0
            heartRateSum = 0.0
            heartRateCount = 0
            lastHeartRateAt = NO_TIME
            lastHeartRateBpm = 0.0
            lastBreakAt = NO_TIME
            steps = 0
            offEvent = false
            lastOffBodyAt = NO_TIME
            lastOnBody = true
            contactSeen = false
            lastAccuracyAt = NO_TIME
            lastAccuracy = HeartRateAccuracy.HIGH
            lateAccel = 0
            lateHeartRate = 0
            lateSteps = 0
            lateOffBody = 0
        }

        fun addChange(d: Double) {
            changes++
            if (d > maxChange) maxChange = d
        }

        fun addHeartRate(
            r: Long,
            bpm: Double,
        ) {
            heartRateSum += bpm
            heartRateCount++
            if (r >= lastHeartRateAt) {
                lastHeartRateAt = r
                lastHeartRateBpm = bpm
            }
        }

        fun breakHold(r: Long) {
            if (r > lastBreakAt) lastBreakAt = r
        }

        fun recordAccuracy(
            r: Long,
            accuracy: HeartRateAccuracy,
        ) {
            if (accuracy != HeartRateAccuracy.NO_CONTACT) contactSeen = true
            if (r >= lastAccuracyAt) {
                lastAccuracyAt = r
                lastAccuracy = accuracy
            }
        }

        fun recordOffBody(
            r: Long,
            onBody: Boolean,
        ) {
            if (!onBody) {
                offEvent = true
                breakHold(r)
            }
            if (r >= lastOffBodyAt) {
                lastOffBodyAt = r
                lastOnBody = onBody
            }
        }
    }

    private companion object {
        const val NS_PER_MS = 1_000_000L
        const val NS_PER_SECOND = 1_000_000_000L
        const val NO_BIN = -1L
        const val NO_TIME = Long.MIN_VALUE

        // Open epochs beyond the timeout span: the epoch being filled, the one of the newest event and one spare.
        const val OPEN_EPOCH_MARGIN = 3
    }
}
