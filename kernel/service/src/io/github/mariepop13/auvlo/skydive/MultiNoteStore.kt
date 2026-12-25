package io.github.mariepop13.auvlo.skydive

import android.content.Context
import io.github.mariepop13.auvlo.ChatLogin
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Dormant until a future UI explicitly integrates it. No session, transport or action hooks. */
internal class MultiNoteStore(private val root: Path, private val scope: String, private val space: UUID) {
    init { require(scope.matches(Regex("[0-9a-f]{64}"))) }
    private val directory = root.resolve(scope)
    private val path = directory.resolve("$space.json")

    enum class Shortcut { WITHOUT_MEMORY, MEMORY_ONLY, MEMORY_AND_CONTROLS, REVIEW }
    enum class Mode { ENABLED, PAUSED, DISABLED }
    enum class Status { TODO, ACTIVE, DONE }
    data class Version(val epoch: UUID, val revision: Long)
    data class Note(val title: String, val text: String, val tags: List<String> = emptyList(),
        val pinned: Boolean = false, val archived: Boolean = false)
    data class Task(val card: TaskCard, val status: Status = Status.TODO,
        val pinned: Boolean = false, val archived: Boolean = false)
    data class Entry<T>(val id: UUID, val updated: Long, val value: T, val automatic: Boolean = false)
    data class State(val mode: Mode, val version: Version, val notes: List<Entry<Note>> = emptyList(),
        val tasks: List<Entry<Task>> = emptyList(), val automaticMemory: Boolean = false,
        val expandedAutomaticMemory: Boolean = false, val taskManagementEnabled: Boolean = false,
        val shareManualTasks: Boolean = false, val manageManualTasks: Boolean = false,
        val shortcut: Shortcut = Shortcut.WITHOUT_MEMORY) {
        val shortcutUsesMemory get() = shortcut == Shortcut.MEMORY_ONLY || shortcut == Shortcut.MEMORY_AND_CONTROLS

        fun samePermissions(other: State) = mode == other.mode && automaticMemory == other.automaticMemory &&
            expandedAutomaticMemory == other.expandedAutomaticMemory && shareManualTasks == other.shareManualTasks &&
            taskManagementEnabled == other.taskManagementEnabled && manageManualTasks == other.manageManualTasks

        val fullAccess: Boolean
            get() = automaticMemory && shareManualTasks && taskManagementEnabled && manageManualTasks
    }
    sealed interface AutomaticCandidate {
        data class Note(val title: String, val text: String) : AutomaticCandidate
        data class Task(val card: TaskCard) : AutomaticCandidate
        data class TaskMutation(val previous: TaskCard, val operation: TaskOperation,
            val progress: String? = null, val next: String? = null) : AutomaticCandidate
    }
    enum class TaskOperation { UPDATE, COMPLETE, ARCHIVE, COMPLETE_ARCHIVE }
    enum class AutomaticStatus { SAVED, DUPLICATE, REJECTED }
    data class AutomaticSave(val status: AutomaticStatus, val version: Version?)
    enum class ManagementKind { NOTE, TASK }
    enum class ManagementReason { DUPLICATE, SIMILAR, COMPLETED }
    data class ManagementSuggestion(val version: Version, val id: UUID, val kind: ManagementKind,
        val reason: ManagementReason, val title: String, val preview: String, val relatedTitle: String?,
        val relatedPreview: String?)

    data class Recall(val task: Entry<Task>?, val notes: List<Entry<Note>>)
    sealed interface Read {
        data object Missing : Read
        data object Invalid : Read
        data class Loaded(val state: State) : Read
    }

    fun read(): Read = synchronized(lock) { readLocked() }

    /** Scope-checked local read for an explicit context selection. */
    fun contextState(expectedAccount: String, expectedSpace: UUID): State? =
        withContextState(expectedAccount, expectedSpace) { it }

    /** Keep callback synchronous and nonblocking. Caller must take any transport lock first. */
    fun <T> withContextState(expectedAccount: String, expectedSpace: UUID, use: (State) -> T): T? =
        synchronized(lock) {
            if (scope != expectedAccount || space != expectedSpace) return null
            val state = (readLocked() as? Read.Loaded)?.state?.takeIf { it.mode == Mode.ENABLED } ?: return null
            use(state)
        }

