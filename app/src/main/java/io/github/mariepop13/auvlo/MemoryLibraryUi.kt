package io.github.mariepop13.auvlo

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.View
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.WindowInsets
import android.window.OnBackInvokedDispatcher
import android.view.ContextThemeWrapper
import android.view.inputmethod.InputMethodManager
import android.content.Context
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.MultiNoteContextSelector
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.*
import io.github.mariepop13.auvlo.skydive.TaskCard
import io.github.mariepop13.auvlo.skydive.TaskMemoryAccess
import java.util.UUID

internal fun MemoryStart.canRequestDeviceControls(): Boolean = when (this) {
    is MemoryStart.Manual, is MemoryStart.Automatic -> true
    is MemoryStart.Original -> card != null && sample == null
    MemoryStart.Suppress -> false
}

/** Local General-space library with a separate, opt-in review for the next voice session. */
internal class MemoryLibraryUi(
    private val activity: Activity,
    private val canUse: () -> Boolean,
    private val sessionActions: (addRow: (Int, () -> Unit) -> Unit, refresh: () -> Unit) -> Unit = { _, _ -> },
    private val textStart: ((MemoryStart) -> Unit)? = null,
    private val allowDictation: (() -> Unit)? = null,
    private val launch: (MemoryStart) -> Unit,
) {
    private val initialScope = ChatLogin(activity).taskMemoryScope()
    private fun store(): MultiNoteStore? {
        if (!canUse() || initialScope == null || activity.isFinishing || activity.isDestroyed ||
            ChatLogin(activity).taskMemoryScope() != initialScope) return null
        return MultiNoteStore.forProbe(activity, MultiNoteStore.GENERAL)
    }
    private var tasks = false
    private var query = ""
    private enum class Filter { ALL, PINNED, ARCHIVED }
    private var filter = Filter.ALL
    private var dialog: Dialog? = null
    private var listScroller: ScrollView? = null
    private enum class Page { START, LIBRARY, SETTINGS, EDITOR, SELECT, REVIEW, SUGGESTIONS, ARCHIVE_REVIEW }
    private var currentPage = Page.LIBRARY
    private var libraryScrollY = 0
    private var settingsPanel: LinearLayout? = null
    private var onSettingsChange: () -> Unit = {}
    private var customizeExpanded = false
    private var selectorScrollY = 0
    private var suggestionsScrollY = 0
    private val selectedNotes = LinkedHashSet<UUID>()
    private val selectedTasks = LinkedHashSet<UUID>()
    private val page = Color.rgb(17, 22, 28)
    private val surface = Color.rgb(24, 32, 41)
    private val outline = Color.rgb(42, 52, 62)
    private val ink = Color.rgb(242, 245, 247)
    private val subtle = Color.rgb(170, 182, 193)
    private val accent = Color.rgb(98, 219, 235)
    private val danger = Color.rgb(246, 171, 165)
    private val themed by lazy { ContextThemeWrapper(activity, android.R.style.Theme_Material) }
    private fun label(id: Int) = activity.getString(id)
    private fun dp(n: Int) = (n * activity.resources.displayMetrics.density + .5f).toInt()
    private fun box(color: Int, radius: Int = 6, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }
    private fun stack() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun inset() = dp(maxOf(16, (activity.resources.configuration.screenWidthDp - 520) / 2))
    private fun panel() = stack().apply { setPadding(inset(), dp(8), inset(), dp(20)) }
    private fun tap(color: Int = Color.TRANSPARENT, radius: Int = 6) =
        RippleDrawable(ColorStateList.valueOf(Color.argb(30, 170, 182, 193)), box(color, radius), box(Color.WHITE, radius))
    private fun LinearLayout.divider() = addView(View(activity).apply { setBackgroundColor(outline) },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
    private fun scroll(content: View) = ScrollView(activity).apply {
        isFillViewport = false
        clipToPadding = false
        addView(content)
    }
    private fun LinearLayout.gap(n: Int) = addView(View(activity), LinearLayout.LayoutParams(1, dp(n)))
    private fun LinearLayout.text(value: CharSequence, size: Float = 14f, color: Int = subtle, bold: Boolean = false) {
        addView(TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(color)
            typeface = if (bold) Typeface.create(Typeface.DEFAULT, 500, false) else Typeface.DEFAULT
        })
    }
    private fun styledButton(value: CharSequence, primary: Boolean, selected: Boolean = false,
        destructive: Boolean = false, run: () -> Unit) = Button(themed).apply {
        text = value
        isAllCaps = false
        textSize = 16f
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        minHeight = dp(48)
        minimumHeight = dp(48)
        minWidth = 0
        minimumWidth = 0
        gravity = Gravity.CENTER
        setTextColor(if (destructive) danger else if (primary || selected) accent else ink)
        setPadding(dp(10), 0, dp(10), 0)
        background = tap(radius = if (selected) 0 else 6)
        isSelected = selected
        setOnClickListener { run() }
    }
    private fun LinearLayout.button(id: Int, primary: Boolean = false, destructive: Boolean = false, onClick: () -> Unit) {
        addView(styledButton(label(id), primary, destructive = destructive, run = onClick).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private fun failed() = Toast.makeText(activity, R.string.memory_library_error, Toast.LENGTH_LONG).show()

    fun show() = showLibrary()

    private fun refreshLibrary() = showLibrary(listScroller?.scrollY ?: libraryScrollY)


    fun dismiss() {
        dialog?.dismiss()
    }

    private fun split(first: LinearLayout, second: LinearLayout): LinearLayout {
        val width = activity.resources.configuration.screenWidthDp
        val wide = width >= 680 && activity.resources.configuration.fontScale <= 1.3f
        val padding = if (wide) dp(maxOf(24, (width - 960) / 2)) else inset()
        return stack().apply {
            setPadding(padding, dp(12), padding, dp(24))
            if (wide) {
                orientation = LinearLayout.HORIZONTAL
                addView(first, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(second, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(40) })
            } else {
                addView(first)
                gap(16)
                divider()
                gap(16)
                addView(second)
            }
        }
    }

    private fun LinearLayout.section(id: Int) {
        text(label(id), 18f, accent, bold = true)
        getChildAt(childCount - 1).isAccessibilityHeading = true
        gap(8)
    }

    private fun LinearLayout.choice(id: Int, value: Int, enabled: Boolean = true, run: () -> Unit) {
        val row = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(0, dp(6), 0, dp(6))
            background = tap()
            filterTouchesWhenObscured = true
            isFocusable = true
            setOnClickListener { if (store() != null) run() else failed() }
            isEnabled = enabled
            contentDescription = label(id)
            stateDescription = label(value)
            text(label(id), 16f, if (enabled) ink else subtle)
            getChildAt(0).layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val active = value == R.string.flow_allowed || value == R.string.flow_on ||
                value == R.string.flow_selected || value == R.string.flow_expanded
            text(label(value) + if (enabled && value != R.string.flow_selected) "  ›" else "",
                14f, if (enabled && active) accent else subtle)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(row, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        divider()
    }

    fun showStart() = startReview(null)

    private fun startReview(preference: MemoryStart?) {
        val local = store() ?: return dismiss()
        val account = initialScope ?: return dismiss()
        val saved = local.read()
        val state = (saved as? Read.Loaded)?.state
        val scope = MultiNoteContextSelector.Scope(account, MultiNoteStore.GENERAL)
        val automatic = state?.let {
            MultiNoteContextSelector.automaticSelection(MultiNoteContextSelector.Snapshot(scope, it))
        }?.let { MemoryStart.Automatic(scope, it) }
        val original = if (automatic == null && saved != Read.Invalid)
            MemoryStart.original(activity, account) else null
        val choice = preference ?: automatic ?: original ?: MemoryStart.Suppress
        if (!choice.current(activity, local)) {
            Toast.makeText(activity, R.string.memory_context_expired, Toast.LENGTH_LONG).show()
            return startReview(MemoryStart.Suppress)
        }
        val options = stack()
        val preview = stack()
        options.section(R.string.flow_session)
        fun option(id: Int, candidate: MemoryStart?) {
            val status = when (candidate) {
                null -> R.string.flow_off
                choice -> R.string.flow_selected
                else -> R.string.flow_use
            }
            options.choice(id, status, candidate != null) { startReview(candidate) }
        }
        when {
            saved == Read.Invalid -> options.text(label(R.string.memory_library_error))
            state == null || state.mode == Mode.DISABLED -> enableLibrary(options, state?.version)
            state.mode == Mode.PAUSED -> {
                options.text(label(R.string.flow_paused))
                options.button(R.string.memory_library_resume, primary = true) {
                    if (store()?.enable(state.version) == true) afterChange() else failed()
                }
            }
            else -> {
                if (automatic != null) option(R.string.flow_automatic, automatic)
                else options.text(label(R.string.memory_settings_hint))
                options.choice(R.string.flow_choose,
                    if (choice is MemoryStart.Manual) R.string.flow_selected else R.string.flow_use) {
                    if (choice !is MemoryStart.Manual) {
                        selectedNotes.clear()
                        selectedTasks.clear()
                        selectorScrollY = 0
                    }
                    showSelector()
                }
            }
        }
        if (original != null) option(if (original.card != null) R.string.flow_original else R.string.flow_sample, original)
        option(R.string.flow_without, MemoryStart.Suppress)
        options.gap(8)
        val explanation = when (choice) {
            is MemoryStart.Manual -> R.string.memory_context_consent
            is MemoryStart.Automatic -> R.string.flow_auto_help
            is MemoryStart.Original -> if (choice.card != null) R.string.flow_card_help
                else if (choice.writing) R.string.flow_sample_write else R.string.flow_sample_read
            MemoryStart.Suppress -> R.string.flow_no_memory
        }
        options.text(label(explanation))
        preview.section(R.string.flow_receive)
        val context = when (choice) {
            is MemoryStart.Manual -> choice.reviewed
            is MemoryStart.Automatic -> choice.reviewed.context
            else -> null
        }
        context?.tasks?.forEachIndexed { i, task ->
            preview.taskPreview(task.goal, task.progress, task.next,
                choice is MemoryStart.Automatic && choice.canEdit(i))
        }
        context?.notes?.forEach { note ->
            preview.text(note.title, 16f, ink, true)
            preview.text(note.text, 15f, ink)
            preview.text(label(R.string.flow_note_read))
            preview.gap(12)
        }
        when (choice) {
            is MemoryStart.Automatic -> {
                if (context == null) preview.text(label(R.string.flow_empty))
                if (!context?.tasks.isNullOrEmpty()) preview.text(label(R.string.continue_preview))
                preview.text(label(if (choice.reviewed.manageTasks) R.string.flow_write
                    else R.string.flow_save), 14f, accent)
                if (state != null) preview.text(label(manualSummary(state)))
            }
            is MemoryStart.Manual -> preview.text(label(R.string.flow_readonly), 14f, accent)
            MemoryStart.Suppress -> preview.text(label(R.string.flow_none))
            is MemoryStart.Original -> {
                val card = choice.card?.card
                if (card != null) preview.taskPreview(card.goal, card.progress, card.next, true)
                else preview.text(choice.sample ?: label(R.string.flow_empty))
            }
        }
        preview.gap(16)
        val policy = if (choice is MemoryStart.Original && !choice.canRequestDeviceControls())
            DeviceControls.NEVER else DeviceControls.read(activity, account)
        preview.text(activity.getString(R.string.controls_summary, label(policy.label)), 15f, accent)
        preview.gap(8)
        fun startReviewed(start: (MemoryStart) -> Unit) {
            val current = store()
            if (current == null || !choice.current(activity, current)) {
                Toast.makeText(activity, R.string.memory_context_expired, Toast.LENGTH_LONG).show()
                startReview(MemoryStart.Suppress)
            } else {
                dismiss()
                start(choice)
            }
        }
        fun startButton(id: Int, start: (MemoryStart) -> Unit) {
            preview.addView(styledButton(label(id), true) { startReviewed(start) }.apply {
                filterTouchesWhenObscured = true
                background = tap(accent, 24)
                setTextColor(page)
            }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        startButton(R.string.flow_start, launch)
        if (textStart != null && (choice !is MemoryStart.Original || choice.card != null)) {
            preview.gap(12)
            preview.text(label(R.string.text_help))
            if (choice is MemoryStart.Automatic) preview.text(label(R.string.draft_info))
            preview.text(label(if (choice == MemoryStart.Suppress) R.string.text_no_memory else R.string.text_memory))
            startButton(R.string.text_start, textStart)
            if (allowDictation != null && activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                preview.button(R.string.text_allow_dictation) { allowDictation.invoke() }
            }
        }
        screen(R.string.flow_title, split(options, preview), if (choice is MemoryStart.Manual) Page.REVIEW else Page.START)
    }

    private fun LinearLayout.taskPreview(goal: String, progress: String, next: String, editable: Boolean) {
        text(goal, 16f, ink, true)
        text(activity.getString(R.string.flow_progress, progress), 15f)
        text(activity.getString(R.string.flow_next, next), 15f, ink)
        text(label(if (editable) R.string.flow_edit else R.string.flow_read), 14f, if (editable) accent else subtle)
        gap(14)
    }

    // Settings owns its scroll view and width. Do not apply the Library dialog insets again.
    fun renderSettings(panel: LinearLayout, onChange: () -> Unit) {
        currentPage = Page.SETTINGS
        settingsPanel = panel
        onSettingsChange = onChange
        panel.removeAllViews()
        val local = store() ?: return panel.text(label(R.string.task_card_scope_missing))
        val first = stack()
        val second = stack()
        val saved = local.read()
        val state = (saved as? Read.Loaded)?.state?.takeUnless { it.mode == Mode.DISABLED }
        if (state == null) {
            if (saved == Read.Invalid) first.text(label(R.string.memory_library_error))
            else enableLibrary(first, (saved as? Read.Loaded)?.state?.version)
        } else {
            val paused = state.mode == Mode.PAUSED
            if (paused) first.text(label(R.string.flow_paused))
            fun LinearLayout.permission(id: Int, checked: Boolean, consent: Int, allow: Int, revoke: Int,
                enabled: Boolean = true, change: (MultiNoteStore, Boolean) -> Boolean) {
                val value = when (id) {
                    R.string.flow_limits -> if (checked) R.string.flow_expanded else R.string.flow_standard
                    R.string.memory_automatic_title -> if (checked) R.string.flow_on else R.string.flow_off
                    else -> if (checked) R.string.flow_allowed else R.string.flow_off
                }
                choice(id, value, checked || (!paused && enabled)) {
                    AlertDialog.Builder(themed).setTitle(id).setMessage(if (checked) revoke else consent)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(if (checked) R.string.flow_turn_off else allow) { _, _ ->
                            if (store()?.let { change(it, !checked) } == true) refreshSettings() else failed()
                        }.show().getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
                }
            }
            first.section(R.string.flow_full_access)
            if (state.fullAccess) {
                if (!paused) first.text(label(R.string.flow_full_active), 16f, accent, true)
            } else if (!paused) {
                first.text(label(R.string.flow_full_summary))
                first.addView(styledButton(label(R.string.flow_full_grant), primary = true) {
                    if (store() == null) return@styledButton failed()
                    AlertDialog.Builder(themed).setTitle(R.string.flow_full_title)
                        .setMessage(R.string.flow_full_consent)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.flow_full_allow) { _, _ ->
                            if (store()?.grantFullAccess(state.version) == true) refreshSettings() else failed()
                        }.show().getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
                }.apply { filterTouchesWhenObscured = true },
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            first.text(label(R.string.flow_private))
            first.disclosure(R.string.flow_customize, initiallyOpen = customizeExpanded,
                onToggle = { customizeExpanded = it }) {
                section(R.string.flow_see)
                permission(R.string.memory_automatic_title, state.automaticMemory, R.string.memory_automatic_consent,
                    R.string.memory_automatic_enable, R.string.flow_auto_off) { s, on -> s.setAutomaticMemory(state.version, on) }
                text(label(R.string.flow_save_help))
                permission(R.string.flow_share, state.shareManualTasks, R.string.memory_share_manual_consent,
                    R.string.memory_share_manual_allow, R.string.flow_share_off, state.automaticMemory) { s, on ->
                    s.setShareManualTasks(state.version, on)
                }
                gap(20)
                section(R.string.flow_change)
                permission(R.string.flow_auvie_edit, state.taskManagementEnabled, R.string.memory_task_management_consent,
                    R.string.memory_task_management_enable, R.string.flow_auvie_off, state.automaticMemory) { s, on ->
                    s.setTaskManagementEnabled(state.version, on)
                }
                permission(R.string.flow_manual_edit, state.manageManualTasks, R.string.memory_manage_manual_consent,
                    R.string.memory_manage_manual_allow, R.string.flow_edit_off,
                    state.shareManualTasks && state.taskManagementEnabled) { s, on ->
                    s.setManageManualTasks(state.version, on)
                }
                gap(8)
                text(label(manualSummary(state)), 14f, accent)
                text(label(R.string.flow_archive_help))
            }
            first.gap(16)
            second.section(R.string.flow_session_limits)
            second.permission(R.string.flow_limits, state.expandedAutomaticMemory, R.string.memory_expanded_consent,
                R.string.memory_expanded_enable, R.string.flow_limits_off, state.automaticMemory) { s, on ->
                s.setExpandedAutomaticMemory(state.version, on)
            }
            val expanded = state.expandedAutomaticMemory
            val counts = LinearLayout(activity)
            listOf((if (expanded) 6 else 2) to R.string.memory_library_notes,
                (if (expanded) 4 else 2) to R.string.memory_context_open_tasks,
                (if (expanded) 12 else 4) to R.string.flow_attempts).forEach { (count, id) ->
                counts.addView(stack().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    text(count.toString(), 21f, ink, true)
                    text(label(id), 13f)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            second.gap(10)
            second.addView(counts)
            second.gap(10)
            second.text(label(R.string.flow_limit_help))
            second.gap(20)
        }
        second.section(R.string.flow_data)
        renderSessionMemory(second)
        if (state != null) second.disclosure(R.string.memory_library_data_management, true) {
            text(label(R.string.memory_library_data_management_help))
            button(R.string.memory_library_clear, destructive = true) {
                confirm(R.string.memory_library_clear, R.string.memory_library_clear_message) {
                    store()?.clear(state.version) == true
                }
            }
            button(R.string.memory_library_disable, destructive = true) {
                confirm(R.string.memory_library_disable, R.string.memory_library_disable_message) {
                    store()?.disable(state.version) == true
                }
            }
        }
        if (state != null) {
            val paused = state.mode == Mode.PAUSED
            first.button(if (paused) R.string.memory_library_resume else R.string.memory_library_pause) {
                val ok = if (paused) store()?.enable(state.version) else store()?.pause(state.version)
                if (ok == true) refreshSettings() else failed()
            }
        }
        panel.addView(first)
        panel.gap(12)
        panel.addView(second)
        panel.divider()
    }

    private fun manualSummary(state: State) = when {
        state.mode == Mode.PAUSED -> R.string.flow_paused
        !state.automaticMemory -> R.string.flow_disabled
        !state.shareManualTasks -> R.string.flow_unshared
        state.manageManualTasks -> R.string.flow_manual_write
        !state.taskManagementEnabled -> R.string.flow_requires_edit
        else -> R.string.flow_manual_read
    }

    private fun LinearLayout.disclosure(id: Int, danger: Boolean = false, initiallyOpen: Boolean = false,
        onToggle: (Boolean) -> Unit = {}, content: LinearLayout.() -> Unit) {
        addSettingsSection(id, nested = true, danger = danger, initiallyOpen = initiallyOpen,
            onToggle = onToggle) { panel -> panel.content() }
    }

    private fun selectorRequest(state: State): MultiNoteContextSelector.Request? {
        val scope = initialScope ?: return null
        return MultiNoteContextSelector.Request(MultiNoteContextSelector.Scope(scope, MultiNoteStore.GENERAL),
            state.version, selectedNotes.toList(), selectedTasks.toList())
    }

    private fun showSelector() {
        val s = store() ?: run { dialog?.dismiss(); return }
        val state = (s.read() as? Read.Loaded)?.state?.takeIf { it.mode == Mode.ENABLED }
            ?: return startReview(MemoryStart.Suppress)
        val notes = state.notes.filterNot { it.value.archived }
        val tasks = state.tasks.filter { !it.value.archived && it.value.status != Status.DONE }
        selectedNotes.retainAll(notes.map { it.id }.toSet())
        selectedTasks.retainAll(tasks.map { it.id }.toSet())
        val panel = panel()
        panel.text(label(R.string.flow_readonly), 14f, accent)
        panel.text(label(R.string.memory_context_limits))
        panel.gap(10)
        val review = styledButton(label(R.string.memory_context_review), primary = true) {
            val request = selectorRequest(state) ?: return@styledButton
            val existing = (store()?.read() as? Read.Loaded)?.state
            if (existing == null || existing.version != request.version || existing.mode != Mode.ENABLED) {
                Toast.makeText(activity, R.string.memory_context_expired, Toast.LENGTH_LONG).show()
                startReview(MemoryStart.Suppress)
                return@styledButton
            }
            val context = store()?.let { MultiNoteContextSelector.fromStore(it, request) }
            if (context == null) {
                Toast.makeText(activity, R.string.memory_context_cannot_use, Toast.LENGTH_LONG).show()
                return@styledButton
            }
            selectorScrollY = listScroller?.scrollY ?: 0
            startReview(MemoryStart.Manual(request, context))
        }
        fun updateReview() {
            review.isEnabled = selectedNotes.isNotEmpty() || selectedTasks.isNotEmpty()
            review.alpha = if (review.isEnabled) 1f else .5f
        }
        fun item(id: UUID, name: String, selected: MutableSet<UUID>) {
            panel.addView(CheckBox(themed).apply {
                text = name
                styleCheck()
                isChecked = id in selected
                var reverting = false
                setOnCheckedChangeListener { _, checked ->
                    if (reverting) return@setOnCheckedChangeListener
                    if (checked && selected.size >= 2) {
                        reverting = true
                        isChecked = false
                        reverting = false
                        Toast.makeText(activity, R.string.memory_context_limit_reached, Toast.LENGTH_SHORT).show()
                    } else {
                        if (checked) selected.add(id) else selected.remove(id)
                        updateReview()
                    }
                }
            }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        panel.heading(R.string.memory_library_notes)
        if (notes.isEmpty()) panel.text(label(R.string.memory_context_no_notes))
        notes.forEach { item(it.id, it.value.title, selectedNotes) }
        panel.gap(12)
        panel.heading(R.string.memory_context_open_tasks)
        if (tasks.isEmpty()) panel.text(label(R.string.memory_context_no_tasks))
        tasks.forEach { item(it.id, it.value.card.goal, selectedTasks) }
        updateReview()
        val footer = stack().apply {
            divider()
            setPadding(inset(), 0, inset(), dp(6))
            addView(review, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        screen(R.string.memory_context_choose, panel, Page.SELECT, scrollY = selectorScrollY, footer = footer)
    }

    private fun LinearLayout.heading(id: Int) {
        addView(TextView(activity).apply {
            text = label(id)
            textSize = 13f
            setTextColor(subtle)
            typeface = Typeface.create(Typeface.DEFAULT, 500, false)
            isAccessibilityHeading = true
        })
        gap(4)
    }

    private fun enableLibrary(panel: LinearLayout, version: Version?) {
        panel.text(label(if (version == null) R.string.memory_library_not_setup else R.string.memory_library_disabled),
            16f, ink, bold = true)
        panel.gap(5)
        panel.text(label(if (version == null) R.string.memory_library_disclosure else R.string.memory_library_disabled_help), 14f)
        panel.gap(4)
        panel.button(R.string.memory_library_enable, primary = true) {
            val consent = if (version == null) R.string.memory_library_consent else R.string.memory_library_reenable_consent
            confirm(R.string.memory_library_enable, consent) {
                val current = store() ?: return@confirm false
                if (version != null) current.enable(version) else {
                    MultiNoteStore.enablePreview(current, TaskMemoryAccess.directory(activity))
                }
            }
        }
    }

    private fun showLibrary(scrollY: Int = 0) {
        val s = store() ?: run { dialog?.dismiss(); return }
        val panel = panel()
        var add: (() -> Unit)? = null
        when (val saved = s.read()) {
            Read.Invalid -> panel.text(label(R.string.memory_library_error))
            Read.Missing -> panel.text(label(R.string.library_setup_hint))
            is Read.Loaded -> {
                render(panel, saved.state)
                if (saved.state.mode != Mode.DISABLED) add = {
                    if (tasks) editTask(saved.state, null) else editNote(saved.state, null)
                }
            }
        }
        screen(R.string.memory_library_title, panel, Page.LIBRARY, scrollY = scrollY,
            action = add?.let { (if (tasks) R.string.memory_library_add_task else R.string.memory_library_add_note) to it })
    }

    private fun hideKeyboard() {
        dialog?.currentFocus?.let {
            (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.hideSoftInputFromWindow(it.windowToken, 0)
        }
    }

    private fun back() {
        hideKeyboard()
        when (currentPage) {
            Page.EDITOR -> showLibrary(libraryScrollY)
            Page.SETTINGS -> Unit // Inline section. The activity handles Back.
            Page.SELECT -> startReview(MemoryStart.Suppress)
            Page.SUGGESTIONS -> showLibrary(libraryScrollY)
            Page.REVIEW -> showSelector()
            Page.ARCHIVE_REVIEW -> showSuggestions(suggestionsScrollY)
            Page.LIBRARY, Page.START -> dismiss()
        }
    }

    private fun screen(title: Int, content: LinearLayout, destination: Page,
        scrollY: Int = 0, action: Pair<Int, () -> Unit>? = null, footer: View? = null) {
        if (store() == null) { dialog?.dismiss(); return }
        currentPage = destination
        val root = stack().apply {
            setBackgroundColor(page)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
                WindowInsets.CONSUMED
            }
        }
        root.isFocusableInTouchMode = true
        root.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        val headerInset = if (destination in listOf(Page.START, Page.REVIEW)) dp(6) else maxOf(dp(4), inset() - dp(12))
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(headerInset, 0, headerInset, 0)
        }
        header.addView(ImageButton(themed).apply {
            setImageResource(R.drawable.ic_memory_library_back)
            contentDescription = label(if (destination == Page.LIBRARY || destination == Page.START)
                R.string.memory_nav_home else R.string.memory_library_back)
            background = tap()
            setOnClickListener { back() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(TextView(activity).apply {
            text = label(title)
            textSize = 22f
            setTextColor(ink)
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            accessibilityHeadingCompat()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { marginStart = dp(4); marginEnd = dp(4) })
        action?.let { (id, run) ->
            if (destination == Page.LIBRARY) {
                header.iconAction(R.drawable.ic_memory_add, id, accent) { run() }
            } else {
                header.addView(styledButton(label(id), primary = true, run = run).apply {
                    textSize = 14f
                    filterTouchesWhenObscured = true
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        root.addView(header)
        root.divider()
        val scroller = scroll(content)
        listScroller = scroller
        root.addView(scroller, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        footer?.let { root.addView(it, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        val windowDialog = dialog ?: Dialog(activity, android.R.style.Theme_Material_NoActionBar).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(false)
            setOnKeyListener { _, code, event ->
                if (code == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                    back()
                    true
                } else false
            }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::back)
            setOnDismissListener {
                selectedTasks.clear()
                selectedNotes.clear()
                query = ""
                dialog = null
                listScroller = null
            }
        }.also { dialog = it }
        root.requestFocus()
        windowDialog.setContentView(root)
        if (!windowDialog.isShowing) windowDialog.show()
        windowDialog.window?.apply {
            setDecorFitsSystemWindows(false)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawableResource(android.R.color.transparent)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            statusBarColor = page
            navigationBarColor = page
        }
        root.requestApplyInsets()
        root.requestFocus()
        scroller.post { if (listScroller === scroller) scroller.scrollTo(0, scrollY) }
    }
    private fun LinearLayout.iconAction(drawable: Int, id: Int, color: Int, run: () -> Unit) {
        addView(ImageButton(themed).apply {
            setImageResource(drawable)
            imageTintList = ColorStateList.valueOf(color)
            contentDescription = label(id)
            tooltipText = label(id)
            background = tap()
            setOnClickListener { if (store() != null) run() else failed() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
    }

    private fun refreshSettings() {
        val panel = settingsPanel ?: return
        if (currentPage != Page.SETTINGS || store() == null) return
        renderSettings(panel, onSettingsChange)
        onSettingsChange()
    }

    private fun afterChange() {
        when (currentPage) {
            Page.SETTINGS -> refreshSettings()
            Page.EDITOR -> showLibrary(libraryScrollY)
            Page.LIBRARY -> refreshLibrary()
            Page.SELECT, Page.REVIEW, Page.START -> startReview(MemoryStart.Suppress)
            Page.SUGGESTIONS -> showSuggestions(suggestionsScrollY)
            Page.ARCHIVE_REVIEW -> showSuggestions(suggestionsScrollY)
        }
    }

    private fun TextView.accessibilityHeadingCompat() { isAccessibilityHeading = true }

    private fun confirm(title: Int, message: Int, action: () -> Boolean) {
        val confirmation = AlertDialog.Builder(themed).setTitle(title).setMessage(message)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(title) { _, _ ->
                if (action()) afterChange() else failed()
            }.show()
        if (title == R.string.memory_library_clear || title == R.string.memory_library_disable ||
            title == R.string.memory_library_delete) {
            confirmation.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(danger)
        }
    }

    private fun render(panel: LinearLayout, state: State) {
        if (state.mode == Mode.DISABLED) {
            panel.text(label(R.string.library_setup_hint))
            return
        }
        if (state.mode == Mode.PAUSED) {
            panel.text(label(R.string.memory_library_paused), 13f)
            panel.gap(4)
        }
        val tabs = LinearLayout(activity).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        fun tab(id: Int, selectTasks: Boolean) {
            val selected = tasks == selectTasks
            val segment = stack()
            val button = styledButton(label(id), primary = false, selected = selected) {
                if (tasks != selectTasks) { tasks = selectTasks; query = ""; filter = Filter.ALL; show() }
            }.apply {
                setPadding(dp(10), 0, dp(10), 0)
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(view: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(view, info)
                        info.isSelected = selected
                    }
                }
            }
            segment.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
            if (selected) {
                segment.addView(View(activity).apply { setBackgroundColor(accent) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)).apply {
                        marginStart = dp(10); marginEnd = dp(10)
                    })
            } else segment.gap(2)
            tabs.addView(segment, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (selectTasks) marginStart = dp(8) })
        }
        tab(R.string.memory_library_notes, false)
        tab(R.string.memory_library_tasks, true)
        panel.addView(tabs)
        panel.gap(7)

        val results = stack()
        val search = EditText(themed).apply {
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(256))
            setHint(if (tasks) R.string.memory_library_search_tasks else R.string.memory_library_search_notes)
            styleField()
            textSize = 16f
            background = null
            setPadding(0, 0, 0, 0)
            imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, id, _ ->
                if (id == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) { hideKeyboard(); true } else false
            }
            setText(query)
            setSelection(text.length)
        }
        val clear = ImageButton(themed).apply {
            setImageResource(R.drawable.ic_memory_search_clear)
            imageTintList = ColorStateList.valueOf(subtle)
            contentDescription = label(R.string.memory_library_clear_search)
            tooltipText = contentDescription
            background = tap()
            setOnClickListener { if (store() != null) search.text.clear() else failed() }
        }
        val searchRow = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = box(surface)
            addView(ImageView(themed).apply {
                setImageResource(R.drawable.ic_memory_search)
                imageTintList = ColorStateList.valueOf(subtle)
                scaleType = ImageView.ScaleType.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(search, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(clear, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        panel.addView(searchRow)
        val filters = LinearLayout(activity)
        listOf(Filter.ALL to R.string.flow_all, Filter.PINNED to R.string.flow_pinned,
            Filter.ARCHIVED to R.string.memory_library_archived).forEach { (kind, id) ->
            val button = styledButton(label(id), false, selected = filter == kind) {
                if (filter != kind) { filter = kind; showLibrary() }
            }.apply {
                textSize = 14f
                setPadding(dp(2), 0, dp(2), 0)
            }
            filters.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        panel.addView(filters)
        val suggestions = MultiNoteStore.managementSuggestions(state)
        if (suggestions.isNotEmpty()) {
            panel.addView(styledButton(activity.getString(R.string.flow_suggestions, suggestions.size), true) {
                libraryScrollY = listScroller?.scrollY ?: 0
                suggestionsScrollY = 0
                showSuggestions()
            }.apply {
                textSize = 14f
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_memory_archive, 0, 0, 0)
                compoundDrawableTintList = ColorStateList.valueOf(accent)
                compoundDrawablePadding = dp(6)
            })
        }

        fun refresh() {
            val archived = filter == Filter.ARCHIVED
            clear.visibility = if (query.isEmpty()) View.INVISIBLE else View.VISIBLE
            results.removeAllViews()
            val current = store()
            val live = (current?.read() as? Read.Loaded)?.state
            if (current == null || live == null || live.version != state.version) {
                results.text(label(R.string.memory_library_error))
                return
            }
            var count = 0
            if (tasks) current.searchTasks(query, archived).forEach { entry ->
                if (entry.value.archived != archived || (filter == Filter.PINNED && !entry.value.pinned)) return@forEach
                count++
                val value = entry.value
                val status = label(statusLabels[value.status.ordinal])
                results.card(value.card.goal, value.card.next, summary(status, value.archived, entry.automatic), value.pinned,
                    open = { editTask(state, entry) }, togglePin = {
                        val saved = store()?.putTask(state.version, value.copy(pinned = !value.pinned), entry.id)
                        if (saved != null) refreshLibrary() else failed()
                    })
            } else current.searchNotes(query, archived).forEach { entry ->
                if (entry.value.archived != archived || (filter == Filter.PINNED && !entry.value.pinned)) return@forEach
                count++
                val value = entry.value
                results.card(value.title, value.text, summary(null, value.archived, entry.automatic), value.pinned,
                    open = { editNote(state, entry) }, togglePin = {
                        val saved = store()?.putNote(state.version, value.copy(pinned = !value.pinned), entry.id)
                        if (saved != null) refreshLibrary() else failed()
                    })
            }
            if (count != 0) return
            val archivedExists = if (tasks) live.tasks.any { it.value.archived } else live.notes.any { it.value.archived }
            val hasEntries = if (tasks) live.tasks.isNotEmpty() else live.notes.isNotEmpty()
            results.gap(13)
            when {
                filter != Filter.ALL && query.isBlank() -> {
                    results.text(label(if (archived) R.string.flow_no_archived else R.string.flow_no_pins))
                }
                !hasEntries -> {
                    results.text(label(if (tasks) R.string.memory_library_empty_tasks else R.string.memory_library_empty_notes),
                        16f, ink, bold = true)
                    results.gap(5)
                    results.text(label(if (tasks) R.string.memory_library_empty_tasks_help else R.string.memory_library_empty_notes_help),
                        14f)
                    results.button(if (tasks) R.string.memory_library_add_task else R.string.memory_library_add_note, primary = true) {
                        if (tasks) editTask(state, null) else editNote(state, null)
                    }
                }
                query.isNotBlank() -> {
                    results.text(label(R.string.memory_library_no_results), 16f, ink, bold = true)
                    results.gap(5)
                    results.text(label(R.string.memory_library_no_results_help), 14f)
                    results.button(R.string.memory_library_clear_search, primary = true) { search.text.clear() }
                }
                !archived && archivedExists -> {
                    results.text(label(R.string.memory_library_only_archived), 16f, ink, bold = true)
                    results.gap(5)
                    results.text(label(R.string.memory_library_only_archived_help), 14f)
                    results.button(R.string.memory_library_reveal_archive, primary = true) { filter = Filter.ARCHIVED; showLibrary() }
                }
                else -> results.text(label(R.string.memory_library_error))
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString().orEmpty()
                refresh()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        results.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        panel.addView(results)
        refresh()
    }

    private fun showSuggestions(scrollY: Int = 0) {
        val s = store() ?: run { dialog?.dismiss(); return }
        val state = (s.read() as? Read.Loaded)?.state?.takeUnless { it.mode == Mode.DISABLED }
            ?: return showLibrary()
        val suggestions = MultiNoteStore.managementSuggestions(state)
        val panel = panel()
        panel.text(label(R.string.memory_manage_suggestions_help), 14f)
        if (suggestions.isEmpty()) {
            panel.gap(16)
            panel.text(label(R.string.memory_manage_empty), 16f, ink, bold = true)
        } else {
            panel.gap(8)
            suggestions.forEach { suggestion ->
                panel.card(suggestion.title, suggestion.preview, suggestionReason(suggestion),
                    open = {
                        suggestionsScrollY = listScroller?.scrollY ?: 0
                        showArchiveReview(suggestion)
                    })
            }
        }
        screen(R.string.memory_manage_suggestions, panel, Page.SUGGESTIONS, scrollY = scrollY)
    }

    private fun suggestionReason(suggestion: ManagementSuggestion): String {
        val reason = label(when (suggestion.reason) {
            ManagementReason.DUPLICATE -> R.string.memory_manage_duplicate
            ManagementReason.SIMILAR -> R.string.memory_manage_similar
            ManagementReason.COMPLETED -> R.string.memory_manage_completed
        })
        return suggestion.relatedTitle?.let { activity.getString(R.string.memory_manage_related, reason, it) } ?: reason
    }

    private fun showArchiveReview(suggestion: ManagementSuggestion) {
        val s = store() ?: run { dialog?.dismiss(); return }
        val state = (s.read() as? Read.Loaded)?.state
        if (state == null || state.version != suggestion.version ||
            MultiNoteStore.managementSuggestions(state).none { it == suggestion }) {
            Toast.makeText(activity, R.string.memory_manage_changed, Toast.LENGTH_LONG).show()
            return showSuggestions(suggestionsScrollY)
        }
        val panel = panel()
        panel.text(suggestionReason(suggestion))
        panel.gap(12)
        when (suggestion.kind) {
            ManagementKind.NOTE -> {
                val note = state.notes.singleOrNull { it.id == suggestion.id }?.value
                    ?: return showSuggestions(suggestionsScrollY)
                panel.text(note.title, 16f, ink, bold = true)
                panel.gap(4)
                panel.text(note.text, 15f, ink)
                if (note.tags.isNotEmpty()) {
                    panel.gap(8)
                    panel.text(note.tags.joinToString(", "))
                }
            }
            ManagementKind.TASK -> {
                val task = state.tasks.singleOrNull { it.id == suggestion.id }?.value
                    ?: return showSuggestions(suggestionsScrollY)
                panel.heading(R.string.task_card_goal)
                panel.text(task.card.goal, 15f, ink)
                panel.gap(8)
                panel.heading(R.string.task_card_progress)
                panel.text(task.card.progress, 15f, ink)
                panel.gap(8)
                panel.heading(R.string.task_card_next)
                panel.text(task.card.next, 15f, ink)
            }
        }
        if (suggestion.relatedPreview != null) {
            panel.gap(12)
            panel.divider()
            panel.gap(12)
            panel.heading(R.string.memory_manage_compare)
            suggestion.relatedTitle?.let { panel.text(it, 15f, ink, bold = true) }
            panel.text(suggestion.relatedPreview, 14f, ink)
        }
        panel.gap(16)
        panel.text(label(R.string.memory_manage_archive_help))
        panel.gap(8)
        panel.button(R.string.memory_manage_archive, primary = true) {
            AlertDialog.Builder(themed).setTitle(R.string.memory_manage_archive)
                .setMessage(R.string.memory_manage_archive_help)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.memory_manage_archive) { _, _ ->
                    if (store()?.archiveSuggested(suggestion.version, suggestion.id) != true) {
                        Toast.makeText(activity, R.string.memory_manage_changed, Toast.LENGTH_LONG).show()
                    }
                    showSuggestions(suggestionsScrollY)
                }.show().getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
        }
        screen(R.string.memory_manage_review, panel, Page.ARCHIVE_REVIEW)
    }

    private fun renderSessionMemory(panel: LinearLayout) {
        val section = stack()
        sessionActions({ id, run ->
            section.button(id, destructive = id == R.string.task_card_clear || id == R.string.task_card_disable) {
                if (store() != null) run() else failed()
            }
        }, ::refreshSettings)
        if (section.childCount < 1) return
        panel.disclosure(R.string.flow_original) {
            text(label(R.string.memory_library_session_disclosure), 14f)
            addView(section)
        }
    }

    private fun summary(status: String?, archived: Boolean, automatic: Boolean) =
        listOfNotNull(status, label(R.string.memory_library_archived).takeIf { archived },
            label(R.string.memory_automatic_saved_by_auvie).takeIf { automatic }).joinToString(" · ")

    private fun LinearLayout.card(title: String, description: String, flags: String, pinned: Boolean = false,
        open: () -> Unit, togglePin: (() -> Unit)? = null) {
        val row = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(stack().apply {
            background = tap(radius = 0)
            minimumHeight = dp(56)
            setPadding(dp(6), dp(9), dp(6), dp(9))
            text(title, 16f, ink, bold = true)
            if (flags.isNotEmpty()) { gap(2); text(flags, 12f, subtle) }
            gap(3)
            addView(TextView(activity).apply {
                text = description
                textSize = 13f
                setTextColor(subtle)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            isFocusable = true
            isClickable = true
            contentDescription = listOf(title, flags, description).filter(String::isNotEmpty).joinToString(", ")
            setOnClickListener { if (store() != null) open() else failed() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (togglePin != null) row.addView(ImageButton(themed).apply {
            setImageResource(if (pinned) R.drawable.ic_memory_pin_filled else R.drawable.ic_memory_pin)
            imageTintList = ColorStateList.valueOf(if (pinned) accent else subtle)
            contentDescription = activity.getString(
                if (pinned) R.string.memory_library_unpin_entry else R.string.memory_library_pin_entry, title)
            isSelected = pinned
            background = tap(radius = 0)
            setOnClickListener { if (store() != null) togglePin() else failed() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(row)
        divider()
    }
    private fun EditText.styleField() {
        setTextColor(ink)
        setHintTextColor(subtle)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        minHeight = dp(48)
        background = box(surface, stroke = outline)
        imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }

    private fun LinearLayout.field(id: Int, value: String, length: Int, multiline: Boolean = false): EditText {
        gap(12)
        text(label(id), 14f, ink, bold = true)
        gap(5)
        return EditText(activity).also {
            it.contentDescription = label(id)
            it.setSingleLine(!multiline)
            if (multiline) { it.minLines = 3; it.gravity = Gravity.TOP or Gravity.START }
            it.styleField()
            it.filters = arrayOf(InputFilter.LengthFilter(length))
            it.setText(value)
            addView(it)
        }
    }
    private fun CheckBox.styleCheck() {
        setTextColor(ink)
        minHeight = dp(48)
        buttonTintList = ColorStateList.valueOf(accent)
    }
    private fun LinearLayout.check(id: Int, value: Boolean) = CheckBox(activity).also {
        it.setText(id)
        it.styleCheck()
        it.isChecked = value
        addView(it)
    }

    private fun editNote(state: State, entry: Entry<Note>?) {
        val n = entry?.value
        val panel = panel()
        val title = panel.field(R.string.memory_library_note_title, n?.title.orEmpty(), 100)
        val body = panel.field(R.string.memory_library_note_text, n?.text.orEmpty(), 2048, true)
        val tags = panel.field(R.string.memory_library_tags, n?.tags?.joinToString(", ").orEmpty(), 280)
        val archived = panel.check(R.string.memory_library_archived, n?.archived == true)
        editor(R.string.memory_library_note_editor, panel, state.version, entry?.id) { s ->
            s.putNote(state.version, Note(title.text.toString().trim(), body.text.toString().trim(),
                tags.text.toString().split(',').map(String::trim).filter(String::isNotEmpty),
                n?.pinned == true, archived.isChecked), entry?.id) != null
        }
    }

    private fun editTask(state: State, entry: Entry<Task>?) {
        val t = entry?.value
        val panel = panel()
        val goal = panel.field(R.string.task_card_goal, t?.card?.goal.orEmpty(), 160)
        val progress = panel.field(R.string.task_card_progress, t?.card?.progress.orEmpty(), 320)
        val next = panel.field(R.string.task_card_next, t?.card?.next.orEmpty(), 160)
        panel.text(label(R.string.memory_library_status))
        val status = Spinner(themed).apply {
            contentDescription = label(R.string.memory_library_status)
            minimumHeight = dp(48)
            adapter = ArrayAdapter(themed, android.R.layout.simple_spinner_item, statusLabels.map(::label)).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            backgroundTintList = ColorStateList.valueOf(accent)
            setSelection(t?.status?.ordinal ?: 0)
        }
        panel.addView(status)
        val archived = panel.check(R.string.memory_library_archived, t?.archived == true)
        panel.text(label(R.string.memory_library_single_active))
        editor(R.string.memory_library_task_editor, panel, state.version, entry?.id) { s ->
            s.putTask(state.version, Task(TaskCard(goal.text.toString().trim(), progress.text.toString().trim(),
                next.text.toString().trim()), Status.entries[status.selectedItemPosition],
                t?.pinned == true, archived.isChecked), entry?.id) != null
        }
    }

    private fun editor(title: Int, panel: LinearLayout, version: Version, id: UUID?,
        save: (MultiNoteStore) -> Boolean) {
        if (id != null) panel.button(R.string.memory_library_delete, destructive = true) {
            confirm(R.string.memory_library_delete, R.string.memory_library_delete_message) {
                store()?.delete(version, id) == true
            }
        }
        libraryScrollY = listScroller?.scrollY ?: libraryScrollY
        screen(title, panel, Page.EDITOR, action = R.string.task_card_save to {
            if (store()?.let(save) == true) showLibrary(libraryScrollY) else failed()
        })
    }

    private val statusLabels = listOf(R.string.memory_library_todo, R.string.memory_library_active,
        R.string.memory_library_done)
}
