package io.github.alien2003.cotorra.spike

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.ContextCompat
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private const val TEST_ALARM_DELAY_MS = 2L * 60L * 1000L
private const val WAKE_STEP_MS = 15L * 60L * 1000L
private const val MIN_NIGHT_MS = 5L * 60L * 1000L
private const val DEFAULT_WAKE_HOUR = 7
private const val MAX_RESULT_LINES = 20

/** How often the test-alarm and night screens re-read state that the alarm receiver changes in the background. */
private const val STATE_REFRESH_MS = 2_000L
private const val READ_HEART_RATE = "android.permission.health.READ_HEART_RATE"
private const val READ_HEALTH_DATA_IN_BACKGROUND = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE HH:mm:ss")

/** The seven probe screens of docs/research/x3-spike.md plus the menu. */
private enum class Screen(
    val title: String,
) {
    MENU("Cotorra spike"),
    PERMISSIONS("1 Permissions"),
    VIBRATION("2 Vibration"),
    TEST_ALARM("3 Test alarm"),
    HEART_RATE("4 Heart-rate A/B"),
    NIGHT("5 Night test"),
    BASELINE("6 Baseline night"),
    DATA_LAYER("7 Data Layer"),
}

private data class PermissionItem(
    val label: String,
    val reason: String,
    val permission: String,
)

@Composable
fun SpikeApp(
    permissionRevision: Int,
    requestPermissions: (Array<String>) -> Unit,
) {
    var screen by remember { mutableStateOf(Screen.MENU) }
    val back = { screen = Screen.MENU }
    BackHandler(enabled = screen != Screen.MENU, onBack = back)
    when (screen) {
        Screen.MENU -> MenuScreen(onOpen = { screen = it })
        Screen.PERMISSIONS -> PermissionsScreen(permissionRevision, requestPermissions, back)
        Screen.VIBRATION -> VibrationScreen(back)
        Screen.TEST_ALARM -> TestAlarmScreen(back)
        Screen.HEART_RATE -> HeartRateScreen(back)
        Screen.NIGHT -> NightScreen(back)
        Screen.BASELINE -> BaselineScreen(back)
        Screen.DATA_LAYER -> DataLayerScreen(back)
    }
}

@Composable
private fun MenuScreen(onOpen: (Screen) -> Unit) {
    SpikeList(title = Screen.MENU.title, onBack = null) {
        Screen.entries.filter { it != Screen.MENU }.forEach { target ->
            item { ActionButton(target.title) { onOpen(target) } }
        }
    }
}

@Composable
private fun PermissionsScreen(
    revision: Int,
    request: (Array<String>) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val items = remember { permissionItems() }
    val granted = remember(revision) { items.map { isGranted(context, it.permission) } }
    val exactAlarms = remember(revision) { context.service<AlarmManager>().canScheduleExactAlarms() }
    val filter = remember(revision) { context.service<NotificationManager>().currentInterruptionFilter }
    SpikeList(title = Screen.PERMISSIONS.title, onBack = onBack) {
        items.forEachIndexed { index, entry ->
            item {
                Button(
                    onClick = { request(arrayOf(entry.permission)) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = entry.label + if (granted[index]) ": granted" else ": tap to request") },
                    secondaryLabel = { Text(text = entry.reason) },
                )
            }
        }
        item { InfoText("Exact alarms allowed: $exactAlarms") }
        item { InfoText("Interruption filter: $filter (1 = all)") }
        item { InfoText("API level: ${Build.VERSION.SDK_INT}") }
    }
}

@Composable
private fun VibrationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val amplitudeControl = remember { Vibes.vibrator(context).hasAmplitudeControl() }
    SpikeList(title = Screen.VIBRATION.title, onBack = onBack) {
        item { InfoText("Amplitude control: $amplitudeControl") }
        item { ActionButton("Strong (alarm)") { Vibes.play(context, "strong", Vibes.strongTest()) } }
        item { ActionButton("Soft pulse") { Vibes.play(context, "soft_pulse", Vibes.softPulse()) } }
        item { ActionButton("Soft x3") { Vibes.play(context, "soft_x3", Vibes.softTriple()) } }
        item { ActionButton("Stop vibration") { Vibes.vibrator(context).cancel() } }
    }
}

