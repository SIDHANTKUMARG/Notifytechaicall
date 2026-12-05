package com.notifytechai.callsync

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Manifest wiring that keeps automatic sync alive without the employee opening the app.
 * Regression guards for the auto-sync fix: PHONE_STATE delivery and boot re-scheduling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 30, 35])
class AutoSyncReceiversTest {
    private val app: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun phoneStateReceiverIsExportedForSystemTelephony() {
        val info = app.packageManager.getReceiverInfo(ComponentName(app, CallReceiver::class.java), 0)
        // ACTION_PHONE_STATE is sent by the telephony stack from a privileged non-system UID;
        // exported=false silently drops it on modern Android and auto-sync never triggers.
        assertTrue("CallReceiver must be exported to receive ACTION_PHONE_STATE", info.exported)
    }

    @Test fun bootAndUpdateReceiverReregistersSyncWork() {
        val intent = Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(app.packageName)
        val receivers = app.packageManager.queryBroadcastReceivers(intent, 0)
        assertTrue(
            "BootReceiver must be registered for BOOT_COMPLETED",
            receivers.any { it.activityInfo?.name == BootReceiver::class.java.name }
        )
        val updated = Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(app.packageName)
        val afterUpdate = app.packageManager.queryBroadcastReceivers(updated, 0)
        assertTrue(
            "BootReceiver must be registered for MY_PACKAGE_REPLACED",
            afterUpdate.any { it.activityInfo?.name == BootReceiver::class.java.name }
        )
    }
}
