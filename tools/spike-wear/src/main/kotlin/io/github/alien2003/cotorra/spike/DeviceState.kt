package io.github.alien2003.cotorra.spike

import android.app.NotificationManager
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager

/** A system service that every watch has; a missing one is a broken device, not a case to handle. */
inline fun <reified T : Any> Context.service(): T = checkNotNull(getSystemService(T::class.java)) { "no ${T::class.java.name}" }

/** Battery, screen and Doze state at one moment (columns of night.csv and baseline.csv). */
data class DeviceState(
    val batteryPercent: Int,
    val charging: Boolean,
    val interactive: Boolean,
    val deviceIdle: Boolean,
    val interruptionFilter: Int,
) {
    fun asMap(): Map<String, Any?> =
        mapOf(
            "battery_pct" to batteryPercent,
            "charging" to charging,
            "screen_interactive" to interactive,
            "device_idle" to deviceIdle,
            "interruption_filter" to interruptionFilter,
        )

    companion object {
        fun read(context: Context): DeviceState {
            val battery = context.service<BatteryManager>()
            val power = context.service<PowerManager>()
            return DeviceState(
                batteryPercent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                charging = battery.isCharging,
                interactive = power.isInteractive,
                deviceIdle = power.isDeviceIdleMode,
                interruptionFilter = context.service<NotificationManager>().currentInterruptionFilter,
            )
        }
    }
}
