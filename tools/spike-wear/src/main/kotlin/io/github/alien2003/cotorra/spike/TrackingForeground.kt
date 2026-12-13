package io.github.alien2003.cotorra.spike

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status

private const val CHANNEL_ID = "spike_tracking"

/** The health-type foreground state shared by the night test and the heart-rate A/B services. */
object TrackingForeground {
    /**
     * Posts a low-importance ongoing notification with an Ongoing Activity and enters the foreground with type health.
     * Returns false (and logs why) when the system refuses, for example without a heart-rate or activity permission.
     */
    fun start(
        service: Service,
        notificationId: Int,
        title: String,
    ): Boolean {
        val manager = service.service<NotificationManager>()
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Spike tracking", NotificationManager.IMPORTANCE_LOW))
        val open =
            PendingIntent.getActivity(
                service,
                notificationId,
                Intent(service, SpikeActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val builder =
            NotificationCompat
                .Builder(service, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_spike)
                .setContentTitle(title)
                .setOngoing(true)
                .setContentIntent(open)
        val ongoing =
            OngoingActivity
                .Builder(service, notificationId, builder)
                .setStaticIcon(R.drawable.ic_spike)
                .setTouchIntent(open)
                .setStatus(Status.Builder().addTemplate(title).build())
                .build()
        ongoing.apply(service)
        var started = false
        try {
            ServiceCompat.startForeground(service, notificationId, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
            started = true
        } catch (e: SecurityException) {
            SpikeLog.event(service, "health_foreground_failed", mapOf("title" to title, "error" to e.toString()))
        } catch (e: IllegalStateException) {
            SpikeLog.event(service, "health_foreground_failed", mapOf("title" to title, "error" to e.toString()))
        }
        return started
    }
}
