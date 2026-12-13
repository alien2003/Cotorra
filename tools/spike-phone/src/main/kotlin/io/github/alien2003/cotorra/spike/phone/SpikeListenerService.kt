package io.github.alien2003.cotorra.spike.phone

import android.util.Log
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService

private const val TAG = "CotorraSpikePhone"

/** Answers the watch's pings with a pong carrying the same payload and records the watch's urgent DataItems. */
class SpikeListenerService : WearableListenerService() {
    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path == PhoneStore.PING_PATH) {
            Wearable.getMessageClient(this).sendMessage(messageEvent.sourceNodeId, PhoneStore.PONG_PATH, messageEvent.data)
            PhoneStore.recordPing(this)
            Log.i(TAG, "ping answered")
        }
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        // The buffer is only valid inside this call, so the values are copied out at once.
        for (event in dataEvents) {
            val item = event.dataItem
            if (event.type == DataEvent.TYPE_CHANGED && item.uri.path == PhoneStore.ITEM_PATH) {
                val map = DataMapItem.fromDataItem(item).dataMap
                PhoneStore.recordItem(this, map.getLong(PhoneStore.KEY_SEQ), map.getLong(PhoneStore.KEY_SENT_AT))
                Log.i(TAG, "data item received")
            }
        }
    }
}
