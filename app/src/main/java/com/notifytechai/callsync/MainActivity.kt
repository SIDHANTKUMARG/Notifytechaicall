package com.notifytechai.callsync

import android.app.DatePickerDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Native, data-driven employee workspace. Never shows design-preview metrics in the real app. */
class MainActivity : AppCompatActivity() {
    private lateinit var settings: Settings
    private lateinit var ui: AppUi
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private lateinit var nav: LinearLayout
    private var tab = "home"
    private var setup = false
    private var step = 0
    private var consent = false
    private var serverDraft = ""
    private var codeDraft = ""
    private var busy = false
    private var enrolling = false
    private var permissionNext: (() -> Unit)? = null
    private var snapshot: SimSnapshot? = null
    private var accountError: String? = null
    private var accountsLoading = false
    private var selectionDraft = mutableSetOf<Pair<String, String>>()
    private var accountJob: Job? = null
    private var dayLoad = ReportLoad(null)
    private var weekLoad = ReportLoad(null)
    private var rangeLoad = ReportLoad(null)
    private var homeLoading = false
    private var rangeLoading = false
    private var homeJob: Job? = null
    private var reportJob: Job? = null
    private var reportStart = today()
    private var reportEnd = today()
    private var shownDays = 30
    private var homeGeneration = 0
    private var reportGeneration = 0
    private var lastObservedSync = 0L
    private var observedDay = today()
    private var statusView: TextView? = null
    private var syncButton: View? = null
    private var serverInput: EditText? = null
    private var codeInput: EditText? = null
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "report_access_denied") runOnUiThread { if (!busy && !enrolling) render(true) }
        else if (key in setOf("active", "policy_pending", "status", "pending_uploads", "last_sync")) runOnUiThread { refreshStatus() }
    }
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val next = permissionNext; permissionNext = null
        if (AppPermissions.granted(this)) {
            if (next != null) next() else if (setup && step == 3) { step = 4; openAccounts() } else render()
        } else {
            settings.status("Call Log and Phone/phone-number access are required to verify selected SIMs. Sharing cannot start. Open Android app settings if access was denied.")
            render()
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        settings.upgradePrivacy(this)
        tab = savedInstanceState?.getString("tab") ?: intent.getStringExtra("open_tab") ?: "home"
        if (tab !in setOf("home", "reports", "privacy", "settings")) tab = "home"
        setup = !settings.enrolled || savedInstanceState?.getBoolean("setup", false) == true
        step = if (settings.enrolled) savedInstanceState?.getInt("step", 3)?.coerceIn(3, 5) ?: 3 else 0
        if (savedInstanceState != null) {
            reportStart = runCatching { LocalDate.parse(savedInstanceState.getString("report_start")) }.getOrDefault(today())
            reportEnd = runCatching { LocalDate.parse(savedInstanceState.getString("report_end")) }.getOrDefault(today())
        }
        delegate.localNightMode = when (settings.prefs.getString("appearance", "system")) {
            "dark" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
            "light" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
            else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        createShell()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    busy || enrolling -> toast("Please wait for the current action to finish.")
                    setup && !settings.enrolled && step > 0 -> { step--; render() }
                    setup && settings.enrolled -> { setup = false; navigate("home") }
                    tab != "home" -> navigate("home")
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
                }
            }
        })
        if (settings.enrolled) {
            loadCachedHome()
            rangeLoad = ReportRepository.cached(this, "selected", reportStart, reportEnd)
            refreshHome()
            if (tab == "reports") refreshReport()
            if ((setup && step == 4) || (!setup && tab == "privacy")) openAccounts() else render()
            if (settings.active || settings.policyPending) SyncWorker.schedule(this)
        } else render()
        lastObservedSync = settings.prefs.getLong("last_sync", 0)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(3000)
                    if (!settings.enrolled) continue
                    refreshStatus()
                    val sync = settings.prefs.getLong("last_sync", 0)
                    if (sync != lastObservedSync || today() != observedDay) {
                        lastObservedSync = sync; observedDay = today(); refreshHome()
                        if (!setup && tab == "reports") refreshReport()
                    }
                }
            }
        }
    }
    override fun onStart() { super.onStart(); settings.prefs.registerOnSharedPreferenceChangeListener(prefsListener) }
    override fun onStop() { settings.prefs.unregisterOnSharedPreferenceChangeListener(prefsListener); super.onStop() }
    override fun onResume() { super.onResume(); if (::settings.isInitialized) refreshStatus() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("tab", tab); outState.putBoolean("setup", setup); outState.putInt("step", step)
        outState.putString("report_start", reportStart.toString()); outState.putString("report_end", reportEnd.toString())
        // Enrollment codes and consent are never saved into the Android instance-state bundle.
        super.onSaveInstanceState(outState)
    }
    private fun today() = LocalDate.now(ZoneId.of("Asia/Kolkata"))
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    private fun createShell() {
        val dark = when (settings.prefs.getString("appearance", "system")) {
            "dark" -> true; "light" -> false
            else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        ui = AppUi(this, dark)
        root = ui.vertical().apply { setBackgroundColor(ui.canvas) }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = ui.card
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
        }
        scroll = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; clipToPadding = false }
        val center = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        body = ui.vertical(22)
        val width = (resources.configuration.screenWidthDp - 4).coerceAtMost(640)
        center.addView(body, LinearLayout.LayoutParams(ui.dp(width), -2))
        scroll.addView(center)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        nav = ui.row().apply { setBackgroundColor(ui.card); setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8)) }
        root.addView(nav, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        // Android 11+ obtains the controller from DecorView. Install content before requesting it.
        WindowCompat.getInsetsController(window, root).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        ViewCompat.requestApplyInsets(root)
    }
    private fun render(preserveScroll: Boolean = false) {
        val y = if (preserveScroll) scroll.scrollY else 0
        if (settings.prefs.getBoolean("report_access_denied", false)) {
            val denied = ReportLoad(null, error = "Server access denied. Verify server access/enrollment and refresh; cached reports are hidden.")
            dayLoad = denied; weekLoad = denied; rangeLoad = denied
        }
        body.removeAllViews(); statusView = null; syncButton = null; serverInput = null; codeInput = null
        nav.visibility = if (setup) View.GONE else View.VISIBLE
        if (setup) renderSetup() else when (tab) {
            "home" -> renderHome(); "reports" -> renderReports(); "privacy" -> renderPrivacy(); else -> renderSettings()
        }
        renderNav(); refreshStatus(); if (y > 0) scroll.post { scroll.scrollTo(0, y) } else scroll.scrollTo(0, 0)
    }
    private fun renderNav() {
        nav.removeAllViews()
        for ((name, label, icon) in listOf(Triple("home", "Home", "grid"), Triple("reports", "Reports", "chart"), Triple("privacy", "Privacy", "shield"), Triple("settings", "Settings", "settings"))) {
            val cell = ui.vertical().apply {
                gravity = Gravity.CENTER; minimumHeight = ui.dp(58); isFocusable = true; contentDescription = "$label tab"; isSelected = tab == name
                setPadding(0, ui.dp(6), 0, ui.dp(6)); background = ui.shape(if (tab == name) ui.mint else ui.card, 11)
                setOnClickListener { navigate(name) }
            }
            ui.add(cell, ui.icon(icon, if (tab == name) ui.positive else ui.muted), 5, width = 20, height = 20)
            ui.add(cell, ui.text(label, 11.5f, tab == name, if (tab == name) ui.positive else ui.muted).apply { gravity = Gravity.CENTER })
            nav.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(2); marginEnd = ui.dp(2) })
        }
    }
    private fun navigate(next: String) {
        if (busy || enrolling) { toast("Please wait for the current action."); return }
        if (!settings.enrolled) { setup = true; render(); return }
        setup = false; tab = next
        if (next == "privacy") openAccounts() else {
            render()
            if (next == "home") refreshHome() else if (next == "reports") refreshReport()
        }
    }
    private fun pageHeader(title: String, subtitle: String? = null) {
        val r = ui.row(); ui.add(r, ui.text(title, 27f, true), width = 0, weight = 1f)
        ui.add(r, ui.iconButton("info", "Privacy and reporting information") { info() }, width = 48, height = 48)
        ui.add(body, r, 10)
        if (subtitle != null) ui.paragraph(body, subtitle, 14f, 19)
    }
    private fun refreshStatus() {
        if (!::settings.isInitialized || !::ui.isInitialized) return
        val title = when {
            !settings.enrolled -> "Not connected"
            settings.policyPending -> "SIM settings pending · collection stopped"
            !AppPermissions.granted(this) -> "Permission required · collection unavailable"
            settings.selectedAccounts.isEmpty() -> "Select work SIMs · no collection"
            settings.active -> "Selected-SIM sharing enabled"
            else -> "Sharing paused · no new collection"
        }
        val last = settings.prefs.getLong("last_sync", 0)
        val lastLabel = if (last > 0) ReportRepository.timeLabel(Instant.ofEpochMilli(last).toString()) else "No successful upload yet"
        val pending = settings.prefs.getLong("pending_uploads", 0)
        statusView?.text = "$title\n$lastLabel · $pending pending (last check)"
        syncButton?.let { ui.enabled(it, !busy && settings.enrolled && (settings.active || settings.policyPending)) }
    }
    private fun statusCard(parent: LinearLayout = body) {
        val c = ui.card(parent, 13, 16)
        statusView = ui.text("Checking sharing status…", 13f, false, ui.muted)
        ui.add(c, statusView!!)
        c.contentDescription = "Device sharing and last successful upload status"
        c.setOnClickListener { showSyncDetails() }; c.isFocusable = true
    }
    private fun renderHome() {
        val brand = ui.row()
        val mark = ui.text("↗", 28f, true, Color.WHITE).apply { gravity = Gravity.CENTER; background = ui.shape(ui.green, 10) }
        ui.add(brand, mark, width = 34, height = 36)
        ui.add(brand, ui.text("NotifyTechAI", 21f, true).apply { setPadding(ui.dp(9), 0, 0, 0) }, width = 0, weight = 1f)
        val avatar = ui.text(UiRules.initials(settings.employee), 12f, true, ui.positive).apply {
            gravity = Gravity.CENTER; background = ui.shape(ui.mint, 24); minimumHeight = ui.dp(48); contentDescription = "Open your profile and settings"; isFocusable = true; setOnClickListener { navigate("settings") }
        }
        ui.add(brand, avatar, width = 48, height = 48); ui.add(body, brand, 25)
        ui.add(body, ui.label(today().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH))), 9)
        val first = settings.employee.trim().substringBefore(' ').ifEmpty { "there" }
        val hour = java.time.ZonedDateTime.now(ZoneId.of("Asia/Kolkata")).hour
        ui.add(body, ui.text("${if (hour < 12) "Good morning" else if (hour < 17) "Good afternoon" else "Good evening"}, $first.", 28f, true), 8)
        ui.paragraph(body, "Here's how your workday is shaping up.", 14f, 18)
        statusCard()
        ui.add(body, ui.button("Attendance · Check In / Check Out", false, "calendar") { startActivity(Intent(this, AttendanceActivity::class.java)) }, 16)
        if (settings.selectedAccounts.isEmpty()) {
            ui.note(body, "Choose and verify your work-SIM accounts before sharing. Unselected/unknown accounts must be excluded.")
            ui.add(body, ui.button("Finish work-SIM setup", false, "sim") { navigate("privacy") }, 16)
        }
        showLoadNotice(dayLoad, homeLoading)
        val r = dayLoad.report; val m = r?.metrics; val day = r?.days?.find { it.date == today().toString() }
        val target = day?.outgoing?.target
        val hero = ui.card(body, 19, 22, ui.green, false)
        ui.add(hero, ui.text(if (day?.dayOff == true) "TODAY · DAY OFF / LEAVE" else "TODAY'S OUTGOING CALL TARGET", 11f, true, ui.accent), 16)
        val row = ui.row()
        val left = ui.vertical()
        ui.add(left, ui.text(if (m == null) "—" else if (target != null) "${m.outgoing} / $target" else "${m.outgoing}", 34f, true, Color.WHITE), 7)
        ui.add(left, ui.text(if (m == null) "Awaiting server report" else "Outgoing calls uploaded", 12f, false, ui.accent))
        ui.add(row, left, width = 0, weight = 1f)
        ui.add(row, TargetRing(this, if (day?.dayOff == true) null else day?.outgoing?.percentage, ui.accent, AppUi.color("#3B6550")), width = 85, height = 85)
        ui.add(hero, row)
        ui.divider(hero)
        val goalText = when {
            m == null -> "Sync or refresh to load your real progress."
            day?.dayOff == true -> "No target required today. Actual calls are still shown."
            target == null -> "No outgoing goal set. Ask your administrator to assign one."
            else -> "${day.outgoing.remaining ?: 0} calls remaining to reach your goal"
        }
        ui.add(hero, ui.text(goalText, 12f, false, ui.accent), 12)
        ui.add(hero, ui.button("View my report", false, "arrow") { navigate("reports") })
        ui.add(body, ui.text("Every connection counts", 16f, true), 13)
        ui.twoStats(body, Triple("Unique numbers", m?.unique?.toString() ?: "—", "Distinct within today"), Triple("Connected calls", m?.connected?.toString() ?: "—", "Positive-duration calls"), "unique", "phone")
        ui.twoStats(body, Triple("Total talk time", m?.let { UiRules.duration(it.talk) } ?: "—", "Incoming + outgoing"), Triple("Avg. talk time", m?.let { UiRules.duration(it.average) } ?: "—", "Across connected calls"), "clock", "chart")
        ui.space(body, 9)
        val chart = ui.card(body)
        ui.add(chart, ui.text("Your calling rhythm", 14f, true), 5)
        ui.paragraph(chart, "Outgoing calls · last 7 days · IST", 11f, 14)
        if (weekLoad.report == null) ui.paragraph(chart, if (homeLoading) "Loading actual calling activity…" else "No chart available. Refresh when connected.", 12f, 0)
        else {
            ui.add(chart, ActivityBars(this, weekLoad.report!!.days, ui), height = 105)
            if (weekLoad.stale) ui.paragraph(chart, "Saved chart · may be out of date", 11f, 0)
        }
        syncButton = ui.button("Sync selected-SIM calls", false, "refresh") { syncNow() }
        ui.add(body, syncButton!!, 10)
        ui.add(body, ui.button(if (homeLoading) "Refreshing report…" else "Refresh my report", false, "chart") { refreshHome(force = true) }, 12)
        ui.paragraph(body, "Reports exclude pending uploads. Android scheduling and connectivity can delay capture. Historical pre-update records may include all SIMs.", 11f, 0)
    }
    private fun showLoadNotice(load: ReportLoad, loading: Boolean, parent: LinearLayout = body) {
        when {
            load.report == null && loading -> ui.note(parent, "Loading your server-synced report…")
            load.report == null -> ui.note(parent, load.error ?: "No report loaded yet. Connect to your server and refresh. Missing data is not shown as zero activity.", true)
            load.stale -> ui.note(parent, "SAVED / STALE COPY · ${ReportRepository.timeLabel(load.report.serverTime)}\n${load.error ?: "Refreshing from the server…"}", true)
            else -> ui.paragraph(parent, "Server snapshot · ${ReportRepository.timeLabel(load.report.serverTime)}", 11f, 13)
        }
    }
    private fun loadCachedHome() {
        dayLoad = ReportRepository.cached(this, "home_today", today(), today())
        weekLoad = ReportRepository.cached(this, "home_week", today().minusDays(6), today())
    }
    private fun refreshHome(force: Boolean = false) {
        if (!settings.enrolled || (homeLoading && !force)) return
        homeJob?.cancel(); homeGeneration++; val generation = homeGeneration; val date = today()
        if (dayLoad.report?.start != date.toString()) dayLoad = ReportRepository.cached(this, "home_today", date, date)
        if (weekLoad.report?.end != date.toString()) weekLoad = ReportRepository.cached(this, "home_week", date.minusDays(6), date)
        homeLoading = true
        if (!setup && tab == "home") render(true)
        homeJob = lifecycleScope.launch {
            try {
                val results = coroutineScope {
                    val day = async { ReportRepository.load(applicationContext, "home_today", date, date) }
                    val week = async { ReportRepository.load(applicationContext, "home_week", date.minusDays(6), date) }
                    day.await() to week.await()
                }
                if (generation == homeGeneration) { dayLoad = results.first; weekLoad = results.second }
            } finally {
                if (generation == homeGeneration) {
                    homeLoading = false
                    if (isActive && !setup && tab == "home") render(true)
                }
            }
        }
    }
    private fun renderReports() {
        pageHeader("Your performance", "Your own uploaded activity, grouped by call start time in India Standard Time.")
        val segments = ui.row().apply { setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)); background = ui.shape(ui.mint, 11) }
        ui.pill(segments, "Today", reportStart == today() && reportEnd == today()) { reportStart = today(); reportEnd = today(); refreshReport() }
        ui.pill(segments, "Yesterday", reportStart == today().minusDays(1) && reportEnd == reportStart) { reportStart = today().minusDays(1); reportEnd = reportStart; refreshReport() }
        ui.pill(segments, "7 days", reportStart == today().minusDays(6) && reportEnd == today()) { reportEnd = today(); reportStart = reportEnd.minusDays(6); refreshReport() }
        ui.add(body, segments, 12)
        val dates = ui.row()
        val start = ui.button("From: ${shortDate(reportStart)}", false, "calendar") { pickDate(true) }
        val end = ui.button("To: ${shortDate(reportEnd)}", false, "calendar") { pickDate(false) }
        dates.addView(start, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.dp(4) })
        dates.addView(end, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(4) }); ui.add(body, dates, 13)
        if (!UiRules.validRange(reportStart, reportEnd)) {
            ui.note(body, "Choose an end date on or after start, with a maximum inclusive range of 366 days.", true); return
        }
        showLoadNotice(rangeLoad, rangeLoading)
        val report = rangeLoad.report
        if (report != null) {
            val m = report.metrics; val c = ui.card(body)
            ui.add(c, ui.label("All shared calls"), 12)
            ui.add(c, ui.text("${m.total}", 35f, true), 3)
            ui.paragraph(c, "Total ingested call records", 12f, 12)
            ui.divider(c, 0, 12)
            ui.paragraph(c, "↗ ${m.outgoing} outgoing   ·   ↙ ${m.incoming} incoming\n${m.missed} missed calls", 13f, 0, ui.ink)
            ui.twoStats(body, Triple("Unique numbers", "${m.unique}", "Distinct in whole period"), Triple("Connected calls", "${m.connected}", "Duration above zero"), "unique", "phone")
            ui.twoStats(body, Triple("Total talk time", UiRules.duration(m.talk), "Connected calls only"), Triple("Avg. talk time", UiRules.duration(m.average), "Talk time ÷ connected"), "clock", "chart")
            ui.space(body, 8); ui.add(body, ui.text("Day-wise goals & actuals", 17f, true), 12)
            ui.paragraph(body, "Daily unique numbers use all shared call types. Zero goals mean no target, not failed work. Daily uniques are not added into a period distinct count.", 12f, 15)
            for (day in report.days.reversed().take(shownDays)) {
                val row = ui.card(body, 15, 11)
                ui.add(row, ui.text(formatDay(day.date), 16f, true), 8)
                ui.paragraph(row, "${day.actual.outgoing} outgoing · ${day.actual.unique} unique · ${UiRules.duration(day.actual.talk)} talk", 12f, 12)
                if (day.dayOff) ui.note(row, "Day off / leave — not a missed target", bottom = 0)
                else if (!day.assigned) ui.paragraph(row, "No daily targets assigned", 12f, 0)
                else {
                    goalLine(row, "Outgoing calls", day.outgoing)
                    goalLine(row, "Unique numbers", day.unique)
                    goalLine(row, "Talk time", day.talk, true)
                }
            }
            if (report.days.size > shownDays) ui.add(body, ui.button("Show more days (${shownDays}/${report.days.size})", false, "arrow") { shownDays += 30; render(true) }, 12)
            ui.note(body, "Only your report is accessible here. Historical pre-0.3 records are retained and may include all SIMs. Last server upload: ${ReportRepository.timeLabel(report.lastSync)}")
        }
        ui.add(body, ui.button(if (rangeLoading) "Refreshing…" else "Refresh report", false, "refresh") { refreshReport() })
    }
    private fun goalLine(parent: LinearLayout, label: String, goal: Goal, seconds: Boolean = false) {
        fun value(v: Long) = if (seconds) UiRules.duration(v.toDouble()) else v.toString()
        if (goal.target == null) { ui.paragraph(parent, "$label · no goal set", 12f, 10); return }
        ui.paragraph(parent, "$label · ${value(goal.actual)} / ${value(goal.target)}", 13f, 6, ui.ink)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = UiRules.progress(goal.percentage ?: 0.0); progressTintList = android.content.res.ColorStateList.valueOf(ui.positive); progressBackgroundTintList = android.content.res.ColorStateList.valueOf(ui.line)
            contentDescription = "$label: ${value(goal.actual)} of ${value(goal.target)}"
        }
        ui.add(parent, bar, 5, height = 7)
        ui.paragraph(parent, "${value(goal.remaining ?: 0)} remaining · ${UiRules.percentLabel(goal.percentage ?: 0.0)}%", 11f, 12)
    }
    private fun shortDate(d: LocalDate) = d.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))
    private fun formatDay(d: String) = runCatching { LocalDate.parse(d).format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.ENGLISH)) }.getOrDefault(d)
    private fun pickDate(first: Boolean) {
        val date = if (first) reportStart else reportEnd
        DatePickerDialog(this, { _, y, m, d ->
            if (first) reportStart = LocalDate.of(y, m + 1, d) else reportEnd = LocalDate.of(y, m + 1, d)
            refreshReport()
        }, date.year, date.monthValue - 1, date.dayOfMonth).show()
    }
    private fun refreshReport() {
        reportJob?.cancel(); reportGeneration++; val generation = reportGeneration; shownDays = 30
        if (!UiRules.validRange(reportStart, reportEnd)) { rangeLoad = ReportLoad(null); rangeLoading = false; if (!setup && tab == "reports") render(); return }
        val a = reportStart; val b = reportEnd
        rangeLoad = ReportRepository.cached(this, "selected", a, b); rangeLoading = true
        if (!setup && tab == "reports") render(true)
        reportJob = lifecycleScope.launch {
            val result = ReportRepository.load(applicationContext, "selected", a, b)
            if (generation != reportGeneration) return@launch
            rangeLoad = result; rangeLoading = false
            if (!setup && tab == "reports") render(true)
        }
    }
    private fun openAccounts() {
        accountJob?.cancel(); snapshot = null; accountError = null; selectionDraft.clear(); accountsLoading = true; render()
        if (!AppPermissions.granted(this)) { accountsLoading = false; accountError = "Allow Call Log and Phone/phone-number access to list verifiable SIM accounts."; render(); return }
        accountJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { SimAccounts.snapshot(applicationContext) }
                snapshot = result
                if (!setup) selectionDraft = settings.selectedAccounts.map { it.id to it.component }.filter { key -> result.accounts.any { it.id to it.component == key } }.toMutableSet()
                if (settings.active && result.fingerprint != settings.prefs.getString("sim_fingerprint", "")) {
                    accountError = "SIM inventory changed. Sharing has been stopped; review and confirm work accounts again."
                    selectionDraft.clear(); updateSharing(emptyList(), "", false, safety = true)
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                accountError = "SIM accounts could not be verified. No fallback SIM will be used. Check permissions, enabled SIMs, distinct SIM names, and device support. ${if (e is SecurityException) "Android denied phone-account access." else e.message.orEmpty()}"
                if (settings.active) updateSharing(emptyList(), "", false, safety = true)
            } finally { accountsLoading = false; if ((setup && step == 4) || (!setup && tab == "privacy")) render(true) }
        }
    }
    private fun renderPrivacy() {
        if (setup) {
            setupHeader(4); ui.heading(body, "Keep work calls\non the work side.", "Choose only the work SIM accounts you want to share. No accounts are selected by default in setup.")
        } else {
            pageHeader("Your privacy, your choice.")
            val hero = ui.card(body, 19, 18, ui.mint, false)
            ui.add(hero, ui.icon("shield", ui.positive, 31), 13, width = 31, height = 31)
            ui.add(hero, ui.text("Share work. Keep control.", 21f, true), 8)
            ui.paragraph(hero, "Selected work-SIM accounts only. Phone labels depend on Android; verify both SIMs with controlled test calls.", 13f, 0)
            statusCard()
        }
        ui.note(body, "Android Call Log permission covers the whole log. The app filters exact account identities before queueing. Personal calls on a selected work SIM can still be shared.", warn = true)
        if (accountsLoading) { ui.note(body, "Loading verifiable SIM accounts…") }
        accountError?.let { ui.note(body, it, true) }
        if (!AppPermissions.granted(this)) ui.add(body, ui.button("Allow device access", true, "shield") { requestAccess { openAccounts() } }, 13)
        val snap = snapshot
        if (snap != null) {
            for (account in snap.accounts) {
                val key = account.id to account.component
                val c = ui.card(body, 15, 11, if (key in selectionDraft) ui.mint else ui.card)
                val r = ui.row(); ui.add(r, ui.icon("sim", ui.positive, 27), width = 28, height = 32)
                val copy = ui.vertical().apply { setPadding(ui.dp(12), 0, ui.dp(6), 0) }
                ui.add(copy, ui.text(account.label, 14f, true), 6)
                val state = ui.text(if (key in selectionDraft) "Selected for sharing" else "Not selected · not shared", 11f, false, ui.muted)
                ui.add(copy, state); ui.add(r, copy, width = 0, weight = 1f)
                val check = CheckBox(this).apply {
                    isChecked = key in selectionDraft; buttonTintList = android.content.res.ColorStateList.valueOf(ui.positive)
                    minimumWidth = ui.dp(48); minimumHeight = ui.dp(48); contentDescription = "Share calls for ${account.label}"
                    setOnCheckedChangeListener { _, selected ->
                        if (selected) selectionDraft.add(key) else selectionDraft.remove(key)
                        state.text = if (selected) "Selected for sharing" else "Not selected · not shared"
                        c.background = ui.shape(if (selected) ui.mint else ui.card, 15, ui.line)
                    }
                }
                ui.add(r, check, width = 48, height = 48); ui.add(c, r)
                c.setOnClickListener { if (!busy) check.isChecked = !check.isChecked }
                check.isEnabled = !busy
            }
            ui.add(body, ui.button(if (busy) "Saving selection…" else "Review selected accounts", true, "arrow") { reviewSelection() }, 13)
        }
        ui.add(body, ui.button("Refresh SIM accounts", false, "refresh") { if (!busy) openAccounts() }, 16)
        ui.paragraph(body, "Unselected or unknown accounts are excluded. Changing selection discards pending local records and starts a new sharing boundary after server acknowledgment. In-flight requests may finish; uploaded history remains.", 12f, 15)
        if (!setup) ui.add(body, ui.button(if (settings.prefs.getBoolean("active", false)) "Pause sharing" else "Resume selected accounts", false, if (settings.prefs.getBoolean("active", false)) "pause" else "play") { toggleSharing() })
        ui.paragraph(body, "No call audio, contact-book access, SMS or location. Account/physical-SIM attribution is OEM-dependent; not every device is supported. Do not guess when labels are ambiguous.", 11f, 0)
    }
    private fun reviewSelection() {
        if (busy) return
        val snap = snapshot ?: return
        val selected = snap.accounts.filter { it.id to it.component in selectionDraft }
        if (selected.isEmpty()) { toast("Choose at least one verified work SIM account. None is selected automatically."); return }
        AlertDialog.Builder(this).setTitle("Confirm selected-SIM sharing")
            .setMessage("Share metadata ONLY for:\n\n${selected.joinToString("\n") { it.label }}\n\nAndroid permission is whole-call-log access; this app filters exact SIM accounts. Verify attribution with controlled work and personal test calls. Personal calls made on a selected SIM may be shared.\n\nPending local records are discarded. Collection starts only after server acknowledgment; earlier calls are not backfilled. In-flight uploads may finish. Uploaded history remains under company retention rules. Disclosure 1.1.")
            .setPositiveButton("I consent — use these SIMs") { _, _ -> updateSharing(selected, snap.fingerprint, true) }
            .setNegativeButton("Cancel", null).show()
    }
    private fun renderSettings() {
        pageHeader("Your workspace")
        val profile = ui.card(body, 20, 22)
        ui.add(profile, ui.text(UiRules.initials(settings.employee), 20f, true, ui.positive).apply { gravity = Gravity.CENTER; background = ui.shape(ui.mint, 18); setPadding(0, ui.dp(14), 0, ui.dp(14)) }, 15)
        ui.add(profile, ui.text(settings.employee, 21f, true), 6)
        ui.paragraph(profile, "Company-enrolled employee · NotifyTechAI CallSync", 12f, 0)
        ui.add(body, ui.label("Work & privacy"), 10)
        val work = ui.card(body, 14, 22)
        ui.item(work, "Attendance & corrections", "Your shift, check-in/out and attendance history", "calendar") { startActivity(Intent(this, AttendanceActivity::class.java)) }
        ui.item(work, "Work SIM selection", "${settings.selectedAccounts.size} selected account(s)", "sim") { navigate("privacy") }
        ui.item(work, if (settings.prefs.getBoolean("active", false)) "Pause call sharing" else "Resume call sharing", if (settings.policyPending) "Awaiting server acknowledgment" else if (settings.active) "Enabled for selected accounts" else "Paused / setup required", "pause") { toggleSharing() }
        ui.item(work, "Device permissions", if (AppPermissions.granted(this)) "Call Log and Phone access granted" else "Access required for verified SIM sharing", "shield") { showPermissions() }
        ui.add(body, ui.label("Your experience"), 10)
        val preferences = ui.card(body, 14, 22)
        ui.item(preferences, "Appearance", when (settings.prefs.getString("appearance", "system")) { "dark" -> "Dark"; "light" -> "Light"; else -> "Use device setting" }, "moon") { appearance() }
        ui.item(preferences, "Company connection", runCatching { Uri.parse(settings.url).host }.getOrNull() ?: "Configured HTTPS server", "link") { AlertDialog.Builder(this).setTitle("Company connection").setMessage("Trusted HTTPS origin:\n${settings.url}\n\nEmployee: ${settings.employee}\n\nTo change companies/server, disconnect and use a new one-time enrollment code. Do not share codes, device tokens or database backups in chat.").setPositiveButton("Done", null).show() }
        ui.item(preferences, "Sync details", "Last contact, pending uploads and troubleshooting", "refresh") { showSyncDetails() }
        ui.item(preferences, "Help & privacy", "What's shared and what stays out", "info") { info() }
        ui.add(body, ui.button("Disconnect this device", false, "logout") { disconnect() }, 20)
        ui.paragraph(body, "NotifyTechAI CallSync ${BuildConfig.VERSION_NAME}\nNative Android employee workspace\nApp updates require the same signing key.", 11f, 0)
    }
    private fun setupHeader(number: Int) {
        val r = ui.row()
        ui.add(r, ui.iconButton("back", "Back") { if (!enrolling && !busy) { if (settings.enrolled) { setup = false; navigate("home") } else { step = (step - 1).coerceAtLeast(0); render() } } }, width = 48, height = 48)
        ui.add(r, ui.text("STEP $number OF 4", 11f, true, ui.muted).apply { gravity = Gravity.END }, width = 0, weight = 1f)
        ui.add(body, r, 24)
    }
    private fun renderSetup() {
        when (step) {
            0 -> {
                ui.space(body, 15)
                ui.add(body, ui.text("↗  NotifyTechAI", 25f, true), 36)
                ui.add(body, ui.label("Your workday, simplified"), 13)
                ui.heading(body, "Good conversations.\nClearer progress.", "Your own goals, meaningful reports, and control over which work-SIM accounts may share metadata.")
                val welcome = ui.card(body, 24, 30, ui.mint, false)
                ui.add(welcome, ui.icon("shield", ui.positive, 55), 18, width = 55, height = 55)
                ui.add(welcome, ui.text("Privacy, built in.", 23f, true), 10)
                ui.paragraph(welcome, "No work SIM is selected by default. Sharing waits for consent, permissions, selection and server acknowledgment.", 14f, 0)
                val benefits = ui.card(body, 15, 24)
                ui.item(benefits, "Know where you stand", "Real daily targets and server-synced reports", "chart")
                ui.item(benefits, "Share intentionally", "Explicitly choose verified work-SIM accounts", "sim")
                ui.item(benefits, "Your report stays yours", "Employee-scoped access, not team-wide data", "lock")
                ui.add(body, ui.button("Connect to your company", true, "arrow") { step = 1; render() }, 14)
                ui.paragraph(body, "Ask your administrator for your trusted HTTPS server and one-time enrollment code. No email-account password is needed.", 12f, 0)
            }
            1 -> {
                setupHeader(1); ui.heading(body, "A trusted connection.\nA simple start.", "Use the server address and one-time enrollment code provided by your company administrator.")
                serverInput = ui.field(body, "Company server", "https://calls.yourcompany.com", serverDraft).also { it.doAfterTextChanged { value -> serverDraft = value.toString() } }
                ui.paragraph(body, "Enter the server origin only, without /login, /#overview, spaces or a GitHub repository path.", 12f)
                codeInput = ui.field(body, "One-time enrollment code", "Paste the code from your administrator", codeDraft, true).also { it.doAfterTextChanged { value -> codeDraft = value.toString() } }
                ui.note(body, "Only connect to a server you trust. Do not use your email, banking or GitHub password as an enrollment code.")
                ui.add(body, ui.button("Continue", true, "arrow") {
                    val origin = UiRules.serverOrigin(serverDraft)
                    if (origin == null) { serverInput?.error = "Enter only a valid HTTPS origin"; return@button }
                    if (codeDraft.trim().length !in 20..100) { codeInput?.error = "Enter the one-time enrollment code (20–100 characters)"; return@button }
                    serverDraft = origin; step = 2; consent = false; render()
                })
            }
            2 -> {
                setupHeader(2); ui.heading(body, "Know what\nyou share.", "Your company must also provide its employee privacy and retention policy. Read this before connecting.")
                disclosureCard("What your company can see", "Selected work-SIM phone numbers, call start times, durations, types and selected account identifiers, including in the background. Administrators can view metadata and export reports.", "phone")
                disclosureCard("What stays out", "The app filters unselected/unknown SIM identities before queueing. No audio recording, contact book, SMS or location. Personal calls made on a selected work SIM may still be shared. Android permission itself is whole-call-log access.", "shield")
                disclosureCard("Your controls", "Pause or disconnect at any time. Pending local records are discarded on sharing changes. In-flight requests may finish; previously uploaded records remain under company policy. SIM attribution depends on device support.", "pause")
                val check = CheckBox(this).apply { text = "I understand and consent to share selected work-SIM call metadata with my company."; textSize = 13f; setTextColor(ui.ink); isChecked = consent; buttonTintList = android.content.res.ColorStateList.valueOf(ui.positive); minimumHeight = ui.dp(56) }
                ui.add(body, check, 20)
                val connect = ui.button(if (enrolling) "Connecting securely…" else "Agree and connect", true, "arrow") { if (consent && !enrolling) enroll() }
                ui.enabled(connect, consent && !enrolling); check.isEnabled = !enrolling
                check.setOnCheckedChangeListener { _, yes -> consent = yes; ui.enabled(connect, yes && !enrolling) }
                ui.add(body, connect, 12); ui.paragraph(body, "Disclosure version 1.1 · Calls before verified selection acknowledgment are not backfilled.", 11f, 0)
            }
            3 -> {
                setupHeader(3); ui.heading(body, "Only the access\nthis feature needs.", "Your company account is connected. Call sharing stays stopped until you select and confirm work SIMs.")
                disclosureCard("Call logs", "Android grants whole-call-log access. The app filters exact selected account identities before anything enters the upload queue.", "phone")
                disclosureCard("Phone & phone-number access", "Android requires these permissions to enumerate and verify SIM phone accounts. The app does not fetch or upload phone numbers assigned to unselected SIMs.", "sim")
                disclosureCard("Android background scheduling", "Battery restrictions, denied/restricted permissions and force-stop can delay or prevent syncing. A 15-minute periodic job is not a real-time guarantee.", "refresh")
                if (settings.prefs.getString("status", "").orEmpty().contains("permission", true)) ui.note(body, settings.prefs.getString("status", "")!!, true)
                ui.add(body, ui.button(if (AppPermissions.granted(this)) "Continue to work SIMs" else "Allow device access", true, "arrow") { requestAccess { step = 4; openAccounts() } }, 13)
                ui.add(body, ui.button("Set up later · open workspace", false, "arrow") { setup = false; navigate("home") })
            }
            4 -> renderPrivacy()
            else -> {
                ui.space(body, 30)
                val mark = ui.text("✓", 44f, true, ui.positive).apply { gravity = Gravity.CENTER; background = ui.shape(ui.mint, 22); setPadding(0, ui.dp(19), 0, ui.dp(19)) }
                ui.add(body, mark, 25)
                ui.heading(body, "Your workday,\nready when you are.", "Your selection is saved locally. The status below reflects the actual device state, not a simulated success.")
                statusCard()
                val selected = ui.card(body)
                ui.add(selected, ui.label("Your selected accounts"), 12)
                ui.paragraph(selected, settings.selectedAccounts.joinToString("\n") { it.label }.ifEmpty { "No SIM selected" }, 14f, 0, ui.ink)
                ui.note(body, "Collection starts only after the server acknowledges the policy. Before relying on privacy filtering, test one controlled call on each SIM and verify the server records.", true)
                ui.add(body, ui.button("Go to my workspace", true, "arrow") { setup = false; navigate("home") })
            }
        }
    }
    private fun disclosureCard(title: String, copy: String, icon: String) {
        val c = ui.card(body, 16, 12); val r = ui.row()
        ui.add(r, ui.icon(icon, ui.positive), width = 20, height = 20)
        ui.add(r, ui.text(title, 14f, true).apply { setPadding(ui.dp(9), 0, 0, 0) }, width = 0, weight = 1f)
        ui.add(c, r, 10); ui.paragraph(c, copy, 13f, 0)
    }
    private fun requestAccess(next: () -> Unit) {
        if (AppPermissions.granted(this)) { next(); return }
        val missing = AppPermissions.missing(this)
        val requested = settings.prefs.getStringSet("requested_permissions_v04", emptySet()).orEmpty()
        if (missing.any { it in requested && !shouldShowRequestPermissionRationale(it) }) {
            AlertDialog.Builder(this).setTitle("Enable device permissions")
                .setMessage("Allow Call logs and Phone/phone-number access in Android app settings, then return and tap Allow device access again. Private APK installers can restrict call-log access; ask your administrator if unavailable. The app cannot bypass Android security controls.")
                .setPositiveButton("Open app settings") { _, _ -> startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
                .setNegativeButton("Not now", null).show(); return
        }
        settings.prefs.edit().putStringSet("requested_permissions_v04", (requested + missing).toSet()).apply()
        permissionNext = next; permissionLauncher.launch(missing.toTypedArray())
    }
    private fun showPermissions() {
        val rows = AppPermissions.required.joinToString("\n") { permission -> "${if (permission in AppPermissions.missing(this)) "Required" else "Granted"} · ${permission.substringAfterLast('.').replace('_', ' ')}" }
        AlertDialog.Builder(this).setTitle("Device access").setMessage("$rows\n\nAndroid Call Log permission is whole-log access, not per-SIM permission. The app applies exact-account filtering before queueing. No collection is possible until required access and SIM verification succeed.")
            .setPositiveButton(if (AppPermissions.granted(this)) "Done" else "Grant access") { _, _ -> if (!AppPermissions.granted(this)) requestAccess { render(); if (settings.policyPending) SyncWorker.schedule(this) } }
            .setNeutralButton("Android settings") { _, _ -> startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }.show()
    }
    private fun enroll() {
        if (!consent || enrolling || settings.enrolled) return
        val origin = UiRules.serverOrigin(serverDraft) ?: return
        val code = codeDraft.trim()
        enrolling = true; render(true)
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val r = Api.post(origin, "/api/device/enroll", JSONObject().put("code", code).put("label", "${Build.MANUFACTURER} ${Build.MODEL}").put("consent", true).put("consent_version", "1.1"))
                    CallQueue(applicationContext).use { it.clear() }; ReportRepository.clear(settings)
                    settings.save(origin, r.getString("token"), r.getString("employee_name"), Instant.parse(r.getString("collect_from")).toEpochMilli())
                }
                codeDraft = ""; consent = false; step = 3; setup = true
                settings.status("Company account connected. Grant permissions and explicitly select work SIMs; no collection yet.")
                loadCachedHome(); refreshHome()
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                val message = if (e is ApiError) when (e.code) {
                    401 -> "Enrollment denied. Check the one-time code and whether the Codespaces port is reachable by the Android app (not behind GitHub browser login). Ask for a fresh code if already used."
                    403 -> "Server denied enrollment. The synthetic demo cannot accept real phones."
                    else -> "Enrollment failed (${e.code}). Check the trusted server and ask your administrator for help."
                } else "Could not connect securely. Check connectivity and HTTPS server origin. If a code was consumed before a network interruption, request a new code."
                AlertDialog.Builder(this@MainActivity).setTitle("Connection needs attention").setMessage(message).setPositiveButton("Try again", null).show()
            } finally { enrolling = false; render(true) }
        }
    }
    private fun updateSharing(accounts: List<SimKey>, fingerprint: String, enabled: Boolean, safety: Boolean = false) {
        if (busy) return
        settings.prefs.edit().putBoolean("active", false).commit(); SyncWorker.cancel(this); busy = true
        if (!safety) render(true)
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SyncWorker.stateLock.withLock {
                        if (enabled) {
                            check(AppPermissions.granted(applicationContext)) { "Grant required permissions first." }
                            val current = SimAccounts.snapshot(applicationContext)
                            check(current.fingerprint == fingerprint && accounts.isNotEmpty() && accounts.all { a -> current.accounts.any { it.id == a.id && it.component == a.component } }) { "SIM identities changed. Refresh and select again; sharing stays paused." }
                        }
                        Sharing.configure(applicationContext, settings, accounts, fingerprint, enabled)
                    }
                }
                SyncWorker.schedule(this@MainActivity)
                if (setup && enabled) step = 5
                toast(if (enabled) "Selection saved. Waiting for server acknowledgment before collection." else "Paused locally. Pending records cleared; server update queued.")
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { settings.status("Sharing remains paused. ${e.message.orEmpty()}"); toast("Sharing paused. Check SIM settings and permissions.")
            } finally { busy = false; render(true) }
        }
    }
    private fun toggleSharing() {
        if (busy) return
        val enabled = settings.prefs.getBoolean("active", false)
        if (!enabled && settings.selectedAccounts.isEmpty()) { navigate("privacy"); return }
        AlertDialog.Builder(this).setTitle(if (enabled) "Pause work call sharing?" else "Resume selected-SIM sharing?")
            .setMessage(if (enabled) "New collection stops and pending local uploads are discarded. In-flight requests may finish. Previously uploaded records remain with your company."
            else "Only the previously selected accounts may share, after verification and a fresh server acknowledgment. Paused-period calls are not backfilled. No new SIM is automatically selected.")
            .setPositiveButton(if (enabled) "Pause" else "Resume") { _, _ ->
                if (!enabled && !AppPermissions.granted(this)) requestAccess { updateSharing(settings.selectedAccounts, settings.prefs.getString("sim_fingerprint", "")!!, true) }
                else updateSharing(settings.selectedAccounts, settings.prefs.getString("sim_fingerprint", "")!!, !enabled)
            }.setNegativeButton("Cancel", null).show()
    }
    private fun syncNow() {
        if (busy) return
        if (!AppPermissions.granted(this) && settings.prefs.getBoolean("active", false)) { requestAccess { SyncWorker.schedule(this) }; return }
        if (!settings.active && !settings.policyPending) { toast("Sharing is paused. Review work SIMs or resume sharing first."); return }
        SyncWorker.schedule(this); toast("Sync requested. Android controls when the background job runs. Reports refresh after acknowledgment.")
    }
    private fun showSyncDetails() {
        val last = settings.prefs.getLong("last_sync", 0)
        AlertDialog.Builder(this).setTitle("Sync details")
            .setMessage("${settings.prefs.getString("status", "No job status yet.")}\n\nLast successful upload: ${if (last > 0) ReportRepository.timeLabel(Instant.ofEpochMilli(last).toString()) else "Not yet"}\nPending selected-SIM uploads (last check): ${settings.prefs.getLong("pending_uploads", 0)}\n\nA successful contact is not proof of complete call capture. Force-stop, deleted/late logs, battery restrictions, permissions and network failures can cause gaps. Codespaces must remain running for your temporary test server.")
            .setPositiveButton("Done", null).setNeutralButton("Refresh reports") { _, _ -> refreshHome(true); if (tab == "reports") refreshReport() }.show()
    }
    private fun appearance() {
        val values = arrayOf("system", "light", "dark"); val current = settings.prefs.getString("appearance", "system")
        AlertDialog.Builder(this).setTitle("Appearance").setSingleChoiceItems(arrayOf("Use device setting", "Light", "Dark"), values.indexOf(current)) { dialog, which ->
            settings.prefs.edit().putString("appearance", values[which]).apply(); dialog.dismiss(); recreate()
        }.setNegativeButton("Cancel", null).show()
    }
    private fun info() {
        AlertDialog.Builder(this).setTitle("Clarity, with control")
            .setMessage("The app shares metadata only for explicitly selected, verifiable work-SIM accounts after server acknowledgment. Android permission itself covers the whole call log. Personal calls on a selected work SIM may be included. Unknown account attribution is excluded; supported behavior depends on your phone. Verify with controlled dual-SIM tests.\n\nNo call audio, contact-book access, SMS or location. Pause/disconnect clears pending local records; in-flight requests may finish. Existing uploaded history remains under company retention rules, including pre-update all-SIM records.\n\nReports use server-synced calls in IST. Average talk time is connected-call talk seconds divided by positive-duration incoming/outgoing calls. Unique numbers use all matching call types, not only outgoing.\n\nYour administrator assigns goals and can export company reports. Ask them for your privacy, retention and support policies.")
            .setPositiveButton("Understood", null).show()
    }
    private fun disconnect() {
        if (busy) return
        AlertDialog.Builder(this).setTitle("Disconnect this device?")
            .setMessage("This clears local enrollment, cached reports and pending uploads. Uploaded history is not deleted. Reconnecting requires a new code. If the phone is offline, ask your administrator to revoke this old device manually.")
            .setPositiveButton("Disconnect") { _, _ ->
                busy = true; settings.prefs.edit().putBoolean("active", false).commit(); SyncWorker.cancel(this)
                homeJob?.cancel(); reportJob?.cancel(); accountJob?.cancel(); reportGeneration++; homeGeneration++; homeLoading = false; rangeLoading = false
                lifecycleScope.launch {
                    var revoked = false
                    try {
                        withContext(Dispatchers.IO) {
                            SyncWorker.stateLock.withLock {
                                revoked = runCatching { Api.post(settings.url, "/api/device/disconnect", JSONObject(), settings.token); true }.getOrDefault(false)
                                CallQueue(applicationContext).use { it.clear() }
                                val appearance = settings.prefs.getString("appearance", "system")
                                settings.prefs.edit().clear().putString("appearance", appearance).commit()
                            }
                        }
                        dayLoad = ReportLoad(null); weekLoad = ReportLoad(null); rangeLoad = ReportLoad(null); snapshot = null; codeDraft = ""; serverDraft = ""; consent = false; setup = true; step = 0
                        toast(if (revoked) "Device disconnected and server access revoked." else "Disconnected locally. Ask your administrator to revoke the old device; server confirmation failed.")
                    } finally { busy = false; render() }
                }
            }.setNegativeButton("Cancel", null).show()
    }
}
