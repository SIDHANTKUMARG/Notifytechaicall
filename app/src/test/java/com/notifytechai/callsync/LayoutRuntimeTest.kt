package com.notifytechai.callsync

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 30, 35], qualifiers = "w360dp-h800dp")
class LayoutRuntimeTest {
    private fun context(scale: Float = 1f): Context {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(app.resources.configuration).apply { fontScale = scale }
        return ContextThemeWrapper(app.createConfigurationContext(config), R.style.Theme_NotifyTechAI)
    }
    private fun measure(v: View, width: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }
    private fun descendants(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList()
    @Test fun buttonGlyphHasBoundedSizeAndNoGiantBlankHeight() {
        for (dark in listOf(false, true)) {
            val ui = AppUi(context(), dark)
            val button = ui.button("Allow device access", true, "shield") {}
            measure(button, ui.dp(300))
            assertTrue("Giant button height", button.measuredHeight <= ui.dp(120))
            assertTrue(button.measuredHeight >= ui.dp(48))
            val glyph = descendants(button).filterIsInstance<GlyphView>().single()
            assertEquals(ui.dp(20), glyph.measuredHeight)
            assertEquals(ui.dp(20), glyph.measuredWidth)
            val text = descendants(button).filterIsInstance<TextView>().single()
            assertTrue(text.measuredWidth > ui.dp(150))
            assertTrue(text.measuredHeight > 0)
        }
    }
    @Test fun settingsRowKeepsTextWidthAndChevronWithinBounds() {
        val ui = AppUi(context(), false); val parent = ui.vertical()
        ui.item(parent, "Work SIM selection", "0 selected accounts", "sim") {}
        measure(parent, ui.dp(300))
        val row = parent.getChildAt(0) as LinearLayout
        val title = descendants(row).filterIsInstance<TextView>().first { it.text.toString() == "Work SIM selection" }
        assertTrue("Weighted copy collapsed", title.measuredWidth >= ui.dp(150))
        assertTrue("Giant settings row", row.measuredHeight <= ui.dp(160))
        val chevron = row.getChildAt(row.childCount - 1)
        assertTrue(chevron.right <= row.measuredWidth)
    }
    @Test fun narrowLargeFontSettingsStillShowsReadableCopy() {
        val ui = AppUi(context(1.6f), true); val parent = ui.vertical()
        ui.item(parent, "Device permissions", "Call Log and Phone access required", "shield") {}
        measure(parent, ui.dp(260))
        val copy = descendants(parent).filterIsInstance<TextView>().first { it.text.toString() == "Device permissions" }
        assertTrue(copy.measuredWidth > ui.dp(100))
        assertTrue(copy.measuredHeight > 0)
        assertTrue(parent.measuredHeight < ui.dp(300))
    }
}
