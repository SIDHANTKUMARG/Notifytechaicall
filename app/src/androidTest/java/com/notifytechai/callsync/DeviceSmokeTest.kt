package com.notifytechai.callsync

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Runs only on an emulator/test device, isolated app data. Never run against an enrolled employee phone. */
@RunWith(AndroidJUnit4::class)
class DeviceSmokeTest {
    @Before fun freshTestData() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        app.getSharedPreferences("company_sync", Context.MODE_PRIVATE).edit().clear().commit()
        app.deleteDatabase("call_outbox.db")
    }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    @Test fun freshLaunchConnectAndRecreate() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                assertTrue(views(a.window.decorView).filterIsInstance<TextView>().any { it.text.contains("Good conversations.") })
                val connect = views(a.window.decorView).first { it.contentDescription?.toString() == "Connect to your company" }
                assertTrue(connect.performClick())
                assertTrue(views(a.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "Company server" })
                assertFalse(Settings(a).active)
                assertTrue(Settings(a).selectedAccounts.isEmpty())
            }
            scenario.recreate()
            scenario.onActivity { a -> assertFalse(Settings(a).enrolled); assertFalse(Settings(a).active) }
        }
    }
    @Test fun freshAttendanceScreenIsSafeWithoutEnrollment() {
        ActivityScenario.launch(AttendanceActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                assertTrue(views(a.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "Your attendance" })
                assertTrue(views(a.window.decorView).filterIsInstance<TextView>().any { it.text.contains("Connect your company account") })
                assertFalse(Settings(a).active)
            }
            scenario.recreate()
            scenario.onActivity { a -> assertFalse(Settings(a).enrolled) }
        }
    }
    @Test fun databaseCleanupAndActionMeasurement() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        CallQueue(app).use { it.clear(); assertEquals(0L, it.count()) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                val ui = AppUi(a, false)
                val button = ui.button("Allow device access", true, "shield") {}
                button.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(300), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ui.dp(1000), View.MeasureSpec.AT_MOST))
                assertTrue(button.measuredHeight <= ui.dp(120))
                val glyph = views(button).filterIsInstance<GlyphView>().single()
                assertEquals(ui.dp(20), glyph.measuredHeight)
            }
        }
    }
}
