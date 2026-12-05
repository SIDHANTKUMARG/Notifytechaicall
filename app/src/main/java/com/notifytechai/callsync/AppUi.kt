package com.notifytechai.callsync

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.graphics.PathParser
import kotlin.math.min

/** Native Android components, not a WebView. All content remains selectable/accessibility readable. */
class AppUi(val context: Context, val dark: Boolean) {
    val ink = color(if (dark) "#E7EFE0" else "#203F34")
    val muted = color(if (dark) "#A5B79C" else "#62765F")
    val canvas = color(if (dark) "#17271F" else "#F6F8F3")
    val card = color(if (dark) "#203329" else "#FFFFFF")
    val line = color(if (dark) "#354937" else "#DFE7D8")
    val mint = color(if (dark) "#2A4030" else "#EAF1E6")
    val green = color(if (dark) "#24533D" else "#174C3B")
    val accent = color("#C6DFA7")
    val positive = color(if (dark) "#C2D9AB" else "#456A3A")
    val warning = color(if (dark) "#E0C797" else "#795C2F")
    val warningBg = color(if (dark) "#3C3525" else "#F8EEDB")
    val danger = color(if (dark) "#E6AD9D" else "#9F5746")
    val dangerBg = color(if (dark) "#412B27" else "#F8E8E3")
    fun dp(n: Int) = (n * context.resources.displayMetrics.density).toInt()
    fun shape(fill: Int, radius: Int = 14, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat(); if (stroke != null) setStroke(dp(1), stroke)
    }
    fun vertical(padding: Int = 0) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    }
    fun row() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun add(parent: LinearLayout, child: View, bottom: Int = 0, width: Int = if (parent.orientation == LinearLayout.HORIZONTAL) -2 else -1, height: Int = -2, weight: Float = 0f) {
        parent.addView(child, LinearLayout.LayoutParams(if (width < 0) width else dp(width), if (height < 0) height else dp(height), weight).apply { bottomMargin = dp(bottom) })
    }
    fun space(parent: LinearLayout, height: Int) { add(parent, View(context), height = height) }
    fun text(value: String, size: Float = 14f, bold: Boolean = false, tint: Int = ink) = TextView(context).apply {
        text = value; textSize = size; setTextColor(tint); includeFontPadding = false
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    fun label(value: String) = text(value.uppercase(), 11.5f, true, muted).apply { letterSpacing = .12f }
    fun paragraph(parent: LinearLayout, value: String, size: Float = 13f, bottom: Int = 14, tint: Int = muted): TextView = text(value, size, false, tint).also { add(parent, it, bottom) }
    fun heading(parent: LinearLayout, title: String, subtitle: String? = null) {
        add(parent, text(title, 27f, true), 10)
        if (subtitle != null) paragraph(parent, subtitle, 14f, 20)
    }
    fun card(parent: LinearLayout, padding: Int = 16, bottom: Int = 14, fill: Int = card, border: Boolean = true): LinearLayout = vertical(padding).also {
        it.background = shape(fill, 15, if (border) line else null); add(parent, it, bottom)
    }
    fun icon(name: String, tint: Int = muted, size: Int = 20) = GlyphView(context, name, tint).apply { layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    fun iconButton(name: String, description: String, action: () -> Unit): View = FrameLayout(context).apply {
        minimumWidth = dp(48); minimumHeight = dp(48); background = RippleDrawable(ColorStateList.valueOf(mint), shape(card, 14, line), null)
        contentDescription = description; isFocusable = true; setOnClickListener { action() }
        addView(icon(name), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
    }
    fun button(label: String, primary: Boolean = true, icon: String? = null, action: () -> Unit): LinearLayout {
        val view = row().apply {
            minimumHeight = dp(52); setPadding(dp(16), dp(13), dp(16), dp(13))
            background = RippleDrawable(ColorStateList.valueOf(if (primary) color("#406F52") else mint), shape(if (primary) green else card, 11, if (primary) null else line), null)
            isFocusable = true; contentDescription = label; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setOnClickListener { if (isEnabled) action() }
        }
        add(view, text(label, 14f, true, if (primary) Color.WHITE else ink), width = 0, weight = 1f)
        if (icon != null) add(view, this.icon(icon, if (primary) Color.WHITE else muted), width = 20, height = 20)
        // Expose one actionable button rather than repeating decorative children to screen readers.
        for (i in 0 until view.childCount) view.getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        view.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.className = "android.widget.Button"
            }
        }
        return view
    }
    fun enabled(view: View, enabled: Boolean) { view.isEnabled = enabled; view.alpha = if (enabled) 1f else .45f }
    /** Structured key/value row: muted label left, bold value right — enterprise detail lists. */
    fun kv(parent: LinearLayout, key: String, value: String, bottom: Int = 11, valueTint: Int = ink): TextView {
        val r = row().apply { gravity = Gravity.CENTER_VERTICAL }
        add(r, text(key, 13f, false, muted))
        val v = text(value, 14f, true, valueTint).apply { gravity = Gravity.END }
        add(r, v, width = 0, weight = 1f)
        add(parent, r, bottom)
        return v
    }
    /** Small-caps eyebrow + bold section title. */
    fun sectionTitle(parent: LinearLayout, title: String, eyebrow: String? = null, bottom: Int = 12) {
        if (eyebrow != null) add(parent, label(eyebrow), 6)
        add(parent, text(title, 19f, true), bottom)
    }
    fun statusTone(status: String): String = when (status) {
        "present", "checked_in", "checked_out", "approved" -> "positive"
        "late", "not_configured", "pending" -> "warning"
        "absent", "rejected" -> "danger"
        else -> "muted" // not_checked_in, weekly_off, leave, holiday, working…
    }
    fun statusColor(status: String): Int = when (statusTone(status)) {
        "positive" -> positive; "warning" -> warning; "danger" -> danger; else -> ink
    }
    /** Rounded, color-coded status badge. */
    fun statusChip(parent: LinearLayout, chipText: String, tone: String, bottom: Int = 0): TextView {
        val fg = when (tone) { "positive" -> positive; "warning" -> warning; "danger" -> danger; else -> muted }
        val bg = when (tone) { "warning" -> warningBg; "danger" -> dangerBg; else -> mint }
        val chip = text(chipText, 12f, true, fg).apply {
            gravity = Gravity.CENTER; setPadding(dp(10), dp(5), dp(10), dp(5)); background = shape(bg, 20)
        }
        add(parent, chip, bottom, width = -2)
        return chip
    }
    fun note(parent: LinearLayout, message: String, warn: Boolean = false, bottom: Int = 14): TextView {
        val holder = row().apply { gravity = Gravity.TOP; setPadding(dp(13), dp(13), dp(13), dp(13)); background = shape(if (warn) warningBg else mint, 11) }
        add(holder, icon(if (warn) "info" else "shield", if (warn) warning else positive), width = 20, height = 20)
        add(holder, text(message, 13f, false, if (warn) warning else muted).apply { setPadding(dp(9), 0, 0, 0) }, width = 0, weight = 1f)
        add(parent, holder, bottom)
        return holder.getChildAt(1) as TextView
    }
    fun field(parent: LinearLayout, title: String, hint: String, value: String = "", code: Boolean = false): EditText {
        add(parent, text(title, 13f, true, muted), 8)
        val input = EditText(context).apply {
            this.hint = hint; setText(value); textSize = 16f; setTextColor(ink); setHintTextColor(muted)
            background = shape(card, 11, line); setPadding(dp(13), dp(13), dp(13), dp(13)); minimumHeight = dp(52)
            isSingleLine = true; isSaveEnabled = false; importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            inputType = if (code) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            contentDescription = title
        }
        add(parent, input, 18); return input
    }
    fun divider(parent: LinearLayout, top: Int = 12, bottom: Int = 12) {
        space(parent, top); add(parent, View(context).apply { setBackgroundColor(line) }, bottom, height = 1)
    }
    fun item(parent: LinearLayout, name: String, subtitle: String, symbol: String, action: (() -> Unit)? = null) {
        val row = row().apply { setPadding(0, dp(13), 0, dp(13)); minimumHeight = dp(58) }
        add(row, icon(symbol), width = 24, height = 24)
        val content = vertical().apply { setPadding(dp(12), 0, dp(8), 0) }
        add(content, text(name, 15f, true), 5); add(content, text(subtitle, 13f, false, muted))
        add(row, content, width = 0, weight = 1f)
        if (action != null) { add(row, text("›", 25f, false, muted)); row.isFocusable = true; row.setOnClickListener { action() }; row.background = RippleDrawable(ColorStateList.valueOf(mint), shape(card, 8), null) }
        add(parent, row)
    }
    fun twoStats(parent: LinearLayout, first: Triple<String, String, String>, second: Triple<String, String, String>, firstIcon: String, secondIcon: String) {
        val r = row().apply { gravity = Gravity.TOP }
        for ((i, spec) in listOf(first, second).withIndex()) {
            val c = vertical(13).apply { background = shape(card, 13, line) }
            val top = row(); add(top, icon(if (i == 0) firstIcon else secondIcon, muted, 15), width = 15, height = 15)
            add(top, text(spec.first, 12f, false, muted).apply { setPadding(dp(6), 0, 0, 0) }, width = 0, weight = 1f)
            add(c, top, 12); add(c, text(spec.second, 26f, true), 5); add(c, text(spec.third, 12f, false, muted))
            r.addView(c, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i == 0) marginEnd = dp(5) else marginStart = dp(5) })
        }
        add(parent, r, 11)
    }
    fun pill(parent: LinearLayout, text: String, selected: Boolean, action: () -> Unit): View = this.text(text, 12f, selected, if (selected) ink else muted).apply {
        gravity = Gravity.CENTER; minimumHeight = dp(48); setPadding(dp(8), dp(10), dp(8), dp(10)); background = shape(if (selected) card else mint, 8)
        isFocusable = true; isSelected = selected; setOnClickListener { action() }
        parent.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
    }
    companion object { fun color(s: String) = Color.parseColor(s) }
}

