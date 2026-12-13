package io.github.alien2003.cotorra.spike

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

private const val NANOS_PER_MILLI = 1_000_000.0

/**
 * Data Layer probe (screen 7): connected nodes, the phone capability, a ping with round-trip time and an urgent
 * DataItem. Every result is logged with timestamps to datalayer.jsonl and returned as one line for the screen. Repeat it
 * with the phone's Bluetooth off to see the failure and the recovery.
 */
class DataLayerProbe(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val sentAtNanos = ConcurrentHashMap<Long, Long>()
    private val sequence = AtomicLong()

    /** Receives pongs while the Data Layer screen is shown; [onLine] gets a printable result. */
    fun pongListener(onLine: (String) -> Unit): MessageClient.OnMessageReceivedListener =
        MessageClient.OnMessageReceivedListener { event -> onPong(event)?.let(onLine) }

    fun addListener(listener: MessageClient.OnMessageReceivedListener) {
        Wearable.getMessageClient(appContext).addListener(listener)
    }

    fun removeListener(listener: MessageClient.OnMessageReceivedListener) {
        Wearable.getMessageClient(appContext).removeListener(listener)
    }

    suspend fun connectedNodes(): String {
        val result = runCatching { Wearable.getNodeClient(appContext).connectedNodes.await() }
        return result.fold(
            onSuccess = { nodes ->
                val described = nodes.joinToString("; ") { "${it.displayName} nearby=${it.isNearby} id=${it.id}" }
                log("nodes", mapOf("count" to nodes.size, "nodes" to described))
                "nodes: ${nodes.size} $described"
            },
            onFailure = { error -> failure("nodes", error) },
        )
    }

    suspend fun capability(): String {
        val result = runCatching { capabilityTask().await() }
        return result.fold(
            onSuccess = { info ->
                val described = info.nodes.joinToString("; ") { "${it.displayName} nearby=${it.isNearby} id=${it.id}" }
                log("capability", mapOf("capability" to info.name, "count" to info.nodes.size, "nodes" to described))
                "capability: ${info.nodes.size} reachable $described"
            },
            onFailure = { error -> failure("capability", error) },
        )
    }

    suspend fun ping(): String {
        val target = phoneNodeId()
        if (target == null) {
            log("ping_no_target")
            return "ping: no phone node"
        }
        val seq = sequence.incrementAndGet()
        sentAtNanos[seq] = SystemClock.elapsedRealtimeNanos()
        val payload = seq.toString().toByteArray(Charsets.UTF_8)
        val result = runCatching { Wearable.getMessageClient(appContext).sendMessage(target, PING_PATH, payload).await() }
        return result.fold(
            onSuccess = { requestId ->
                log("ping_sent", mapOf("seq" to seq, "target" to target, "request_id" to requestId))
                "ping $seq sent"
            },
            onFailure = { error ->
                sentAtNanos.remove(seq)
                failure("ping_send", error)
            },
        )
    }

    suspend fun putDataItem(): String {
        val seq = sequence.incrementAndGet()
        val sentAt = System.currentTimeMillis()
        val mapRequest = PutDataMapRequest.create(ITEM_PATH)
        mapRequest.dataMap.putLong(KEY_SEQ, seq)
        mapRequest.dataMap.putLong(KEY_SENT_AT, sentAt)
        val request = mapRequest.asPutDataRequest().setUrgent()
        val result = runCatching { Wearable.getDataClient(appContext).putDataItem(request).await() }
        return result.fold(
            onSuccess = { item ->
                log("data_put", mapOf("seq" to seq, "sent_at" to sentAt, "uri" to item.uri.toString()))
                "data item $seq stored"
            },
            onFailure = { error -> failure("data_put", error) },
        )
    }

    private suspend fun phoneNodeId(): String? {
        val capable = runCatching { capabilityTask().await().nodes }.getOrNull()
        val fallback = runCatching { Wearable.getNodeClient(appContext).connectedNodes.await() }.getOrNull()
        return (capable?.firstOrNull() ?: fallback?.firstOrNull())?.id
    }

    private fun capabilityTask() =
        Wearable.getCapabilityClient(appContext).getCapability(PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)

    private fun onPong(event: MessageEvent): String? {
        if (event.path != PONG_PATH) return null
        val seq = String(event.data, Charsets.UTF_8).toLongOrNull()
        val sent = seq?.let { sentAtNanos.remove(it) }
        val rttMs = sent?.let { (SystemClock.elapsedRealtimeNanos() - it) / NANOS_PER_MILLI }
        log("pong", mapOf("seq" to seq, "source" to event.sourceNodeId, "rtt_ms" to rttMs))
        return "pong $seq rtt ${rttMs?.toLong()} ms"
    }

    private fun failure(
        step: String,
        error: Throwable,
    ): String {
        log("${step}_failed", mapOf("error" to error.toString()))
        return "$step failed: $error"
    }

    private fun log(
        type: String,
        fields: Map<String, Any?> = emptyMap(),
    ) {
        SpikeLog.json(appContext, SpikeLog.DATA_LAYER, type, fields)
    }

    companion object {
        const val PHONE_CAPABILITY = "cotorra_spike_phone"
        const val PING_PATH = "/spike/ping"
        const val PONG_PATH = "/spike/pong"
        const val ITEM_PATH = "/spike/item"
        const val KEY_SEQ = "seq"
        const val KEY_SENT_AT = "sent_at"
    }
}
