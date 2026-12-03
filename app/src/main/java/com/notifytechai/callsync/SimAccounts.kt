package com.notifytechai.callsync

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.telecom.PhoneAccount
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** No substring matching or guessing a SIM from a number/slot. Unknown attribution is excluded. */
data class SimKey(val id: String, val component: String, val label: String) {
    fun json() = JSONObject().put("id", id).put("component", component).put("label", label)
    companion object {
        fun decode(raw: String): List<SimKey> {
            val array = JSONArray(raw)
            return (0 until array.length()).map { i -> array.getJSONObject(i).let { SimKey(it.getString("id"), it.getString("component"), it.getString("label")) } }
        }
    }
}
data class SimSnapshot(val accounts: List<SimKey>, val fingerprint: String)
object SimAccounts {
    @Suppress("MissingPermission")
    fun snapshot(context: Context): SimSnapshot {
        val telecom = context.getSystemService(TelecomManager::class.java)
        val telephony = context.getSystemService(TelephonyManager::class.java)
        val subscriptions = context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty()
        check(subscriptions.isNotEmpty()) { "No active SIM subscriptions can be verified. Sharing is stopped." }
        val accounts = telecom.callCapablePhoneAccounts.mapNotNull { handle ->
            val account = telecom.getPhoneAccount(handle) ?: return@mapNotNull null
            if (!account.hasCapabilities(PhoneAccount.CAPABILITY_SIM_SUBSCRIPTION)) return@mapNotNull null
            val slot = if (Build.VERSION.SDK_INT >= 30) {
                val subId = telephony.createForPhoneAccountHandle(handle)?.subscriptionId
                subscriptions.find { it.subscriptionId == subId }?.simSlotIndex
            } else null
            val label = if (slot != null && slot >= 0) "SIM ${slot + 1} · ${account.label}" else "${account.label} · account ${handle.componentName.className.substringAfterLast('.')}"
            SimKey(handle.id, handle.componentName.flattenToString(), label.take(80))
        }.distinctBy { it.id to it.component }.sortedWith(compareBy({ it.component }, { it.id }))
        check(accounts.map { it.label }.distinct().size == accounts.size) { "SIM labels are ambiguous on this phone. Do not guess. Give SIMs distinct names in Android settings or use a supported work device." }
        check(accounts.isNotEmpty()) { "This phone does not expose verifiable SIM phone accounts. Sharing is stopped." }
        // Store only this digest for the complete device inventory; unselected account details never go to the server.
        val inventory = accounts.joinToString("|") { "${it.component}:${it.id}" } + "#" + subscriptions.sortedBy { it.subscriptionId }.joinToString("|") { "${it.subscriptionId}:${it.simSlotIndex}:${it.carrierName}" }
        val hash = MessageDigest.getInstance("SHA-256").digest(inventory.toByteArray()).joinToString("") { "%02x".format(it) }
        return SimSnapshot(accounts, hash)
    }
    fun verified(context: Context, settings: Settings): Boolean = runCatching {
        val current = snapshot(context)
        val selected = settings.selectedAccounts
        selected.isNotEmpty() && current.fingerprint == settings.prefs.getString("sim_fingerprint", "") &&
            selected.all { s -> current.accounts.any { it.id == s.id && it.component == s.component } }
    }.getOrDefault(false)
    fun component(raw: String): String? = ComponentName.unflattenFromString(raw)?.flattenToString()
}
