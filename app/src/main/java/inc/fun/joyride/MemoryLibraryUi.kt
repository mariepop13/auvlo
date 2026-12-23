package inc.`fun`.joyride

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
import android.widget.Switch
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import inc.`fun`.joyride.skydive.MultiNoteStore
import inc.`fun`.joyride.skydive.MultiNoteContextSelector
import inc.`fun`.joyride.skydive.MultiNoteStore.*
import inc.`fun`.joyride.skydive.TaskCard
import java.util.UUID

/** Local General-space library with a separate, opt-in review for the next voice session. */
internal class MemoryLibraryUi(
    private val activity: Activity,
    private val canUse: () -> Boolean,
    private val sessionActions: (addRow: (Int, () -> Unit) -> Unit, refresh: () -> Unit) -> Unit = { _, _ -> },
    private val queuedSelection: () -> MultiNoteContextSelector.Request? = { null },
    private val stageSelection: (MultiNoteContextSelector.Request?) -> Boolean = { false },
) {
    private val initialScope = ChatLogin(activity).taskMemoryScope()
    private fun store(): MultiNoteStore? {
        if (!canUse() || initialScope == null || activity.isFinishing || activity.isDestroyed ||
            ChatLogin(activity).taskMemoryScope() != initialScope) return null
        return MultiNoteStore.forProbe(activity, MultiNoteStore.GENERAL)
    }
    private var tasks = false
    private var query = ""
    private var archived = false
    private var dialog: Dialog? = null
    private var listScroller: ScrollView? = null
    private enum class Page { LIBRARY, SETTINGS, EDITOR, SELECT, REVIEW, SUGGESTIONS, ARCHIVE_REVIEW }
    private var currentPage = Page.LIBRARY
    private var libraryScrollY = 0
    private var settingsScrollY = 0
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

    private fun openSettings() {
        libraryScrollY = listScroller?.scrollY ?: libraryScrollY
        settingsScrollY = 0
        hideKeyboard()
        showSettings()
    }

    private fun showSettings() {
        val s = store() ?: run { dialog?.dismiss(); return }
        val panel = panel()
        panel.heading(R.string.memory_library_controls)
        val saved = s.read()
        when (saved) {
            Read.Invalid -> panel.text(label(R.string.memory_library_error))
            Read.Missing -> enableLibrary(panel, null)
            is Read.Loaded -> if (saved.state.mode == Mode.DISABLED) {
                enableLibrary(panel, saved.state.version)
            } else renderLibraryControls(panel, saved.state)
        }
        val state = (saved as? Read.Loaded)?.state
        panel.gap(12)
        panel.divider()
        panel.gap(10)
        panel.heading(R.string.memory_context_heading)
        if (state?.mode == Mode.ENABLED) {
            panel.button(R.string.memory_context_choose) {
                settingsScrollY = listScroller?.scrollY ?: settingsScrollY
                selectedNotes.clear()
                selectedTasks.clear()
                selectorScrollY = 0
                showSelector()
            }
            queuedSelection()?.let { request ->
                panel.text(activity.resources.getQuantityString(R.plurals.memory_context_queued,
                    request.noteIds.size + request.taskIds.size, request.noteIds.size + request.taskIds.size))
                panel.button(R.string.memory_context_cancel_selection) {
                    if (store() != null && stageSelection(null)) refreshSettings() else failed()
                }
            }
        } else {
            panel.text(label(R.string.memory_context_needs_enabled))
        }
        renderSessionMemory(panel)
        screen(R.string.memory_library_settings, panel, Page.SETTINGS, scrollY = settingsScrollY)
    }

    private fun selectorRequest(state: State): MultiNoteContextSelector.Request? {
        val scope = initialScope ?: return null
        return MultiNoteContextSelector.Request(MultiNoteContextSelector.Scope(scope, MultiNoteStore.GENERAL),
            state.version, selectedNotes.toList(), selectedTasks.toList())
    }

    private fun showSelector() {
        val s = store() ?: run { dialog?.dismiss(); return }
        val state = (s.read() as? Read.Loaded)?.state?.takeIf { it.mode == Mode.ENABLED }
            ?: return showSettings()
        val notes = state.notes.filterNot { it.value.archived }
        val tasks = state.tasks.filter { !it.value.archived && it.value.status != Status.DONE }
        selectedNotes.retainAll(notes.map { it.id }.toSet())
        selectedTasks.retainAll(tasks.map { it.id }.toSet())
        val panel = panel()
        panel.text(label(R.string.memory_context_limits))
        panel.gap(10)
        val review = styledButton(label(R.string.memory_context_review), primary = true) {
            val request = selectorRequest(state) ?: return@styledButton
            val existing = (store()?.read() as? Read.Loaded)?.state
            if (existing == null || existing.version != request.version || existing.mode != Mode.ENABLED) {
                Toast.makeText(activity, R.string.memory_context_expired, Toast.LENGTH_LONG).show()
                showSettings()
                return@styledButton
            }
            val context = store()?.let { MultiNoteContextSelector.fromStore(it, request) }
            if (context == null) {
                Toast.makeText(activity, R.string.memory_context_cannot_use, Toast.LENGTH_LONG).show()
                return@styledButton
            }
            selectorScrollY = listScroller?.scrollY ?: 0
            showReview(request, context)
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

    private fun showReview(request: MultiNoteContextSelector.Request, context: MultiNoteContextSelector.Context) {
        val panel = panel()
        panel.text(label(R.string.memory_context_consent), 15f)
        context.notes.forEach {
            panel.gap(12)
            panel.heading(R.string.memory_context_note)
            panel.text(it.title, 16f, ink, bold = true)
            panel.text(it.text, 15f, ink)
        }
        context.tasks.forEach {
            panel.gap(12)
            panel.heading(R.string.memory_context_task)
            panel.text(label(R.string.task_card_goal))
            panel.text(it.goal, 15f, ink)
            panel.text(label(R.string.task_card_progress))
            panel.text(it.progress, 15f, ink)
            panel.text(label(R.string.task_card_next))
            panel.text(it.next, 15f, ink)
        }
        panel.gap(14)
        panel.button(R.string.memory_context_use_once, primary = true) {
            if (store()?.let { MultiNoteContextSelector.fromStore(it, request) } != context ||
                !stageSelection(request)) {
                Toast.makeText(activity, R.string.memory_context_expired, Toast.LENGTH_LONG).show()
            }
            selectedNotes.clear()
            selectedTasks.clear()
            showSettings()
        }
        screen(R.string.memory_context_review, panel, Page.REVIEW)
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
                    val oldDir = activity.noBackupFilesDir.toPath().resolve("joyride-task-card-v1")
                    MultiNoteStore.enablePreview(current, oldDir)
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
            Read.Missing -> enableLibrary(panel, null)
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
            Page.EDITOR, Page.SETTINGS -> showLibrary(libraryScrollY)
            Page.SELECT, Page.SUGGESTIONS -> showSettings()
            Page.REVIEW -> showSelector()
            Page.ARCHIVE_REVIEW -> showSuggestions(suggestionsScrollY)
            Page.LIBRARY -> dialog?.dismiss()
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
        val headerInset = maxOf(dp(4), inset() - dp(12))
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(headerInset, 0, headerInset, 0)
        }
        header.addView(ImageButton(themed).apply {
            setImageResource(R.drawable.ic_memory_library_back)
            contentDescription = label(R.string.memory_library_back)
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
                header.addView(styledButton(label(id), primary = true, run = run), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        if (destination == Page.LIBRARY) {
            header.iconAction(R.drawable.ic_memory_settings, R.string.memory_library_settings, subtle, ::openSettings)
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
            setOnDismissListener { dialog = null; listScroller = null }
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
        if (currentPage == Page.SETTINGS) {
            settingsScrollY = listScroller?.scrollY ?: settingsScrollY
            showSettings()
        }
    }

    private fun afterChange() {
        when (currentPage) {
            Page.SETTINGS -> refreshSettings()
            Page.EDITOR -> showLibrary(libraryScrollY)
            Page.LIBRARY -> refreshLibrary()
            Page.SELECT, Page.REVIEW -> showSettings()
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
            enableLibrary(panel, state.version)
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
                if (tasks != selectTasks) { tasks = selectTasks; show() }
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
        val filter = styledButton("", primary = false) { }.apply {
            textSize = 13f
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(4), 0, dp(8), 0)
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_memory_archive, 0, 0, 0)
            compoundDrawablePadding = dp(8)
        }
        panel.addView(filter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))

        fun refresh() {
            val archiveState = label(if (archived) R.string.memory_library_archive_shown else R.string.memory_library_archive_hidden)
            filter.text = archiveState
            filter.contentDescription = label(R.string.memory_library_archive_accessibility)
            filter.stateDescription = label(if (archived) R.string.memory_library_archive_state_shown else R.string.memory_library_archive_state_hidden)
            filter.isSelected = archived
            filter.setTextColor(if (archived) accent else subtle)
            filter.compoundDrawableTintList = ColorStateList.valueOf(if (archived) accent else subtle)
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
                count++
                val value = entry.value
                val status = label(statusLabels[value.status.ordinal])
                results.card(value.card.goal, value.card.next, summary(status, value.archived, entry.automatic), value.pinned,
                    open = { editTask(state, entry) }, togglePin = {
                        val saved = store()?.putTask(state.version, value.copy(pinned = !value.pinned), entry.id)
                        if (saved != null) refreshLibrary() else failed()
                    })
            } else current.searchNotes(query, archived).forEach { entry ->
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
                    results.button(R.string.memory_library_reveal_archive, primary = true) { archived = true; refresh() }
                }
                else -> results.text(label(R.string.memory_library_error))
            }
        }
        filter.setOnClickListener {
            if (store() != null) { archived = !archived; refresh() } else failed()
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

    private fun renderLibraryControls(panel: LinearLayout, state: State) {
        panel.text(label(if (state.mode == Mode.PAUSED) R.string.memory_library_paused else R.string.memory_library_on), 13f)
        panel.button(if (state.mode == Mode.PAUSED) R.string.memory_library_resume else R.string.memory_library_pause) {
            val success = if (state.mode == Mode.PAUSED) store()?.enable(state.version) else store()?.pause(state.version)
            if (success == true) refreshSettings() else failed()
        }
        panel.gap(8)
        panel.divider()
        panel.gap(12)
        renderAutomaticMemory(panel, state)
        panel.gap(8)
        panel.divider()
        panel.gap(12)
        panel.heading(R.string.memory_library_data_management)
        panel.text(label(R.string.memory_library_data_management_help), 13f)
        panel.button(R.string.memory_manage_suggestions) {
            settingsScrollY = listScroller?.scrollY ?: settingsScrollY
            suggestionsScrollY = 0
            showSuggestions()
        }
        panel.button(R.string.memory_library_clear, destructive = true) {
            confirm(R.string.memory_library_clear, R.string.memory_library_clear_message) {
                store()?.clear(state.version) == true
            }
        }
        panel.button(R.string.memory_library_disable, destructive = true) {
            confirm(R.string.memory_library_disable, R.string.memory_library_disable_message) {
                store()?.disable(state.version) == true
            }
        }
    }

    private fun renderAutomaticMemory(panel: LinearLayout, state: State) {
        val paused = state.mode == Mode.PAUSED
        panel.memorySwitch(R.string.memory_automatic_title, state.automaticMemory,
            canEnable = !paused, change = { enabled -> store()?.setAutomaticMemory(state.version, enabled) == true },
            consent = R.string.memory_automatic_consent, confirmLabel = R.string.memory_automatic_enable)
        val detail = when {
            paused && state.automaticMemory -> R.string.memory_automatic_paused_on
            paused -> R.string.memory_automatic_paused_off
            state.automaticMemory && state.expandedAutomaticMemory -> R.string.memory_expanded_on
            state.automaticMemory -> R.string.memory_automatic_on
            else -> R.string.memory_automatic_off
        }
        panel.text(label(detail), 13f)
        if (state.automaticMemory) {
            panel.memorySwitch(R.string.memory_expanded_title, state.expandedAutomaticMemory,
                canEnable = !paused, change = { enabled ->
                    store()?.setExpandedAutomaticMemory(state.version, enabled) == true
                }, consent = R.string.memory_expanded_consent, confirmLabel = R.string.memory_expanded_enable)
            if (!paused) panel.text(label(if (state.expandedAutomaticMemory) R.string.memory_expanded_limits
                else R.string.memory_expanded_default_limits), 13f)
        }
    }

    private fun LinearLayout.memorySwitch(title: Int, checkedBefore: Boolean, canEnable: Boolean,
        change: (Boolean) -> Boolean, consent: Int, confirmLabel: Int) {
        addView(Switch(themed).apply {
            setText(title)
            setTextColor(ink)
            textSize = 16f
            minHeight = dp(48)
            minimumHeight = dp(48)
            switchPadding = dp(12)
            background = tap(radius = 0)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(accent, subtle))
            trackTintList = ColorStateList(states, intArrayOf(Color.rgb(38, 119, 129), outline))
            isChecked = checkedBefore
            isEnabled = canEnable || checkedBefore
            filterTouchesWhenObscured = true
            var resetting = false
            setOnCheckedChangeListener { _, checked ->
                if (resetting) return@setOnCheckedChangeListener
                resetting = true
                isChecked = checkedBefore
                resetting = false
                if (!checked) {
                    if (change(false)) refreshSettings() else failed()
                } else if (canEnable) {
                    AlertDialog.Builder(themed).setTitle(title)
                        .setMessage(consent)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(confirmLabel) { _, _ ->
                            if (change(true)) refreshSettings() else failed()
                        }
                        .show().getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
                }
            }
        }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showSuggestions(scrollY: Int = 0) {
        val s = store() ?: run { dialog?.dismiss(); return }
        val state = (s.read() as? Read.Loaded)?.state?.takeUnless { it.mode == Mode.DISABLED }
            ?: return showSettings()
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
        if (section.childCount == 0) return
        panel.gap(12)
        panel.divider()
        panel.gap(10)
        panel.heading(R.string.memory_library_session_heading)
        panel.text(label(R.string.memory_library_session_disclosure), 13f)
        panel.addView(section)
    }

    private fun summary(status: String?, archived: Boolean, automatic: Boolean) =
        listOfNotNull(status, label(R.string.memory_library_archived).takeIf { archived },
            label(R.string.memory_automatic_saved_by_joy).takeIf { automatic }).joinToString(" · ")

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
