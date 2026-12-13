package io.github.alien2003.cotorra.spike

import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorEventListener2
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock

private const val NOTIFICATION_ID = 19
private const val ACCEL_PERIOD_US = 20_000
private const val HR_PERIOD_US = 1_000_000
private const val MAX_REPORT_LATENCY_US = 60_000_000
private const val ROW_INTERVAL_MS = 60_000L
private const val TICK_MS = 60_000L
private const val FLUSH_TIMEOUT_MS = 10_000L
private const val FLUSH_WAKE_LOCK_TIMEOUT_MS = 10_000L
private const val WAKE_LOCK_TAG = "cotorra:SpikeNightFlush"
private const val KEY_NIGHT_ACTIVE = "night_active"
private const val KEY_NIGHT_WAKE_AT = "night_wake_at"

/**
 * Night test (screen 5): a health foreground service until the wake time with the accelerometer (about 50 Hz, batched
 * with a 60 s max report latency), heart rate, off-body and step detector sensors. Once a minute, triggered by sensor
 * deliveries or a backup tick, it takes a partial wake lock, flushes the accelerometer FIFO, writes one aggregate row
 * to night.csv and releases the lock. Lifecycle events (start, restart by the system, stop) go to events.jsonl. The
 * morning alarm is the test-alarm path (AlarmScheduler.REASON_NIGHT), which also stops this service.
 */
class NightService : Service() {
    private lateinit var sensors: SensorManager
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var wakeLock: PowerManager.WakeLock
    private val aggregate = NightAggregate()
    private var tracking = false
    private var lastRowElapsed = 0L
    private var flushPending = false
    private var flushRequestedElapsed = 0L

    private val accelListener =
        object : SensorEventListener2 {
            override fun onSensorChanged(event: SensorEvent) {
                aggregate.onAccelerometer(event.timestamp, SystemClock.elapsedRealtimeNanos())
                maybeRequestRow()
            }

            override fun onAccuracyChanged(
                sensor: Sensor,
                accuracy: Int,
            ) {
                // Accuracy of the accelerometer is not used by the spike.
            }

            override fun onFlushCompleted(sensor: Sensor) {
                completeRow(flushOk = true)
            }
        }

