package io.github.mariepop13.auvlo.skydive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.accessibility.*
import android.view.inputmethod.EditorInfo
import io.github.mariepop13.auvlo.MainActivity
import io.github.mariepop13.auvlo.StartWidget

class SkydiveWindows : AccessibilityService() {
    companion object {
        var instance: SkydiveWindows? = null
            private set
    }
    override fun onServiceConnected() {
        instance = this
        // Restore Joy if Android killed the previous process before the session could end.
        StartWidget.refresh(this)
        MainActivity.update()
    }
    override fun onUnbind(intent: Intent): Boolean {
        dismissEndAlert()
        binding = null
        instance = null
        SkydiveForeground.active?.end()
        MainActivity.update()
        return super.onUnbind(intent)
    }
    override fun onInterrupt() { SkydiveForeground.active?.end() }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val active = SkydiveForeground.active ?: return
        if (event.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) active.interruptInput()
        active.observe()
    }

    // The non-interactive pill outlives the foreground session.
    private var endAlert: View? = null

    internal fun dismissEndAlert() {
        val banner = endAlert ?: return
        endAlert = null
        if (banner.parent != null) getSystemService(WindowManager::class.java)?.removeViewImmediate(banner)
    }

    internal fun keepEndPill(pill: View, durationMs: Long) {
        dismissEndAlert()
        endAlert = pill
        pill.postDelayed({ if (endAlert === pill) dismissEndAlert() }, durationMs)
    }

    // Identity, not value equality: even a restart in the same view retires old pictures.
    internal class Binding(val window: Int?, val app: String, private var virtual: VirtualEditor? = null,
                           private var rootless: Boolean = virtual == null) {
        var retired = false
            private set

        fun matches(id: Int, pkg: String?, type: Int) = !retired && (rootless || virtual != null) &&
            window == id && app.isNotBlank() && app == pkg && textInput(type)

        // A known stale session is not the same as sharing an already open
        // editor for which we never received onStartInput.
        fun observeWindow(id: Int) { if (window != null && window != id) retire() }
        private fun retire() {
            retired = true
            virtual = null
        }

        // Only onStartInput can establish a pair. Losing it cannot redirect a
        // live connection, even if the old host or child later reappears.
        fun retireVirtual() { if (virtual != null) retire() }
        fun observeTree(current: () -> VirtualEditor?): Binding? {
            // Losing a previously visible tree is not a way to bypass its checks.
            rootless = false
            if (virtual == null) return null
            if (virtual != current()) retire()
            return takeUnless { retired }
        }
    }
    private var binding: Binding? = null

    internal fun clearBinding() { binding = null }
    internal fun isCurrent(session: Binding?) = session === binding

    override fun onCreateInputMethod() = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            val active = SkydiveForeground.active ?: return
            val window = windows.firstOrNull { it.isFocused }?.takeIf { it.displayId == 0 && it.isActive }
            val app = attribute.packageName.orEmpty()
            val bound = if (window != null && textInput(attribute.inputType)) runCatching {
                val root = window.root
                // Android can still cache the previous field when the new input
                // connection starts. Resolve focus from this window once per session.
                if (root != null) clearCachedSubtree(root)
                val field = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                val virtual = virtualEditor(window, app, root, field)
                Binding(window.id, app, virtual, rootless = root == null)
            }.getOrNull() else null
            binding = bound ?: Binding(window?.id, app, rootless = false)
            active.observe()
        }
        override fun onFinishInput() {
            super.onFinishInput()
            binding = null
            SkydiveForeground.active?.observe()
        }
    }

    // Both routes fence commands by session, but only the one without a
    // focused editor must restrict editing to text and field navigation.
    internal data class Target(val id: Int, val app: String, val keyboard: Int?, val editor: EditNode?,
                               val session: Binding? = null) {
        val input = if (editor == null) session else null
        fun accepts(node: EditNode) = session?.retired != true && editor == node &&
            node.safe(id, app) && node.enabled && node.focused && node.editable
    }

    private fun virtualEditor(window: AccessibilityWindowInfo, app: String, root: AccessibilityNodeInfo?,
                              field: AccessibilityNodeInfo?): VirtualEditor? {
        if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION ||
            !window.isActive || !window.isFocused || window.displayId != 0 ||
            root == null || field == null || field.isEditable ||
            root.windowId != window.id || root.packageName?.toString() != app ||
            app == packageName || app == "com.android.systemui" || !navigationAllowed(window.type, app, root))
            return null
        val ime = inputMethod ?: return null
        val info = ime.currentInputEditorInfo ?: return null
        if (!ime.currentInputStarted || ime.currentInputConnection == null || info.packageName != app ||
            !textInput(info.inputType) || !field.refresh()) return null
        return field.editNode().virtualEditor(window.id, app, field.childCount) { i ->
            field.getChild(i)?.takeIf { it.refresh() }?.editNode()
        }
    }

    internal fun target(): Target? {
        if (instance !== this || getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked ||
            !getSystemService(PowerManager::class.java)!!.isInteractive) {
            binding?.retireVirtual()
            return null
        }
        val all = windows
        val focused = all.firstOrNull { it.isFocused }
        if (focused == null || focused.displayId != 0) {
            binding?.retireVirtual()
            return null
        }
        val bound = binding
        bound?.observeWindow(focused.id)
        val keyboard = all.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.id
        val root = focused.root
        // A system window must identify itself through its tree, never a stale editor binding.
        if (root == null) {
            bound?.retireVirtual()
            if (focused.type != AccessibilityWindowInfo.TYPE_APPLICATION || !focused.isActive || bound == null)
                return null
            val ime = inputMethod ?: return null
            val info = ime.currentInputEditorInfo ?: return null
            if (!ime.currentInputStarted || ime.currentInputConnection == null ||
                !bound.matches(focused.id, info.packageName, info.inputType) ||
                bound.app == packageName || !navigationAllowed(focused.type, bound.app, null)) return null
            return Target(focused.id, bound.app, keyboard, null, bound)
        }
        val pkg = root.packageName?.toString()
        if (pkg == null || pkg == packageName || !navigationAllowed(focused.type, pkg, root)) {
            bound?.retireVirtual()
            return null
        }
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        return treeTarget(focused.id, pkg, keyboard, field?.editNode(), bound) {
            runCatching { virtualEditor(focused, pkg, root, field) }.getOrNull()
        }
    }
}

