package io.github.alien2003.cotorra.spike

import android.app.Service
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.health.services.client.HealthServices
import androidx.health.services.client.HealthServicesException
import androidx.health.services.client.MeasureCallback
import androidx.health.services.client.MeasureClient
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DeltaDataType
import androidx.health.services.client.data.HeartRateAccuracy
import androidx.health.services.client.getCapabilities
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
private const val WAKE_LOCK_MARGIN_MS = 60_000L
private const val WAKE_LOCK_TIMEOUT_MS = 2L * PHASE_MS + WAKE_LOCK_MARGIN_MS
private const val WAKE_LOCK_TAG = "cotorra:SpikeHrAb"

/**
 * Heart-rate A/B (screen 4): 5 minutes of SensorManager TYPE_HEART_RATE, then 5 minutes of Health Services
 * MeasureClient, inside a health foreground service so the screen can be off. Every sample goes to hr_ab.jsonl, each
 * phase ends with a summary line (count, median and max interval, phase start and end on both clocks).
 *
 * Both phases run under one partial wake lock, so the CPU stays awake and the two sources are compared under the same
 * conditions: without it, `delay` (Handler.postDelayed, uptime clock) stops during suspend and the non-wake-up heart-rate
 * sensor drops samples while Health Services keeps buffering in its own process. The screen-off case without a wake lock
 * is covered by the night test (screen 5).
 */
class HrAbService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running = false
    private var wakeLock: PowerManager.WakeLock? = null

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
                acquireWakeLock()
                hrLog("hr_ab_start", mapOf("wake_lock_timeout_ms" to WAKE_LOCK_TIMEOUT_MS) + DeviceState.read(this).asMap())
                scope.launch {
                    try {
                        runSensorManagerPhase()
                        runMeasureClientPhase()
                        hrLog("hr_ab_done", DeviceState.read(this@HrAbService).asMap())
                    } finally {
                        releaseWakeLock()
                    }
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
        releaseWakeLock()
        hrLog("hr_ab_destroy")
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        wakeLock =
            service<PowerManager>().newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock -> if (lock.isHeld) lock.release() }
        wakeLock = null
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
        val phase = PhaseClock()
        hrLog(
            "hr_phase_start",
            mapOf("source" to "sensor_manager", "sensor" to sensor?.name, "registered" to registered) + phase.startFields(),
        )
        try {
            delay(PHASE_MS)
        } finally {
            manager.unregisterListener(listener)
            hrLog("hr_phase_summary", stats.summary() + phase.endFields(wakeLockHeld()))
        }
    }

    private suspend fun runMeasureClientPhase() {
        val client = HealthServices.getClient(this).measureClient
        if (!measureHeartRateSupported(client)) {
            hrLog("hr_measure_unsupported")
            return
        }
        val stats = HeartRateStats("measure_client")
        val callback = measureCallback(stats)
        val phase = PhaseClock()
        hrLog("hr_phase_start", mapOf("source" to "measure_client") + phase.startFields())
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
            hrLog("hr_phase_summary", stats.summary() + phase.endFields(wakeLockHeld()))
        }
    }

    /** Logs the MeasureClient capabilities and tells whether HEART_RATE_BPM is among them. */
    private suspend fun measureHeartRateSupported(client: MeasureClient): Boolean {
        var supported = false
        try {
            val measureTypes = client.getCapabilities().supportedDataTypesMeasure
            supported = DataType.HEART_RATE_BPM in measureTypes
            hrLog(
                "hr_measure_capabilities",
                mapOf("supported_measure" to measureTypes.joinToString(",") { it.name }, "heart_rate_supported" to supported),
            )
        } catch (e: HealthServicesException) {
            hrLog("hr_measure_capabilities_failed", mapOf("error" to e.toString()))
        } catch (e: SecurityException) {
            hrLog("hr_measure_capabilities_failed", mapOf("error" to e.toString()))
        }
        return supported
    }

    private fun measureCallback(stats: HeartRateStats): MeasureCallback =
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
                    // Same rule as the SensorManager phase: only medium or high accuracy counts as reliable.
                    val status = (point.accuracy as? HeartRateAccuracy)?.sensorStatus
                    val reliable =
                        status == HeartRateAccuracy.SensorStatus.ACCURACY_MEDIUM ||
                            status == HeartRateAccuracy.SensorStatus.ACCURACY_HIGH
                    stats.add(sampleMs, point.value, reliable)
                    hrLog(
                        "hr_sample",
                        mapOf(
                            "source" to "measure_client",
                            "sample_ms" to sampleMs,
                            "bpm" to point.value,
                            "accuracy" to point.accuracy?.toString(),
                            "reliable" to reliable,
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

    private fun wakeLockHeld(): Boolean = wakeLock?.isHeld == true

    private fun hrLog(
        type: String,
        fields: Map<String, Any?> = emptyMap(),
    ) {
        SpikeLog.json(this, SpikeLog.HR_AB, type, fields)
    }

    /** Phase start on both clocks; the end fields show the real phase length and the time the CPU was suspended. */
    private class PhaseClock {
        private val startElapsed = SystemClock.elapsedRealtime()
        private val startUptime = SystemClock.uptimeMillis()

        fun startFields(): Map<String, Any?> = mapOf("phase_start_elapsed_ms" to startElapsed, "phase_start_uptime_ms" to startUptime)

        fun endFields(wakeLockHeld: Boolean): Map<String, Any?> {
            val endElapsed = SystemClock.elapsedRealtime()
            val endUptime = SystemClock.uptimeMillis()
            return startFields() +
                mapOf(
                    "phase_end_elapsed_ms" to endElapsed,
                    "phase_end_uptime_ms" to endUptime,
                    "phase_elapsed_ms" to endElapsed - startElapsed,
                    "phase_suspended_ms" to (endElapsed - startElapsed) - (endUptime - startUptime),
                    "wake_lock_held" to wakeLockHeld,
                )
        }
    }

    companion object {
        const val ACTION_STOP = "io.github.alien2003.cotorra.spike.action.STOP_HR_AB"
    }
}
