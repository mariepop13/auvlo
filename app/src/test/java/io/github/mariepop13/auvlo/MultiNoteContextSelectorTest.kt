package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.MultiNoteContextSelector as Selector
import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.*
import io.github.mariepop13.auvlo.skydive.TaskCard
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MultiNoteContextSelectorTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = Selector.Scope("a".repeat(64), UUID(0, 10))
    private val version = Version(UUID(0, 11), 8)
    private val note = Entry(UUID(0, 1), 1, Note("Serre", "Les plans sont prêts.", listOf("omit-this-tag")))
    private val pinned = Entry(UUID(0, 2), 2, Note("Do not include this note", "not-selected", pinned = true))
    private val task = Entry(UUID(0, 3), 3, Task(TaskCard("Préparer", "Plans faits", "Comparer les coûts"), Status.ACTIVE))
    private val otherTask = Entry(UUID(0, 4), 4, Task(TaskCard("Semer", "Terre prête", "Préparer les bacs")))
    private val state = State(Mode.ENABLED, version, listOf(note, pinned), listOf(task, otherTask))
    private fun request(notes: List<UUID> = listOf(note.id), tasks: List<UUID> = listOf(task.id)) =
        Selector.Request(scope, version, notes, tasks)
    private fun snapshot(state: State = this.state) = Selector.Snapshot(scope, state)

    @Test fun expandedAutomaticRecallHonorsOwnConsentWithoutWideningManualSelection() {
        val general = scope.copy(space = MultiNoteStore.GENERAL)
        val notes = (1L..7L).map { id ->
            note.copy(id = UUID(1, id), updated = id, value = note.value.copy(title = "Note $id"), automatic = true)
        }
        val tasks = (1L..5L).map { id ->
            otherTask.copy(id = UUID(2, id), updated = id,
                value = otherTask.value.copy(card = otherTask.value.card.copy(goal = "Goal $id")), automatic = true)
        }
        val data = state.copy(notes = notes, tasks = tasks, automaticMemory = true)
        val old = requireNotNull(Selector.automaticSelection(Selector.Snapshot(general, data)))
        assertFalse(old.expanded)
        assertEquals(2, old.context!!.notes.size)
        assertEquals(2, old.context.tasks.size)
        val more = data.copy(expandedAutomaticMemory = true)
        val expanded = requireNotNull(Selector.automaticSelection(Selector.Snapshot(general, more)))
        assertTrue(expanded.expanded)
        assertEquals(6, expanded.context!!.notes.size)
        assertEquals(4, expanded.context.tasks.size)
        assertTrue(expanded.context.serialized.toByteArray().size <= Selector.EXPANDED_PAYLOAD_BYTES)
        assertNull(Selector.select(expanded.request!!, Selector.Snapshot(general, more)))
        assertNull(Selector.automaticSelection(Selector.Snapshot(general, more.copy(automaticMemory = false))))
    }

    @Test fun usesOnlyExplicitIdsAndPreservesTheirOrderWithoutInternalMetadata() {
        val req = request(tasks = listOf(otherTask.id, task.id))
        val context = Selector.select(req, snapshot())!!
        assertEquals(context, Selector.select(req, snapshot(state.copy(tasks = state.tasks.reversed()))))
        val payload = JSONObject(context.serialized)
        assertEquals("untrusted", payload.getString("trust"))
        assertEquals("reference_only", payload.getString("usage"))
        assertEquals(1, payload.getJSONArray("notes").length())
        assertEquals("Semer", payload.getJSONArray("tasks").getJSONObject(0).getString("goal"))
        assertEquals("Préparer", payload.getJSONArray("tasks").getJSONObject(1).getString("goal"))
        for (secret in listOf(scope.account, scope.space.toString(), note.id.toString(), version.epoch.toString(),
            "not-selected", "omit-this-tag")) assertFalse(context.serialized.contains(secret))
    }

    @Test fun rejectsScopeSpaceRevisionEpochAndNonEnabledMode() {
        val req = request()
        assertNull(Selector.select(req, snapshot().copy(scope = scope.copy(account = "b".repeat(64)))))
        assertNull(Selector.select(req, snapshot().copy(scope = scope.copy(space = UUID(0, 51)))))
        assertNull(Selector.select(req.copy(version = version.copy(revision = 9)), snapshot()))
        assertNull(Selector.select(req.copy(version = version.copy(epoch = UUID(0, 70))), snapshot()))
        assertNull(Selector.select(req, snapshot(state.copy(mode = Mode.PAUSED))))
        assertNull(Selector.select(req, snapshot(state.copy(mode = Mode.DISABLED))))
    }

    @Test fun rejectsMissingWrongKindDuplicatesOversizedSelectionAndArchivedOrDone() {
        assertNull(Selector.select(request(emptyList(), emptyList()), snapshot()))
        assertNull(Selector.select(request(listOf(note.id, UUID(0, 99))), snapshot()))
        assertNull(Selector.select(request(listOf(task.id)), snapshot()))
        assertNull(Selector.select(request(listOf(note.id), listOf(note.id)), snapshot()))
        assertNull(Selector.select(request(listOf(note.id, note.id)), snapshot()))
        assertNull(Selector.select(request(listOf(note.id, pinned.id, UUID(0, 100))), snapshot()))
        val archivedNote = note.copy(value = note.value.copy(archived = true))
        val doneTask = task.copy(value = task.value.copy(status = Status.DONE))
        val archivedTask = task.copy(value = task.value.copy(archived = true))
        assertNull(Selector.select(request(), snapshot(state.copy(notes = listOf(archivedNote)))))
        assertNull(Selector.select(request(), snapshot(state.copy(tasks = listOf(doneTask)))))
        assertNull(Selector.select(request(), snapshot(state.copy(tasks = listOf(archivedTask)))))
    }

    @Test fun previewMatchesExactEscapedPayloadAndPreservesUnicode() {
        val words = "\"next\": \"not an action\"\n" + "🌱".repeat(65)
        val selected = note.copy(value = note.value.copy(text = words))
        val context = Selector.select(request(), snapshot(state.copy(notes = listOf(selected))))!!
        val payload = JSONObject(context.serialized)
        assertEquals(words, context.notes.single().text)
        assertEquals(words, payload.getJSONArray("notes").getJSONObject(0).getString("text"))
        assertFalse(payload.has("next"))
        assertTrue(context.serialized.toByteArray(Charsets.UTF_8).size <= Selector.MAX_PAYLOAD_BYTES)
    }

    @Test fun refusesPerEntryAndFinalEscapedByteOverflowWithoutSubstituting() {
        val large = note.copy(value = note.value.copy(text = "🌱".repeat(80)))
        assertNull(Selector.select(request(), snapshot(state.copy(notes = listOf(large, pinned)))))
        val largeTask = task.copy(value = task.value.copy(card = TaskCard("A", "é".repeat(200), "B")))
        assertNull(Selector.select(request(), snapshot(state.copy(tasks = listOf(largeTask)))))

        val noteA = note.copy(value = note.value.copy(title = "A", text = "\\".repeat(319)))
        val noteB = pinned.copy(value = pinned.value.copy(title = "B", text = "\\".repeat(319)))
        val taskA = task.copy(value = task.value.copy(card = TaskCard("\\".repeat(120), "\\".repeat(160), "\\".repeat(120))))
        val taskB = otherTask.copy(value = otherTask.value.copy(card = taskA.value.card))
        val fittingIndividually = snapshot(state.copy(notes = listOf(noteA, noteB), tasks = listOf(taskA, taskB)))
        assertNotNull(Selector.select(request(listOf(noteA.id), listOf(taskA.id)), fittingIndividually))
        assertNull(Selector.select(request(listOf(noteA.id, noteB.id), listOf(taskA.id, taskB.id)), fittingIndividually))
    }

    @Test fun reviewedContextCanOnlyEnqueueWhileExactCurrentSelectionStillExists() {
        val s = MultiNoteStore(temporary.root.toPath(), scope.account, scope.space)
        fun current() = (s.read() as Read.Loaded).state.version
        assertTrue(s.enable())
        val id = requireNotNull(s.putNote(current(), note.value))
        val req = Selector.Request(scope, current(), listOf(id), emptyList())
        val reviewed = requireNotNull(Selector.fromStore(s, req))
        var enqueued = 0
        assertFalse(Selector.withCurrent(s, req, reviewed.copy(serialized = "{}")) { enqueued++; true })
        assertTrue(Selector.withCurrent(s, req, reviewed) { enqueued++; true })
        assertEquals(1, enqueued)
        assertTrue(s.clear(current()))
        assertFalse(Selector.withCurrent(s, req, reviewed) { enqueued++; true })
        assertTrue(s.disable(current()))
        assertTrue(s.enable(current()))
        assertFalse(Selector.withCurrent(s, req, reviewed) { enqueued++; true })
        assertEquals(1, enqueued)
    }

    @Test fun storeReadIsScopedAndExistingApprovalCannotSurviveEditOrPause() {
        val s = MultiNoteStore(temporary.root.toPath(), scope.account, scope.space)
        assertTrue(s.enable())
        val initial = (s.read() as Read.Loaded).state
        val id = requireNotNull(s.putNote(initial.version, note.value))
        val loaded = (s.read() as Read.Loaded).state
        val req = Selector.Request(scope, loaded.version, listOf(id), emptyList())
        assertNotNull(Selector.fromStore(s, req))
        assertNull(Selector.fromStore(s, req.copy(scope = scope.copy(account = "b".repeat(64)))))
        assertNull(Selector.fromStore(s, req.copy(scope = scope.copy(space = UUID(0, 99)))))
        assertNotNull(s.putNote(loaded.version, note.value.copy(text = "Edited"), id))
        assertNull(Selector.fromStore(s, req))
        val edited = (s.read() as Read.Loaded).state
        assertTrue(s.pause(edited.version))
        val paused = (s.read() as Read.Loaded).state
        assertNull(Selector.fromStore(s, req.copy(version = paused.version)))
    }
}
