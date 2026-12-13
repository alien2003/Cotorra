package io.github.alien2003.cotorra.spike

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

private val BASELINE_HEADER =
    listOf("wall_time", "elapsed_ms", "uptime_ms", "battery_pct", "charging", "screen_interactive", "device_idle")

/**
 * Receives the spike's alarms. The ring alarm (test alarm or the night test's morning alarm) stops the night service and
 * starts the systemExempted ringing service at once, inside the alarm's FGS-start allowance.
 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        when (intent.action) {
            AlarmScheduler.ACTION_RING -> onRing(context, intent)
            AlarmScheduler.ACTION_BASELINE -> onBaseline(context)
            else -> SpikeLog.event(context, "receiver_unknown_action", mapOf("action" to intent.action))
        }
    }

    private fun onRing(
        context: Context,
        intent: Intent,
    ) {
        val reason = intent.getStringExtra(AlarmScheduler.EXTRA_REASON) ?: "unknown"
        AlarmScheduler.clearRing(context)
        SpikeLog.event(context, "alarm_fired", mapOf("reason" to reason) + DeviceState.read(context).asMap())
        val nightStopped = context.stopService(Intent(context, NightService::class.java))
        if (nightStopped) {
            SpikeLog.event(context, "night_stopped_by_alarm")
        }
        val ring = Intent(context, RingService::class.java).putExtra(AlarmScheduler.EXTRA_REASON, reason)
        try {
            context.startForegroundService(ring)
            SpikeLog.event(context, "ring_service_start_requested")
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException is an IllegalStateException.
            SpikeLog.event(context, "ring_service_start_failed", mapOf("error" to e.toString()))
        } catch (e: SecurityException) {
            SpikeLog.event(context, "ring_service_start_failed", mapOf("error" to e.toString()))
        }
    }

    private fun onBaseline(context: Context) {
        val state = DeviceState.read(context)
        SpikeLog.csv(
            context,
            SpikeLog.BASELINE,
            BASELINE_HEADER,
            listOf(
                SpikeLog.wallNow(),
                SystemClock.elapsedRealtime(),
                SystemClock.uptimeMillis(),
                state.batteryPercent,
                state.charging,
                state.interactive,
                state.deviceIdle,
            ),
        )
        if (AlarmScheduler.isBaselineActive(context)) {
            AlarmScheduler.scheduleNextBaseline(context)
        }
    }
}
