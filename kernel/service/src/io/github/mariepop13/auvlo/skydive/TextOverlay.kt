package io.github.mariepop13.auvlo.skydive

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.animation.ValueAnimator
import android.view.accessibility.AccessibilityWindowInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.WindowManager.LayoutParams.*
import android.widget.*
import io.github.mariepop13.auvlo.R
import kotlin.math.hypot
import kotlin.math.roundToInt

// The icon contains no user data. Private panels use separate windows protected by default.
internal enum class TextWindow(val flags: Int) {
    RAY(FLAG_NOT_FOCUSABLE),
    PRIVATE_PANEL(FLAG_WATCH_OUTSIDE_TOUCH or FLAG_SECURE)
}

internal data class TextPosition(val x: Int, val y: Int)

// Keep the drag anchor in full-screen coordinates. IME avoidance is temporary.
internal fun visibleRayOffset(anchor: Float, screenSize: Int, start: Int, end: Int, size: Int): Int =
    ((screenSize - size) * anchor).roundToInt().coerceIn(start, maxOf(start, end - size))

internal fun dockedKeyboardInset(top: Int, bottom: Int, displayBottom: Int, bottomBar: Int): Int =
    if (top in 1 until displayBottom && bottom in (displayBottom - bottomBar)..displayBottom)
        displayBottom - top else 0

internal fun positionTextPanel(width: Int, height: Int, x: Int, y: Int, size: Int,
    panelWidth: Int, panelHeight: Int, gap: Int): TextPosition {
    val left = x - gap - panelWidth
    val right = x + size + gap
    val beside = left >= 0 || right + panelWidth <= width
    val px = when {
        !beside -> x + (size - panelWidth) / 2
        left >= 0 && (x + size / 2 >= width / 2 || right + panelWidth > width) -> left
        else -> right
    }
    val py = when {
        beside -> y + (size - panelHeight) / 2
        y + size + gap + panelHeight <= height -> y + size + gap
        else -> y - gap - panelHeight
    }
    return TextPosition(px.coerceIn(0, (width - panelWidth).coerceAtLeast(0)),
        py.coerceIn(0, (height - panelHeight).coerceAtLeast(0)))
}

