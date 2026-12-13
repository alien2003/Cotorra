package io.github.alien2003.cotorra.algo.synthetic

import io.github.alien2003.cotorra.algo.detector.DetectorParams
import io.github.alien2003.cotorra.algo.features.EpochFeatures
import io.github.alien2003.cotorra.algo.features.ExtractorConfig
import io.github.alien2003.cotorra.algo.features.FeatureExtractor
import io.github.alien2003.cotorra.algo.features.HeartRateAccuracy
import io.github.alien2003.cotorra.algo.features.SensorEventSink
import java.util.Random

/** Sleep stage of a synthetic hypnogram; drives movement rates and the heart-rate offset. */
public enum class SyntheticStage(
    internal val burstProbability: Double,
    internal val twitchProbability: Double,
    internal val heartRateOffset: Double,
) {
    /** Awake: frequent posture changes, heart rate up. */
    WAKE(0.15, 0.30, 12.0),

    /** N1 / N2. */
    LIGHT(0.02, 0.08, 2.0),

    /** N3: almost no movement, heart rate down. */
    DEEP(0.002, 0.01, -4.0),

    /** REM: twitches, little posture change. */
    REM(0.01, 0.10, 5.0),
}

/**
 * A heart-rate change from an epoch on.
 *
 * @property fromEpoch First epoch with the new level.
 * @property factor Multiplier of the heart rate from [fromEpoch].
 */
public data class HeartRateStep(
    val fromEpoch: Int,
    val factor: Double,
)

/**
 * An accelerometer rate change from an epoch on.
 *
 * @property fromEpoch First epoch with the new rate.
 * @property hz New sampling rate.
 */
public data class RateChange(
    val fromEpoch: Int,
    val hz: Double,
)

/**
 * What one synthetic night contains (ADR 0006 section 14). Epoch indices are on the grid of [t0ElapsedNs].
 *
 * @property durationEpochs Length of the night in 10-s epochs.
 * @property accelHz Accelerometer rate (10-66 Hz).
 * @property hypnogram One stage per 30 s; `null` = a random hypnogram from the seed.
 * @property randomMovement Stage-driven random posture changes and twitches; false = still except [bursts].
 * @property bursts Scripted posture changes (45 degrees over 1 s, starting 2 s into each listed epoch).
 * @property heartRate Whether heart-rate events are emitted.
 * @property hrBaselineBpm Heart-rate baseline.
 * @property hrNoiseSd Innovation sd of the AR(1) heart-rate noise (phi 0.8); 0 = no noise.
 * @property hrIntervalSeconds Heart-rate event interval.
 * @property hrOnChange Emit heart rate only when its whole-bpm value changes (on-change sensor, ADR 0006 3.3).
 * @property hrSteps Heart-rate changes.
 * @property steps Epoch ranges with walking (2 steps per second, arm swing).
 * @property offBody Epoch ranges off the wrist.
 * @property accelGaps Epoch ranges without accelerometer samples.
 * @property rateChanges Accelerometer rate changes.
 * @property noiseSd Gaussian accelerometer noise per axis, m/s^2.
 * @property t0ElapsedNs Grid origin in the elapsed-nanosecond base.
 */
