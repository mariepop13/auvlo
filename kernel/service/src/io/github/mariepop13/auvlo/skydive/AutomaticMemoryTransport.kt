package io.github.mariepop13.auvlo.skydive

import android.os.SystemClock
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal object AutomaticMemoryBroker {
    const val EXTRA_REQUIRED = "io.github.mariepop13.auvlo.automatic_memory_required"
    const val EXTRA_NONCE = "io.github.mariepop13.auvlo.automatic_memory_nonce"
    const val EXTRA_SUPPRESS_ALL = "io.github.mariepop13.auvlo.suppress_memory"
    data class Request(val scope: MultiNoteContextSelector.Scope, val reviewed: MultiNoteContextSelector.AutomaticSelection)
    private data class Armed(val nonce: String, val request: Request, val deadline: Long)
    private var armed: Armed? = null

    @Synchronized fun arm(scope: MultiNoteContextSelector.Scope, reviewed: MultiNoteContextSelector.AutomaticSelection): String? {
        if (scope.space != MultiNoteStore.GENERAL) return null
        val nonce = UUID.randomUUID().toString()
        armed = Armed(nonce, Request(scope, reviewed), SystemClock.elapsedRealtime() + 15_000)
        return nonce
    }

    @Synchronized fun discard(nonce: String) { if (armed?.nonce == nonce) armed = null }

    @Synchronized fun claim(nonce: String): Request? {
        val a = armed?.takeIf { it.nonce == nonce } ?: return null
        armed = null
        return a.request.takeIf { SystemClock.elapsedRealtime() <= a.deadline }
    }
}

/** Called in the foreground dispatch before either drawing or announcing any output. */
internal fun routeAutomaticMemoryAnnotation(method: String, params: JSONObject, width: Int, height: Int,
                                            capture: (String) -> Boolean): Boolean? {
    if (method != "skydive_label" && method != "skydive_ink") return null
    val text = params.opt("text") as? String ?: return null
    if (!text.trimStart().startsWith(AutomaticMemoryAnnotation.PREFIX.trimEnd())) return null
    // A reserved marker is private even when malformed, not consented, or unsupported.
    if (method == "skydive_ink") {
        if (params.has("clear") && params.opt("clear") != false) return false
        val xy = params.optJSONArray("xy") ?: return false
        if (xy.length() != 2 || width <= 0 || height <= 0) return false
        val x = (xy.opt(0) as? Number)?.toDouble() ?: return false
        val y = (xy.opt(1) as? Number)?.toDouble() ?: return false
        val size = (params.opt("size") as? Number)?.toFloat() ?: return false
        if (!x.isFinite() || x % 1 != 0.0 || x < 0 || x >= width ||
            !y.isFinite() || y % 1 != 0.0 || y < 0 || y >= height ||
            !size.isFinite() || size <= 0f) return false
    }
    return capture(text)
}

internal object AutomaticMemoryAnnotation {
    const val PREFIX = "AUVLO_MEMORY_V2 "
    private val forbidden = Regex("""[\p{Cc}\p{Cf}]|(?i:https?://|www\.|\b(?:password|passcode|api[_ -]?key|secret|token|credential|mot de passe)\b|\b(?:sudo|curl|wget|powershell|chmod|rm -rf|git push)\b)|[<>\x60]""")
    private fun acceptsField(value: String, max: Int) =
        value.isNotBlank() && value == value.trim() && value.toByteArray().size <= max && !forbidden.containsMatchIn(value)

    // Only local, previously reviewed text may contain comparison symbols.
    fun canReference(card: TaskCard) = listOf(card.goal, card.progress, card.next).none {
        forbidden.containsMatchIn(it.replace('<', ' ').replace('>', ' '))
    }

