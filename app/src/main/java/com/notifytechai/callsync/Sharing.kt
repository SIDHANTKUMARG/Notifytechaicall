package com.notifytechai.callsync

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

/** Call only inside SyncWorker.stateLock. Selection never becomes active before server acknowledgement. */
object Sharing {
    fun configure(context: Context, settings: Settings, accounts: List<SimKey>, fingerprint: String, enabled: Boolean) {
        CallQueue(context).use { it.clear() }
        val at = System.currentTimeMillis()
        settings.prefs.edit().putString("selected_accounts", JSONArray().apply { accounts.forEach { put(it.json()) } }.toString())
            .putString("sim_fingerprint", fingerprint).putBoolean("active", enabled)
            .putLong("pending_uploads", 0).putBoolean("policy_pending", true).putString("policy_request", UUID.randomUUID().toString())
            .putLong("since", at).putLong("scan", at).commit()
        settings.status("SIM sharing change pending. No calls collected until the server acknowledges it. Earlier pending uploads cleared.")
    }
    fun applyPending(context: Context, settings: Settings) {
        if (!settings.policyPending) return
        val enabled = settings.prefs.getBoolean("active", false)
        val accounts = settings.selectedAccounts
        if (enabled && !SimAccounts.verified(context, settings)) {
            configure(context, settings, emptyList(), "", false)
        }
        val currentEnabled = settings.prefs.getBoolean("active", false)
        val response = Api.post(settings.url, "/api/device/privacy", JSONObject()
            .put("request_id", settings.prefs.getString("policy_request", ""))
            .put("consent_version", "1.1").put("enabled", currentEnabled)
            .put("accounts", JSONArray().apply { settings.selectedAccounts.forEach { put(it.json()) } }), settings.token)
        val from = maxOf(settings.since, Instant.parse(response.getString("enabled_from")).toEpochMilli())
        settings.prefs.edit().putBoolean("policy_pending", false).putInt("policy_revision", response.getInt("revision"))
            .putLong("since", from).putLong("scan", from).commit()
    }
}