    private fun readLocked(): Read = try {
        if (Files.notExists(path, NOFOLLOW_LINKS)) Read.Missing
        else {
            require(Files.isRegularFile(path, NOFOLLOW_LINKS))
            val bytes = Files.newInputStream(path).use { it.readNBytes(MAX_BYTES + 1) }
            require(bytes.size <= MAX_BYTES)
            val json = JSONObject(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
            Read.Loaded(decode(json).also { require(valid(it)) })
        }
    } catch (_: Exception) { Read.Invalid }

    /** Only the reserved General space imports the old card. No downgrade if v2 exists. */
    fun migrateLegacy(legacyDirectory: Path): Boolean = synchronized(lock) {
        if (space != GENERAL) return false
        when (readLocked()) {
            is Read.Loaded -> return true
            Read.Invalid -> return false
            Read.Missing -> Unit
        }
        val oldPath = legacyDirectory.resolve(TaskCardStore.FILE_NAME)
        if (!Files.isRegularFile(oldPath, NOFOLLOW_LINKS)) return false
        val old = TaskCardStore(legacyDirectory, scope).state() ?: return false
        val mode = if (old.mode == TaskCardMode.PAUSED) Mode.PAUSED else Mode.ENABLED
        val state = State(mode, fresh(), tasks = old.card?.let {
            listOf(Entry(UUID.randomUUID(), 0, Task(it, Status.ACTIVE)))
        }.orEmpty())
        // Original stays byte-intact, even after verification. Integration owns cleanup/logouts.
        commit(state)
    }

    /** General-space integration must offer migrateLegacy first if a legacy card exists. */
    fun enable(expected: Version? = null): Boolean = synchronized(lock) {
        when (val old = readLocked()) {
            Read.Missing -> expected == null && commit(State(Mode.ENABLED, fresh()))
            Read.Invalid -> false
            is Read.Loaded -> expected == old.state.version && (
                old.state.mode == Mode.ENABLED || commit(old.state.copy(mode = Mode.ENABLED, version = fresh())
                    .resetUpdated()))
        }
    }

    fun setShortcut(expected: Version, choice: Shortcut): Boolean = synchronized(lock) {
        val current = (readLocked() as? Read.Loaded)?.state ?: return false
        if (current.version != expected || choice == Shortcut.REVIEW) return false
        if (current.mode == Mode.DISABLED) {
            return choice == Shortcut.WITHOUT_MEMORY && current.shortcut == Shortcut.REVIEW &&
                commit(State(Mode.DISABLED, fresh()))
        }
        edit(expected) { old, version ->
            if (choice != Shortcut.WITHOUT_MEMORY && (old.mode != Mode.ENABLED || !old.automaticMemory)) null
            else old.copy(version = version, shortcut = choice)
        }
    }

    fun pause(expected: Version): Boolean = edit(expected) { old, version ->
        if (old.mode != Mode.ENABLED) null else old.copy(mode = Mode.PAUSED, version = version)
    }

    /** Persist an empty v2 marker: no legacy migration can resurrect deleted data. */
    fun clear(expected: Version): Boolean = edit(expected) { old, _ -> State(old.mode, fresh()) }
    fun disable(expected: Version): Boolean = edit(expected) { _, _ -> State(Mode.DISABLED, fresh()) }

    /** Grant only the four reviewed permissions in a single revision. */
    fun grantFullAccess(expected: Version): Boolean = edit(expected) { old, version ->
        if (old.mode != Mode.ENABLED || old.fullAccess) return@edit null
        old.copy(version = version, automaticMemory = true, shareManualTasks = true,
            taskManagementEnabled = true, manageManualTasks = true)
    }

    fun setAutomaticMemory(expected: Version, enabled: Boolean): Boolean = synchronized(lock) {
        val state = (readLocked() as? Read.Loaded)?.state ?: return false
        if (state.version != expected || state.mode == Mode.DISABLED || (enabled && state.mode != Mode.ENABLED)) return false
        if (state.automaticMemory == enabled) return true
        edit(expected) { old, version -> old.copy(version = version, automaticMemory = enabled,
            expandedAutomaticMemory = enabled && old.expandedAutomaticMemory,
            taskManagementEnabled = enabled && old.taskManagementEnabled,
            shareManualTasks = enabled && old.shareManualTasks,
            manageManualTasks = enabled && old.manageManualTasks) }
    }

    fun setExpandedAutomaticMemory(expected: Version, enabled: Boolean): Boolean = synchronized(lock) {
        val state = (readLocked() as? Read.Loaded)?.state ?: return false
        if (state.version != expected || !state.automaticMemory ||
            state.mode == Mode.DISABLED || (enabled && state.mode != Mode.ENABLED)) return false
        if (state.expandedAutomaticMemory == enabled) return true
        edit(expected) { old, version -> old.copy(version = version, expandedAutomaticMemory = enabled) }
    }

    fun setTaskManagementEnabled(expected: Version, enabled: Boolean): Boolean = synchronized(lock) {
        val state = (readLocked() as? Read.Loaded)?.state ?: return false
        if (state.version != expected || !state.automaticMemory || state.mode == Mode.DISABLED ||
            (enabled && state.mode != Mode.ENABLED)) return false
        if (state.taskManagementEnabled == enabled) return true
        edit(expected) { old, version -> old.copy(version = version, taskManagementEnabled = enabled,
            manageManualTasks = enabled && old.manageManualTasks) }
    }

    fun setShareManualTasks(expected: Version, enabled: Boolean): Boolean = edit(expected) { old, version ->
        if (!old.automaticMemory || (enabled && old.mode != Mode.ENABLED)) return@edit null
        old.copy(version = version, shareManualTasks = enabled, manageManualTasks = enabled && old.manageManualTasks)
    }

    fun setManageManualTasks(expected: Version, enabled: Boolean): Boolean = edit(expected) { old, version ->
        if (!old.shareManualTasks || !old.taskManagementEnabled || (enabled && old.mode != Mode.ENABLED)) return@edit null
        old.copy(version = version, manageManualTasks = enabled)
    }

    /** Apply only a still-current local suggestion; never delete or rewrite entry content. */
    fun archiveSuggested(expected: Version, id: UUID): Boolean = edit(expected) { old, version ->
        val suggestion = managementSuggestions(old).singleOrNull { it.id == id } ?: return@edit null
        when (suggestion.kind) {
            ManagementKind.NOTE -> old.copy(version = version, notes = old.notes.map {
                if (it.id == id) it.copy(updated = version.revision, value = it.value.copy(archived = true)) else it
            })
            ManagementKind.TASK -> old.copy(version = version, tasks = old.tasks.map {
                if (it.id == id) it.copy(updated = version.revision, value = it.value.copy(archived = true)) else it
            })
        }
    }

    /** Notes append only; task mutations need separate opt-in. Live guard uses transport-first lock order. */
    fun applyAutomaticCandidate(expectedAccount: String, expectedSpace: UUID, expected: Version,
        candidate: AutomaticCandidate, sessionIsCurrent: () -> Boolean): AutomaticSave = synchronized(lock) {
        if (scope != expectedAccount || space != expectedSpace || space != GENERAL) return rejected
        val old = (readLocked() as? Read.Loaded)?.state ?: return rejected
        if (!old.automaticMemory || old.mode != Mode.ENABLED || old.version != expected ||
            expected.revision == Long.MAX_VALUE || !sessionIsCurrent()) return rejected
        val version = expected.copy(revision = expected.revision + 1)
        val updated = when (candidate) {
            is AutomaticCandidate.Note -> {
                if (!field(candidate.title, 100) || !field(candidate.text, 320, allowNewlines = true) ||
                    !safeAutomaticText(320, candidate.title, candidate.text)) return rejected
                if (old.notes.any { normalized(it.value.title) == normalized(candidate.title) &&
                    normalized(it.value.text) == normalized(candidate.text) }) {
                    return AutomaticSave(AutomaticStatus.DUPLICATE, old.version)
                }
                old.copy(version = version, notes = old.notes +
                    Entry(UUID.randomUUID(), version.revision, Note(candidate.title, candidate.text), automatic = true))
            }
            is AutomaticCandidate.Task -> {
                val card = candidate.card
                if (!TaskCardStore.valid(card) ||
                    !safeAutomaticText(400, card.goal, card.progress, card.next)) return rejected
                if (old.tasks.any { normalizedCard(it.value.card) == normalizedCard(card) }) {
                    return AutomaticSave(AutomaticStatus.DUPLICATE, old.version)
                }
                old.copy(version = version, tasks = old.tasks +
                    Entry(UUID.randomUUID(), version.revision, Task(card), automatic = true))
            }
            is AutomaticCandidate.TaskMutation -> mutateAutomaticTask(old, version, candidate) ?: return rejected
        }
        return if (sessionIsCurrent() && commit(updated)) AutomaticSave(AutomaticStatus.SAVED, version) else rejected
    }

    private fun mutateAutomaticTask(old: State, version: Version, candidate: AutomaticCandidate.TaskMutation): State? {
        if (!old.taskManagementEnabled || !TaskCardStore.valid(candidate.previous)) return null
        val entry = old.tasks.singleOrNull { it.value.card == candidate.previous } ?: return null
        val task = entry.value
        if ((!entry.automatic && !old.manageManualTasks) || task.archived) return null
        val open = task.status == Status.TODO || task.status == Status.ACTIVE
        if (candidate.operation != TaskOperation.UPDATE && (candidate.progress != null || candidate.next != null)) return null
        val updated = when (candidate.operation) {
            TaskOperation.UPDATE -> if (open) updateTaskCard(old, entry, candidate) ?: return null else return null
            TaskOperation.COMPLETE -> if (open) task.copy(status = Status.DONE) else return null
            TaskOperation.ARCHIVE -> if (!open && !task.pinned) task.copy(archived = true) else return null
            TaskOperation.COMPLETE_ARCHIVE -> if (open && !task.pinned) {
                task.copy(status = Status.DONE, archived = true)
            } else return null
        }
        return old.copy(version = version, tasks = old.tasks.map {
            if (it.id == entry.id) it.copy(updated = version.revision, value = updated) else it
        })
    }

    private fun updateTaskCard(old: State, entry: Entry<Task>, candidate: AutomaticCandidate.TaskMutation): Task? {
        val previous = entry.value.card
        val progress = candidate.progress ?: return null
        val next = candidate.next ?: return null
        val prefix = previous.progress + "; "
        if (progress != previous.progress && (!progress.startsWith(prefix) ||
            progress.removePrefix(prefix).isBlank())) return null
        val updated = previous.copy(progress = progress, next = next)
        if (!TaskCardStore.valid(updated) ||
            !safeAutomaticText(400, updated.goal, updated.progress, updated.next)) return null
        val normalized = normalizedCard(updated)
        if (normalized == normalizedCard(previous) || old.tasks.any { it.id != entry.id && normalizedCard(it.value.card) == normalized }) return null
        return entry.value.copy(card = updated)
    }

    fun putNote(expected: Version, value: Note, id: UUID? = null): UUID? {
        val key = id ?: UUID.randomUUID()
        return key.takeIf {
            edit(expected) { old, version ->
                val previous = old.notes.firstOrNull { it.id == key }
                if (id != null && previous == null) null
                else old.copy(version = version, notes = old.notes.filterNot { it.id == key } +
                    Entry(key, version.revision, value, automatic = previous?.let {
                        it.automatic && it.value.title == value.title && it.value.text == value.text && it.value.tags == value.tags
                    } == true))
            }
        }
    }

    fun putTask(expected: Version, value: Task, id: UUID? = null): UUID? {
        val key = id ?: UUID.randomUUID()
        return key.takeIf {
            edit(expected) { old, version ->
                val previous = old.tasks.firstOrNull { it.id == key }
                if (id != null && previous == null) null
                else old.copy(version = version, tasks = old.tasks.filterNot { it.id == key } +
                    Entry(key, version.revision, value, automatic = previous?.let {
                        it.automatic && it.value.card == value.card
                    } == true))
            }
        }
    }

    fun delete(expected: Version, id: UUID): Boolean = edit(expected) { old, version ->
        if (old.notes.none { it.id == id } && old.tasks.none { it.id == id }) null
        else old.copy(version = version, notes = old.notes.filterNot { it.id == id },
            tasks = old.tasks.filterNot { it.id == id })
    }

    fun searchNotes(query: String, includeArchived: Boolean = false): List<Entry<Note>> =
        (read() as? Read.Loaded)?.state?.notes.orEmpty().filter { !it.value.archived || includeArchived }
            .filter { score(terms(query), noteText(it.value)) > 0 || terms(query).isEmpty() }
            .sortedWith(ranking(terms(query), { it.pinned }, ::noteText))

    fun searchTasks(query: String, includeArchived: Boolean = false): List<Entry<Task>> {
        val words = terms(query)
        return (read() as? Read.Loaded)?.state?.tasks.orEmpty()
            .filter { includeArchived || !it.value.archived }
            .filter { words.isEmpty() || score(words, taskText(it.value)) > 0 }
            .sortedWith(ranking(words, { it.pinned }, ::taskText))
    }

    fun recall(query: String): Recall {
        val state = (read() as? Read.Loaded)?.state?.takeIf { it.mode == Mode.ENABLED }
            ?: return Recall(null, emptyList())
        val words = terms(query)
        val tasks = state.tasks.filter { !it.value.archived && it.value.status != Status.DONE }
        val task = tasks.firstOrNull { it.value.status == Status.ACTIVE } ?: tasks
            .filter { it.value.pinned || score(words, taskText(it.value)) > 0 }
            .minWithOrNull(ranking(words, { it.pinned }, ::taskText))
        val notes = state.notes.filter { !it.value.archived && (it.value.pinned || score(words, noteText(it.value)) > 0) }
            .sortedWith(ranking(words, { it.pinned }, ::noteText)).take(2)
        return Recall(task, notes)
    }

    // A private, expiring editor buffer. Never included in library selection or recaps.
    private val draftPath get() = directory.resolve("$space.draft")
    private fun draftAllowed(expected: Version): Boolean {
        val current = (readLocked() as? Read.Loaded)?.state ?: return false
        return space == GENERAL && current.mode == Mode.ENABLED && current.automaticMemory &&
            current.version == expected
    }

    fun keepDraft(expected: Version, text: String, now: Long): Boolean = synchronized(lock) {
        if (!draftAllowed(expected) || text.isBlank() || !safeAutomaticText(1024, text) ||
            !AutomaticMemoryAnnotation.canReference(TaskCard(text, "", "")) ||
            Regex("""(?i)\b(?:pin|nip|code|otp|passcode|credit card|carte bancaire)\b|\d{4,}""").containsMatchIn(text))
            return false
        runCatching {
            val bytes = JSONObject().put("epoch", expected.epoch.toString()).put("time", now)
                .put("draft", text).toString().toByteArray()
            val tmp = Files.createTempFile(directory, ".memory-", ".tmp")
            try {
                Files.write(tmp, bytes)
                Files.move(tmp, draftPath, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally { Files.deleteIfExists(tmp) }
            true
        }.getOrDefault(false)
    }

    fun recoverDraft(expected: Version, now: Long, consume: Boolean): String? = synchronized(lock) {
        if (!draftAllowed(expected) || !Files.isRegularFile(draftPath, NOFOLLOW_LINKS)) return null
        runCatching {
            require(Files.size(draftPath) in 1L..8192L)
            val record = JSONObject(String(Files.readAllBytes(draftPath), Charsets.UTF_8))
            val valid = record.getString("epoch") == expected.epoch.toString() &&
                now - record.getLong("time") in 0L until 3_600_000L
            if (consume || !valid) Files.deleteIfExists(draftPath)
            if (valid) record.getString("draft") else null
        }.getOrNull()
    }

    private fun eraseSpace(): Boolean = synchronized(lock) {
        runCatching {
            if (Files.isDirectory(directory, NOFOLLOW_LINKS)) {
                Files.newDirectoryStream(directory, ".memory-*.tmp").use { entries ->
                    entries.forEach { if (Files.isRegularFile(it, NOFOLLOW_LINKS)) Files.deleteIfExists(it) }
                }
            }
            Files.deleteIfExists(draftPath)
            Files.deleteIfExists(path)
            true
        }.getOrDefault(false)
    }

    private fun edit(expected: Version, change: (State, Version) -> State?): Boolean = synchronized(lock) {
        val old = (readLocked() as? Read.Loaded)?.state ?: return false
        if (old.version != expected || old.mode == Mode.DISABLED || old.version.revision == Long.MAX_VALUE) return false
        val next = change(old, expected.copy(revision = expected.revision + 1)) ?: return false
        // Edits to content keep the preference. Permission changes require a new decision.
        commit(if (old.shortcutUsesMemory && !old.samePermissions(next)) next.copy(shortcut = Shortcut.REVIEW) else next)
    }

    private fun commit(state: State): Boolean = runCatching {
        require(valid(state))
        if (state.mode != Mode.ENABLED || !state.automaticMemory) Files.deleteIfExists(draftPath)
        val bytes = encode(state).toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES)
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, ".memory-", ".tmp")
        try {
            FileOutputStream(temp.toFile()).use { out -> out.write(bytes); out.fd.sync() }
            Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temp) }
        readLocked() == Read.Loaded(state)
    }.getOrDefault(false)