public data class SyntheticNightSpec(
    val durationEpochs: Int,
    val accelHz: Double = DEFAULT_ACCEL_HZ,
    val hypnogram: List<SyntheticStage>? = null,
    val randomMovement: Boolean = true,
    val bursts: List<Int> = emptyList(),
    val heartRate: Boolean = true,
    val hrBaselineBpm: Double = DEFAULT_HR_BASELINE_BPM,
    val hrNoiseSd: Double = DEFAULT_HR_NOISE_SD,
    val hrIntervalSeconds: Int = DEFAULT_HR_INTERVAL_SECONDS,
    val hrOnChange: Boolean = false,
    val hrSteps: List<HeartRateStep> = emptyList(),
    val steps: List<IntRange> = emptyList(),
    val offBody: List<IntRange> = emptyList(),
    val accelGaps: List<IntRange> = emptyList(),
    val rateChanges: List<RateChange> = emptyList(),
    val noiseSd: Double = DEFAULT_NOISE_SD,
    val t0ElapsedNs: Long = DEFAULT_T0_ELAPSED_NS,
) {
    /** Defaults. */
    public companion object {
        /** 25 Hz. */
        public const val DEFAULT_ACCEL_HZ: Double = 25.0

        /** 58 bpm. */
        public const val DEFAULT_HR_BASELINE_BPM: Double = 58.0

        /** 1 bpm. */
        public const val DEFAULT_HR_NOISE_SD: Double = 1.0

        /** About every 5 s. */
        public const val DEFAULT_HR_INTERVAL_SECONDS: Int = 5

        /** 0.02 m/s^2 **[hypothesis]**. */
        public const val DEFAULT_NOISE_SD: Double = 0.02

        /** An arbitrary boot-relative origin (1 h after boot). */
        public const val DEFAULT_T0_ELAPSED_NS: Long = 3_600_000_000_000L
    }
}

/**
 * Synthetic nights (ADR 0006 section 14): a scripted or random hypnogram drives posture changes (10-90 degrees over
 * 0.5-3 s), small twitches and the heart rate (baseline + stage offset + AR(1) noise, phi 0.8); optional steps,
 * off-body intervals, accelerometer gaps and rate changes; accelerometer at the chosen rate with Gaussian noise.
 * Deterministic per [seed]: the motion is drawn from its own stream, so the same seed gives the same motion at every
 * sampling rate. Only for regression and sanity checks, never for choosing defaults.
 *
 * @param seed Seed of every random choice.
 */
public class SyntheticNightGenerator(
    private val seed: Long,
) {
    /** A random hypnogram of [count] 30-s stages (a simple Markov chain starting in light sleep). */
    public fun hypnogram(count: Int): List<SyntheticStage> {
        val random = Random(seed xor HYPNOGRAM_SALT)
        val stages = ArrayList<SyntheticStage>(count)
        var stage = SyntheticStage.LIGHT
        repeat(count) {
            if (random.nextDouble() < STAGE_CHANGE_PROBABILITY) {
                stage = SyntheticStage.entries[random.nextInt(SyntheticStage.entries.size)]
            }
            stages += stage
        }
        return stages
    }

    /** Emits the night of [spec] into [sink], all streams merged in time order. */
    public fun generate(
        spec: SyntheticNightSpec,
        sink: SensorEventSink,
    ) {
        val stages = spec.hypnogram ?: hypnogram((spec.durationEpochs + EPOCHS_PER_STAGE - 1) / EPOCHS_PER_STAGE)
        val night = NightRenderer(spec, stages, seed, sink)
        for (k in 0 until spec.durationEpochs) night.renderEpoch(k)
    }

    /**
     * The quantised epoch features of the night of [spec], from a [FeatureExtractor] in ordered-input mode (offline,
     * no lateness), with step-detector and off-body streams registered and the heart-rate stream if [spec] has one.
     */
    public fun features(
        spec: SyntheticNightSpec,
        params: DetectorParams,
    ): List<EpochFeatures> {
        val result = ArrayList<EpochFeatures>(spec.durationEpochs)
        val extractor =
            FeatureExtractor(
                ExtractorConfig(t0ElapsedNs = spec.t0ElapsedNs, heartRate = spec.heartRate, orderedInput = true),
                params,
            ) { result += it }
        generate(spec, extractor)
        extractor.finaliseThrough(spec.t0ElapsedNs + spec.durationEpochs * EPOCH_NS)
        return result
    }

    internal companion object {
        const val EPOCH_NS = 10_000_000_000L
        const val EPOCHS_PER_STAGE = 3
        const val HYPNOGRAM_SALT = 0x5DEECE66DL
        const val STAGE_CHANGE_PROBABILITY = 0.08
    }
}

