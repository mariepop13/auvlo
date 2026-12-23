package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.MultiNoteContextSelector as Selector
import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.*
import io.github.mariepop13.auvlo.skydive.TaskCard
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutomaticMultiNoteStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val account = "a".repeat(64)
    private val scope = Selector.Scope(account, MultiNoteStore.GENERAL)
    private fun store() = MultiNoteStore(temporary.root.toPath(), account, scope.space)
    private fun state() = (store().read() as Read.Loaded).state
    private fun setup(on: Boolean = true) {
        assertTrue(store().enable())
        if (on) assertTrue(store().setAutomaticMemory(state().version, true))
    }
    private fun add(candidate: AutomaticCandidate, version: Version = state().version,
        current: () -> Boolean = { true }) =
        store().applyAutomaticCandidate(account, scope.space, version, candidate, current)

    @Test fun optInIsDurableAndPauseDisableAndClearRevokeEligibility() {
        setup(on = false)
        val note = AutomaticCandidate.Note("Tomates", "Le terrain est prêt.")
        assertFalse(state().automaticMemory)
        val oldShape = temporary.root.toPath().resolve(account).resolve("${scope.space}.json")
        assertFalse(java.nio.file.Files.readString(oldShape).contains("automaticMemory"))
        assertEquals(AutomaticStatus.REJECTED, add(note).status)
        assertNull(Selector.automaticSelection(store(), scope))
        assertTrue(store().setAutomaticMemory(state().version, true))
        assertNotNull(Selector.automaticSelection(store(), scope))
        assertEquals(AutomaticStatus.SAVED, add(note).status)
        val beforePause = state().version
        assertTrue(store().pause(beforePause))
        assertTrue(state().automaticMemory)
        assertNull(Selector.automaticSelection(store(), scope))
        assertEquals(AutomaticStatus.REJECTED, add(note).status)
        assertTrue(store().enable(state().version))
        assertEquals(AutomaticStatus.REJECTED, add(note, beforePause).status)
        assertTrue(store().clear(state().version))
        assertFalse(state().automaticMemory)
        assertTrue(state().notes.isEmpty())
        assertTrue(store().setAutomaticMemory(state().version, true))
        assertTrue(store().disable(state().version))
        assertTrue(store().enable(state().version))
        assertFalse(state().automaticMemory)
    }

    @Test fun captureNeverEditsExistingRecordsAndChecksScopeSessionAndVersion() {
        setup()
        val candidate = AutomaticCandidate.Note("Semis", "Les semis sont faits.")
        val pinned = requireNotNull(store().putNote(state().version,
            Note(candidate.title, candidate.text, listOf("garden"), pinned = true)))
        val before = state()
        assertEquals(AutomaticStatus.DUPLICATE, add(candidate).status)
        assertEquals(before, state())
        val fresh = AutomaticCandidate.Note("Serre", "Plan dessiné.")
        assertEquals(AutomaticStatus.REJECTED,
            store().applyAutomaticCandidate("b".repeat(64), scope.space, before.version, fresh) { true }.status)
        assertEquals(AutomaticStatus.REJECTED,
            store().applyAutomaticCandidate(account, UUID.randomUUID(), before.version, fresh) { true }.status)
        assertEquals(AutomaticStatus.REJECTED, add(fresh, current = { false }).status)
        var attempt = 0
        assertEquals(AutomaticStatus.REJECTED, add(fresh, current = { ++attempt == 1 }).status)
        assertEquals(before, state())
        val saved = add(fresh)
        assertEquals(AutomaticStatus.SAVED, saved.status)
        assertEquals(saved.version, state().version)
        assertEquals(AutomaticStatus.REJECTED, add(fresh, before.version).status)
        assertEquals(AutomaticStatus.DUPLICATE, add(fresh).status)
        assertEquals(pinned, state().notes.single { !it.automatic }.id)
        assertTrue(state().notes.single { !it.automatic }.value.pinned)
    }

    @Test fun onlyAuvieEntriesRecallAndSubstantiveEditsConvertThemToManual() {
        setup()
        assertNotNull(store().putNote(state().version, Note("Manuel", "Ne quitte pas le téléphone", pinned = true)))
        assertEquals(AutomaticStatus.SAVED, add(AutomaticCandidate.Note("Auvie", "Serre terminée.")).status)
        val auvie = state().notes.single { it.automatic }
        assertEquals(auvie.id, store().putNote(state().version, auvie.value.copy(pinned = true), auvie.id))
        val reviewed = requireNotNull(Selector.automaticSelection(store(), scope))
        assertEquals(listOf("Auvie"), reviewed.context!!.notes.map { it.title })
        assertTrue(Selector.withAutomaticCurrent(store(), scope, reviewed) { true })
        assertEquals(auvie.id, store().putNote(state().version, auvie.value.copy(archived = true), auvie.id))
        assertNull(Selector.automaticSelection(store(), scope)?.context)
        assertFalse(Selector.withAutomaticCurrent(store(), scope, reviewed) { error("stale enqueue") })
        assertEquals(auvie.id, store().putNote(state().version, auvie.value.copy(text = "Modifié par moi."), auvie.id))
        assertFalse(state().notes.single { it.id == auvie.id }.automatic)
        assertNull(Selector.automaticSelection(store(), scope)?.context)
    }

    @Test fun boundedRecallPrefersActiveAndPinnedAndCaptureRejectsSensitiveOrOversized() {
        setup()
        assertEquals(AutomaticStatus.REJECTED,
            add(AutomaticCandidate.Note("Compte", "password: example-only")).status)
        assertEquals(AutomaticStatus.REJECTED,
            add(AutomaticCandidate.Note("Grand", "é".repeat(161))).status)
        val optional = AutomaticCandidate.Task(TaskCard("Semis", "Plans prêts", "Comparer les graines"))
        val active = AutomaticCandidate.Task(TaskCard("Terrain", "Photos triées", "Mesurer la largeur"))
        assertEquals(AutomaticStatus.SAVED, add(optional).status)
        assertEquals(AutomaticStatus.SAVED, add(active).status)
        val original = state().tasks.single { it.value.card == active.card }
        assertEquals(original.id, store().putTask(state().version, original.value.copy(status = Status.ACTIVE), original.id))
        assertEquals(AutomaticStatus.SAVED, add(AutomaticCandidate.Note("À épingler", "Prêt.")).status)
        val pinned = state().notes.single()
        assertEquals(pinned.id, store().putNote(state().version, pinned.value.copy(pinned = true), pinned.id))
        for (i in 1..3) assertEquals(AutomaticStatus.SAVED, add(AutomaticCandidate.Note("Récent $i", "Prêt.")).status)
        val recalled = Selector.automaticSelection(store(), scope)!!.context!!
        assertEquals(listOf("Terrain", "Semis"), recalled.tasks.map { it.goal })
        assertEquals(listOf("À épingler", "Récent 3"), recalled.notes.map { it.title })
        assertTrue(recalled.serialized.toByteArray(Charsets.UTF_8).size <= Selector.MAX_PAYLOAD_BYTES)
        val currentTask = state().tasks.single { it.id == original.id }
        assertNotNull(store().putTask(state().version, currentTask.value.copy(status = Status.DONE), currentTask.id))
        assertEquals(listOf("Semis"), Selector.automaticSelection(store(), scope)!!.context!!.tasks.map { it.goal })
    }
}