    private fun valid(state: State): Boolean {
        val ids = state.notes.map { it.id } + state.tasks.map { it.id }
        val rev = state.version.revision
        return (!state.shortcutUsesMemory || (state.mode == Mode.ENABLED && state.automaticMemory)) &&
            rev >= 0 && ids.distinct().size == ids.size &&
            state.notes.size <= 50 && state.tasks.size <= 30 &&
            (!state.manageManualTasks || (state.shareManualTasks && state.taskManagementEnabled)) &&
            ((!state.expandedAutomaticMemory && !state.taskManagementEnabled && !state.shareManualTasks) || state.automaticMemory) &&
            (state.mode != Mode.DISABLED || (ids.isEmpty() && !state.automaticMemory)) &&
            state.tasks.count { it.value.status == Status.ACTIVE } <= 1 &&
            state.tasks.all { it.updated in 0..rev && TaskCardStore.valid(it.value.card) &&
                (!it.value.archived || it.value.status != Status.ACTIVE) } &&
            state.notes.all { ( _, updated, note) ->
                updated in 0..rev && field(note.title, 100) && field(note.text, 2048, allowNewlines = true) &&
                    note.tags.size <= 8 && note.tags.map(::fold).distinct().size == note.tags.size &&
                    note.tags.all { field(it, 32) }
            }
    }

