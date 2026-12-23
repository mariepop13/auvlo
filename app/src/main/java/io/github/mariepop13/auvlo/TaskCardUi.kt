package io.github.mariepop13.auvlo

import android.app.Activity
import android.app.AlertDialog
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Toast
import io.github.mariepop13.auvlo.skydive.TaskCard
import io.github.mariepop13.auvlo.skydive.TaskCardMode
import io.github.mariepop13.auvlo.skydive.TaskCardStore

internal object TaskCardUi {
    fun addOptions(activity: Activity, options: PopupMenu, store: TaskCardStore, active: Boolean, onInvalidate: () -> Unit = {}, beforeEnable: () -> Boolean = { true }) {
        addActions(activity, store, active, onInvalidate, beforeEnable) { label, run ->
            options.menu.add(label).setOnMenuItemClickListener { run(); true }
        }
    }

    fun addActions(
        activity: Activity,
        store: TaskCardStore,
        active: Boolean,
        onInvalidate: () -> Unit = {},
        beforeEnable: () -> Boolean = { true },
        canUse: () -> Boolean = { true },
        afterChange: () -> Unit = {},
        add: (Int, () -> Unit) -> Unit,
    ) {
        val state = store.state()
        fun action(label: Int, run: () -> Unit) = add(label) {
            if (canUse()) run()
        }
        fun report(success: Boolean) {
            if (success) afterChange()
            else Toast.makeText(activity, R.string.task_card_failed, Toast.LENGTH_SHORT).show()
        }
        fun confirm(title: Int, message: Int, button: Int, run: () -> Boolean) {
            AlertDialog.Builder(activity).setTitle(title).setMessage(if (message == R.string.task_card_enable_message) activity.getString(R.string.task_card_consent) + "\n\n" + activity.getString(message) else activity.getString(message))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(button) { _, _ -> if (canUse()) report(run()) }.show()
        }
        fun change(run: () -> Boolean): Boolean {
            onInvalidate()
            return run()
        }
        when (state?.mode) {
            TaskCardMode.ENABLED -> {
                action(R.string.task_card_view) { editor(activity, store, active, onInvalidate, canUse, afterChange) }
                action(R.string.task_card_pause) { report(change(store::pause)) }
            }
            TaskCardMode.PAUSED -> {
                action(R.string.task_card_view) { editor(activity, store, active, onInvalidate, canUse, afterChange) }
                if (!active) action(R.string.task_card_resume) {
                    confirm(R.string.task_card_resume, R.string.task_card_consent, R.string.task_card_resume, { change(store::enable) })
                }
            }
            else -> if (!active) action(R.string.task_card_enable) {
                confirm(R.string.task_card_enable, R.string.task_card_enable_message, R.string.task_card_enable) {
                    beforeEnable() && change(store::enable)
                }
            }
        }
        if (state?.mode == TaskCardMode.ENABLED || state?.mode == TaskCardMode.PAUSED) {
            if (state?.card != null) action(R.string.task_card_clear) {
                confirm(R.string.task_card_clear, R.string.task_card_clear_message, R.string.task_card_clear, { change(store::clear) })
            }
            action(R.string.task_card_disable) {
                confirm(R.string.task_card_disable, R.string.task_card_disable_message, R.string.task_card_disable, { change(store::disable) })
            }
        }
    }

    private fun editor(activity: Activity, store: TaskCardStore, active: Boolean,
        onInvalidate: () -> Unit, canUse: () -> Boolean, afterChange: () -> Unit) {
        val card = store.state()?.card
        val scroll = ScrollView(activity)
        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, padding)
        }
        scroll.addView(fields)
        fun field(label: Int, value: String?): EditText = EditText(activity).apply {
            setHint(label)
            contentDescription = activity.getString(label)
            setText(value.orEmpty())
            isEnabled = !active
            fields.addView(this)
        }
        val goal = field(R.string.task_card_goal, card?.goal)
        val progress = field(R.string.task_card_progress, card?.progress)
        val next = field(R.string.task_card_next, card?.next)
        val dialog = AlertDialog.Builder(activity).setTitle(R.string.task_card_view).setView(scroll)
            .setNegativeButton(if (active) android.R.string.ok else android.R.string.cancel, null)
            .apply { if (!active) setPositiveButton(R.string.task_card_save, null) }.create()
        dialog.show()
        if (!active) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (!canUse()) {
                dialog.dismiss()
                return@setOnClickListener
            }
            val edited = TaskCard(goal.text.toString().trim(), progress.text.toString().trim(), next.text.toString().trim())
            onInvalidate()
            if (store.edit(edited)) {
                dialog.dismiss()
                afterChange()
            } else goal.error = activity.getString(R.string.task_card_invalid)
        }
    }
}
