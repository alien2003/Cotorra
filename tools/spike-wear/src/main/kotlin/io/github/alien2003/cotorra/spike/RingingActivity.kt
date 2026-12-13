package io.github.alien2003.cotorra.spike

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

/**
 * The ringing screen. It shows over the lock screen and turns the screen on, and logs every create, new intent and
 * resume with the path that brought it up (direct start, full-screen intent, notification tap, Ongoing Activity touch).
 */
class RingingActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        logLifecycle("ringing_activity_create")
        setContent {
            MaterialTheme {
                AppScaffold {
                    ScalingLazyColumn(modifier = Modifier.fillMaxSize()) {
                        item { Text(text = "Alarm ringing") }
                        item {
                            Button(
                                onClick = { stopRinging() },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text(text = "Stop") },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        logLifecycle("ringing_activity_new_intent")
    }

    override fun onResume() {
        super.onResume()
        lastResumeElapsed = SystemClock.elapsedRealtime()
        lastResumeSource = intent.getStringExtra(EXTRA_SOURCE) ?: SOURCE_UNKNOWN
        logLifecycle("ringing_activity_resume")
    }

    override fun onPause() {
        logLifecycle("ringing_activity_pause")
        super.onPause()
    }

    private fun stopRinging() {
        startService(Intent(this, RingService::class.java).setAction(RingService.ACTION_STOP))
        finish()
    }

    private fun logLifecycle(type: String) {
        val ringStarted = RingService.ringStartedElapsed
        SpikeLog.event(
            this,
            type,
            mapOf(
                "source" to (intent.getStringExtra(EXTRA_SOURCE) ?: SOURCE_UNKNOWN),
                "since_ring_start_ms" to if (ringStarted > 0L) SystemClock.elapsedRealtime() - ringStarted else null,
                "keyguard_locked" to service<KeyguardManager>().isKeyguardLocked,
            ) + DeviceState.read(this).asMap(),
        )
    }

    companion object {
        const val EXTRA_SOURCE = "source"
        const val SOURCE_SERVICE_DIRECT = "service_direct_start"
        const val SOURCE_FULL_SCREEN = "full_screen_intent"
        const val SOURCE_NOTIFICATION_TAP = "notification_tap"
        const val SOURCE_ONGOING_TOUCH = "ongoing_activity_touch"
        const val SOURCE_UNKNOWN = "unknown"

        @Volatile
        var lastResumeElapsed: Long = 0L

        @Volatile
        var lastResumeSource: String = SOURCE_UNKNOWN

        fun intent(
            context: Context,
            source: String,
        ): Intent = Intent(context, RingingActivity::class.java).putExtra(EXTRA_SOURCE, source)

        fun pendingIntent(
            context: Context,
            source: String,
            requestCode: Int,
        ): PendingIntent =
            PendingIntent.getActivity(
                context,
                requestCode,
                intent(context, source),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