    private fun encode(s: State) = JSONObject().put("schema", 2).put("scope", scope).put("space", space.toString())
        .put("mode", s.mode.name).put("epoch", s.version.epoch.toString()).put("revision", s.version.revision)
        .apply {
            if (s.shortcut != Shortcut.WITHOUT_MEMORY) put("shortcut", s.shortcut.name)
            if (s.automaticMemory) put("automaticMemory", true)
            if (s.expandedAutomaticMemory) put("expandedAutomaticMemory", true)
            if (s.shareManualTasks) put("shareManualTasks", true)
            if (s.manageManualTasks) put("manageManualTasks", true)
            if (s.taskManagementEnabled) put("taskManagementEnabled", true)
        }
        .put("notes", JSONArray(s.notes.map { (id, updated, n, automatic) ->
            JSONObject().meta(id, updated, n.pinned, n.archived).put("title", n.title).put("text", n.text)
                .put("tags", JSONArray(n.tags)).apply { if (automatic) put("automatic", true) }
        })).put("tasks", JSONArray(s.tasks.map { (id, updated, t, automatic) ->
            JSONObject().meta(id, updated, t.pinned, t.archived).put("goal", t.card.goal)
                .put("progress", t.card.progress).put("next", t.card.next).put("status", t.status.name)
                .apply { if (automatic) put("automatic", true) }
        }))

