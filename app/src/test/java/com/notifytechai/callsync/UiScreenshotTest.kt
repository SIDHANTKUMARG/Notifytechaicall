package com.notifytechai.callsync

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Opt-in UI screenshot harness (CALLSYNC_SHOTS=1). Renders real activity view trees to PNG via
 * Robolectric native graphics — skipped in CI unless the env var is set. No real company data.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiScreenshotTest {
    private lateinit var app: Context
    private val outDir = File("build/ui-shots")

    @Before fun reset() {
        Assume.assumeTrue("set CALLSYNC_SHOTS=1 to capture", System.getenv("CALLSYNC_SHOTS") != null)
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("company_sync", Context.MODE_PRIVATE).edit().clear().commit()
        outDir.mkdirs()
    }

    private fun shoot(name: String, a: Activity) {
        // Let any fast-fail background work (DNS errors etc.) post results before drawing.
        Thread.sleep(700)
        shadowOf(Looper.getMainLooper()).idle()
        val decor = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels
        val h = a.resources.displayMetrics.heightPixels
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(outDir, "$name.png").outputStream().use { s -> bmp.compress(Bitmap.CompressFormat.PNG, 100, s) }
    }

    private fun enrolledPrefs(dark: Boolean = false) {
        app.getSharedPreferences("company_sync", Context.MODE_PRIVATE).edit()
            .putString("token", "synthetic-session")
            .putString("employee", "Ramesh Kumar")
            .putString("url", "https://trusted.example")
            .putBoolean("privacy_v3", true)
            .putBoolean("active", false)
            .putString("selected_accounts", "[]")
            .putString("appearance", if (dark) "dark" else "light")
            .commit()
    }

    @Test fun homeLight() {
        enrolledPrefs()
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        try { shoot("01-home-light", c.get()) } finally { c.pause().stop().destroy() }
    }

    @Test fun homeDark() {
        enrolledPrefs(dark = true)
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        try { shoot("02-home-dark", c.get()) } finally { c.pause().stop().destroy() }
    }

    @Test fun setupFresh() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        try { shoot("03-setup-fresh", c.get()) } finally { c.pause().stop().destroy() }
    }

    @Test fun attendanceWorkingDay() {
        val c = Robolectric.buildActivity(AttendanceActivity::class.java).setup()
        try {
            val a = c.get()
            val j = JSONObject(javaClass.getResource("/attendance.json")!!.readText())
            Settings(a).prefs.edit().putString("token", "synthetic-session")
                .putString("appearance", "light").commit()
            AttendanceActivity::class.java.getDeclaredField("data").apply { isAccessible = true }.set(a, j)
            AttendanceActivity::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(a)
            shoot("04-attendance-working", a)
        } finally { c.pause().stop().destroy() }
    }

    @Test fun attendanceWeeklyOff() {
        val c = Robolectric.buildActivity(AttendanceActivity::class.java).setup()
        try {
            val a = c.get()
            val j = JSONObject(javaClass.getResource("/attendance.json")!!.readText())
            j.put("can_check_in", false)
            j.getJSONObject("current").put("status", "weekly_off").put("day_kind", "weekly_off")
            Settings(a).prefs.edit().putString("token", "synthetic-session")
                .putString("appearance", "light").commit()
            AttendanceActivity::class.java.getDeclaredField("data").apply { isAccessible = true }.set(a, j)
            AttendanceActivity::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(a)
            shoot("05-attendance-weekly-off", a)
        } finally { c.pause().stop().destroy() }
    }
}
