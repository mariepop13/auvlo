package io.github.mariepop13.auvlo

import android.content.SharedPreferences
import android.view.WindowManager.LayoutParams.*
import io.github.mariepop13.auvlo.skydive.ScreenshotPrivacy
import io.github.mariepop13.auvlo.skydive.ScreenshotPrivacy.*
import io.github.mariepop13.auvlo.skydive.TextWindow
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class ScreenshotPrivacyTest {
    private val saved = mutableMapOf<String, Any>()

    private fun preferences(): SharedPreferences {
        val pending = mutableMapOf<String, Any>()
        val editor = SharedPreferences.Editor::class.java
        val prefs = SharedPreferences::class.java
        val edit = Proxy.newProxyInstance(editor.classLoader, arrayOf(editor)) { proxy, method, args ->
            when (method.name) {
                "putString", "putBoolean" -> { pending[args[0] as String] = args[1]; proxy }
                "apply" -> { saved.putAll(pending); pending.clear() }
                else -> error(method.name)
            }
        }
        return Proxy.newProxyInstance(prefs.classLoader, arrayOf(prefs)) { _, method, _ ->
            when (method.name) {
                "getAll" -> saved.toMap()
                "edit" -> edit
                else -> error(method.name)
            }
        } as SharedPreferences
    }

    @Test fun cancelKeepsPreviousModeAndConfirmationSurvivesRestart() {
        assertEquals(PRIVATE_PANELS, ScreenshotPrivacy.read(preferences()))
        assertTrue(ScreenshotPrivacy.select(preferences(), ALWAYS))
        assertFalse(ScreenshotPrivacy.select(preferences(), ALLOW))
        assertEquals(ALWAYS, ScreenshotPrivacy.read(preferences()))
        assertTrue(ScreenshotPrivacy.select(preferences(), ALLOW, confirmed = true))
        assertEquals(ALLOW, ScreenshotPrivacy.read(preferences()))
        assertTrue(ScreenshotPrivacy.select(preferences(), PRIVATE_PANELS))
        assertEquals(PRIVATE_PANELS, ScreenshotPrivacy.read(preferences()))
        assertTrue(ScreenshotPrivacy.select(preferences(), ALLOW))
    }

    @Test fun unknownOrUnconfirmedSettingCannotExposePanels() {
        for (raw in listOf("ALLOW", true, "unknown")) {
            saved[ScreenshotPrivacy.KEY] = raw
            assertEquals(PRIVATE_PANELS, ScreenshotPrivacy.read(preferences()))
        }
    }

    @Test fun changingAndRecreatingWindowsPreservesFocusAndTouchFlags() {
        for (window in TextWindow.entries) {
            val base = (window.flags and FLAG_SECURE.inv()) or FLAG_LAYOUT_IN_SCREEN or FLAG_NOT_TOUCH_MODAL
            var current = base
            for (mode in listOf(PRIVATE_PANELS, ALWAYS, ALLOW, PRIVATE_PANELS)) {
                current = mode.flagsFor(window, current)
                val secure = mode == ALWAYS || (mode == PRIVATE_PANELS && window == TextWindow.PRIVATE_PANEL)
                assertEquals(base or (if (secure) FLAG_SECURE else 0), current)
                assertEquals(current, mode.flagsFor(window, current))
                assertEquals(current, mode.flagsFor(window) or FLAG_LAYOUT_IN_SCREEN or FLAG_NOT_TOUCH_MODAL)
            }
        }
    }
}
