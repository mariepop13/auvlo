package io.github.mariepop13.auvlo.skydive

import java.util.UUID
import org.json.JSONObject

/** Builds local, inert excerpts for review; does not authorize or perform delivery. */
internal object MultiNoteContextSelector {
    const val MAX_PAYLOAD_BYTES = 2048
    const val EXPANDED_PAYLOAD_BYTES = 6144
    const val EXPANDED_MAX_NOTES = 6
    const val EXPANDED_MAX_TASKS = 4
    private const val MAX_NOTE_BYTES = 320
    private const val MAX_TASK_BYTES = 400
    private const val MAX_PER_KIND = 2
    private val accountPattern = Regex("[0-9a-f]{64}")

    data class Scope(val account: String, val space: UUID)
    data class Snapshot(val scope: Scope, val state: MultiNoteStore.State)
    data class Request(val scope: Scope, val version: MultiNoteStore.Version,
        val noteIds: List<UUID>, val taskIds: List<UUID>)
    data class NoteExcerpt(val title: String, val text: String)
    data class TaskExcerpt(val goal: String, val progress: String, val next: String)
    data class Context(val version: MultiNoteStore.Version, val notes: List<NoteExcerpt>,
        val tasks: List<TaskExcerpt>, val serialized: String)

    data class AutomaticSelection(val version: MultiNoteStore.Version, val request: Request?, val context: Context?,
        val expanded: Boolean = false, val manageTasks: Boolean = false,
        val readOnlyTaskIndices: List<Int> = emptyList())

    fun automaticSelection(store: MultiNoteStore, scope: Scope): AutomaticSelection? {
        val state = store.contextState(scope.account, scope.space) ?: return null
        return automaticSelection(Snapshot(scope, state))
    }

    /** Consent, current scoped revision, provenance and exact payload are rechecked at local enqueue. */
    fun withAutomaticCurrent(store: MultiNoteStore, scope: Scope, reviewed: AutomaticSelection,
        use: (AutomaticSelection) -> Boolean): Boolean =
        store.withContextState(scope.account, scope.space) { state ->
            val current = automaticSelection(Snapshot(scope, state))
            current != null && current == reviewed && use(current)
        } ?: false

    fun automaticSelection(snapshot: Snapshot): AutomaticSelection? {
        val scope = snapshot.scope
        val state = snapshot.state
        if (!accountPattern.matches(scope.account) || scope.space != MultiNoteStore.GENERAL ||
            state.mode != MultiNoteStore.Mode.ENABLED || !state.automaticMemory) return null
        val expanded = state.expandedAutomaticMemory
        val maxNotes = if (expanded) EXPANDED_MAX_NOTES else MAX_PER_KIND
        val maxTasks = if (expanded) EXPANDED_MAX_TASKS else MAX_PER_KIND
        val maxBytes = if (expanded) EXPANDED_PAYLOAD_BYTES else MAX_PAYLOAD_BYTES
        val tasks = state.tasks.asSequence()
            .filter { (it.automatic || state.shareManualTasks) && !it.value.archived && it.value.status != MultiNoteStore.Status.DONE }
            .sortedWith(compareByDescending<MultiNoteStore.Entry<MultiNoteStore.Task>> {
                it.value.status == MultiNoteStore.Status.ACTIVE
            }.thenByDescending { it.value.pinned }.thenByDescending { it.updated }.thenBy { it.id.toString() })
        val notes = state.notes.asSequence().filter { it.automatic && !it.value.archived }.sortedWith(
            compareByDescending<MultiNoteStore.Entry<MultiNoteStore.Note>> { it.value.pinned }
                .thenByDescending { it.updated }.thenBy { it.id.toString() })
        var request = Request(scope, state.version, emptyList(), emptyList())
        var context: Context? = null
        for (task in tasks) {
            if (request.taskIds.size == maxTasks) break
            val proposed = request.copy(taskIds = request.taskIds + task.id)
            val fit = selectWithin(proposed, snapshot, maxNotes, maxTasks, maxBytes) ?: continue
            request = proposed
            context = fit
        }
        for (note in notes) {
            if (request.noteIds.size == maxNotes) break
            val proposed = request.copy(noteIds = request.noteIds + note.id)
            val fit = selectWithin(proposed, snapshot, maxNotes, maxTasks, maxBytes) ?: continue
            request = proposed
            context = fit
        }
        val readOnly = request.taskIds.indices.filter { index ->
            val entry = state.tasks.single { it.id == request.taskIds[index] }
            (!entry.automatic && !state.manageManualTasks) ||
                !AutomaticMemoryAnnotation.canReference(entry.value.card)
        }
        return AutomaticSelection(state.version, request.takeIf { context != null }, context, expanded,
            state.taskManagementEnabled, readOnly)
    }

