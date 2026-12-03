package com.notifytechai.callsync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager

/** Enqueue durable work within onReceive; never launch an unowned coroutine here. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED || !Settings(context).active) return
        if (intent.getStringExtra(TelephonyManager.EXTRA_STATE) == TelephonyManager.EXTRA_STATE_IDLE) {
            // The periodic overlap scan handles missed broadcasts and late provider writes.
            SyncWorker.enqueue(context, 5)
        }
    }
}