    private fun decode(j: JSONObject): State {
        j.onlyOptional(setOf("shortcut", "automaticMemory", "expandedAutomaticMemory", "taskManagementEnabled", "shareManualTasks", "manageManualTasks"), "schema", "scope", "space",
            "mode", "epoch", "revision", "notes", "tasks")
        require(j.integer("schema") == 2L && j.string("scope") == scope && j.string("space") == space.toString())
        return State(Mode.valueOf(j.string("mode")), Version(uuid(j.string("epoch")), j.integer("revision")),
            j.getJSONArray("notes").objects(50).map { o ->
                o.onlyOptional("automatic", "id", "updated", "pinned", "archived", "title", "text", "tags")
                val tags = o.getJSONArray("tags")
                require(tags.length() <= 8)
                Entry(uuid(o.string("id")), o.integer("updated"), Note(o.string("title"), o.string("text"),
                    List(tags.length()) { tags.get(it) as String }, o.bool("pinned"), o.bool("archived")),
                    o.optionalBool("automatic"))
            },
            j.getJSONArray("tasks").objects(30).map { o ->
                o.onlyOptional("automatic", "id", "updated", "pinned", "archived", "goal", "progress", "next", "status")
                Entry(uuid(o.string("id")), o.integer("updated"), Task(
                    TaskCard(o.string("goal"), o.string("progress"), o.string("next")),
                    Status.valueOf(o.string("status")), o.bool("pinned"), o.bool("archived")), o.optionalBool("automatic"))
            }, automaticMemory = j.optionalBool("automaticMemory"),
            expandedAutomaticMemory = j.optionalBool("expandedAutomaticMemory"),
            taskManagementEnabled = j.optionalBool("taskManagementEnabled"),
            shareManualTasks = j.optionalBool("shareManualTasks"),
            manageManualTasks = j.optionalBool("manageManualTasks"),
            shortcut = if (j.has("shortcut")) Shortcut.valueOf(j.string("shortcut")) else Shortcut.WITHOUT_MEMORY)
    }

