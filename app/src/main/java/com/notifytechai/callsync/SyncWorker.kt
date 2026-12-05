package com.notifytechai.callsync

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        private const val TAG = "company-call-sync"
        val stateLock = Mutex()
        fun schedule(context: Context) {
            val periodic = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .addTag(TAG).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("call-catchup", ExistingPeriodicWorkPolicy.KEEP, periodic)
            enqueue(context)
        }
        fun enqueue(context: Context, delaySeconds: Long = 0) {
            val work = OneTimeWorkRequestBuilder<SyncWorker>().addTag(TAG)
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            // Append ensures a call ending during an existing upload still triggers a later scan.
            WorkManager.getInstance(context).enqueueUniqueWork("call-immediate", ExistingWorkPolicy.APPEND_OR_REPLACE, work)
        }
        fun cancel(context: Context) { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) }
    }
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        stateLock.withLock {
            val s = Settings(applicationContext)
            s.upgradePrivacy(applicationContext)
            if (!s.enrolled || (!s.active && !s.policyPending)) return@withLock Result.success()
            try {
                val token = s.token
                // A pending pause must reach the server even if the user revoked phone permissions.
                if (s.prefs.getBoolean("active", false) && !AppPermissions.granted(applicationContext)) {
                    Sharing.configure(applicationContext, s, s.selectedAccounts, s.prefs.getString("sim_fingerprint", "")!!, false)
                    Sharing.applyPending(applicationContext, s)
                    s.status("Sharing paused because Call Log / Phone permissions are missing. Grant access and explicitly resume sharing.")
                    return@withLock Result.failure()
                }
                Sharing.applyPending(applicationContext, s)
                if (!s.active) { s.status("Sharing paused. No new calls collected."); return@withLock Result.success() }
                if (!SimAccounts.verified(applicationContext, s)) {
                    Sharing.configure(applicationContext, s, emptyList(), "", false)
                    Sharing.applyPending(applicationContext, s)
                    s.status("SIM inventory changed or cannot be verified. Select your work SIMs again; no calls are collected.")
                    return@withLock Result.success()
                }
                CallQueue(applicationContext).use { queue ->
                    queue.capture(applicationContext, s)
                    s.prefs.edit().putLong("pending_uploads", queue.count()).apply()
                    // Bound each run. Remaining rows are durable and retried in a new job.
                    repeat(10) {
                        if (isStopped || !s.active || s.token != token) return@withLock Result.success()
                        if (!SimAccounts.verified(applicationContext, s)) {
                            Sharing.configure(applicationContext, s, emptyList(), "", false)
                            s.status("SIM inventory changed. Sharing stopped and queue cleared; select SIMs again.")
                            enqueue(applicationContext)
                            return@withLock Result.success()
                        }
                        val (ids, calls) = queue.batch()
                        val response = Api.post(s.url, "/api/device/calls", JSONObject().put("calls", calls).put("client_version", "0.3.0").put("policy_revision", s.prefs.getInt("policy_revision", 0)), token)
                        check(response.optBoolean("success") && response.optInt("accepted", -1) == ids.size) { "Server did not acknowledge the complete batch" }
                        queue.acknowledge(ids)
                        s.prefs.edit().putLong("pending_uploads", queue.count()).apply()
                        s.prefs.edit().putLong("last_sync", System.currentTimeMillis()).apply()
                        if (queue.count() == 0L) {
                            s.status("Up to date. No pending uploads.")
                            return@withLock Result.success()
                        }
                    }
                }
                enqueue(applicationContext)
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (e.code == 401 || e.code == 403) {
                    s.prefs.edit().putBoolean("active", false).apply()
                    cancel(applicationContext)
                    s.status("Access revoked. Disconnect this device and request a new code.")
                    Result.failure()
                } else if (e.code in 400..499 && e.code != 429) {
                    // Do NOT fail(): Result.failure() cancels the 15-minute periodic catch-up
                    // permanently, so a one-off 4xx (policy mismatch, clock skew) would silently
                    // stop auto-sync until the employee opened the app again. Retry with backoff;
                    // queued rows are durable and the server ack is idempotent.
                    s.status("Upload needs attention (${e.code}). Will retry automatically; queued data retained. Contact your administrator if it persists.")
                    Result.retry()
                } else {
                    s.status("Server unavailable. Calls stay queued for automatic retry.")
                    Result.retry()
                }
            } catch (e: SecurityException) {
                s.status("Permission revoked. Open the app to grant call access.")
                Result.failure()
            } catch (e: Exception) {
                s.status("Waiting to sync. Check connectivity and your server address. Queued calls are retained.")
                Result.retry()
            }
        }
    }
}
