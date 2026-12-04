package com.notifytechai.callsync

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate

/** No offline punches/backdating. Persist only uncertain command IDs/bodies, never invent a receipt. */
object AttendanceClient {
    private fun key(kind: String): String { require(kind in setOf("punch", "correction")); return "attendance_pending_$kind" }
    fun pending(s: Settings, kind: String): JSONObject? = runCatching {
        val j = JSONObject(s.prefs.getString(key(kind), "")!!)
        check(s.enrolled && j.getString("session") == s.prefs.getString("token", "") && j.getString("url") == s.url)
        j.getJSONObject("body")
    }.getOrNull()
    fun clear(s: Settings) { s.prefs.edit().remove(key("punch")).remove(key("correction")).commit() }
    suspend fun load(context: Context, start: LocalDate, end: LocalDate): JSONObject = withContext(Dispatchers.IO) {
        val s = Settings(context); check(s.enrolled) { "Connect your company account first." }
        check(UiRules.validRange(start, end)) { "Choose a valid range up to 366 days." }
        val session = s.prefs.getString("token", "")
        val result = Api.get(s.url, "/api/device/attendance?start=$start&end=$end", s.token)
        check(s.enrolled && session == s.prefs.getString("token", "")) { "Account changed. Reopen attendance." }
        result
    }
    suspend fun send(context: Context, kind: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val s = Settings(context); check(s.enrolled) { "Connect your company account first." }
        val old = pending(s, kind)
        check(old == null || old.getString("request_id") == body.getString("request_id")) { "Retry the existing unconfirmed request before starting another." }
        val session = s.prefs.getString("token", ""); val slot = key(kind)
        s.prefs.edit().putString(slot, JSONObject().put("session", session).put("url", s.url).put("body", body).toString()).commit()
        val path = if (kind == "punch") "/api/device/attendance/punch" else "/api/device/attendance/corrections"
        try {
            val result = Api.post(s.url, path, body, s.token)
            if (kind == "punch") check(result.getBoolean("confirmed") && result.getBoolean("success")) { "Server did not confirm attendance." }
            check(s.enrolled && session == s.prefs.getString("token", "")) { "Account changed. Reopen attendance." }
            s.prefs.edit().remove(slot).commit()
            result
        } catch (e: ApiError) {
            // A definitive rejection is not queued for later backdated submission.
            if (e.code in 400..499 && e.code !in setOf(408, 429) && session == s.prefs.getString("token", "")) s.prefs.edit().remove(slot).commit()
            throw e
        }
    }
    fun error(e: Exception): String = when {
        e is ApiError && e.code == 404 -> "Attendance needs backend 0.5.0 or newer. Ask your administrator to update the existing server."
        e is ApiError && e.code in setOf(401, 403) -> "Access denied. Verify company enrollment/server access with your administrator. No attendance is confirmed here."
        e is ApiError && e.code in setOf(409, 422) -> "${e.message.orEmpty()} Refresh attendance or ask your administrator for a correction."
        else -> "Could not confirm with the server. Check internet/server access. An interrupted submission may have reached the server: retry the same saved request, not a new check-in."
    }
}
