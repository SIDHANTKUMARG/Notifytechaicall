package com.notifytechai.callsync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 30, 35])
class PrivacyStateRuntimeTest {
    private lateinit var app: Context
    private lateinit var settings: Settings
    private val start = LocalDate.of(2026, 11, 10)
    private val end = start.plusDays(1)
    @Before fun reset() {
        app = ApplicationProvider.getApplicationContext()
        settings = Settings(app)
        settings.prefs.edit().clear().putString("token", "synthetic-session-id").putBoolean("privacy_v3", true).commit()
        app.deleteDatabase("call_outbox.db")
    }
    private fun saveReport(session: String = "synthetic-session-id") {
        val data = JSONObject(javaClass.getResource("/employee-report.json")!!.readText())
        settings.prefs.edit().putString("ui_report_selected", JSONObject()
            .put("session", session).put("range", "$start|$end").put("data", data).toString()).commit()
    }
    @Test fun pendingSelectionCannotBecomeActiveBeforeServerAcknowledgmentAndClearsQueue() {
        CallQueue(app).use { it.writableDatabase.execSQL("INSERT INTO outbox(id,payload,date) VALUES('old','{}',1)") }
        val account = SimKey("work", "example.phone/example.phone.Provider", "Synthetic Work")
        Sharing.configure(app, settings, listOf(account), "synthetic-inventory", true)
        assertTrue(settings.policyPending)
        assertFalse(settings.active)
        assertEquals(listOf(account), settings.selectedAccounts)
        assertTrue(settings.prefs.getString("policy_request", "")!!.length >= 16)
        CallQueue(app).use { assertEquals(0L, it.count()) }
    }
    @Test fun pauseClearsQueueAndPendingCounterAndSetsNewBoundary() {
        val before = System.currentTimeMillis()
        settings.prefs.edit().putBoolean("active", true).putLong("pending_uploads", 5).commit()
        CallQueue(app).use { it.writableDatabase.execSQL("INSERT INTO outbox(id,payload,date) VALUES('old','{}',1)") }
        Sharing.configure(app, settings, emptyList(), "", false)
        assertFalse(settings.active)
        assertTrue(settings.policyPending)
        assertEquals(0L, settings.prefs.getLong("pending_uploads", -1))
        assertTrue(settings.since >= before)
        CallQueue(app).use { assertEquals(0L, it.count()) }
    }
    @Test fun cacheIsStaleAndSessionAndRangeScoped() {
        saveReport()
        val result = ReportRepository.cached(app, "selected", start, end)
        assertNotNull(result.report); assertTrue(result.stale)
        assertNull(ReportRepository.cached(app, "selected", start, start).report)
        settings.prefs.edit().putString("token", "different-session").commit()
        assertNull(ReportRepository.cached(app, "selected", start, end).report)
    }
    @Test fun deniedAccessHidesCachedReportAndClearRemovesEverySlot() {
        saveReport()
        settings.prefs.edit().putBoolean("report_access_denied", true).commit()
        assertNull(ReportRepository.cached(app, "selected", start, end).report)
        settings.prefs.edit().putString("ui_report_home_today", "saved").putString("ui_report_home_week", "saved").commit()
        ReportRepository.clear(settings)
        for (slot in listOf("selected", "home_today", "home_week")) assertFalse(settings.prefs.contains("ui_report_$slot"))
    }
    @Test fun corruptSavedReportAndUnsupportedSimFailClosed() {
        settings.prefs.edit().putString("ui_report_selected", "not-json").commit()
        assertNull(ReportRepository.cached(app, "selected", start, end).report)
        assertFalse(SimAccounts.verified(app, settings))
        assertTrue(settings.selectedAccounts.isEmpty())
    }
}