private fun textInput(type: Int) =
    type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT && !SkydiveEditor.sensitive(type)

internal fun treeTarget(id: Int, app: String, keyboard: Int?, field: EditNode?,
                        session: SkydiveWindows.Binding?, current: () -> VirtualEditor?): SkydiveWindows.Target? {
    val input = session?.observeTree {
        if (session.window != id || session.app != app || field?.canHost(id, app) != true) null
        else current()?.takeIf { it.host == field.id }
    }
    if (field?.sensitive == true) return null
    val editor = field?.takeIf { it.editable }
    return SkydiveWindows.Target(id, app, keyboard, editor, if (editor != null) session else input)
}

internal fun AccessibilityNodeInfo.editNode() = EditNode(this, windowId, packageName?.toString(),
    isFocused, isEnabled, isVisibleToUser, isEditable, isPassword, inputType,
    Build.VERSION.SDK_INT >= 34 && isAccessibilityDataSensitive)

// AccessibilityNodeInfo equality compares source (including virtual ID) and window.
// Only use these identities, never bounds, class names, text or sibling order.
internal data class VirtualEditor(val host: Any, val child: Any)

internal data class EditNode(val id: Any, val window: Int, val app: String?, val focused: Boolean,
    val enabled: Boolean, val visible: Boolean, val editable: Boolean, val password: Boolean,
    val inputType: Int, val dataSensitive: Boolean) {
    val sensitive get() = password || dataSensitive || SkydiveEditor.sensitive(inputType)
    fun safe(win: Int, pkg: String) = window == win && pkg.isNotBlank() && app == pkg && !sensitive
    fun canHost(win: Int, pkg: String) = safe(win, pkg) && enabled && visible && focused && !editable

    fun virtualEditor(win: Int, pkg: String, count: Int, childAt: (Int) -> EditNode?): VirtualEditor? {
        if (!canHost(win, pkg)) return null
        // Each refresh can require IPC on the main thread. Reject a large
        // container rather than declaring a child unique from a partial scan.
        if (count !in 1..AccessibilityNodeInfo.MAX_NUMBER_OF_PREFETCHED_NODES) return null
        var editor: EditNode? = null
        for (i in 0 until count) {
            val child = childAt(i) ?: return null
            if (child.id == id || !child.safe(win, pkg)) return null
            if (!child.enabled || !child.visible || !child.editable) continue
            if (editor != null) return null
            editor = child
        }
        return VirtualEditor(id, editor?.id ?: return null)
    }
}

// Match specific panel contents because System UI also owns confirmation dialogs.
private val systemPanelIds = listOf(
    "notification_stack_scroller", "qs_panel", "quick_settings_panel",
    "volume_panel_expand_view_contents"
)

private fun AccessibilityNodeInfo.isNavigationPanel(): Boolean {
    if (systemPanelIds.any { findAccessibilityNodeInfosByViewId("com.android.systemui:id/$it").isNotEmpty() })
        return true

    // Compose exposes VolumePanel on a virtual node that Android's ID search can miss.
    // Look only near the root so unrelated dialogs never require a full tree walk.
    val pending = ArrayDeque<AccessibilityNodeInfo>()
    pending.add(this)
    var remaining = 24
    while (pending.isNotEmpty()) {
        val node = pending.removeFirst()
        if (node.viewIdResourceName == "com.android.systemui:id/VolumePanel") return true
        for (i in 0 until minOf(node.childCount, remaining)) {
            remaining--
            node.getChild(i)?.let(pending::addLast)
        }
    }
    return false
}

internal fun navigationAllowed(type: Int, pkg: String, root: AccessibilityNodeInfo?): Boolean {
    if (type != AccessibilityWindowInfo.TYPE_APPLICATION && type != AccessibilityWindowInfo.TYPE_SYSTEM) return false
    return when (pkg) {
        "com.android.systemui" -> root?.isNavigationPanel() == true
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller" -> false
        else -> type == AccessibilityWindowInfo.TYPE_APPLICATION
    }
}