@Composable
private fun TestAlarmScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(describeRing(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(STATE_REFRESH_MS)
            status = describeRing(context)
        }
    }
    SpikeList(title = Screen.TEST_ALARM.title, onBack = onBack) {
        item { InfoText(status) }
        item {
            ActionButton("Test alarm in 2 min") {
                AlarmScheduler.scheduleRing(context, System.currentTimeMillis() + TEST_ALARM_DELAY_MS, AlarmScheduler.REASON_TEST)
                status = describeRing(context)
            }
        }
        item {
            ActionButton("Cancel test alarm") {
                AlarmScheduler.cancelRing(context, AlarmScheduler.REASON_TEST)
                status = describeRing(context)
            }
        }
        item { ActionButton("Stop ringing") { stopRinging(context) } }
        item { InfoText("Lock the watch or turn the screen off after scheduling.") }
    }
}

@Composable
private fun HeartRateScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    SpikeList(title = Screen.HEART_RATE.title, onBack = onBack) {
        item { InfoText("5 min SensorManager, then 5 min Health Services. Turn the screen off after start.") }
        item {
            ActionButton("Start A/B") {
                // startService, not startForegroundService: the screen is visible, and a refused startForeground can
                // then end in stopSelf without a "did not call startForeground" crash.
                context.startService(Intent(context, HrAbService::class.java))
            }
        }
        item {
            ActionButton("Stop A/B") {
                context.startService(Intent(context, HrAbService::class.java).setAction(HrAbService.ACTION_STOP))
            }
        }
    }
}

@Composable
private fun NightScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var wakeAt by remember { mutableStateOf(initialWakeAt(context)) }
    var active by remember { mutableStateOf(NightService.isActive(context)) }
    LaunchedEffect(Unit) {
        // The morning alarm stops the night test in the background; re-read the flag so the screen does not go stale.
        while (true) {
            delay(STATE_REFRESH_MS)
            active = NightService.isActive(context)
        }
    }
    SpikeList(title = Screen.NIGHT.title, onBack = onBack) {
        item { InfoText("Wake at ${formatTime(wakeAt)}") }
        item { InfoText(if (active) "Night test running" else "Night test stopped") }
        item { ActionButton("Wake +15 min") { wakeAt += WAKE_STEP_MS } }
        item {
            ActionButton("Wake -15 min") {
                wakeAt = maxOf(wakeAt - WAKE_STEP_MS, System.currentTimeMillis() + MIN_NIGHT_MS)
            }
        }
        item {
            ActionButton("Start night test") {
                NightService.start(context, wakeAt)
                active = true
            }
        }
        item {
            ActionButton("Stop night test") {
                NightService.stop(context)
                active = false
            }
        }
    }
}

@Composable
private fun BaselineScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var active by remember { mutableStateOf(AlarmScheduler.isBaselineActive(context)) }
    SpikeList(title = Screen.BASELINE.title, onBack = onBack) {
        item { InfoText(if (active) "Baseline running (battery every 30 min)" else "Baseline stopped") }
        item {
            ActionButton("Start baseline") {
                AlarmScheduler.startBaseline(context)
                active = true
            }
        }
        item {
            ActionButton("Stop baseline") {
                AlarmScheduler.stopBaseline(context)
                active = false
            }
        }
    }
}

