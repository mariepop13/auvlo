package io.github.mariepop13.auvlo

import android.content.Context
import io.github.mariepop13.auvlo.skydive.MemoryProbeResume
import io.github.mariepop13.auvlo.skydive.MultiNoteContextSelector as Selector
import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.TaskCardMode
import io.github.mariepop13.auvlo.skydive.TaskCardState
import io.github.mariepop13.auvlo.skydive.TaskMemoryAccess

/** Kept in memory only until the system permission flow finishes. */
internal sealed interface MemoryStart {
    data class Manual(val request: Selector.Request, val reviewed: Selector.Context) : MemoryStart {
        fun matches(store: MultiNoteStore) = Selector.fromStore(store, request) == reviewed
    }
    data class Automatic(val scope: Selector.Scope, val reviewed: Selector.AutomaticSelection) : MemoryStart {
        fun matches(store: MultiNoteStore) = Selector.automaticSelection(store, scope) == reviewed
        fun canEdit(index: Int) = reviewed.manageTasks &&
            index in reviewed.context?.tasks.orEmpty().indices && index !in reviewed.readOnlyTaskIndices
    }
    data class Original(val account: String, val card: TaskCardState?, val sample: String?,
        val writing: Boolean) : MemoryStart
    data object Suppress : MemoryStart

    fun current(context: Context, store: MultiNoteStore): Boolean = when (this) {
        is Manual -> matches(store)
        is Automatic -> matches(store)
        is Original -> original(context, account) == this
        Suppress -> true
    }

    companion object {
        fun original(context: Context, account: String): Original? {
            val handle = TaskMemoryAccess.handle(context)?.takeIf { it.scope == account } ?: return null
            val state = handle.store.state()
            if (state != null) return if (state.mode == TaskCardMode.ENABLED)
                Original(account, state, null, false) else null
            val sample = MemoryProbeResume.savedNote(context) ?: return null
            return Original(account, null, sample, MemoryProbeResume.writingEnabled(context))
        }
    }
}
