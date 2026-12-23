package io.github.mariepop13.auvlo

import android.content.Context
import android.graphics.Insets
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import io.github.mariepop13.auvlo.art.dp

internal const val PAGE_WIDTH_DP = 520
internal const val SETTINGS_GUTTER_DP = 16

internal fun pageSidePadding(available: Int, limit: Int) = ((available - limit) / 2).coerceAtLeast(0)

internal fun View.applyPageInsets(width: Int, safe: Insets, limitWidth: Boolean = true) {
    val pad = if (limitWidth) pageSidePadding(width - safe.left - safe.right, context.dp(PAGE_WIDTH_DP)) else 0
    setPadding(safe.left + pad, safe.top, safe.right + pad, safe.bottom)
}

internal fun Context.settingsBody() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    // The activity already centers and limits the page. Only add local gutters here.
    val gutter = dp(SETTINGS_GUTTER_DP)
    setPadding(gutter, dp(4), gutter, dp(16))
}

internal fun Context.cursorSwitch(iconTint: Int) = Switch(this).apply {
    setText(R.string.discreet_cursor)
    textSize = 16f
    compoundDrawablePadding = dp(12)
    val icon = getDrawable(R.drawable.ic_preview_settings_cursor)?.mutate()?.apply {
        setTint(iconTint)
        setBounds(0, 0, dp(20), dp(20))
    }
    setCompoundDrawablesRelative(icon, null, null, null)
    minHeight = dp(48)
    minimumHeight = dp(48)
    filterTouchesWhenObscured = true
    gravity = Gravity.START or Gravity.CENTER_VERTICAL
    setPadding(dp(4), dp(5), dp(4), dp(5))
}