@Composable
private fun DataLayerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val probe = remember { DataLayerProbe(context) }
    val lines = remember { mutableStateListOf<String>() }
    val scope = rememberCoroutineScope()
    val show: (String) -> Unit = { line ->
        lines.add(0, line)
        if (lines.size > MAX_RESULT_LINES) {
            lines.removeAt(lines.lastIndex)
        }
    }
    DisposableEffect(probe) {
        val listener = probe.pongListener { line -> show(line) }
        probe.addListener(listener)
        onDispose { probe.removeListener(listener) }
    }
    SpikeList(title = Screen.DATA_LAYER.title, onBack = onBack) {
        item { ActionButton("Run all") { scope.launch { runAllProbes(probe, show) } } }
        item { ActionButton("Nodes") { scope.launch { show(probe.connectedNodes()) } } }
        item { ActionButton("Capability") { scope.launch { show(probe.capability()) } } }
        item { ActionButton("Ping") { scope.launch { show(probe.ping()) } } }
        item { ActionButton("Urgent DataItem") { scope.launch { show(probe.putDataItem()) } } }
        lines.forEach { line -> item { InfoText(line) } }
    }
}

private suspend fun runAllProbes(
    probe: DataLayerProbe,
    show: (String) -> Unit,
) {
    show(probe.connectedNodes())
    show(probe.capability())
    show(probe.ping())
    show(probe.putDataItem())
}

@Composable
private fun SpikeList(
    title: String,
    onBack: (() -> Unit)?,
    content: ScalingLazyListScope.() -> Unit,
) {
    ScalingLazyColumn(modifier = Modifier.fillMaxSize()) {
        item { ListHeader { Text(text = title) } }
        content()
        if (onBack != null) {
            item { ActionButton("Back", onBack) }
        }
    }
}

@Composable
private fun ActionButton(
    label: String,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(text = label) },
    )
}

@Composable
private fun InfoText(text: String) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
    )
}

private fun permissionItems(): List<PermissionItem> {
    // Wear OS 6 (API 36) replaced BODY_SENSORS with the health.* permissions (docs/research/platform-facts.md, section 3).
    val healthPermissions = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
    return listOf(
        PermissionItem(
            label = "Heart rate",
            reason = "Reads the heart-rate sensor in the A/B and night tests.",
            permission = if (healthPermissions) READ_HEART_RATE else Manifest.permission.BODY_SENSORS,
        ),
        PermissionItem(
            label = "Background health data",
            reason = "Keeps heart rate readable when the night service restarts in the background. Ask after heart rate.",
            permission = if (healthPermissions) READ_HEALTH_DATA_IN_BACKGROUND else Manifest.permission.BODY_SENSORS_BACKGROUND,
        ),
        PermissionItem(
            label = "Notifications",
            reason = "Shows the ringing alarm and the tracking notifications.",
            permission = Manifest.permission.POST_NOTIFICATIONS,
        ),
        PermissionItem(
            label = "Activity recognition",
            reason = "Step detector, and lets the health service start without heart rate.",
            permission = Manifest.permission.ACTIVITY_RECOGNITION,
        ),
    )
}

private fun isGranted(
    context: Context,
    permission: String,
): Boolean = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun stopRinging(context: Context) {
    context.startService(Intent(context, RingService::class.java).setAction(RingService.ACTION_STOP))
}

private fun describeRing(context: Context): String {
    val at = AlarmScheduler.scheduledRingAt(context, AlarmScheduler.REASON_TEST)
    return if (at > 0L) "Test alarm at ${formatTime(at)}" else "No test alarm scheduled"
}

private fun initialWakeAt(context: Context): Long {
    val saved = NightService.wakeAt(context)
    return if (saved > System.currentTimeMillis()) saved else nextDefaultWake()
}

private fun nextDefaultWake(): Long {
    val now = ZonedDateTime.now()
    val today = now.with(LocalTime.of(DEFAULT_WAKE_HOUR, 0))
    val wake = if (today.isAfter(now)) today else today.plusDays(1)
    return wake.toInstant().toEpochMilli()
}

private fun formatTime(millis: Long): String = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(TIME_FORMAT)
