package com.notifytechai.callsync

import android.app.DatePickerDialog
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Explicit attendance actions. Call/SIM permissions and sharing state do not gate attendance. */
class AttendanceActivity : AppCompatActivity() {
    private lateinit var settings: Settings
    private lateinit var ui: AppUi
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private var start = today().minusDays(6)
    private var end = today()
    private var data: JSONObject? = null
    private var error: String? = null
    private var receipt: String? = null
    private var busy = false
    private var loadJob: Job? = null
    private var generation = 0
    private var shown = 14
    private fun today() = LocalDate.now(ZoneId.of("Asia/Kolkata"))
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        delegate.localNightMode = when (settings.prefs.getString("appearance", "system")) {
            "dark" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
            "light" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
            else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (savedInstanceState != null) {
            start = runCatching { LocalDate.parse(savedInstanceState.getString("start")) }.getOrDefault(start)
            end = runCatching { LocalDate.parse(savedInstanceState.getString("end")) }.getOrDefault(end)
        }
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        ui = AppUi(this, dark)
        val root = ui.vertical().apply { setBackgroundColor(ui.canvas) }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = ui.canvas
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, i ->
            val bars = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom); i
        }
        scroll = ScrollView(this).apply { isFillViewport = true }
        val center = ui.vertical().apply { gravity = Gravity.CENTER_HORIZONTAL }
        body = ui.vertical(20)
        center.addView(body, LinearLayout.LayoutParams(ui.dp((resources.configuration.screenWidthDp - 4).coerceAtMost(640)), -2))
        scroll.addView(center); root.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        setContentView(root)
        WindowCompat.getInsetsController(window, root).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        ViewCompat.requestApplyInsets(root)
        refresh()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("start", start.toString()); outState.putString("end", end.toString())
        super.onSaveInstanceState(outState)
    }
    private fun line(parent: LinearLayout, title: String, value: String) { ui.paragraph(parent, "$title\n$value", 13f, 12, ui.ink) }
    private fun label(raw: String) = raw.replace('_', ' ').replaceFirstChar { it.uppercase() }
    private fun time(raw: String?): String = if (raw.isNullOrBlank()) "—" else ReportRepository.timeLabel(raw)
    private fun value(j: JSONObject, key: String): String? = if (j.isNull(key)) null else j.getString(key)
    private fun render() {
        val y = scroll.scrollY; body.removeAllViews()
        ui.add(body, ui.button("Back to workspace", false, "back") { if (!busy) finish() }, 20)
        ui.heading(body, "Your attendance", "Check in intentionally. Your company controls shifts, grace time and weekly offs. Call counts do not determine attendance.")
        if (!settings.enrolled) { ui.note(body, "Connect your company account in the main app first.", true); return }
        receipt?.let { ui.note(body, it) }
        error?.let { ui.note(body, it, true) }
        if (busy) ui.note(body, "Contacting your company server… No new attendance is confirmed until acknowledged.")
        val current = data?.getJSONObject("current")
        if (current != null) {
            val card = ui.card(body, 18, 16, ui.mint, false)
            ui.add(card, ui.label("SHIFT DATE · ${data!!.getString("shift_date")}"), 10)
            ui.add(card, ui.text(label(current.getString("status")), 25f, true), 12)
            if (current.getBoolean("checkout_missing")) ui.note(card, "Check-out missing. Close an eligible open shift or request a correction.", true)
            val p = current.optJSONObject("policy")
            if (p == null) ui.paragraph(card, "Attendance is not configured for this date. Ask your administrator to assign a shift.", 13f, 10)
            else {
                line(card, p.getString("name"), "${p.getString("start_time")}–${p.getString("end_time")} IST · ${p.getString("work_mode")}")
                ui.paragraph(card, "Late grace: ${p.getInt("grace_minutes")} minutes · Saved shift/date rules apply.", 12f)
            }
            line(card, "Check in", time(value(current, "check_in")))
            line(card, "Check out", time(value(current, "check_out")))
            line(card, "Elapsed check-in/out time", if (current.isNull("duration_seconds")) "Available after checkout" else UiRules.duration(current.getDouble("duration_seconds")))
            ui.paragraph(card, "Server snapshot: ${time(data!!.getString("server_time"))}", 11f, 0)
            if (error == null && !busy && AttendanceClient.pending(settings, "punch") == null) {
                val canIn = data!!.getBoolean("can_check_in"); val canOut = data!!.getBoolean("can_check_out")
                val action = if (canOut) "out" else "in"
                val b = ui.button(if (canOut) "Check Out" else "Check In", true, "clock") { confirmPunch(action) }
                ui.enabled(b, canIn || canOut); ui.add(body, b, 12)
                if (!canIn && !canOut) ui.paragraph(body, "Action unavailable: check shift assignment, working day, time window or completed/open attendance. For a missed day, request a correction.", 12f)
            }
        }
        for ((kind, title) in listOf("punch" to "Retry unconfirmed attendance action", "correction" to "Retry unconfirmed correction request")) {
            AttendanceClient.pending(settings, kind)?.let { pending ->
                ui.note(body, "An earlier $kind request has no confirmed response on this device. It may already exist on the server. Retrying uses its original ID; it will not backdate an offline tap.", true)
                val retry = ui.button(title, false, "refresh") { send(kind, pending) }; ui.enabled(retry, !busy); ui.add(body, retry, 12)
            }
        }
        val refresh = ui.button("Refresh server status", false, "refresh") { refresh() }; ui.enabled(refresh, !busy); ui.add(body, refresh, 18)
        ui.note(body, "No location, selfie or physical-presence verification. Duration is elapsed check-in/out time, not payroll or verified productive hours. Check-in opens 2 hours before shift and closes at shift end. No automatic offline punches.")
        ui.add(body, ui.text("Your history & corrections", 20f, true), 12)
        val presets = ui.row()
        ui.pill(presets, "7 days", false) { if (!busy) { start = today().minusDays(6); end = today(); refresh() } }
        ui.pill(presets, "30 days", false) { if (!busy) { start = today().minusDays(29); end = today(); refresh() } }
        ui.add(body, presets, 12)
        ui.add(body, ui.button("From: $start", false, "calendar") { if (!busy) pick(true) }, 8)
        ui.add(body, ui.button("Through: $end", false, "calendar") { if (!busy) pick(false) }, 14)
        if (!UiRules.validRange(start, end)) ui.note(body, "End must follow start; maximum 366 inclusive days.", true)
        val rows = data?.optJSONArray("rows")
        if (rows != null) {
            for (i in (rows.length() - 1 downTo 0).take(shown)) {
                val r = rows.getJSONObject(i); val c = ui.card(body)
                ui.add(c, ui.text("${r.getString("date")} · ${label(r.getString("status"))}", 15f, true), 10)
                ui.paragraph(c, "In: ${time(value(r, "check_in"))}\nOut: ${time(value(r, "check_out"))}", 12f)
                if (!r.isNull("pending_correction")) ui.note(c, "Correction awaiting admin approval.")
                val day = LocalDate.parse(r.getString("date"))
                if (day <= today() && day >= today().minusDays(366) && !r.isNull("policy") && r.isNull("pending_correction")) {
                    val request = ui.button("Request time correction", false, "clock") { correctionDialog(r) }
                    ui.enabled(request, !busy && AttendanceClient.pending(settings, "correction") == null); ui.add(c, request)
                }
            }
            if (rows.length() > shown) ui.add(body, ui.button("Show more days", false, "arrow") { shown += 30; render() }, 12)
        }
        val requests = data?.optJSONArray("requests")
        if (requests != null && requests.length() > 0) {
            ui.add(body, ui.text("Correction decisions", 17f, true), 12)
            for (i in 0 until requests.length()) {
                val r = requests.getJSONObject(i); val c = ui.card(body)
                ui.paragraph(c, "${r.getString("date")} · ${label(r.getString("status"))}\n${r.getString("reason")}", 12f, 8)
                value(r, "decision_reason")?.let { ui.paragraph(c, "Admin: $it", 12f, 0) }
            }
        }
        ui.paragraph(body, "Use admin correction for missing entries. Weekly off/leave and attendance do not change your separate call targets or SIM sharing.", 11f, 0)
        scroll.post { scroll.scrollTo(0, y) }
    }
    private fun refresh() {
        if (busy) return
        loadJob?.cancel(); generation++; val g = generation
        if (!settings.enrolled || !UiRules.validRange(start, end)) { data = null; render(); return }
        busy = true; data = null; error = null; shown = 14; render()
        loadJob = lifecycleScope.launch {
            try { val result = AttendanceClient.load(applicationContext, start, end); if (g == generation) data = result
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { if (g == generation) { data = null; error = AttendanceClient.error(e) }
            } finally { if (g == generation) { busy = false; render() } }
        }
    }
    private fun pick(from: Boolean) {
        val d = if (from) start else end
        DatePickerDialog(this, { _, y, m, day ->
            if (from) start = LocalDate.of(y, m + 1, day) else end = LocalDate.of(y, m + 1, day)
            refresh()
        }, d.year, d.monthValue - 1, d.dayOfMonth).show()
    }
    private fun confirmPunch(action: String) {
        if (busy) return
        AlertDialog.Builder(this).setTitle(if (action == "in") "Confirm check-in?" else "Confirm check-out?")
            .setMessage("Attendance uses the server's receipt time in IST, not a backdated phone timestamp. Internet and a running server are required. This is independent of SIM call sharing.")
            .setPositiveButton("Confirm") { _, _ -> send("punch", JSONObject().put("request_id", UUID.randomUUID().toString()).put("action", action)) }
            .setNegativeButton("Cancel", null).show()
    }
    private fun send(kind: String, payload: JSONObject) {
        if (busy) return
        busy = true; error = null; render()
        lifecycleScope.launch {
            try {
                val response = AttendanceClient.send(applicationContext, kind, payload)
                receipt = if (kind == "punch") "Server confirmed check-${response.getString("action")} at ${time(response.getString("server_time"))}. Refresh shows the latest attendance state." else "Correction request received: ${response.getString("status")}. Only admin approval changes attendance."
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { data = null; receipt = null; error = AttendanceClient.error(e)
            } finally { busy = false; render() }
            if (error == null) refresh()
        }
    }
    private fun correctionDialog(row: JSONObject) {
        if (busy) return
        val content = ui.vertical(18)
        ui.paragraph(content, "Shift date ${row.getString("date")}. Enter IST timestamps as YYYY-MM-DD HH:mm. For night shifts, checkout may be the next date. Future timestamps are not accepted.", 12f)
        val inputFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(java.time.format.ResolverStyle.STRICT)
        fun draft(key: String) = value(row, key)?.let { runCatching { java.time.Instant.parse(it).atZone(ZoneId.of("Asia/Kolkata")).format(inputFormat) }.getOrNull() }.orEmpty()
        val ci = ui.field(content, "Requested check in (IST)", "YYYY-MM-DD HH:mm", draft("check_in"))
        val co = ui.field(content, "Requested check out (optional)", "YYYY-MM-DD HH:mm", draft("check_out"))
        val reason = ui.field(content, "Reason", "Explain the missing/wrong entry")
        val dialog = AlertDialog.Builder(this).setTitle("Request correction").setView(ScrollView(this).apply { addView(content) }).setPositiveButton("Submit request", null).setNegativeButton("Cancel", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val z = ZoneId.of("Asia/Kolkata")
                    val checkIn = LocalDateTime.parse(ci.text.toString().trim(), inputFormat).atZone(z).toInstant()
                    val checkOut = co.text.toString().trim().takeIf { it.isNotEmpty() }?.let { LocalDateTime.parse(it, inputFormat).atZone(z).toInstant() }
                    require(reason.text.toString().trim().length in 3..400) { "Reason must be 3–400 characters." }
                    require(checkOut == null || checkOut > checkIn) { "Checkout must be after check-in." }
                    val payload = JSONObject().put("request_id", UUID.randomUUID().toString()).put("date", row.getString("date")).put("check_in", checkIn.toString()).put("check_out", checkOut?.toString() ?: JSONObject.NULL).put("reason", reason.text.toString().trim())
                    dialog.dismiss(); send("correction", payload)
                } catch (e: Exception) { reason.error = e.message ?: "Check timestamps and reason." }
            }
        }
        dialog.show()
    }
}
