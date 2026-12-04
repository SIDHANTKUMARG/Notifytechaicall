package com.notifytechai.callsync

import java.net.URI
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToLong

/** Pure presentation rules, shared by native UI and JVM regression tests. */
object UiRules {
    fun duration(seconds: Double): String {
        if (!seconds.isFinite() || seconds < 0) return "—"
        val s = seconds.roundToLong()
        return when {
            s >= 3600 -> "${s / 3600}h ${(s % 3600) / 60}m"
            s >= 60 -> "${s / 60}m ${s % 60}s"
            else -> "${s}s"
        }
    }
    fun progress(percent: Double): Int = if (percent.isFinite()) percent.coerceIn(0.0, 100.0).roundToLong().toInt() else 0
    fun percentLabel(percent: Double): String = if (!percent.isFinite()) "—" else String.format(Locale.ENGLISH, "%.0f", percent.coerceAtLeast(0.0))
    fun validRange(start: LocalDate, end: LocalDate) = !end.isBefore(start) && ChronoUnit.DAYS.between(start, end) <= 365
    fun serverOrigin(raw: String): String? = runCatching {
        val clean = raw.trim().trimEnd('/')
        val u = URI(clean)
        if (u.scheme != "https" || u.host.isNullOrBlank() || u.userInfo != null || u.query != null || u.fragment != null || !u.path.isNullOrEmpty()) null else clean
    }.getOrNull()
    fun initials(name: String): String = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase(Locale.getDefault()) }.ifEmpty { "ME" }
}
