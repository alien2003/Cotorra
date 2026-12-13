package io.github.alien2003.cotorra.spike

import android.app.Service
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.IBinder
import androidx.health.services.client.HealthServices
import androidx.health.services.client.HealthServicesException
import androidx.health.services.client.MeasureCallback
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DeltaDataType
import androidx.health.services.client.unregisterMeasureCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val NOTIFICATION_ID = 18
private const val PHASE_MS = 5L * 60L * 1000L
private const val HR_SAMPLING_PERIOD_US = 1_000_000
private const val NANOS_PER_MILLI = 1_000_000L

/**
 * Heart-rate A/B (screen 4): 5 minutes of SensorManager TYPE_HEART_RATE, then 5 minutes of Health Services
 * MeasureClient, inside a health foreground service so the screen can be off. Every sample goes to hr_ab.jsonl, each
 * phase ends with a summary line (count, median and max interval).
 */
class HrAbService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running = false

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_STOP) {
            hrLog("hr_ab_stop_requested")
            stopSelf()
        } else if (!running) {
            running = true
            if (TrackingForeground.start(this, NOTIFICATION_ID, "Heart-rate A/B")) {
                hrLog("hr_ab_start", DeviceState.read(this).asMap())
                scope.launch {
                    runSensorManagerPhase()
                    runMeasureClientPhase()
                    hrLog("hr_ab_done", DeviceState.read(this@HrAbService).asMap())
                    stopSelf()
                }
            } else {
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        hrLog("hr_ab_destroy")
        super.onDestroy()
    }

    private suspend fun runSensorManagerPhase() {
        val manager = service<SensorManager>()
        val sensor: Sensor? = manager.getDefaultSensor(Sensor.TYPE_HEART_RATE)
        val stats = HeartRateStats("sensor_manager")
        val listener =
            object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val sampleMs = event.timestamp / NANOS_PER_MILLI
                    val bpm = event.values[0].toDouble()
                    val reliable = event.accuracy > SensorManager.SENSOR_STATUS_UNRELIABLE
                    stats.add(sampleMs, bpm, reliable)
                    hrLog(
                        "hr_sample",
                        mapOf("source" to "sensor_manager", "sample_ms" to sampleMs, "bpm" to bpm, "accuracy" to event.accuracy),
                    )
                }

                override fun onAccuracyChanged(
                    sensor: Sensor,
                    accuracy: Int,
                ) {
                    hrLog("hr_accuracy", mapOf("accuracy" to accuracy))
                }
            }
        val registered = sensor != null && manager.registerListener(listener, sensor, HR_SAMPLING_PERIOD_US)
        hrLog(
            "hr_phase_start",
            mapOf("source" to "sensor_manager", "sensor" to sensor?.name, "registered" to registered),
        )
        try {
            delay(PHASE_MS)
        } finally {
            manager.unregisterListener(listener)
            hrLog("hr_phase_summary", stats.summary())
        }
    }

    private suspend fun runMeasureClientPhase() {
        val client = HealthServices.getClient(this).measureClient
        val stats = HeartRateStats("measure_client")
        val callback =
            object : MeasureCallback {
                override fun onAvailabilityChanged(
                    dataType: DeltaDataType<*, *>,
                    availability: Availability,
                ) {
                    hrLog("hr_availability", mapOf("availability" to availability.toString()))
                }

                override fun onDataReceived(data: DataPointContainer) {
                    data.getData(DataType.HEART_RATE_BPM).forEach { point ->
                        val sampleMs = point.timeDurationFromBoot.toMillis()
                        stats.add(sampleMs, point.value, true)
                        hrLog(
                            "hr_sample",
                            mapOf(
                                "source" to "measure_client",
                                "sample_ms" to sampleMs,
                                "bpm" to point.value,
                                "accuracy" to point.accuracy?.toString(),
                            ),
                        )
                    }
                }

                override fun onRegistered() {
                    hrLog("hr_measure_registered")
                }

                override fun onRegistrationFailed(throwable: Throwable) {
                    hrLog("hr_measure_registration_failed", mapOf("error" to throwable.toString()))
                }
            }
        hrLog("hr_phase_start", mapOf("source" to "measure_client"))
        client.registerMeasureCallback(DataType.HEART_RATE_BPM, callback)
        try {
            delay(PHASE_MS)
        } finally {
            withContext(NonCancellable) {
                try {
                    client.unregisterMeasureCallback(DataType.HEART_RATE_BPM, callback)
                } catch (e: HealthServicesException) {
                    hrLog("hr_measure_unregister_failed", mapOf("error" to e.toString()))
                }
            }
            hrLog("hr_phase_summary", stats.summary())
        }
    }

    private fun hrLog(
        type: String,
        fields: Map<String, Any?> = emptyMap(),
    ) {
        SpikeLog.json(this, SpikeLog.HR_AB, type, fields)
    }

    companion object {
        const val ACTION_STOP = "io.github.alien2003.cotorra.spike.action.STOP_HR_AB"
    }
}