class GlyphView(context: Context, symbol: String, private val tint: Int) : View(context) {
    private val path = PathParser.createPathFromPathData(paths[symbol] ?: paths.getValue("info"))!!
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint; style = Paint.Style.STROKE; strokeWidth = 1.65f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    override fun onDraw(canvas: Canvas) { super.onDraw(canvas); val scale = min(width, height) / 24f; canvas.save(); canvas.translate((width - 24 * scale) / 2, (height - 24 * scale) / 2); canvas.scale(scale, scale); canvas.drawPath(path, paint); canvas.restore() }
    companion object {
        private val paths = mapOf(
            "grid" to "M3,3H10V10H3Z M14,3H21V10H14Z M3,14H10V21H3Z M14,14H21V21H14Z",
            "chart" to "M4,4V20H21 M8,15V11 M13,15V7 M18,15V9",
            "shield" to "M12,2L20,6V12C20,17 12,22 12,22S4,17 4,12V6Z M8,11L11,14L16,8",
            "settings" to "M12,8A4,4 0,1 0,12,16A4,4 0,0 0,12,8 M12,2V5 M12,19V22 M2,12H5 M19,12H22 M5,5L7,7 M17,17L19,19 M5,19L7,17 M17,7L19,5",
            "arrow" to "M5,12H19 M14,7L19,12L14,17", "back" to "M19,12H5 M10,7L5,12L10,17",
            "phone" to "M5,3H9L11,8L8,10C10,14 11,15 14,16L16,13L21,15V19C21,21 19,22 17,21C9,19 4,14 3,7C2,5 3,3 5,3Z",
            "clock" to "M12,7V12L15,14 M22,12A10,10 0,1 0,2,12A10,10 0,0 0,22,12",
            "unique" to "M8,11A4,4 0,1 0,8,3A4,4 0,0 0,8,11 M1,21V18A4,4 0,0 1,5,14H11 M16,17L19,20L23,14",
            "refresh" to "M20,7A8,8 0,1 0,20,17 M20,2V8H14",
            "info" to "M12,8H12.01 M12,11V17 M22,12A10,10 0,1 0,2,12A10,10 0,0 0,22,12",
            "sim" to "M9,2H17A2,2 0,0 1,19,4V20A2,2 0,0 1,17,22H7A2,2 0,0 1,5,20V6Z M8,11H16V18H8Z M12,11V18 M8,14H16",
            "lock" to "M5,10H19V21H5Z M8,10V6A4,4 0,0 1,16,6V10",
            "moon" to "M21,13A9,9 0,0 1,11,3A9,9 0,1 0,21,13Z",
            "link" to "M10,13A5,5 0,0 0,17,13L20,10A5,5 0,0 0,13,3L10,6 M14,11A5,5 0,0 0,7,11L4,14A5,5 0,0 0,11,21L14,18",
            "logout" to "M9,4H4V20H9 M12,12H22 M18,8L22,12L18,16", "pause" to "M8,5V19 M16,5V19",
            "play" to "M7,4L21,12L7,20Z", "spark" to "M12,2L14.5,9.5L22,12L14.5,14.5L12,22L9.5,14.5L2,12L9.5,9.5Z",
            "calendar" to "M4,5H20V21H4Z M8,2V8 M16,2V8 M4,11H20"
        )
    }
}

