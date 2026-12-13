package io.github.alien2003.cotorra.spike.phone

import android.content.Context
import android.content.SharedPreferences

private const val PREFS = "spike_phone"
private const val KEY_PING_COUNT = "ping_count"
private const val KEY_LAST_PING_AT = "last_ping_at"
private const val KEY_ITEM_SEQ = "item_seq"
private const val KEY_ITEM_SENT_AT = "item_sent_at"
private const val KEY_ITEM_RECEIVED_AT = "item_received_at"

/** What the phone spike has seen from the watch, kept across process restarts. */
data class PhoneSnapshot(
    val pingCount: Long,
    val lastPingAt: Long,
    val itemSeq: Long,
    val itemSentAt: Long,
    val itemReceivedAt: Long,
)

/** Small SharedPreferences store written by the listener service and the screen, read by the screen. */
object PhoneStore {
    /** Path prefix shared with the watch spike (DataLayerProbe on the watch). */
    const val PING_PATH = "/spike/ping"
    const val PONG_PATH = "/spike/pong"
    const val ITEM_PATH = "/spike/item"
    const val KEY_SEQ = "seq"
    const val KEY_SENT_AT = "sent_at"

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun recordPing(context: Context) {
        val prefs = prefs(context)
        prefs
            .edit()
            .putLong(KEY_PING_COUNT, prefs.getLong(KEY_PING_COUNT, 0L) + 1L)
            .putLong(KEY_LAST_PING_AT, System.currentTimeMillis())
            .apply()
    }

    fun recordItem(
        context: Context,
        seq: Long,
        sentAt: Long,
    ) {
        prefs(context)
            .edit()
            .putLong(KEY_ITEM_SEQ, seq)
            .putLong(KEY_ITEM_SENT_AT, sentAt)
            .putLong(KEY_ITEM_RECEIVED_AT, System.currentTimeMillis())
            .apply()
    }

    fun snapshot(context: Context): PhoneSnapshot {
        val prefs = prefs(context)
        return PhoneSnapshot(
            pingCount = prefs.getLong(KEY_PING_COUNT, 0L),
            lastPingAt = prefs.getLong(KEY_LAST_PING_AT, 0L),
            itemSeq = prefs.getLong(KEY_ITEM_SEQ, 0L),
            itemSentAt = prefs.getLong(KEY_ITEM_SENT_AT, 0L),
            itemReceivedAt = prefs.getLong(KEY_ITEM_RECEIVED_AT, 0L),
        )
    }
}
