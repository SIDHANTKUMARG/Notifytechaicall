package com.notifytechai.callsync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Re-arms automatic sync after a reboot or app update without requiring the employee to
 * open the app. Covers the case where WorkManager jobs were cancelled (earlier failure
 * path, OEM cleanup) so the 15-minute catch-up and the immediate scan come back on their own.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = Settings(context)
        if (settings.enrolled && (settings.active || settings.policyPending)) {
            SyncWorker.schedule(context)
        }
    }
}