class TargetRing(context: Context, private val percentage: Double?, private val foreground: Int, private val backgroundTint: Int) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    init { contentDescription = percentage?.let { "${UiRules.percentLabel(it)} percent of target" } ?: "No target progress available" }
    override fun onDraw(c: Canvas) {
        val d = min(width, height).toFloat(); val stroke = d * .065f; val rect = RectF(stroke, stroke, d - stroke, d - stroke)
        pen.style = Paint.Style.STROKE; pen.strokeWidth = stroke; pen.strokeCap = Paint.Cap.ROUND; pen.color = backgroundTint; c.drawOval(rect, pen)
        if (percentage != null) { pen.color = foreground; c.drawArc(rect, -90f, UiRules.progress(percentage) * 3.6f, false, pen) }
        pen.style = Paint.Style.FILL; pen.color = foreground; pen.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); pen.textSize = d * .22f; pen.textAlign = Paint.Align.CENTER
        c.drawText(percentage?.let { "${UiRules.percentLabel(it)}%" } ?: "—", d / 2, d * .54f, pen)
        pen.textSize = d * .075f; c.drawText(if (percentage == null) "NO GOAL" else "OF DAILY GOAL", d / 2, d * .7f, pen)
    }
}

class ActivityBars(context: Context, private val days: List<DayReport>, private val ui: AppUi) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    init { contentDescription = "Outgoing calls by date: " + days.joinToString { "${it.date}: ${it.actual.outgoing}" } }
    override fun onDraw(c: Canvas) {
        if (days.isEmpty()) return
        val gap = width / days.size.toFloat(); val max = days.maxOf { it.actual.outgoing }.coerceAtLeast(1).toFloat(); val h = height - ui.dp(26)
        days.forEachIndexed { i, day ->
            val bar = min(ui.dp(25).toFloat(), gap * .55f); val x = (i + .5f) * gap; val bh = day.actual.outgoing / max * (h - ui.dp(4))
            pen.color = if (i == days.lastIndex) ui.positive else ui.line
            if (bh > 0) c.drawRoundRect(x - bar / 2, h - bh, x + bar / 2, h.toFloat(), ui.dp(4).toFloat(), ui.dp(4).toFloat(), pen)
            else c.drawLine(x - bar / 2, h.toFloat(), x + bar / 2, h.toFloat(), pen)
            pen.color = ui.muted; pen.textAlign = Paint.Align.CENTER; pen.textSize = 11 * resources.displayMetrics.scaledDensity
            val label = runCatching { java.time.LocalDate.parse(day.date).format(java.time.format.DateTimeFormatter.ofPattern("EEEEE", java.util.Locale.ENGLISH)) }.getOrDefault("—")
            c.drawText(label, x, height - ui.dp(5).toFloat(), pen)
        }
    }
}
