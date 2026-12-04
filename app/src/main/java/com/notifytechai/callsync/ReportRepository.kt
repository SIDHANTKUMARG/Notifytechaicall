package com.notifytechai.callsync

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

/** Never manufacture performance values. A failed load is absent/stale, not zero activity. */
data class Metrics(val total: Long, val outgoing: Long, val incoming: Long, val missed: Long, val unique: Long, val connected: Long, val talk: Double, val average: Double) {
    companion object { fun parse(j: JSONObject) = Metrics(j.getLong("total_calls"), j.getLong("outgoing"), j.getLong("incoming"), j.getLong("missed"), j.getLong("unique_numbers"), j.getLong("connected"), j.getDouble("talk_seconds"), j.getDouble("average_talk_seconds")) }
}
data class Goal(val target: Long?, val actual: Long, val remaining: Long?, val percentage: Double?) {
    companion object { fun parse(j: JSONObject) = Goal(if (j.isNull("target")) null else j.getLong("target"), j.getLong("actual"), if (j.isNull("remaining")) null else j.getLong("remaining"), if (j.isNull("percent")) null else j.getDouble("percent")) }
}
data class DayReport(val date: String, val dayOff: Boolean, val assigned: Boolean, val actual: Metrics, val outgoing: Goal, val unique: Goal, val talk: Goal) {
    companion object {
        fun parse(j: JSONObject): DayReport {
            val p = j.getJSONObject("progress")
            return DayReport(j.getString("date"), j.getBoolean("day_off"), j.getBoolean("target_assigned"), Metrics.parse(j.getJSONObject("actual")), Goal.parse(p.getJSONObject("outgoing")), Goal.parse(p.getJSONObject("unique_numbers")), Goal.parse(p.getJSONObject("talk_seconds")))
        }
    }
}
data class EmployeeReport(val name: String, val start: String, val end: String, val serverTime: String, val lastSync: String?, val metrics: Metrics, val days: List<DayReport>) {
    companion object {
        fun parse(j: JSONObject): EmployeeReport {
            val array = j.getJSONArray("daily")
            return EmployeeReport(j.getString("employee_name"), j.getString("start"), j.getString("end"), j.getString("server_time"), if (j.isNull("last_sync")) null else j.getString("last_sync"), Metrics.parse(j.getJSONObject("summary")), (0 until array.length()).map { DayReport.parse(array.getJSONObject(it)) }.sortedBy { it.date })
        }
    }
}
data class ReportLoad(val report: EmployeeReport?, val stale: Boolean = false, val error: String? = null)

object ReportRepository {
    private val slots = setOf("home_today", "home_week", "selected")
    private fun key(slot: String): String { require(slot in slots); return "ui_report_$slot" }
    fun cached(context: Context, slot: String, start: LocalDate, end: LocalDate): ReportLoad = runCatching {
        val s = Settings(context)
        val entry = JSONObject(s.prefs.getString(key(slot), "")!!)
        // The encrypted token envelope is a local session identity. Never expose/decrypt it for display.
        check(!s.prefs.getBoolean("report_access_denied", false))
        check(s.enrolled && entry.getString("session") == s.prefs.getString("token", ""))
        check(entry.getString("range") == "$start|$end")
        ReportLoad(EmployeeReport.parse(entry.getJSONObject("data")), stale = true)
    }.getOrDefault(ReportLoad(null))
    suspend fun load(context: Context, slot: String, start: LocalDate, end: LocalDate): ReportLoad = withContext(Dispatchers.IO) {
        val s = Settings(context)
        val session = s.prefs.getString("token", "")
        if (!s.enrolled) return@withContext ReportLoad(null, error = "Connect your company account first.")
        try {
            val raw = Api.get(s.url, "/api/device/performance?start=$start&end=$end", s.token)
            val result = EmployeeReport.parse(raw)
            check(result.start == start.toString() && result.end == end.toString()) { "Unexpected report range" }
            if (!s.enrolled || s.prefs.getString("token", "") != session) return@withContext ReportLoad(null, error = "Account changed. Refresh after connecting.")
            s.prefs.edit().putBoolean("report_access_denied", false).putString(key(slot), JSONObject().put("session", session).put("range", "$start|$end").put("data", raw).toString()).apply()
            ReportLoad(result)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            if (!s.enrolled || s.prefs.getString("token", "") != session) return@withContext ReportLoad(null)
            if (e is ApiError && e.code in setOf(401, 403)) {
                clear(s)
                s.prefs.edit().putBoolean("active", false).putBoolean("report_access_denied", true).apply()
                SyncWorker.cancel(context)
                s.status("Server access denied. Check port access or ask your administrator to verify enrollment.")
                return@withContext ReportLoad(null, error = "Server access denied (${e.code}). Verify server access and enrollment; no cached report is shown.")
            }
            val message = when {
                e is ApiError && e.code == 404 -> "Employee reports require backend 0.3.0 or newer. Ask your administrator to update the server."
                e is ApiError && e.code == 422 -> "The server rejected these report dates. Choose a valid range and check server time."
                e is ApiError -> "Server response ${e.code}. Try refreshing or contact your administrator."
                else -> "Cannot refresh the report. Check internet, server availability, and your server address."
            }
            val cached = cached(context, slot, start, end)
            cached.copy(error = message)
        }
    }
    fun clear(s: Settings) {
        val edit = s.prefs.edit().remove("performance")
        slots.forEach { edit.remove(key(it)) }
        edit.apply()
    }
    fun timeLabel(iso: String?): String = if (iso.isNullOrBlank()) "Not yet synced" else runCatching {
        Instant.parse(iso).atZone(java.time.ZoneId.of("Asia/Kolkata")).format(java.time.format.DateTimeFormatter.ofPattern("d MMM, h:mm a 'IST'", java.util.Locale.ENGLISH))
    }.getOrDefault("Timestamp unavailable")
}
