package io.github.mariepop13.auvlo

import android.content.res.Configuration
import android.graphics.Insets
import android.view.ContextThemeWrapper
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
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
                assertEquals("Discreet cursor", cursor.text.toString())
                assertEquals("wrapped at $width dp", 1, cursor.lineCount)
                assertEquals(0, cursor.layout.getEllipsisCount(0))
                assertTrue(cursor.paint.measureText(cursor.text.toString()) <=
                    cursor.width - cursor.compoundPaddingLeft - cursor.compoundPaddingRight)
            }
        }
    }
}