    private val otherListener =
        object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    Sensor.TYPE_HEART_RATE -> onHeartRate(event)
                    Sensor.TYPE_STEP_DETECTOR -> aggregate.onStep()
                    Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT -> onOffBody(event.values[0])
                }
                maybeRequestRow()
            }

            override fun onAccuracyChanged(
                sensor: Sensor,
                accuracy: Int,
            ) {
                // Heart-rate accuracy is read per event.
            }
        }

    private val tick =
        object : Runnable {
            override fun run() {
                maybeRequestRow()
                handler.postDelayed(this, TICK_MS)
            }
        }

    override fun onCreate() {
        super.onCreate()
        sensors = service<SensorManager>()
        thread = HandlerThread("spike-night").apply { start() }
        handler = Handler(thread.looper)
        wakeLock =
            service<PowerManager>().newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
            }
        SpikeLog.event(this, "night_create", DeviceState.read(this).asMap())
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val prefs = AlarmScheduler.prefs(this)
        val active = prefs.getBoolean(KEY_NIGHT_ACTIVE, false)
        SpikeLog.event(
            this,
            "night_start_command",
            mapOf(
                "restarted_by_system" to (intent == null),
                "flags" to flags,
                "start_id" to startId,
                "active" to active,
                "wake_at" to prefs.getLong(KEY_NIGHT_WAKE_AT, 0L),
                "already_tracking" to tracking,
            ) + DeviceState.read(this).asMap(),
        )
        when {
            tracking -> Unit
            active && TrackingForeground.start(this, NOTIFICATION_ID, "Night test") -> startTracking()
            else -> stopSelf()
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        SpikeLog.event(this, "night_task_removed")
        super.onTaskRemoved(rootIntent)
    }

    override fun onTrimMemory(level: Int) {
        SpikeLog.event(this, "night_trim_memory", mapOf("level" to level))
        super.onTrimMemory(level)
    }

    override fun onDestroy() {
        SpikeLog.event(this, "night_destroy", mapOf("was_tracking" to tracking) + DeviceState.read(this).asMap())
        setActive(this, false)
        handler.removeCallbacks(tick)
        if (tracking) {
            tracking = false
            sensors.unregisterListener(accelListener)
            sensors.unregisterListener(otherListener)
            handler.post {
                writeRow(flushOk = null)
                if (wakeLock.isHeld) wakeLock.release()
            }
        }
        thread.quitSafely()
        super.onDestroy()
    }

    private fun startTracking() {
        tracking = true
        lastRowElapsed = SystemClock.elapsedRealtime()
        val accelerometer =
            sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        register("accelerometer", accelerometer, accelListener, ACCEL_PERIOD_US, MAX_REPORT_LATENCY_US)
        register("heart_rate", sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE), otherListener, HR_PERIOD_US, MAX_REPORT_LATENCY_US)
        register(
            "offbody",
            sensors.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT),
            otherListener,
            SensorManager.SENSOR_DELAY_NORMAL,
            0,
        )
        register(
            "step_detector",
            sensors.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR),
            otherListener,
            SensorManager.SENSOR_DELAY_NORMAL,
            MAX_REPORT_LATENCY_US,
        )
        handler.postDelayed(tick, TICK_MS)
    }

    private fun register(
        name: String,
        sensor: Sensor?,
        listener: SensorEventListener,
        periodUs: Int,
        latencyUs: Int,
    ) {
        val registered = sensor != null && sensors.registerListener(listener, sensor, periodUs, latencyUs, handler)
        SpikeLog.event(
            this,
            "night_sensor",
            mapOf(
                "sensor" to name,
                "present" to (sensor != null),
                "registered" to registered,
                "name" to sensor?.name,
                "vendor" to sensor?.vendor,
                "wake_up" to sensor?.isWakeUpSensor,
                "fifo_reserved" to sensor?.fifoReservedEventCount,
                "fifo_max" to sensor?.fifoMaxEventCount,
                "min_delay_us" to sensor?.minDelay,
                "max_delay_us" to sensor?.maxDelay,
                "period_us" to periodUs,
                "latency_us" to latencyUs,
            ),
        )
    }

    private fun onHeartRate(event: SensorEvent) {
        aggregate.onHeartRate(event.timestamp, event.values[0], event.accuracy > SensorManager.SENSOR_STATUS_UNRELIABLE)
    }

    private fun onOffBody(value: Float) {
        aggregate.onOffBody(value)
        SpikeLog.event(this, "night_offbody", mapOf("value" to value))
    }

    /** Runs on the sensor thread. Starts a flush once a minute; the row is written when the flush completes. */
    private fun maybeRequestRow() {
        val now = SystemClock.elapsedRealtime()
        if (flushPending && now - flushRequestedElapsed > FLUSH_TIMEOUT_MS) {
            completeRow(flushOk = false)
        }
        if (!flushPending && now - lastRowElapsed >= ROW_INTERVAL_MS) {
            flushPending = true
            flushRequestedElapsed = now
            wakeLock.acquire(FLUSH_WAKE_LOCK_TIMEOUT_MS)
            if (!sensors.flush(accelListener)) {
                completeRow(flushOk = false)
            }
        }
    }

    private fun completeRow(flushOk: Boolean) {
        if (flushPending) {
            flushPending = false
            lastRowElapsed = SystemClock.elapsedRealtime()
            writeRow(flushOk)
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun writeRow(flushOk: Boolean?) {
        val state = DeviceState.read(this)
        val leading = listOf(SpikeLog.wallNow(), SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())
        val trailing = listOf(state.batteryPercent, state.charging, state.interactive, state.deviceIdle, flushOk)
        SpikeLog.csv(this, SpikeLog.NIGHT, NightAggregate.HEADER, leading + aggregate.drain() + trailing)
    }

    companion object {
        private const val EXTRA_WAKE_AT = "wake_at"

        fun isActive(context: Context): Boolean = AlarmScheduler.prefs(context).getBoolean(KEY_NIGHT_ACTIVE, false)

        fun wakeAt(context: Context): Long = AlarmScheduler.prefs(context).getLong(KEY_NIGHT_WAKE_AT, 0L)

        /**
         * Started from the visible spike screen, so the health FGS starts with while-in-use permissions. A plain
         * `startService` (not `startForegroundService`): a foreground app may start a service that then calls
         * `startForeground`, and when `startForeground` is refused the service can stop itself without the system's
         * "did not then call Service.startForeground()" crash.
         */
        fun start(
            context: Context,
            wakeAtMillis: Long,
        ) {
            AlarmScheduler
                .prefs(context)
                .edit()
                .putBoolean(KEY_NIGHT_ACTIVE, true)
                .putLong(KEY_NIGHT_WAKE_AT, wakeAtMillis)
                .apply()
            SpikeLog.event(context, "night_start_requested", mapOf("wake_at" to wakeAtMillis))
            context.startService(Intent(context, NightService::class.java).putExtra(EXTRA_WAKE_AT, wakeAtMillis))
            AlarmScheduler.scheduleRing(context, wakeAtMillis, AlarmScheduler.REASON_NIGHT)
        }

        private fun setActive(
            context: Context,
            active: Boolean,
        ) {
            val prefs = AlarmScheduler.prefs(context)
            prefs.edit().putBoolean(KEY_NIGHT_ACTIVE, active).apply()
        }

        fun stop(context: Context) {
            setActive(context, false)
            SpikeLog.event(context, "night_stop_requested")
            context.stopService(Intent(context, NightService::class.java))
            AlarmScheduler.cancelRing(context, AlarmScheduler.REASON_NIGHT)
        }
    }
}