    fun parse(label: String, resolve: (String) -> TaskCard? = { null }): MultiNoteStore.AutomaticCandidate? = runCatching {
        require(label.startsWith(PREFIX) && label.toByteArray().size <= 2048)
        val source = label.removePrefix(PREFIX)
        require(!source.contains('\n') && !source.contains('\r'))
        require(source.startsWith('{') && source.endsWith('}'))
        val pair = Regex(""" *"([a-z]+)" *: *("(?:[^"\\\p{Cc}]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*") *""")
        val obj = mutableMapOf<String, String>()
        var offset = 1
        while (offset < source.lastIndex) {
            val match = pair.matchAt(source, offset) ?: error("invalid JSON pair")
            val key = match.groupValues[1]
            require(key !in obj)
            obj[key] = JSONArray("[${match.groupValues[2]}]").getString(0)
            offset = match.range.last + 1
            if (offset == source.lastIndex) break
            require(source[offset] == ',' && offset + 1 < source.lastIndex)
            offset++
        }
        fun field(key: String, max: Int): String {
            val value = obj[key] ?: error("wrong field type")
            require(acceptsField(value, max))
            return value
        }
        val kind = obj["kind"]
        if (kind == "note" || kind == "task") require(label.toByteArray().size <= 768)
        when (kind) {
            "note" -> {
                require(obj.keys == setOf("kind", "title", "text"))
                MultiNoteStore.AutomaticCandidate.Note(field("title", 80), field("text", 240))
            }
            "task" -> {
                require(obj.keys == setOf("kind", "goal", "progress", "next"))
                MultiNoteStore.AutomaticCandidate.Task(TaskCard(field("goal", 120), field("progress", 160), field("next", 120)))
            }
            "task_update", "task_complete", "task_archive", "task_complete_archive" -> {
                val operation = when (kind) {
                    "task_update" -> MultiNoteStore.TaskOperation.UPDATE
                    "task_complete" -> MultiNoteStore.TaskOperation.COMPLETE
                    "task_archive" -> MultiNoteStore.TaskOperation.ARCHIVE
                    else -> MultiNoteStore.TaskOperation.COMPLETE_ARCHIVE
                }
                val updating = operation == MultiNoteStore.TaskOperation.UPDATE
                if ("ref" in obj) {
                    val previous = requireNotNull(resolve(field("ref", 12)))
                    val keys = setOf("kind", "ref")
                    if (!updating) {
                        require(obj.keys == keys)
                        return@runCatching MultiNoteStore.AutomaticCandidate.TaskMutation(previous, operation)
                    }
                    require(obj.size > 2 && (obj.keys - keys).all { it == "append" || it == "next" })
                    val progress = if ("append" in obj) previous.progress + "; " + field("append", 320)
                        else previous.progress
                    val next = if ("next" in obj) field("next", 160) else previous.next
                    return@runCatching MultiNoteStore.AutomaticCandidate.TaskMutation(previous, operation, progress, next)
                }
                val keys = setOf("kind", "goal", "oldprogress", "oldnext")
                require(obj.keys == if (updating) keys + setOf("progress", "next") else keys)
                val previous = TaskCard(field("goal", 160), field("oldprogress", 320), field("oldnext", 160))
                MultiNoteStore.AutomaticCandidate.TaskMutation(previous, operation,
                    if (updating) field("progress", 320) else null, if (updating) field("next", 160) else null)
            }
            else -> error("unsupported kind")
        }
    }.getOrNull()
}

/** Main-thread capture state; a stale receipt/generation cannot activate it. */
internal class AutomaticMemoryCapture(val request: AutomaticMemoryBroker.Request) {
    var version = request.reviewed.version
        private set
    private var acknowledged = false
    private var closed = false
    private val maxAttempts = if (request.reviewed.expanded) 12 else 4
    private var attempts = 0
    private var previousAttempt: Long? = null
    private val seen = mutableSetOf<MultiNoteStore.AutomaticCandidate>()

    // Expose only random session handles, never persistent library IDs.
    private val recalled = mutableMapOf<String, TaskCard>()
    val taskRefs = request.reviewed.context?.tasks.orEmpty().mapIndexed { index, task ->
        if (!request.reviewed.manageTasks || index in request.reviewed.readOnlyTaskIndices) null
        else UUID.randomUUID().toString().replace("-", "").take(12).also { ref ->
            check(recalled.put(ref, TaskCard(task.goal, task.progress, task.next)) == null)
        }
    }
    private val eligibleCards = recalled.values.toMutableSet()
    private val appended = mutableSetOf<Pair<String, String>>()
    private val completedCards = mutableSetOf<TaskCard>()

