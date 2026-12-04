package com.notifytechai.callsync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The bearer token is encrypted with a non-exportable Android Keystore key. */
class Settings(context: Context) {
    val prefs = context.getSharedPreferences("company_sync", Context.MODE_PRIVATE)
    val enrolled get() = prefs.contains("token")
    val active get() = prefs.getBoolean("active", false) && enrolled && prefs.getBoolean("privacy_v3", false) && !policyPending
    val policyPending get() = prefs.getBoolean("policy_pending", false)
    val selectedAccounts get() = SimKey.decode(prefs.getString("selected_accounts", "[]")!!)
    fun upgradePrivacy(context: Context) {
        if (!prefs.getBoolean("privacy_v3", false)) {
            prefs.edit().putBoolean("active", false).putBoolean("privacy_v3", true).putString("selected_accounts", "[]").putLong("pending_uploads", 0).remove("performance").commit()
            CallQueue(context).use { it.clear() }
            status("Select work SIMs and accept the updated disclosure before sharing. Old pending uploads have been discarded for privacy.")
        }
    }
    val url get() = prefs.getString("url", "")!!
    val employee get() = prefs.getString("employee", "")!!
    val since get() = prefs.getLong("since", Long.MAX_VALUE)
    val token: String get() {
        val encoded = prefs.getString("token", null) ?: return ""
        val parts = encoded.split(":")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    }
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("callsync_device", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("callsync_device", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun save(url: String, token: String, employee: String, since: Long) {
        ReportRepository.clear(this)
        AttendanceClient.clear(this)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val bytes = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val encrypted = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(bytes, Base64.NO_WRAP)
        prefs.edit().putString("url", url).putString("token", encrypted).putString("employee", employee)
            .putLong("since", since).putLong("scan", since).putBoolean("active", false).putBoolean("privacy_v3", true)
            .putString("selected_accounts", "[]").putBoolean("report_access_denied", false).putBoolean("policy_pending", false).putLong("pending_uploads", 0).remove("performance").commit()
    }
    fun status(message: String) { prefs.edit().putString("status", message).apply() }
}