/** Renders one night epoch by epoch; keeps the orientation and the heart-rate noise state between epochs. */
private class NightRenderer(
    private val spec: SyntheticNightSpec,
    private val stages: List<SyntheticStage>,
    seed: Long,
    private val sink: SensorEventSink,
) {
    private val motion = Random(seed xor MOTION_SALT)
    private val noise = Random(seed xor NOISE_SALT)
    private val heart = Random(seed xor HEART_SALT)
    private var orientation = doubleArrayOf(0.0, 0.0, 1.0)
    private var segmentStartNs = 0L
    private var segmentIndex = 0L
    private var currentHz = spec.accelHz
    private var heartNoise = 0.0
    private var lastEmittedBpm = Int.MIN_VALUE
    private val others = ArrayList<OtherEvent>()

    fun renderEpoch(k: Int) {
        val stage = stages[(k / SyntheticNightGenerator.EPOCHS_PER_STAGE).coerceAtMost(stages.size - 1)]
        val offBody = spec.offBody.any { k in it }
        val walking = spec.steps.any { k in it }
        val burst = drawBurst(k, stage, offBody, walking)
        val twitch = drawTwitch(stage, offBody)
        others.clear()
        addOtherEvents(k, stage, offBody, walking)
        val epochStart = k * SyntheticNightGenerator.EPOCH_NS
        val epochEnd = epochStart + SyntheticNightGenerator.EPOCH_NS
        val hz = spec.rateChanges.lastOrNull { it.fromEpoch <= k }?.hz ?: spec.accelHz
        if (hz != currentHz) {
            segmentStartNs = nextSampleNs().coerceAtLeast(epochStart)
            segmentIndex = 0L
            currentHz = hz
        }
        val gap = spec.accelGaps.any { k in it }
        val start = orientation
        val shape = EpochMotion(start, burst?.let { rotate(start, it.axis, it.angle) } ?: start, burst, twitch)
        var other = 0
        var t = nextSampleNs()
        while (t < epochEnd) {
            while (other < others.size && others[other].t <= t) emitOther(others[other++])
            if (!gap) emitAccel(t - epochStart, shape, spec.t0ElapsedNs + t)
            segmentIndex++
            t = nextSampleNs()
        }
        while (other < others.size) emitOther(others[other++])
        orientation = shape.end
    }

    /** Time of the next accelerometer sample: exact multiples of the period from the start of the current rate. */
    private fun nextSampleNs(): Long = segmentStartNs + Math.round(segmentIndex * NS_PER_SECOND / currentHz)

    private fun drawBurst(
        k: Int,
        stage: SyntheticStage,
        offBody: Boolean,
        walking: Boolean,
    ): Burst? {
        val roll = motion.nextDouble()
        val axis = randomAxis()
        val scripted = k in spec.bursts
        val angleDegrees = MIN_ANGLE_DEGREES + motion.nextDouble() * (MAX_ANGLE_DEGREES - MIN_ANGLE_DEGREES)
        val duration = MIN_BURST_NS + motion.nextDouble() * (MAX_BURST_NS - MIN_BURST_NS)
        val startOffset = motion.nextDouble() * MAX_BURST_START_NS
        val random = spec.randomMovement && !offBody && (walking || roll < stage.burstProbability)
        return when {
            scripted -> Burst(SCRIPTED_START_NS, SCRIPTED_DURATION_NS, axis, Math.toRadians(SCRIPTED_ANGLE_DEGREES))
            random -> Burst(startOffset, duration, axis, Math.toRadians(angleDegrees))
            else -> null
        }
    }

    private fun drawTwitch(
        stage: SyntheticStage,
        offBody: Boolean,
    ): Twitch? {
        val roll = motion.nextDouble()
        val direction = randomAxis()
        val amplitude = MIN_TWITCH + motion.nextDouble() * (MAX_TWITCH - MIN_TWITCH)
        val duration = MIN_TWITCH_NS + motion.nextDouble() * (MAX_TWITCH_NS - MIN_TWITCH_NS)
        val startOffset = motion.nextDouble() * MAX_TWITCH_START_NS
        val happens = spec.randomMovement && !offBody && roll < stage.twitchProbability
        return if (happens) Twitch(startOffset, duration, direction, amplitude) else null
    }

    private fun addOtherEvents(
        k: Int,
        stage: SyntheticStage,
        offBody: Boolean,
        walking: Boolean,
    ) {
        val epochStart = k * SyntheticNightGenerator.EPOCH_NS
        if (spec.offBody.any { it.first == k }) others += OtherEvent(epochStart, OtherKind.OFF_BODY_OFF, 0.0)
        if (spec.offBody.any { it.last + 1 == k }) others += OtherEvent(epochStart, OtherKind.OFF_BODY_ON, 0.0)
        if (walking) {
            var t = epochStart + STEP_OFFSET_NS
            while (t < epochStart + SyntheticNightGenerator.EPOCH_NS) {
                others += OtherEvent(t, OtherKind.STEP, 0.0)
                t += STEP_INTERVAL_NS
            }
        }
        if (spec.heartRate) addHeartRateEvents(k, stage, offBody)
        others.sortBy { it.t }
    }

    private fun addHeartRateEvents(
        k: Int,
        stage: SyntheticStage,
        offBody: Boolean,
    ) {
        val intervalNs = spec.hrIntervalSeconds * NS_PER_SECOND.toLong()
        val epochStart = k * SyntheticNightGenerator.EPOCH_NS
        val factor = spec.hrSteps.lastOrNull { it.fromEpoch <= k }?.factor ?: 1.0
        var t = ((epochStart + intervalNs - 1) / intervalNs) * intervalNs + HR_OFFSET_NS
        while (t < epochStart + SyntheticNightGenerator.EPOCH_NS) {
            heartNoise = AR_PHI * heartNoise + heart.nextGaussian() * spec.hrNoiseSd
            val bpm = (spec.hrBaselineBpm + stage.heartRateOffset + heartNoise) * factor
            when {
                offBody -> {
                    others += OtherEvent(t, OtherKind.HEART_RATE_NO_CONTACT, 0.0)
                }

                !spec.hrOnChange -> {
                    others += OtherEvent(t, OtherKind.HEART_RATE, bpm)
                }

                Math.round(bpm).toInt() != lastEmittedBpm -> {
                    lastEmittedBpm = Math.round(bpm).toInt()
                    others += OtherEvent(t, OtherKind.HEART_RATE, lastEmittedBpm.toDouble())
                }

                else -> {
                    Unit
                }
            }
            t += intervalNs
        }
    }

    private fun emitOther(event: OtherEvent) {
        val t = spec.t0ElapsedNs + event.t
        when (event.kind) {
            OtherKind.STEP -> sink.onStep(t)
            OtherKind.OFF_BODY_OFF -> sink.onOffBody(t, false)
            OtherKind.OFF_BODY_ON -> sink.onOffBody(t, true)
            OtherKind.HEART_RATE -> sink.onHeartRate(t, event.value, HeartRateAccuracy.HIGH)
            OtherKind.HEART_RATE_NO_CONTACT -> sink.onHeartRate(t, 0.0, HeartRateAccuracy.NO_CONTACT)
        }
    }

    private fun emitAccel(
        offsetNs: Long,
        shape: EpochMotion,
        timestampNs: Long,
    ) {
        val start = shape.start
        val end = shape.end
        val burst = shape.burst
        val twitch = shape.twitch
        val u =
            when {
                burst == null || offsetNs < burst.start -> start
                offsetNs >= burst.start + burst.duration -> end
                else -> rotate(start, burst.axis, burst.angle * (offsetNs - burst.start) / burst.duration)
            }
        var x = GRAVITY * u[0]
        var y = GRAVITY * u[1]
        var z = GRAVITY * u[2]
        if (twitch != null && offsetNs >= twitch.start && offsetNs < twitch.start + twitch.duration) {
            val pulse = StrictMath.sin(Math.PI * (offsetNs - twitch.start) / twitch.duration) * twitch.amplitude
            x += pulse * twitch.direction[0]
            y += pulse * twitch.direction[1]
            z += pulse * twitch.direction[2]
        }
        sink.onAccelerometer(
            timestampNs,
            x + noise.nextGaussian() * spec.noiseSd,
            y + noise.nextGaussian() * spec.noiseSd,
            z + noise.nextGaussian() * spec.noiseSd,
        )
    }

    private fun randomAxis(): DoubleArray {
        val v = doubleArrayOf(motion.nextGaussian(), motion.nextGaussian(), motion.nextGaussian())
        val norm = StrictMath.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).coerceAtLeast(MIN_NORM)
        return doubleArrayOf(v[0] / norm, v[1] / norm, v[2] / norm)
    }

    private class Burst(
        val start: Double,
        val duration: Double,
        val axis: DoubleArray,
        val angle: Double,
    )

    private class EpochMotion(
        val start: DoubleArray,
        val end: DoubleArray,
        val burst: Burst?,
        val twitch: Twitch?,
    )

    private class Twitch(
        val start: Double,
        val duration: Double,
        val direction: DoubleArray,
        val amplitude: Double,
    )

    private enum class OtherKind { STEP, OFF_BODY_OFF, OFF_BODY_ON, HEART_RATE, HEART_RATE_NO_CONTACT }

    private class OtherEvent(
        val t: Long,
        val kind: OtherKind,
        val value: Double,
    )

    private companion object {
        const val MOTION_SALT = 0x1F3A5L
        const val NOISE_SALT = 0x2B7C9L
        const val HEART_SALT = 0x3D4E1L
        const val GRAVITY = 9.80665
        const val NS_PER_SECOND = 1e9
        const val MIN_ANGLE_DEGREES = 10.0
        const val MAX_ANGLE_DEGREES = 90.0
        const val MIN_BURST_NS = 0.5e9
        const val MAX_BURST_NS = 3.0e9
        const val MAX_BURST_START_NS = 6.0e9
        const val SCRIPTED_START_NS = 2.0e9
        const val SCRIPTED_DURATION_NS = 1.0e9
        const val SCRIPTED_ANGLE_DEGREES = 45.0
        const val MIN_TWITCH = 0.05
        const val MAX_TWITCH = 0.3
        const val MIN_TWITCH_NS = 0.2e9
        const val MAX_TWITCH_NS = 0.6e9
        const val MAX_TWITCH_START_NS = 9.0e9
        const val STEP_OFFSET_NS = 250_000_000L
        const val STEP_INTERVAL_NS = 500_000_000L
        const val HR_OFFSET_NS = 500_000_000L
        const val AR_PHI = 0.8
        const val MIN_NORM = 1e-9

        /** [v] rotated by [angle] radians around the unit [axis] (Rodrigues). */
        fun rotate(
            v: DoubleArray,
            axis: DoubleArray,
            angle: Double,
        ): DoubleArray {
            val cos = StrictMath.cos(angle)
            val sin = StrictMath.sin(angle)
            val dot = axis[0] * v[0] + axis[1] * v[1] + axis[2] * v[2]
            val cx = axis[1] * v[2] - axis[2] * v[1]
            val cy = axis[2] * v[0] - axis[0] * v[2]
            val cz = axis[0] * v[1] - axis[1] * v[0]
            return doubleArrayOf(
                v[0] * cos + cx * sin + axis[0] * dot * (1 - cos),
                v[1] * cos + cy * sin + axis[1] * dot * (1 - cos),
                v[2] * cos + cz * sin + axis[2] * dot * (1 - cos),
            )
        }
    }
}