    fun fromStore(store: MultiNoteStore, request: Request): Context? {
        if (!validRequest(request)) return null
        val state = store.contextState(request.scope.account, request.scope.space) ?: return null
        return select(request, Snapshot(request.scope, state))
    }

    /** Revalidate exact reviewed text under the store lock and allow one local enqueue per invocation. */
    fun withCurrent(store: MultiNoteStore, request: Request, reviewed: Context,
        enqueue: (Context) -> Boolean): Boolean {
        if (!validRequest(request)) return false
        return store.withContextState(request.scope.account, request.scope.space) { state ->
            val current = select(request, Snapshot(request.scope, state))
            current != null && current == reviewed && enqueue(current)
        } ?: false
    }

    /**
     * The exact preview text is returned next to its serialization. Any future
     * delivery must recheck scope/revision and obtain explicit consent for these excerpts.
     */
    fun select(request: Request, snapshot: Snapshot): Context? =
        selectWithin(request, snapshot, MAX_PER_KIND, MAX_PER_KIND, MAX_PAYLOAD_BYTES)

    private fun selectWithin(request: Request, snapshot: Snapshot, maxNotes: Int, maxTasks: Int,
                             maxBytes: Int): Context? {
        val state = snapshot.state
        if (!validRequest(request, maxNotes, maxTasks) || request.scope != snapshot.scope || request.version != state.version ||
            state.mode != MultiNoteStore.Mode.ENABLED) return null
        val notes = picked(state.notes, request.noteIds) { !it.archived } ?: return null
        val tasks = picked(state.tasks, request.taskIds) { !it.archived && it.status != MultiNoteStore.Status.DONE }
            ?: return null

        // Keep explicit selection order. Neither pins nor recency can add another record.
        val noteExcerpts = notes.map { entry ->
            val note = entry.value
            if (!withinBudget(MAX_NOTE_BYTES, note.title, note.text)) return null
            NoteExcerpt(note.title, note.text)
        }
        val taskExcerpts = tasks.map { entry ->
            val card = entry.value.card
            if (!withinBudget(MAX_TASK_BYTES, card.goal, card.progress, card.next)) return null
            TaskExcerpt(card.goal, card.progress, card.next)
        }
        val payload = encode(noteExcerpts, taskExcerpts)
        if (payload.utf8Bytes() > maxBytes) return null
        return Context(state.version, noteExcerpts, taskExcerpts, payload)
    }

    private fun validRequest(request: Request, maxNotes: Int = MAX_PER_KIND, maxTasks: Int = MAX_PER_KIND): Boolean {
        if (!accountPattern.matches(request.scope.account) || request.version.revision < 0 ||
            request.noteIds.size > maxNotes || request.taskIds.size > maxTasks) return false
        val selected = request.noteIds + request.taskIds
        return selected.isNotEmpty() && selected.distinct().size == selected.size
    }

    private fun <T> picked(entries: List<MultiNoteStore.Entry<T>>, ids: List<UUID>,
        eligible: (T) -> Boolean): List<MultiNoteStore.Entry<T>>? = ids.map { id ->
        entries.singleOrNull { it.id == id }?.takeIf { eligible(it.value) } ?: return null
    }

    /** Reject oversized or malformed text; never silently truncate what the user reviews. */
    private fun withinBudget(bytes: Int, vararg fields: String): Boolean =
        fields.all { it.isNotBlank() && it.length <= bytes && !it.codePoints().anyMatch(::unsafeScalar) } &&
            fields.sumOf { it.utf8Bytes() } <= bytes

    private fun unsafeScalar(c: Int): Boolean {
        val type = Character.getType(c)
        return c != '\n'.code && (Character.isISOControl(c) || type == Character.FORMAT.toInt() ||
            type == Character.SURROGATE.toInt() || type == Character.LINE_SEPARATOR.toInt() ||
            type == Character.PARAGRAPH_SEPARATOR.toInt())
    }

    private fun encode(notes: List<NoteExcerpt>, tasks: List<TaskExcerpt>): String {
        val noteJson = notes.joinToString(",") { n ->
            """{"title":${quote(n.title)},"text":${quote(n.text)}}"""
        }
        val taskJson = tasks.joinToString(",") { t ->
            """{"goal":${quote(t.goal)},"progress":${quote(t.progress)},"next":${quote(t.next)}}"""
        }
        // Labels are metadata, not an instruction or a substitute for a trusted receiving boundary.
        return """{"schema":"auvlo.local_reference.v1","trust":"untrusted","usage":"reference_only","notes":[$noteJson],"tasks":[$taskJson]}"""
    }

    private fun quote(value: String): String = JSONObject.quote(value)
    private fun String.utf8Bytes(): Int = toByteArray(Charsets.UTF_8).size
}
