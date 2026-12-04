package com.notifytechai.callsync

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 30, 35], qualifiers = "w360dp-h800dp")
class AttendanceRuntimeTest {
    private lateinit var app: Context
    @Before fun reset() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("company_sync", Context.MODE_PRIVATE).edit().clear().commit()
    }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun texts(a: AttendanceActivity) = views(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun snapshot(a: AttendanceActivity, modify: (JSONObject) -> Unit = {}) {
        // Real API response fixture from an isolated synthetic FastAPI test DB, not invented UI values.
        val j = JSONObject(javaClass.getResource("/attendance.json")!!.readText()); modify(j)
        Settings(a).prefs.edit().putString("token", "synthetic-session").commit()
        AttendanceActivity::class.java.getDeclaredField("data").apply { isAccessible = true }.set(a,j)
        AttendanceActivity::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(a)
    }
    @Test fun freshAttendanceScreenDoesNotCrashOrRequestPhonePermissions() {
        val c = Robolectric.buildActivity(AttendanceActivity::class.java).setup()
        try {
            assertTrue(texts(c.get()).contains("Your attendance"))
            assertTrue(texts(c.get()).any { it.contains("Connect your company account") })
            assertFalse(Settings(c.get()).active)
            assertTrue(Settings(c.get()).selectedAccounts.isEmpty())
        } finally { c.pause().stop().destroy() }
    }
    @Test fun serverContractRendersShiftAndEnabledCheckInEvenWhenCallSharingIsPaused() {
        val c = Robolectric.buildActivity(AttendanceActivity::class.java).setup()
        try {
            val a=c.get(); snapshot(a)
            assertTrue(texts(a).any { it.contains("Day shift") })
            assertTrue(texts(a).any { it.contains("10:00–19:00 IST") })
            val checkIn=views(a.window.decorView).first { it.contentDescription?.toString()=="Check In" }
            assertTrue(checkIn.isEnabled)
            assertFalse(Settings(a).active)
            assertFalse(AppPermissions.granted(a))
        } finally { c.pause().stop().destroy() }
    }
    @Test fun nonWorkingServerStateDoesNotEnablePunch() {
        val c = Robolectric.buildActivity(AttendanceActivity::class.java).setup()
        try {
            val a=c.get(); snapshot(a) { j -> j.put("can_check_in",false); j.getJSONObject("current").put("status","weekly_off").put("day_kind","weekly_off") }
            val b=views(a.window.decorView).first { it.contentDescription?.toString()=="Check In" }
            assertFalse(b.isEnabled)
            assertTrue(texts(a).contains("Weekly off"))
        } finally { c.pause().stop().destroy() }
    }
    @Test fun interruptedCommandsAreSessionAndServerScopedAndNeverCreateAttendanceLocally() {
        val s=Settings(app); s.prefs.edit().putString("token","synthetic-session").putString("url","https://trusted.example").commit()
        val payload=JSONObject().put("request_id","synthetic-punch-00001").put("action","in")
        val envelope=JSONObject().put("session","synthetic-session").put("url",s.url).put("body",payload)
        s.prefs.edit().putString("attendance_pending_punch",envelope.toString()).commit()
        assertEquals("in",AttendanceClient.pending(s,"punch")!!.getString("action"))
        assertFalse(s.active)
        s.prefs.edit().putString("token","different-session").commit()
        assertNull(AttendanceClient.pending(s,"punch"))
        s.prefs.edit().putString("token","synthetic-session").putString("url","https://other.example").commit()
        assertNull(AttendanceClient.pending(s,"punch"))
        AttendanceClient.clear(s); assertFalse(s.prefs.contains("attendance_pending_punch"))
    }
    @Test fun backendUpgradeAndAuthorizationErrorsAreActionable() {
        assertTrue(AttendanceClient.error(ApiError(404,"Not found")).contains("0.5.0"))
        assertTrue(AttendanceClient.error(ApiError(401,"Unauthorized")).contains("Access denied"))
        assertTrue(AttendanceClient.error(ApiError(409,"Shift unavailable")).contains("Shift unavailable"))
        assertTrue(AttendanceClient.error(java.io.IOException("Network unavailable")).contains("retry the same saved request"))
    }
}
