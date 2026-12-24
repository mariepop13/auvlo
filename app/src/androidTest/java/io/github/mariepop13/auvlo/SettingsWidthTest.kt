package io.github.mariepop13.auvlo

import android.content.res.Configuration
import android.graphics.Insets
import android.view.ContextThemeWrapper
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.view.View
import android.widget.ScrollView
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mariepop13.auvlo.art.dp
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsWidthTest {
    @Test fun compactAndExpandedRowsKeepTheCursorLabelReadable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val target = instrumentation.targetContext
            for (width in listOf(360, 900, 1024)) {
                val config = Configuration(target.resources.configuration).apply {
                    screenWidthDp = width
                    screenHeightDp = 1100
                    fontScale = 1f
                    setLocale(Locale.US)
                }
                val context = ContextThemeWrapper(target.createConfigurationContext(config),
                    android.R.style.Theme_Material_NoActionBar)
                val body = context.settingsBody()
                val cursor = context.cursorSwitch(0xffaab6c1.toInt())
                body.addView(cursor, MATCH_PARENT, WRAP_CONTENT)
                var renders = 0
                body.addSettingsSection(R.string.memory_library_settings) { panel ->
                    renders++
                    panel.addSettingsSection(R.string.flow_customize, nested = true) { it.addView(View(context)) }
                }
                val memory = body.getChildAt(1) as Button
                val panel = body.getChildAt(2) as android.widget.LinearLayout
                assertEquals(View.GONE, panel.visibility)
                assertEquals(0, renders)
                assertTrue(memory.performClick())
                assertEquals(View.VISIBLE, panel.visibility)
                assertEquals(1, renders)
                assertTrue(memory.text.contains("Memory & tasks"))
                assertTrue(memory.isActivated)
                assertEquals("Expanded", memory.stateDescription)
                val nested = panel.getChildAt(0) as Button
                assertEquals("Collapsed", nested.stateDescription)
                assertTrue(nested.performClick())
                assertTrue(nested.isActivated)
                assertTrue(nested.compoundDrawablesRelative[2] != null)
                val pages = FrameLayout(context)
                pages.addView(body, MATCH_PARENT, WRAP_CONTENT)
                val scroll = ScrollView(context).apply {
                    isFillViewport = true
                    isVerticalScrollBarEnabled = false
                    addView(pages, MATCH_PARENT, MATCH_PARENT)
                }
                val safe = Insets.of(context.dp(8), 0, context.dp(4), 0)
                val window = context.dp(width) + safe.left + safe.right
                val height = context.dp(1100)
                scroll.applyPageInsets(window, safe)
                scroll.measure(MeasureSpec.makeMeasureSpec(window, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
                scroll.layout(0, 0, window, height)
                val expected = context.dp(minOf(width, 520))
                assertTrue("page at $width dp", pages.width in expected..expected + 1)
                assertEquals("row at $width dp", pages.width - 2 * context.dp(16), cursor.width)
                assertEquals(cursor.width, memory.width)
                assertEquals(cursor.width, panel.width)
                assertEquals(1, memory.lineCount)
                assertEquals(1, nested.lineCount)
                assertTrue(nested.width < panel.width)
                assertTrue(panel.paddingStart > 0)
                assertTrue(panel.getChildAt(1).paddingStart > 0)
                assertTrue(memory.height >= context.dp(48))
                assertTrue(memory.performClick())
                assertEquals(View.GONE, panel.visibility)
                assertEquals(0, panel.childCount)
                assertTrue(memory.performClick())
                assertEquals(2, renders)
                assertEquals(2, panel.childCount)
                assertEquals(View.GONE, panel.getChildAt(1).visibility)
                assertEquals("Discreet cursor", cursor.text.toString())
                assertEquals("wrapped at $width dp", 1, cursor.lineCount)
                assertEquals(0, cursor.layout.getEllipsisCount(0))
                assertTrue(cursor.paint.measureText(cursor.text.toString()) <=
                    cursor.width - cursor.compoundPaddingLeft - cursor.compoundPaddingRight)
            }
        }
    }
}
