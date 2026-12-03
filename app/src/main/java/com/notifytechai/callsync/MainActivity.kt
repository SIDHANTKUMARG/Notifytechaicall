package com.notifytechai.callsync

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.notifytechai.callsync.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.text.DateFormat
import java.util.Date

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var settings: Settings
    private var openSimChooser = false
    private var busy = false
    private val permissions = arrayOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS)
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasPermissions()) {
            if (openSimChooser) chooseSims() else if (settings.active || settings.policyPending) SyncWorker.schedule(this)
        } else settings.status("Call permissions are missing. Grant Call logs and Phone in Settings to select and verify work SIMs.")
        openSimChooser = false
        render()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        settings = Settings(this)
        settings.upgradePrivacy(this)
        binding.btnSims.setOnClickListener { chooseSims() }
        binding.btnPerformance.setOnClickListener { startActivity(Intent(this, PerformanceActivity::class.java)) }
        binding.btnEnroll.setOnClickListener { enroll() }
        binding.btnSync.setOnClickListener {
            if (settings.selectedAccounts.isEmpty()) chooseSims()
            else if (settings.policyPending) SyncWorker.schedule(this)
            else if (!settings.active) settings.status("Sharing is paused. Resume sharing first.") else requestPermissionsAndSync()
            render()
        }
        binding.btnPause.setOnClickListener {
            val resume = !settings.prefs.getBoolean("active", false)
            AlertDialog.Builder(this).setTitle(if (resume) "Resume call sharing?" else "Pause call sharing?")
                .setMessage(if (resume) "Calls starting from now will be shared. Calls from the paused period will not be uploaded."
                else "Future collection stops and pending local records are discarded. Uploads already in flight may finish. Previously uploaded records remain with your company.")
                .setPositiveButton(if (resume) "Resume" else "Pause") { _, _ -> changeSharing(resume) }
                .setNegativeButton("Cancel", null).show()
        }
        binding.btnDisconnect.setOnClickListener {
            AlertDialog.Builder(this).setTitle("Disconnect this device?")
                .setMessage("This clears your local token and pending data. A new enrollment code will be needed. Uploaded records are not deleted. If offline, ask your administrator to revoke the old device in the dashboard.")
                .setPositiveButton("Disconnect") { _, _ -> disconnect() }.setNegativeButton("Cancel", null).show()
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) { render(); delay(2500) }
            }
        }
        if ((settings.active || settings.policyPending) && hasPermissions()) SyncWorker.schedule(this)
        render()
    }
    private fun hasPermissions() = permissions.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    private fun requestPermissionsAndSync() {
        if (hasPermissions()) {
            if (settings.selectedAccounts.isEmpty()) chooseSims()
            else { SyncWorker.schedule(this); settings.status("Sync requested. Only selected work SIMs will be shared.") }
        } else if (settings.prefs.getBoolean("asked_permissions_v031", false) && permissions.any { !shouldShowRequestPermissionRationale(it) && ContextCompat.checkSelfPermission(this,it)!=PackageManager.PERMISSION_GRANTED }) {
            AlertDialog.Builder(this).setTitle("Grant call permissions")
                .setMessage("Enable Call logs and Phone access in app settings. On some private APK installers, restricted call-log access may require administrator/installer support.")
                .setPositiveButton("Open Settings") { _, _ -> startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
                .setNegativeButton("Cancel", null).show()
        } else {
            settings.prefs.edit().putBoolean("asked_permissions_v031", true).apply()
            permissionLauncher.launch(permissions)
        }
    }
    private fun enroll() {
        if (!binding.cbConsent.isChecked) { settings.status("Read the disclosure and tick the consent checkbox before connecting."); render(); return }
        val url = binding.etServer.text.toString().trim().trimEnd('/')
        val uri = Uri.parse(url)
        if (uri.scheme != "https" || uri.host.isNullOrBlank() || !uri.userInfo.isNullOrEmpty() || !uri.query.isNullOrEmpty() || !uri.fragment.isNullOrEmpty() || !uri.path.isNullOrEmpty()) {
            settings.status("Enter only your trusted HTTPS server origin, for example https://calls.yourcompany.com"); render(); return
        }
        val code = binding.etCode.text.toString().trim()
        if (code.length < 20) { settings.status("Enter the one-time code provided by your administrator."); render(); return }
        binding.btnEnroll.isEnabled = false
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val r = Api.post(url, "/api/device/enroll", JSONObject().put("code",code).put("label", "${Build.MANUFACTURER} ${Build.MODEL}").put("consent",true).put("consent_version","1.1"))
                    CallQueue(applicationContext).use { it.clear() }
                    settings.save(url, r.getString("token"), r.getString("employee_name"), Instant.parse(r.getString("collect_from")).toEpochMilli())
                    r
                }
                binding.etCode.text?.clear()
                settings.status("Connected as ${result.getString("employee_name")}. Grant permissions to start syncing.")
                chooseSims()
            } catch (e: Exception) { settings.status(if (e is ApiError) "Enrollment failed: ${e.message}" else "Could not connect. Check the trusted HTTPS URL and connectivity.") }
            finally { binding.btnEnroll.isEnabled = true; render() }
        }
    }
    private fun chooseSims() {
        if (busy) return
        if (!hasPermissions()) {
            openSimChooser = true
            requestPermissionsAndSync()
            return
        }
        try {
            val snapshot = SimAccounts.snapshot(this)
            val chosen = BooleanArray(snapshot.accounts.size) // Explicit consent: never preselect all SIMs.
            val labels = snapshot.accounts.mapIndexed { index, a -> "${index + 1}. ${a.label}" }.toTypedArray()
            val dialog = AlertDialog.Builder(this).setTitle("Choose WORK SIM accounts")
                .setMultiChoiceItems(labels, chosen) { _, i, checked -> chosen[i] = checked }
                .setPositiveButton("Review selection", null).setNegativeButton("Cancel", null).create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val selected = snapshot.accounts.filterIndexed { i, _ -> chosen[i] }
                    if (selected.isEmpty()) { settings.status("Select at least one work SIM. Nothing is shared without a selection."); render(); return@setOnClickListener }
                    dialog.dismiss()
                    AlertDialog.Builder(this).setTitle("Confirm selected-SIM sharing")
                        .setMessage("Share call metadata ONLY for:\n\n" + selected.joinToString("\n") { it.label } +
                            "\n\nAndroid grants whole-call-log access; this app filters exact SIM accounts before queueing. Unselected or unknown accounts are excluded. Account order may differ from physical SIM slots: verify with work and personal test calls. All calls on the selected SIM, including personal calls, may be shared.\n\nPending uploads are discarded. Sharing starts only after server acknowledgement; earlier calls are not backfilled. In-flight requests may finish. Uploaded history stays with your company. Consent disclosure 1.1.")
                        .setPositiveButton("I consent — use these SIMs") { _, _ -> updateSharing(selected, snapshot.fingerprint, true) }
                        .setNegativeButton("Cancel", null).show()
                }
            }
            dialog.show()
        } catch (e: Exception) {
            settings.status("Cannot verify SIM accounts. No new SIM selection saved. Check Phone permission, active SIMs, and device support. " + e.message.orEmpty())
            render()
        }
    }
    private fun changeSharing(resume: Boolean) {
        if (resume && !SimAccounts.verified(this, settings)) { chooseSims(); return }
        updateSharing(settings.selectedAccounts, settings.prefs.getString("sim_fingerprint", "")!!, resume)
    }
    private fun updateSharing(accounts: List<SimKey>, fingerprint: String, enabled: Boolean) {
        settings.prefs.edit().putBoolean("active", false).commit()
        SyncWorker.cancel(this)
        busy = true
        render()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SyncWorker.stateLock.withLock { Sharing.configure(applicationContext, settings, accounts, fingerprint, enabled) }
                }
                SyncWorker.schedule(this@MainActivity)
            } finally { busy = false; render() }
        }
    }
    private fun disconnect() {
        settings.prefs.edit().putBoolean("active", false).commit()
        SyncWorker.cancel(this)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                SyncWorker.stateLock.withLock {
                    runCatching { Api.post(settings.url, "/api/device/disconnect", JSONObject(), settings.token) }
                    CallQueue(applicationContext).use { it.clear() }
                    settings.prefs.edit().clear().commit()
                }
            }
            render()
        }
    }
    private fun render() {
        val enrolled = settings.enrolled
        binding.enrollmentForm.visibility = if (enrolled) View.GONE else View.VISIBLE
        binding.connectedControls.visibility = if (enrolled) View.VISIBLE else View.GONE
        binding.tvIdentity.text = if (enrolled) settings.employee else "Connect your employee account"
        binding.tvServer.text = settings.url
        binding.btnPause.text = if (settings.prefs.getBoolean("active", false)) "Pause sharing" else "Resume sharing"
        binding.btnSims.isEnabled = !busy
        binding.btnPause.isEnabled = !busy
        binding.btnDisconnect.isEnabled = !busy
        val labels = settings.selectedAccounts.joinToString("\n") { "✓ ${it.label}" }
        binding.tvSimStatus.text = if (labels.isEmpty()) "No work SIM selected. No call collection." else "Selected work SIMs:\n$labels\nUnknown/unselected SIM calls are excluded. Verify attribution with test calls."

        val last = settings.prefs.getLong("last_sync", 0)
        val state = if (!enrolled) "Not connected. No call data is collected." else if (settings.policyPending) "SIM configuration pending — collection stopped" else if (settings.active) "Selected-SIM sharing enabled" else "Sharing paused"
        binding.tvStatus.text = state + "\n\n" + settings.prefs.getString("status", "") + "\n\nPending selected-SIM uploads (last check): ${settings.prefs.getLong("pending_uploads", 0)}" +
            if (last > 0) "\n\nLast server contact: ${DateFormat.getDateTimeInstance().format(Date(last))}" else ""
    }
}
