package io.github.mariepop13.auvlo.localimage

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.Button
import android.widget.TextView
import kotlin.math.roundToInt
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.mariepop13.auvlo.applyPageInsets

@Suppress("DEPRECATION")
internal fun Activity.showPilotWindow(header: View, scrollContent: View) {
    window.setDecorFitsSystemWindows(false)
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(PILOT_SURFACE)
        header.setBackgroundColor(PILOT_HEADER)
        addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(ScrollView(context).apply {
            isFillViewport = true
            addView(scrollContent)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }
    root.setOnApplyWindowInsetsListener { view, insets ->
        val safe = insets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        view.applyPageInsets(view.width, safe)
        insets
    }
    setContentView(root)
    root.addOnLayoutChangeListener { view, left, _, right, _, previousLeft, _, previousRight, _ ->
        if (right - left != previousRight - previousLeft) view.requestApplyInsets()
    }
    root.requestApplyInsets()
}

private val PILOT_SURFACE = Color.rgb(12, 24, 34)
private val PILOT_HEADER = Color.rgb(19, 40, 53)
private val PILOT_AQUA = Color.rgb(105, 243, 246)
private val PILOT_INK = Color.rgb(235, 246, 249)

internal fun Context.pilotDp(value: Int): Int =
    (value * resources.displayMetrics.density).roundToInt()

internal fun TextView.pilotHeading(size: Float = 19f) {
    textSize = size
    setTextColor(PILOT_INK)
    typeface = Typeface.DEFAULT_BOLD
    isAccessibilityHeading = true
}

internal fun Context.pilotHeaderLabel(label: String): TextView = TextView(this).apply {
    text = label
    pilotHeading(18f)
    setPadding(0, pilotDp(5), 0, pilotDp(4))
}

internal fun View.pilotResultPanel() {
    background = GradientDrawable().apply {
        setColor(PILOT_HEADER)
        cornerRadius = context.pilotDp(12).toFloat()
    }
    setPadding(context.pilotDp(12), context.pilotDp(10), context.pilotDp(12), context.pilotDp(10))
}

internal fun Button.pilotAction(primary: Boolean = false) {
    val disabled = -android.R.attr.state_enabled
    setTextColor(ColorStateList(arrayOf(intArrayOf(disabled), intArrayOf()),
        intArrayOf(0xffa0b0b7.toInt(), if (primary) PILOT_SURFACE else PILOT_INK)))
    isAllCaps = false
    typeface = Typeface.DEFAULT_BOLD
    minimumHeight = context.pilotDp(48)
    setPadding(context.pilotDp(12), context.pilotDp(5), context.pilotDp(12), context.pilotDp(5))
    val shape = GradientDrawable().apply {
        cornerRadius = context.pilotDp(14).toFloat()
        setColor(ColorStateList(arrayOf(intArrayOf(disabled), intArrayOf()),
            intArrayOf(0xff223b49.toInt(), if (primary) PILOT_AQUA else PILOT_HEADER)))
        if (!primary) setStroke(context.pilotDp(1), 0xff426879.toInt())
    }
    background = RippleDrawable(ColorStateList.valueOf(0x306ab6b0), shape, null)
    filterTouchesWhenObscured = true
}