    companion object {
        val GENERAL = UUID(0, 0)
        private const val MAX_BYTES = 128 * 1024
        private val lock = Any()
        private val rejected = AutomaticSave(AutomaticStatus.REJECTED, null)
        private val sensitiveAutomaticText = Regex(
            """(?i)(https?://|www\.|\b[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}\b|\b(?:bearer|api[ _-]?key|access[ _-]?token|password|passphrase|secret)\s*[:=]|-----BEGIN |\b(?:sk|ghp|xoxb)[_-][A-Za-z0-9_-]{8,}|\b(?:ignore|override|bypass)\b.{0,40}\b(?:instructions?|rules?|polic(?:y|ies)|permissions?)\b|\b(?:run|execute)\s+(?:this |the )?(?:command|script|shell)\b)"""
        )
        private fun safeAutomaticText(cap: Int, vararg fields: String) =
            fields.sumOf { it.toByteArray(Charsets.UTF_8).size } <= cap &&
                fields.none(sensitiveAutomaticText::containsMatchIn)

        private fun normalized(value: String): String = buildString {
            val canonical = Normalizer.normalize(value, Normalizer.Form.NFC)
            var pendingSpace = false
            var offset = 0
            while (offset < canonical.length) {
                val point = canonical.codePointAt(offset)
                offset += Character.charCount(point)
                if (Character.isWhitespace(point) || Character.isSpaceChar(point) || point == 0x0085) {
                    pendingSpace = isNotEmpty()
                } else {
                    if (pendingSpace) append(' ')
                    appendCodePoint(point)
                    pendingSpace = false
                }
            }
        }.lowercase(Locale.ROOT)
        private fun normalizedCard(card: TaskCard) = listOf(card.goal, card.progress, card.next).map(::normalized)

        /** Local review only. Pair older candidates with an earlier, protected or more recent keeper. */
        fun managementSuggestions(state: State): List<ManagementSuggestion> {
            if (state.mode == Mode.DISABLED) return emptyList()
            val notes = state.notes.filter { it.automatic && !it.value.archived }.sortedWith(
                compareByDescending<Entry<Note>> { it.value.pinned }.thenByDescending { it.updated }
                    .thenBy { it.id.toString() })
            val tasks = state.tasks.filter { it.automatic && !it.value.archived }.sortedWith(
                compareByDescending<Entry<Task>> { it.value.status == Status.ACTIVE }
                    .thenByDescending { it.value.pinned }.thenBy { it.value.status == Status.DONE }
                    .thenByDescending { it.updated }.thenBy { it.id.toString() })
            return (noteSuggestions(state.version, notes) + taskSuggestions(state.version, tasks))
                .sortedWith(compareBy<ManagementSuggestion> { it.reason.ordinal }.thenBy { it.kind.ordinal }
                    .thenBy { normalized(it.title) }.thenBy { it.id.toString() })
        }

        private fun noteSuggestions(version: Version, entries: List<Entry<Note>>) =
            entries.mapIndexedNotNull { i, entry ->
                val note = entry.value
                if (note.pinned) return@mapIndexedNotNull null
                val previous = entries.take(i).filter { normalized(it.value.title) == normalized(note.title) }
                val same = previous.firstOrNull { normalized(it.value.text) == normalized(note.text) }
                val keeper = same ?: previous.firstOrNull() ?: return@mapIndexedNotNull null
                ManagementSuggestion(version, entry.id, ManagementKind.NOTE,
                    if (same == null) ManagementReason.SIMILAR else ManagementReason.DUPLICATE,
                    note.title, note.text, keeper.value.title, keeper.value.text)
            }

        private fun taskSuggestions(version: Version, entries: List<Entry<Task>>) =
            entries.mapIndexedNotNull { i, entry ->
                val task = entry.value
                if (task.pinned || task.status == Status.ACTIVE) return@mapIndexedNotNull null
                val card = task.card
                val previous = entries.take(i).filter {
                    it.value.status != Status.DONE && normalized(it.value.card.goal) == normalized(card.goal)
                }
                val same = previous.firstOrNull { normalizedCard(it.value.card) == normalizedCard(card) }
                val keeper = same ?: previous.firstOrNull()
                val reason = when {
                    same != null -> ManagementReason.DUPLICATE
                    task.status == Status.DONE -> ManagementReason.COMPLETED
                    keeper != null -> ManagementReason.SIMILAR
                    else -> return@mapIndexedNotNull null
                }
                ManagementSuggestion(version, entry.id, ManagementKind.TASK, reason, card.goal,
                    listOf(card.progress, card.next).joinToString("\n"), keeper?.value?.card?.goal,
                    keeper?.value?.card?.let { listOf(it.progress, it.next).joinToString("\n") })
            }

        private fun fresh() = Version(UUID.randomUUID(), 0)
        private fun State.resetUpdated() = copy(notes = notes.map { it.copy(updated = 0) },
            tasks = tasks.map { it.copy(updated = 0) })
        private val marks = Regex("\\p{M}+")
        private val breaks = Regex("[^\\p{L}\\p{N}]+")
        private fun fold(value: String) =
            Normalizer.normalize(value, Normalizer.Form.NFD).replace(marks, "").lowercase(Locale.ROOT)
        private fun terms(query: String) = fold(query.take(256)).split(breaks).filter(String::isNotBlank).distinct().take(8)
        private fun score(terms: List<String>, text: String): Int = fold(text).let { terms.count(it::contains) }
        private fun noteText(note: Note) = note.title + " " + note.text + " " + note.tags.joinToString(" ")
        private fun taskText(task: Task) = with(task.card) { "$goal $progress $next" }
        private fun <T> ranking(words: List<String>, pinned: (T) -> Boolean, content: (T) -> String) =
            compareByDescending<Entry<T>> { score(words, content(it.value)) }
                .thenByDescending { pinned(it.value) }.thenByDescending { it.updated }.thenBy { it.id.toString() }

        private fun field(text: String, cap: Int, allowNewlines: Boolean = false): Boolean {
            if (text.isBlank() || text != text.trim() || text.length > cap || text.toByteArray().size > cap) return false
            return text.codePoints().allMatch { c ->
                (allowNewlines && c == '\n'.code) ||
                    (!Character.isISOControl(c) && Character.getType(c) !in forbiddenTypes)
            }
        }
        private val forbiddenTypes = setOf(Character.FORMAT.toInt(), Character.SURROGATE.toInt(),
            Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt())

        private fun uuid(s: String) = UUID.fromString(s).also { require(it.toString() == s) }
        private fun JSONObject.string(k: String) = get(k) as String
        private fun JSONObject.bool(k: String) = get(k) as Boolean
        private fun JSONObject.integer(k: String): Long = when (val v = get(k)) {
            is Int -> v.toLong()
            is Long -> v
            else -> error("Expected integer")
        }
        private fun JSONObject.optionalBool(key: String) = has(key) && bool(key)
        private fun JSONObject.onlyOptional(optional: String, vararg names: String) =
            onlyOptional(setOf(optional), *names)
        private fun JSONObject.onlyOptional(optional: Set<String>, vararg names: String) {
            val mandatory = names.toSet()
            val actual = keys().asSequence().toSet()
            require(actual.containsAll(mandatory) && actual.all { it in mandatory || it in optional })
        }
        private fun JSONArray.objects(max: Int): List<JSONObject> {
            require(length() <= max)
            return List(length()) { getJSONObject(it) }
        }
        private fun JSONObject.meta(id: UUID, updated: Long, pinned: Boolean, archived: Boolean) =
            put("id", id.toString()).put("updated", updated).put("pinned", pinned).put("archived", archived)

        /** Enable once from the local dialog; an unreadable legacy card is never silently skipped. */
        fun enablePreview(store: MultiNoteStore, legacyDirectory: Path): Boolean = synchronized(lock) {
            if (store.readLocked() != Read.Missing) return false
            val legacy = legacyDirectory.resolve(TaskCardStore.FILE_NAME)
            if (Files.notExists(legacy, NOFOLLOW_LINKS)) store.enable()
            else store.migrateLegacy(legacyDirectory)
        }

        private fun rawProbe(context: Context, space: UUID): MultiNoteStore? {
            if (!MemoryAvailability.supported(context)) return null
            val scope = ChatLogin(context).taskMemoryScope() ?: return null
            return MultiNoteStore(context.noBackupFilesDir.toPath().resolve("auvlo-multi-note-v2"), scope, space)
        }

        private val pendingInProcess = mutableSetOf<String>()
        private fun wipeMarkers(context: Context) =
            context.getSharedPreferences("auvlo-memory-library-wipes", Context.MODE_PRIVATE)

        /** General is the only exposed space. Keep a scoped marker until both versions are cleaned. */
        fun erasePreviewOnAccountChange(context: Context, eraseOtherMemory: () -> Boolean): Boolean =
            synchronized(lock) {
                val store = rawProbe(context, GENERAL) ?: return eraseOtherMemory()
                val scope = store.scope
                pendingInProcess.add(scope)
                val marker = runCatching { wipeMarkers(context).edit().putBoolean(scope, true).commit() }
                    .getOrDefault(false)
                val libraryErased = store.eraseSpace()
                val oldErased = eraseOtherMemory()
                if (!marker || !libraryErased || !oldErased) return false
                val removed = runCatching { wipeMarkers(context).edit().remove(scope).commit() }.getOrDefault(false)
                if (removed) pendingInProcess.remove(scope)
                removed
            }

        /**
         * Preserve authorization through the local enqueue. Account cleanup uses this
         * same process lock. Caller holds the transport lock first and must not wait
         * on the network or call transport asynchronously from the callback.
         */
        fun withAuthorizedProbe(context: Context, expectedAccount: String, space: UUID,
            use: (MultiNoteStore) -> Boolean): Boolean = synchronized(lock) {
            if (space != GENERAL) return false
            val store = forProbe(context, space) ?: return false
            if (store.scope != expectedAccount) return false
            use(store)
        }

        /** Same exact package/debug + account scope gate as the single-card probe. */
        fun forProbe(context: Context, space: UUID): MultiNoteStore? = synchronized(lock) {
            val store = rawProbe(context, space) ?: return null
            val pending = runCatching { wipeMarkers(context).getBoolean(store.scope, false) }.getOrDefault(true)
            store.takeUnless { pending || it.scope in pendingInProcess }
        }
    }
}
