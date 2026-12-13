package io.github.alien2003.cotorra.spike

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status

private const val CHANNEL_ID = "spike_ring"
private const val NOTIFICATION_ID = 17
private const val RING_DURATION_MS = 60_000L
private const val WAKE_LOCK_TIMEOUT_MS = 70_000L
private const val SCREEN_CHECK_DELAY_MS = 5_000L
private const val WAKE_LOCK_TAG = "cotorra:SpikeRing"
private const val REQUEST_CONTENT = 10
private const val REQUEST_FULL_SCREEN = 11
private const val REQUEST_ONGOING = 12
private const val REQUEST_STOP = 13

/**
 * The ringing path under test (screen 3): a systemExempted foreground service with a CATEGORY_ALARM notification and an
 * Ongoing Activity, a 60 s USAGE_ALARM vibration loop, and two separately logged attempts to show the ringing screen:
 * a direct `startActivity` from the service and a full-screen intent on the notification.
 */
class RingService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { finishRinging("timeout") }
    private val screenCheck = Runnable { logScreenCheck() }
    private var wakeLock: PowerManager.WakeLock? = null
    private var ringing = false

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when {
            intent?.action == ACTION_STOP -> finishRinging("stop_action")
            ringing -> SpikeLog.event(this, "ring_already_running")
            else -> startRinging(intent?.getStringExtra(AlarmScheduler.EXTRA_REASON) ?: "manual")
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (ringing) {
            finishRinging("destroy")
        }
        super.onDestroy()
    }

    private fun startRinging(reason: String) {
        ringing = true
        ringStartedElapsed = SystemClock.elapsedRealtime()
        wakeLock =
            service<PowerManager>().newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        if (!enterForeground(reason)) {
            // The receiver started this service with startForegroundService, which is the ringing path under test.
            // Stopping without a successful startForeground is expected to make the system crash the process
            // ("Context.startForegroundService() did not then call Service.startForeground()"); this line and
            // ring_foreground_failed are written first, so the log still shows why. Hypothesis until seen on the X3.
            SpikeLog.event(this, "ring_stop_without_foreground", mapOf("expect" to "process_crash"))
            finishRinging("foreground_failed")
            return
        }
        val vibrator = Vibes.vibrator(this)
        vibrator.vibrate(Vibes.ringing(), Vibes.alarmAttributes)
        SpikeLog.event(
            this,
            "ring_vibration_started",
            mapOf("has_amplitude_control" to vibrator.hasAmplitudeControl()) + DeviceState.read(this).asMap(),
        )
        handler.postDelayed(timeout, RING_DURATION_MS)
        handler.postDelayed(screenCheck, SCREEN_CHECK_DELAY_MS)
        tryDirectStart()
    }

    private fun enterForeground(reason: String): Boolean {
        var started = false
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED,
            )
            started = true
            SpikeLog.event(this, "ring_foreground_started", mapOf("reason" to reason))
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException and ForegroundServiceTypeException are IllegalStateExceptions.
            SpikeLog.event(this, "ring_foreground_failed", mapOf("reason" to reason, "error" to e.toString()))
        } catch (e: SecurityException) {
            SpikeLog.event(this, "ring_foreground_failed", mapOf("reason" to reason, "error" to e.toString()))
        }
        return started
    }

    /** Background activity launch is documented as blocked here; the attempt and its outcome are what the spike records. */
    private fun tryDirectStart() {
        val launch = RingingActivity.intent(this, RingingActivity.SOURCE_SERVICE_DIRECT).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(launch)
            SpikeLog.event(this, "ring_direct_start_called")
        } catch (e: ActivityNotFoundException) {
            SpikeLog.event(this, "ring_direct_start_failed", mapOf("error" to e.toString()))
        } catch (e: SecurityException) {
            SpikeLog.event(this, "ring_direct_start_failed", mapOf("error" to e.toString()))
        }
    }

    private fun logScreenCheck() {
        val resumedAfterRing = RingingActivity.lastResumeElapsed >= ringStartedElapsed
        SpikeLog.event(
            this,
            "ring_screen_check",
            mapOf(
                "ringing_screen_resumed" to resumedAfterRing,
                "resume_source" to if (resumedAfterRing) RingingActivity.lastResumeSource else null,
                "resume_delay_ms" to if (resumedAfterRing) RingingActivity.lastResumeElapsed - ringStartedElapsed else null,
            ) + DeviceState.read(this).asMap(),
        )
    }

    private fun finishRinging(reason: String) {
        if (ringing) {
            ringing = false
            Vibes.vibrator(this).cancel()
            handler.removeCallbacks(timeout)
            handler.removeCallbacks(screenCheck)
            SpikeLog.event(
                this,
                "ring_stopped",
                mapOf("reason" to reason, "duration_ms" to SystemClock.elapsedRealtime() - ringStartedElapsed),
            )
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        wakeLock?.let { lock -> if (lock.isHeld) lock.release() }
        wakeLock = null
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val channel =
            NotificationChannel(CHANNEL_ID, "Spike alarm", NotificationManager.IMPORTANCE_HIGH).apply {
                // The service vibrates itself with USAGE_ALARM; the channel stays silent to keep the two apart.
                setSound(null, null)
                enableVibration(false)
            }
        service<NotificationManager>().createNotificationChannel(channel)
        val stop =
            PendingIntent.getService(
                this,
                REQUEST_STOP,
                Intent(this, RingService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val builder =
            NotificationCompat
                .Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_spike)
                .setContentTitle("Spike alarm")
                .setContentText("Test alarm is ringing")
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                .setContentIntent(RingingActivity.pendingIntent(this, RingingActivity.SOURCE_NOTIFICATION_TAP, REQUEST_CONTENT))
                .setFullScreenIntent(RingingActivity.pendingIntent(this, RingingActivity.SOURCE_FULL_SCREEN, REQUEST_FULL_SCREEN), true)
                .addAction(R.drawable.ic_spike, "Stop", stop)
        val ongoing =
            OngoingActivity
                .Builder(this, NOTIFICATION_ID, builder)
                .setStaticIcon(R.drawable.ic_spike)
                .setTouchIntent(RingingActivity.pendingIntent(this, RingingActivity.SOURCE_ONGOING_TOUCH, REQUEST_ONGOING))
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setStatus(Status.Builder().addTemplate("Alarm ringing").build())
                .build()
        ongoing.apply(this)
        return builder.build()
    }

    companion object {
        const val ACTION_STOP = "io.github.alien2003.cotorra.spike.action.STOP_RING"

        /** elapsedRealtime of the last ring start, read by the ringing screen to log how long it took to appear. */
        @Volatile
        var ringStartedElapsed: Long = 0L
    }
}
