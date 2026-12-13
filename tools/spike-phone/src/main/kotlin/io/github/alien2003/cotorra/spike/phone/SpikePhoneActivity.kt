package io.github.alien2003.cotorra.spike.phone

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val REFRESH_MS = 1_000L
private const val MILLIS_PER_SECOND = 1_000L
private const val SCREEN_PADDING_DP = 16
private const val SPACING_DP = 8

private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

/**
 * Phone side of the X3 Data Layer probe: lists connected nodes, shows how many pings were answered and the last
 * DataItem from the watch with its age. Pings are answered by [SpikeListenerService] even when this screen is closed.
 */
class SpikePhoneActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Scaffold { padding ->
                    SpikePhoneScreen(modifier = Modifier.padding(padding))
                }
            }
        }
    }
}

@Composable
private fun SpikePhoneScreen(modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var nodes by remember { mutableStateOf("Tap refresh") }
    var stored by remember { mutableStateOf("") }
    var snapshot by remember { mutableStateOf(PhoneStore.snapshot(context)) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            snapshot = PhoneStore.snapshot(context)
            now = System.currentTimeMillis()
            delay(REFRESH_MS)
        }
    }
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(SCREEN_PADDING_DP.dp),
        verticalArrangement = Arrangement.spacedBy(SPACING_DP.dp),
    ) {
        Text(text = "Cotorra spike (phone)", style = MaterialTheme.typography.titleLarge)
        Button(
            onClick = {
                scope.launch {
                    nodes = connectedNodes(context)
                    stored = storedItem(context)
                }
            },
        ) {
            Text(text = "Refresh")
        }
        Text(text = "Connected nodes: $nodes")
        Text(text = "Pings answered: ${snapshot.pingCount}, last at ${formatTime(snapshot.lastPingAt)}")
        Text(
            text =
                if (snapshot.itemReceivedAt > 0L) {
                    "Last DataItem: seq ${snapshot.itemSeq}, sent ${formatTime(snapshot.itemSentAt)}, " +
                        "received ${formatTime(snapshot.itemReceivedAt)}, age ${(now - snapshot.itemSentAt) / MILLIS_PER_SECOND} s"
                } else {
                    "No DataItem from the watch yet"
                },
        )
        Text(text = "Stored DataItem (DataClient): $stored")
        Text(text = "Capability declared: cotorra_spike_phone")
    }
}

private suspend fun connectedNodes(context: Context): String {
    val result = runCatching { Wearable.getNodeClient(context).connectedNodes.await() }
    return result.fold(
        onSuccess = { list ->
            if (list.isEmpty()) "none" else list.joinToString("; ") { "${it.displayName} nearby=${it.isNearby}" }
        },
        onFailure = { error -> "failed: $error" },
    )
}

/** Reads the watch's DataItem from the local Data Layer store, independent of the listener service. */
private suspend fun storedItem(context: Context): String {
    val result = runCatching { Wearable.getDataClient(context).dataItems.await() }
    val buffer = result.getOrElse { error -> return "failed: $error" }
    val described = mutableListOf<String>()
    try {
        for (item in buffer) {
            if (item.uri.path == PhoneStore.ITEM_PATH) {
                val map = DataMapItem.fromDataItem(item).dataMap
                described += "seq ${map.getLong(PhoneStore.KEY_SEQ)} sent ${formatTime(map.getLong(PhoneStore.KEY_SENT_AT))}"
            }
        }
    } finally {
        buffer.release()
    }
    return if (described.isEmpty()) "none" else described.joinToString("; ")
}

private fun formatTime(millis: Long): String =
    if (millis > 0L) Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(TIME_FORMAT) else "never"