/** The touch target is independent of the remote pointer. Only the visible panel receives focus. */
internal class TextOverlay(
    private val ax: SkydiveWindows,
    private val block: (Boolean) -> Unit,
    private val listening: (Boolean) -> Unit,
    private val submit: (String) -> Boolean,
    private val recover: (Boolean) -> String?,
    private val stop: () -> Unit,
) : AutoCloseable {
    private val wm = ax.getSystemService(WindowManager::class.java)!!
    private var size = ax.px(54)
    private var fx = .82f
    private var fy = .56f
    private val screenBounds = Rect()
    private var panel: View? = null
    private var keyboardHeight = 0
    private var keyboardTarget = 0
    private var motion: ValueAnimator? = null
    private val refreshKeyboard = Runnable { updateKeyboard() }

    fun keyboardChanged() {
        if (closed || panel !== editor) return
        ray.removeCallbacks(refreshKeyboard)
        ray.postOnAnimation(refreshKeyboard)
    }

    private fun updateKeyboard() {
        if (closed || panel !== editor) return
        val metrics = wm.currentWindowMetrics
        if (metrics.bounds != screenBounds) {
            layout()
            return
        }
        moveKeyboard(keyboardInset(metrics))
    }

    private fun keyboardInset(metrics: WindowMetrics): Int {
        if (panel !== editor) return 0
        val bounds = metrics.bounds
        // A small overlay may receive clipped IME insets. Compare the keyboard window to the current display.
        val keyboard = Rect()
        ax.windows.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.displayId == Display.DEFAULT_DISPLAY
        }?.getBoundsInScreen(keyboard)
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val docked = if (!keyboard.isEmpty && keyboard.width() >= bounds.width() / 2)
            dockedKeyboardInset(keyboard.top - bounds.top, keyboard.bottom - bounds.top, bounds.height(), bars.bottom)
        else 0
        val ime = if (docked > 0) docked else metrics.windowInsets.getInsets(WindowInsets.Type.ime()).bottom
        return if (ime > bars.bottom) ime + ax.px(8) else 0
    }

    private fun moveKeyboard(target: Int) {
        if (target == keyboardTarget) return
        keyboardTarget = target
        motion?.cancel()
        motion = ValueAnimator.ofInt(keyboardHeight, target).apply {
            duration = 160L
            addUpdateListener {
                keyboardHeight = it.animatedValue as Int
                layout()
            }
            start()
        }
    }
    private var pending: String? = null
    private var waitingForFrame = false
    private val noFrame = Runnable { if (waitingForFrame) receipt(false) }

    fun freshFrame() {
        if (!waitingForFrame || closed || panel != null) return
        val message = pending ?: return
        waitingForFrame = false
        ray.removeCallbacks(noFrame)
        if (!submit(message)) receipt(false)
    }
    private var closed = false
    private val history = ArrayDeque<String>()
    private val ray = ImageButton(ax).apply {
        contentDescription = ax.getString(R.string.text_ray)
        setImageResource(R.drawable.auvlo_manta)
        scaleType = ImageView.ScaleType.FIT_CENTER
        background = rounded(size)
        setPadding(0, 0, 0, 0)
        filterTouchesWhenObscured = true
    }
    private fun rounded(radius: Int) = GradientDrawable().apply {
        setColor(0xf7092233.toInt())
        cornerRadius = radius.toFloat()
        setStroke(ax.px(1), 0xff458792.toInt())
    }
    private val setup = ax.getSharedPreferences("setup", Context.MODE_PRIVATE)
    private var privacy = ScreenshotPrivacy.read(setup)
    private val privacyListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!closed && (key == null || key == ScreenshotPrivacy.KEY)) {
            privacy = ScreenshotPrivacy.read(setup)
            try {
                panel?.let { updatePrivacy(it, TextWindow.PRIVATE_PANEL) }
                updatePrivacy(ray, TextWindow.RAY)
            } catch (_: RuntimeException) {
                // End safely if the window manager cannot apply a privacy change.
                stop()
            }
        }
    }

    private fun updatePrivacy(view: View, window: TextWindow) {
        val lp = view.layoutParams as WindowManager.LayoutParams
        val flags = privacy.flagsFor(window, lp.flags)
        if (flags == lp.flags) return
        lp.flags = flags
        wm.updateViewLayout(view, lp)
    }

    // Gesture coordinates are physical display pixels, including in RTL.
    @SuppressLint("RtlHardcoded")
    private fun params(w: Int, h: Int, window: TextWindow) = WindowManager.LayoutParams(w, h,
        TYPE_ACCESSIBILITY_OVERLAY, privacy.flagsFor(window) or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        setFitInsetsTypes(0)
        softInputMode = SOFT_INPUT_ADJUST_NOTHING
    }
    private val rayParams = params(size, size, TextWindow.RAY)
    private val editor: TextComposer = TextComposer(ax, {
        toast(R.string.text_permission)
    }, listening) { message ->
        if (pending == null) {
            waitingForFrame = true
            ray.postDelayed(noFrame, 5000)
            pending = message
            editorPending(true)
            collapse()
        } else toast(R.string.text_failed)
    }
    private fun editorPending(value: Boolean) = editor.pending(value)
    private fun toast(id: Int) = Toast.makeText(ax, id, Toast.LENGTH_SHORT).show()
    private fun remember(name: Int, text: String) {
        if (history.size >= 24) history.removeFirst()
        history.addLast(ax.getString(name) + "\n" + text)
    }
    fun note(text: String) {
        if (!closed && text.isNotBlank()) remember(R.string.app_name, text.take(8192))
    }
    private var uncertain = false
    fun unsentDraft() = if (pending == null && !uncertain) editor.draft() else null
    fun pendingMessage() = pending

    fun receipt(ok: Boolean) {
        val message = pending ?: return
        waitingForFrame = false
        ray.removeCallbacks(noFrame)
        pending = null
        uncertain = !ok
        editorPending(false)
        if (ok) {
            remember(R.string.text_user, message)
            editor.clearDraft()
        } else toast(R.string.text_failed)
    }
    private var downX = 0f
    private var downY = 0f
    private var left = 0
    private var top = 0
    private var moved = false
    private var held = false
    private val hold = Runnable { held = true; ray.performLongClick() }
    private val slop = ViewConfiguration.get(ax).scaledTouchSlop
    private val outside = Runnable { if (panel != null) collapse() }
    private val resume = Runnable { if (!closed && panel == null) block(false) }

    @SuppressLint("ClickableViewAccessibility")
    fun show(firstMessage: String) {
        if (firstMessage.isNotEmpty()) remember(R.string.text_user, firstMessage)
        editor.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (panel === editor) layout() }
        ray.setOnClickListener {
            when {
                panel != null -> collapse()
                pending != null -> toast(R.string.text_pending)
                editor.draft().isEmpty() && recover(false) != null -> open(recoveryView())
                else -> open(editor)
            }
        }
        ray.setOnLongClickListener {
            collapse()
            open(historyView())
            true
        }
        ray.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ray.removeCallbacks(outside)
                    moved = false
                    held = false
                    downX = e.rawX
                    downY = e.rawY
                    left = rayParams.x
                    top = rayParams.y
                    ray.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> if (!held) {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (hypot(dx, dy) > slop) moved = true
                    if (moved) {
                        ray.removeCallbacks(hold)
                        fx = ((left + dx) / (screenBounds.width() - size).coerceAtLeast(1)).coerceIn(0f, 1f)
                        fy = ((top + dy) / (screenBounds.height() - size).coerceAtLeast(1)).coerceIn(0f, 1f)
                        layout()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    ray.removeCallbacks(hold)
                    if (!moved && !held) ray.performClick()
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    held = true
                    ray.removeCallbacks(hold)
                }
            }
            true
        }
        setup.registerOnSharedPreferenceChangeListener(privacyListener)
        privacy = ScreenshotPrivacy.read(setup)
        rayParams.flags = privacy.flagsFor(TextWindow.RAY, rayParams.flags)
        wm.addView(ray, rayParams)
        layout()
    }

    private fun recoveryView(): View = LinearLayout(ax).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = rounded(ax.px(18))
        fun choice(title: Int, restore: Boolean) {
            addView(Button(ax).apply {
                setText(title)
                isAllCaps = false
                filterTouchesWhenObscured = true
                setOnClickListener {
                    val text = recover(true)
                    collapse()
                    if (restore && text != null) editor.restoreDraft(text)
                    open(editor)
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        choice(R.string.draft_restore, true)
        choice(R.string.draft_discard, false)
    }

    private fun historyView(): View = LinearLayout(ax).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(ax.px(18))
        val pad = ax.px(14)
        setPadding(pad, pad, pad, pad)
        addView(TextView(ax).apply {
            setText(R.string.text_history)
            setTextColor(Color.WHITE)
            textSize = 18f
        })
        val scroll = ScrollView(ax).apply {
            addView(TextView(ax).apply {
                setTextColor(Color.WHITE)
                text = history.joinToString("\n\n")
                textSize = 15f
                setPadding(0, pad, 0, pad)
            })
        }
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        addView(LinearLayout(ax).apply {
            fun action(label: Int, click: () -> Unit) {
                addView(Button(ax).apply {
                    isAllCaps = false
                    setText(label)
                    filterTouchesWhenObscured = true
                    setOnClickListener { click() }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            action(android.R.string.cancel) { collapse() }
            action(R.string.stop_session, stop)
        })
    }

    // This listener handles only outside touches. Buttons and the editor own clicks.
    @SuppressLint("ClickableViewAccessibility")
    private fun open(view: View) {
        if (closed) return
        ray.removeCallbacks(resume)
        block(true)
        panel = view
        val lp = params(ax.px(300), if (view === editor) WRAP_CONTENT else ax.px(320), TextWindow.PRIVATE_PANEL)
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && !hits(event.rawX, event.rawY)) {
                ray.postDelayed(outside, 100)
            }
            false
        }
        view.setOnApplyWindowInsetsListener { _, insets -> keyboardChanged(); insets }
        try {
            wm.addView(view, lp)
            view.findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::collapse)
            layout()
            if (view === editor) {
                editor.focus()
                keyboardChanged()
            }
        } catch (_: RuntimeException) { collapse(); toast(R.string.text_failed_ui); stop() }
    }

    fun layout() {
        if (closed || ray.parent == null) return
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        if (screenBounds != metrics.bounds) onDisplayResized(metrics)
        val width = screenBounds.width()
        val height = screenBounds.height()
        val area = Rect(insets.left, insets.top, maxOf(insets.left, width - insets.right),
            maxOf(insets.top, height - maxOf(keyboardHeight, insets.bottom)))
        val x = visibleRayOffset(fx, width, area.left, area.right, size)
        val y = visibleRayOffset(fy, height, area.top, area.bottom, size)
        if (rayParams.x != x || rayParams.y != y || rayParams.width != size) {
            rayParams.x = x
            rayParams.y = y
            rayParams.width = size
            rayParams.height = size
            wm.updateViewLayout(ray, rayParams)
        }
        val view = panel ?: return
        layoutPanel(view, area, x, y)
    }

    private fun onDisplayResized(metrics: WindowMetrics) {
        screenBounds.set(metrics.bounds)
        size = ax.px(54)
        // An in-flight touch and the previous IME animation used the old display coordinates.
        held = true
        ray.removeCallbacks(hold)
        ray.removeCallbacks(outside)
        motion?.cancel()
        keyboardTarget = keyboardInset(metrics)
        keyboardHeight = keyboardTarget
        // Keep the same attached editor and input connection while the display changes.
        keyboardChanged()
    }

    private fun layoutPanel(view: View, area: Rect, x: Int, y: Int) {
        val lp = view.layoutParams as WindowManager.LayoutParams
        val w = minOf(ax.px(310), area.width() - ax.px(12)).coerceAtLeast(1)
        val h = if (view === editor) maxOf(ax.px(56), view.height) else minOf(ax.px(320), area.height() * 2 / 3)
        val pos = positionTextPanel(area.width(), area.height(), x - area.left, y - area.top, size, w, h, ax.px(6))
        val newHeight = if (view === editor) WRAP_CONTENT else h
        if (lp.x == pos.x + area.left && lp.y == pos.y + area.top && lp.width == w && lp.height == newHeight) return
        lp.x = pos.x + area.left
        lp.y = pos.y + area.top
        lp.width = w
        lp.height = newHeight
        wm.updateViewLayout(view, lp)
    }

    fun hits(x: Float, y: Float) = x >= rayParams.x && x <= rayParams.x + size &&
        y >= rayParams.y && y <= rayParams.y + size

    private fun collapse() {
        ray.removeCallbacks(outside)
        val view = panel ?: return
        panel = null
        ray.removeCallbacks(refreshKeyboard)
        if (!closed) moveKeyboard(0)
        editor.cancel()
        view.windowInsetsController?.hide(WindowInsets.Type.ime())
        if (view.parent != null) wm.removeViewImmediate(view)
        layout()
        if (!closed) ray.postDelayed(resume, 350)
    }

    override fun close() {
        closed = true
        setup.unregisterOnSharedPreferenceChangeListener(privacyListener)
        motion?.cancel()
        ray.removeCallbacks(noFrame)
        ray.removeCallbacks(hold)
        ray.removeCallbacks(resume)
        collapse()
        if (ray.parent != null) wm.removeViewImmediate(ray)
        history.clear()
        editor.clearDraft()
        pending = null
    }
}
