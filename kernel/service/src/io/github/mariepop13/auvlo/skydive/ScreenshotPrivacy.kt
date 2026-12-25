package io.github.mariepop13.auvlo.skydive

import android.content.SharedPreferences
import android.view.WindowManager.LayoutParams.FLAG_SECURE

internal enum class ScreenshotPrivacy {
    PRIVATE_PANELS, ALWAYS, ALLOW;

    fun flagsFor(window: TextWindow, current: Int = window.flags): Int {
        val protect = this == ALWAYS || (this == PRIVATE_PANELS && window != TextWindow.RAY)
        return if (protect) current or FLAG_SECURE else current and FLAG_SECURE.inv()
    }

    companion object {
        const val KEY = "screenshot_privacy"
        private const val ACK = "screenshot_privacy_acknowledged"

        fun read(setup: SharedPreferences): ScreenshotPrivacy {
            val prefs = setup.all
            return when (prefs[KEY]) {
                ALWAYS.name -> ALWAYS
                ALLOW.name -> if (prefs[ACK] == true) ALLOW else PRIVATE_PANELS
                else -> PRIVATE_PANELS
            }
        }

        fun select(setup: SharedPreferences, mode: ScreenshotPrivacy, confirmed: Boolean = false): Boolean {
            val warn = mode == ALLOW && setup.all[ACK] != true
            if (warn && !confirmed) return false
            val edit = setup.edit().putString(KEY, mode.name)
            if (warn) edit.putBoolean(ACK, true)
            edit.apply()
            return true
        }
    }
}