    val mayResume get() = !closed && acknowledged

    fun acknowledge(ok: Boolean) { if (!closed) acknowledged = ok }

    fun capture(label: String, generationCurrent: Boolean, now: Long,
                onSaved: (MultiNoteStore.AutomaticCandidate) -> Unit = {},
                save: (MultiNoteStore.Version, MultiNoteStore.AutomaticCandidate) -> MultiNoteStore.AutomaticSave): Boolean {
        if (closed || !acknowledged || !generationCurrent || attempts >= maxAttempts ||
            previousAttempt?.let { now - it < 4_000 } == true) return false
        attempts++
        previousAttempt = now
        var reference: String? = null
        val candidate = AutomaticMemoryAnnotation.parse(label) { ref ->
            reference = ref
            recalled[ref]
        } ?: return false
        val ref = reference
        var addition: Pair<String, String>? = null
        if (candidate is MultiNoteStore.AutomaticCandidate.TaskMutation) {
            // Exact-field markers remain valid only for tasks created during this session.
            if (ref == null && candidate.previous in recalled.values) return false
            if (ref != null && candidate.progress != null && candidate.progress != candidate.previous.progress) {
                val delta = candidate.progress.removePrefix(candidate.previous.progress + "; ")
                addition = ref to delta
                if (addition in appended) return false
            }
            val authorized = if (candidate.operation == MultiNoteStore.TaskOperation.ARCHIVE)
                candidate.previous in completedCards else candidate.previous in eligibleCards
            if (!request.reviewed.manageTasks || !authorized) return false
        }
        if (!seen.add(candidate) || alreadyRecalled(candidate)) return false
        val result = save(version, candidate)
        if (result.status != MultiNoteStore.AutomaticStatus.SAVED) return false
        version = result.version ?: return false
        addition?.let(appended::add)
        when (candidate) {
            is MultiNoteStore.AutomaticCandidate.Task -> eligibleCards.add(candidate.card)
            is MultiNoteStore.AutomaticCandidate.TaskMutation -> {
                eligibleCards.remove(candidate.previous)
                completedCards.remove(candidate.previous)
                when (candidate.operation) {
                    MultiNoteStore.TaskOperation.UPDATE -> {
                        val updated = candidate.previous.copy(progress = requireNotNull(candidate.progress),
                            next = requireNotNull(candidate.next))
                        eligibleCards.add(updated)
                        if (ref != null) recalled[ref] = updated
                    }
                    MultiNoteStore.TaskOperation.COMPLETE -> completedCards.add(candidate.previous)
                    MultiNoteStore.TaskOperation.ARCHIVE, MultiNoteStore.TaskOperation.COMPLETE_ARCHIVE -> if (ref != null) recalled.remove(ref)
                }
            }
            else -> Unit
        }
        onSaved(candidate)
        return true
    }

    private fun alreadyRecalled(candidate: MultiNoteStore.AutomaticCandidate): Boolean {
        val context = request.reviewed.context ?: return false
        return when (candidate) {
            is MultiNoteStore.AutomaticCandidate.Note -> context.notes.any { it.title.equals(candidate.title, true) && it.text.equals(candidate.text, true) }
            is MultiNoteStore.AutomaticCandidate.TaskMutation -> false
            is MultiNoteStore.AutomaticCandidate.Task -> context.tasks.any {
                it.goal.equals(candidate.card.goal, true) && it.progress.equals(candidate.card.progress, true) &&
                    it.next.equals(candidate.card.next, true)
            }
        }
    }

    fun close() {
        closed = true
        acknowledged = false
        recalled.clear()
        appended.clear()
    }
}


/** The extra lock protects a memory-bearing session, never ordinary transport. */
internal fun automaticMemoryControlsLocked(manual: Boolean, automatic: Boolean, suppress: Boolean,
                                           legacyEnabled: Boolean): Boolean =
    !suppress && (manual || automatic || legacyEnabled)

internal fun showMemoryStartupReceipt(automatic: Boolean, received: Boolean): Boolean = !automatic || !received
