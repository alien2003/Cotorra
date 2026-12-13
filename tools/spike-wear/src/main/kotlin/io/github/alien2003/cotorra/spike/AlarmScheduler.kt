package io.github.alien2003.cotorra.spike

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.Instant

private const val REQUEST_RING = 1
private const val REQUEST_SHOW = 2
private const val REQUEST_BASELINE = 3
private const val PREFS = "spike"
private const val KEY_BASELINE_ACTIVE = "baseline_active"
private const val KEY_RING_AT = "ring_at"

/** Baseline night: one battery row every 30 minutes through inexact alarms. */
private const val BASELINE_INTERVAL_MS = 30L * 60L * 1000L

/** Alarm scheduling of the spike: the test alarm, the night test's morning alarm and the baseline night. */
object AlarmScheduler {
    const val ACTION_RING = "io.github.alien2003.cotorra.spike.action.RING"
    const val ACTION_BASELINE = "io.github.alien2003.cotorra.spike.action.BASELINE"
    const val EXTRA_REASON = "reason"
    const val REASON_TEST = "test"
    const val REASON_NIGHT = "night"

    fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Wall-clock time of the pending ring, or 0 when none is scheduled by the spike. */
    fun scheduledRingAt(context: Context): Long = prefs(context).getLong(KEY_RING_AT, 0L)

    /** `setAlarmClock` with USE_EXACT_ALARM; returns false when the system refuses exact alarms. */
    fun scheduleRing(
        context: Context,
        triggerAtMillis: Long,
        reason: String,
    ): Boolean {
        val alarms = context.service<AlarmManager>()
        val allowed = alarms.canScheduleExactAlarms()
        var scheduled = false
        if (allowed) {
            try {
                alarms.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent(context)), ringIntent(context, reason))
                prefs(context).edit().putLong(KEY_RING_AT, triggerAtMillis).apply()
                scheduled = true
            } catch (e: SecurityException) {
                SpikeLog.event(context, "alarm_schedule_failed", mapOf("error" to e.toString()))
            }
        }
        SpikeLog.event(
            context,
            "alarm_schedule",
            mapOf(
                "reason" to reason,
                "trigger" to Instant.ofEpochMilli(triggerAtMillis).toString(),
                "can_schedule_exact" to allowed,
                "scheduled" to scheduled,
            ),
        )
        return scheduled
    }

    fun cancelRing(context: Context) {
        context.service<AlarmManager>().cancel(ringIntent(context, REASON_TEST))
        prefs(context).edit().putLong(KEY_RING_AT, 0L).apply()
        SpikeLog.event(context, "alarm_cancel")
    }

    /** Called by the receiver when the ring alarm fired. */
    fun clearRing(context: Context) {
        prefs(context).edit().putLong(KEY_RING_AT, 0L).apply()
    }

    fun isBaselineActive(context: Context): Boolean = prefs(context).getBoolean(KEY_BASELINE_ACTIVE, false)

    fun startBaseline(context: Context) {
        prefs(context).edit().putBoolean(KEY_BASELINE_ACTIVE, true).apply()
        SpikeLog.event(context, "baseline_start", DeviceState.read(context).asMap())
        scheduleNextBaseline(context)
    }

    fun stopBaseline(context: Context) {
        prefs(context).edit().putBoolean(KEY_BASELINE_ACTIVE, false).apply()
        context.service<AlarmManager>().cancel(baselineIntent(context))
        SpikeLog.event(context, "baseline_stop", DeviceState.read(context).asMap())
    }

    /** Inexact on purpose: `setAndAllowWhileIdle` is what a sensor-free night would cost at most. */
    fun scheduleNextBaseline(context: Context) {
        context.service<AlarmManager>().setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            System.currentTimeMillis() + BASELINE_INTERVAL_MS,
            baselineIntent(context),
        )
    }

    private fun ringIntent(
        context: Context,
        reason: String,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_RING,
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_RING).putExtra(EXTRA_REASON, reason),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun baselineIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_BASELINE,
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_BASELINE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** The AlarmClockInfo show intent: a harmless screen (the spike menu), never the ring action. */
    private fun showIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQUEST_SHOW,
            Intent(context, SpikeActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
