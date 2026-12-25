package io.github.mariepop13.auvlo

import android.content.Context
import android.graphics.Insets
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import androidx.core.graphics.drawable.toDrawable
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

internal fun Context.cursorSwitch(iconTint: Int) =
    sessionSwitch(iconTint, R.string.discreet_cursor, R.drawable.ic_preview_settings_cursor)

internal fun Context.sessionSwitch(iconTint: Int, title: Int, drawable: Int) = Switch(this).apply {
    setText(title)
    textSize = 16f
    compoundDrawablePadding = dp(12)
    val icon = getDrawable(drawable)?.mutate()?.apply {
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

internal fun LinearLayout.addSettingsSection(
    title: Int,
    nested: Boolean = false,
    danger: Boolean = false,
    initiallyOpen: Boolean = false,
    onToggle: (Boolean) -> Unit = {},
    render: (LinearLayout) -> Unit,
) {
    val accent = if (danger) 0xfff6aba5.toInt() else 0xff62dbeb.toInt()
    val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        val surface = if (nested) 0xff202d36.toInt() else 0xff162128.toInt()
        background = android.graphics.drawable.LayerDrawable(arrayOf(surface.toDrawable(), accent.toDrawable())).apply {
            setLayerWidth(1, context.dp(2))
            setLayerGravity(1, Gravity.START or Gravity.FILL_VERTICAL)
        }
        val inset = context.dp(if (nested) 10 else 12)
        setPaddingRelative(inset, context.dp(8), context.dp(6), context.dp(8))
    }
    val toggle = Button(context).apply {
        setText(title)
        isAllCaps = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        isAccessibilityHeading = true
        filterTouchesWhenObscured = true
        minimumHeight = context.dp(52)
        setPaddingRelative(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
        compoundDrawablePadding = context.dp(8)
        setTextColor(if (nested && !danger) 0xfff2f5f7.toInt() else accent)
        textSize = 16f
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 600, false)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x2662dbeb),
            android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_activated), 0xff20323c.toInt().toDrawable())
                addState(intArrayOf(), 0xff182029.toInt().toDrawable())
            }, android.graphics.Color.WHITE.toDrawable())
        compoundDrawableTintList = android.content.res.ColorStateList.valueOf(accent)
    }
    fun update(expanded: Boolean) {
        toggle.isActivated = expanded
        toggle.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
            if (expanded) R.drawable.ic_section_down else R.drawable.ic_preview_settings_next, 0)
        toggle.stateDescription = context.getString(if (expanded) R.string.flow_expanded else R.string.flow_collapsed)
        panel.visibility = if (expanded) View.VISIBLE else View.GONE
        if (expanded) render(panel) else panel.removeAllViews()
    }
    toggle.setOnClickListener {
        val expand = !toggle.isActivated
        onToggle(expand)
        update(expand)
    }
    addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(6) })
    addView(panel, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    update(initiallyOpen)
}
