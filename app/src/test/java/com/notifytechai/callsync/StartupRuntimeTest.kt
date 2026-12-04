package com.notifytechai.callsync

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Android framework simulation, not an emulator or a physical OEM device. No real company data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 30, 35], qualifiers = "w360dp-h800dp")
class StartupRuntimeTest {
    private lateinit var app: Context
    @Before fun freshPrivateStorage() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("company_sync", Context.MODE_PRIVATE).edit().clear().commit()
        app.deleteDatabase("call_outbox.db")
    }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun all(a: MainActivity) = views(a.window.decorView)
    private fun click(a: MainActivity, description: String) {
        assertTrue("Missing action: $description", all(a).first { it.contentDescription?.toString() == description }.performClick())
    }
    @Test fun freshInstallLaunchAndCompanyConnectDoNotCrash() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertTrue(all(activity).filterIsInstance<TextView>().any { it.text.contains("Good conversations.") })
            click(activity, "Connect to your company")
            assertTrue(all(activity).filterIsInstance<TextView>().any { it.text.toString() == "Company server" })
            assertFalse(Settings(activity).enrolled)
            assertFalse(Settings(activity).active)
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun freshOnboardingValidatesOriginAndRequiresUncheckedExplicitConsent() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val a = controller.get(); click(a, "Connect to your company")
            val inputs = all(a).filterIsInstance<EditText>()
            inputs[0].setText("http://untrusted.example")
            inputs[1].setText("synthetic-enrollment-code-123456")
            click(a, "Continue")
            assertNotNull(inputs[0].error)
            inputs[0].setText("https://trusted.example")
            click(a, "Continue")
            val consent = all(a).filterIsInstance<CheckBox>().single()
            val agree = all(a).first { it.contentDescription?.toString() == "Agree and connect" }
            assertFalse(consent.isChecked); assertFalse(agree.isEnabled)
            consent.performClick(); assertTrue(agree.isEnabled)
            consent.performClick(); assertFalse(agree.isEnabled)
            assertFalse(Settings(a).enrolled)
            assertTrue(Settings(a).selectedAccounts.isEmpty())
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun recreationNeverRestoresUnsubmittedConsentOrEnrollmentCode() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val a = controller.get(); click(a, "Connect to your company")
            val inputs = all(a).filterIsInstance<EditText>()
            inputs[0].setText("https://trusted.example"); inputs[1].setText("synthetic-enrollment-code-123456")
            click(a, "Continue")
            all(a).filterIsInstance<CheckBox>().single().performClick()
            controller.recreate()
            val restored = controller.get()
            assertFalse(Settings(restored).enrolled)
            assertFalse(Settings(restored).active)
            assertFalse(all(restored).filterIsInstance<CheckBox>().any { it.isChecked })
            assertFalse(all(restored).filterIsInstance<EditText>().any { it.text.contains("synthetic-enrollment") })
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun queueCloseAndPrivacyMigrationWorkOnOldAndroid() {
        CallQueue(app).use { q ->
            q.writableDatabase.execSQL("INSERT INTO outbox(id,payload,date) VALUES('synthetic','{}',1)")
            assertEquals(1L, q.count())
        }
        val settings = Settings(app)
        settings.prefs.edit().putBoolean("active", true).commit()
        settings.upgradePrivacy(app)
        assertFalse(settings.active)
        assertTrue(settings.selectedAccounts.isEmpty())
        CallQueue(app).use { assertEquals(0L, it.count()) }
        // Migration must not repeat and discard later pending data on every launch.
        CallQueue(app).use { it.writableDatabase.execSQL("INSERT INTO outbox(id,payload,date) VALUES('later','{}',2)") }
        settings.upgradePrivacy(app)
        CallQueue(app).use { assertEquals(1L, it.count()) }
    }
    @Test fun enrolledPausedStartupAndAllTabsRenderWithoutPermissions() {
        // Deliberately unusable envelope exercises error handling without any actual network request.
        val prefs = app.getSharedPreferences("company_sync", Context.MODE_PRIVATE)
        prefs.edit().putString("token", "malformed-test-envelope")
            .putString("employee", "Synthetic Employee").putString("url", "https://trusted.example")
            .putBoolean("privacy_v3", true).putBoolean("active", false).commit()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val a = controller.get()
            for (tab in listOf("Reports", "Privacy", "Settings", "Home")) click(a, "$tab tab")
            click(a, "Privacy tab")
            assertTrue(all(a).filterIsInstance<TextView>().any { it.text.contains("Allow Call Log and Phone/") })
            assertTrue(Settings(a).selectedAccounts.isEmpty())
            assertFalse(Settings(a).active)
            click(a, "Settings tab")
            assertTrue(all(a).filterIsInstance<TextView>().any { it.text.toString() == "Work SIM selection" })
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun savedDarkAppearanceFreshStartupDoesNotCrash() {
        app.getSharedPreferences("company_sync", Context.MODE_PRIVATE).edit().putString("appearance", "dark").commit()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            assertTrue(all(controller.get()).filterIsInstance<TextView>().any { it.text.contains("Good conversations.") })
            assertFalse(Settings(controller.get()).active)
        } finally { controller.pause().stop().destroy() }
    }
}
