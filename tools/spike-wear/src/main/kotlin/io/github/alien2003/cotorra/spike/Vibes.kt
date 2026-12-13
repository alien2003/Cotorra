package io.github.alien2003.cotorra.spike

import android.content.Context
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

private const val MAX_AMPLITUDE = 255
private const val SOFT_AMPLITUDE = 60
private const val STRONG_ON_MS = 800L
private const val STRONG_OFF_MS = 400L
private const val SOFT_ON_MS = 150L
private const val SOFT_GAP_MS = 350L
private const val NO_REPEAT = -1

/** Index of the first "on" segment: the ringing waveform loops from there until cancel(). */
private const val RING_REPEAT_INDEX = 1

/**
 * Vibration patterns of the spike. Every vibration uses VibrationAttributes USAGE_ALARM through
 * `Vibrator.vibrate(VibrationEffect, VibrationAttributes)` (API 33+; the watch minSdk is 34), because alarm usage is the
 * one that survives battery saver and silent mode (docs/research/platform-facts.md, section 4).
 */
object Vibes {
    val alarmAttributes: VibrationAttributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM)

    fun vibrator(context: Context): Vibrator = context.service<VibratorManager>().defaultVibrator

    /** Three strong pulses, played once. */
    fun strongTest(): VibrationEffect =
        VibrationEffect.createWaveform(
            longArrayOf(0, STRONG_ON_MS, STRONG_OFF_MS, STRONG_ON_MS, STRONG_OFF_MS, STRONG_ON_MS),
            intArrayOf(0, MAX_AMPLITUDE, 0, MAX_AMPLITUDE, 0, MAX_AMPLITUDE),
            NO_REPEAT,
        )

    /** One short soft pulse (the "gentle early" signal). */
    fun softPulse(): VibrationEffect =
        VibrationEffect.createWaveform(
            longArrayOf(0, SOFT_ON_MS),
            intArrayOf(0, SOFT_AMPLITUDE),
            NO_REPEAT,
        )

    /** Three short soft pulses. */
    fun softTriple(): VibrationEffect =
        VibrationEffect.createWaveform(
            longArrayOf(0, SOFT_ON_MS, SOFT_GAP_MS, SOFT_ON_MS, SOFT_GAP_MS, SOFT_ON_MS),
            intArrayOf(0, SOFT_AMPLITUDE, 0, SOFT_AMPLITUDE, 0, SOFT_AMPLITUDE),
            NO_REPEAT,
        )

    /** Strong on/off loop that plays until cancel() (the ringing alarm). */
    fun ringing(): VibrationEffect =
        VibrationEffect.createWaveform(
            longArrayOf(0, STRONG_ON_MS, STRONG_OFF_MS),
            intArrayOf(0, MAX_AMPLITUDE, 0),
            RING_REPEAT_INDEX,
        )

    fun play(
        context: Context,
        name: String,
        effect: VibrationEffect,
    ) {
        val vibrator = vibrator(context)
        vibrator.vibrate(effect, alarmAttributes)
        SpikeLog.event(
            context,
            "vibration",
            mapOf(
                "pattern" to name,
                "has_vibrator" to vibrator.hasVibrator(),
                "has_amplitude_control" to vibrator.hasAmplitudeControl(),
            ) + DeviceState.read(context).asMap(),
        )
    }
}
