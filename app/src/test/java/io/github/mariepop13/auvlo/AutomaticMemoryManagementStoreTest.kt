package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.*
import io.github.mariepop13.auvlo.skydive.TaskCard
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutomaticMemoryManagementStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val account = "b".repeat(64)
    private fun store() = MultiNoteStore(temporary.root.toPath(), account, MultiNoteStore.GENERAL)
    private fun state() = (store().read() as Read.Loaded).state
    private fun optIn() {
        assertTrue(store().enable())
        assertTrue(store().setAutomaticMemory(state().version, true))
    }
    private fun add(candidate: AutomaticCandidate) = store().applyAutomaticCandidate(
        account, MultiNoteStore.GENERAL, state().version, candidate
    ) { true }

    @Test fun expansionRequiresFreshConsentAndDoesNotOutliveOptOutOrErase() {
        assertTrue(store().enable())
        assertFalse(state().expandedAutomaticMemory)
        assertFalse(store().setExpandedAutomaticMemory(state().version, true))
        assertTrue(store().setAutomaticMemory(state().version, true))
        val base = state().version
        assertTrue(store().setExpandedAutomaticMemory(base, true))
        assertTrue(state().expandedAutomaticMemory)
        assertFalse(store().setExpandedAutomaticMemory(base, false))
        assertTrue(store().pause(state().version))
        assertTrue(state().expandedAutomaticMemory)
        assertTrue(store().enable(state().version))
        assertTrue(state().expandedAutomaticMemory)
        assertTrue(store().setAutomaticMemory(state().version, false))
        assertFalse(state().expandedAutomaticMemory)
        assertTrue(store().setAutomaticMemory(state().version, true))
        assertFalse(state().expandedAutomaticMemory)
        assertTrue(store().setExpandedAutomaticMemory(state().version, true))
        assertTrue(store().clear(state().version))
        assertFalse(state().expandedAutomaticMemory)
        assertTrue(store().setAutomaticMemory(state().version, true))
        assertTrue(store().setExpandedAutomaticMemory(state().version, true))
        assertTrue(store().disable(state().version))
        assertFalse(state().expandedAutomaticMemory)
    }

    @Test fun normalizedExactDuplicateOfArchivedNoteDoesNotResurrectIt() {
        optIn()
        assertEquals(AutomaticStatus.SAVED,
            add(AutomaticCandidate.Note("Éclairage", "Vérifier  l’inventaire")).status)
        val saved = state().notes.single()
        assertNotNull(store().putNote(state().version, saved.value.copy(archived = true), saved.id))
        val before = state()
        assertEquals(AutomaticStatus.DUPLICATE,
            add(AutomaticCandidate.Note("E\u0301CLAIRAGE", "Vérifier\nl’inventaire")).status)
        assertEquals(before, state())
        assertTrue(state().notes.single().value.archived)
    }

    @Test fun relatedNotesAreReviewOnlyAndArchiveRequiresTheirExactVersion() {
        optIn()
        assertEquals(AutomaticStatus.SAVED, add(AutomaticCandidate.Note("Semis", "Première version")).status)
        val older = state().notes.single()
        assertEquals(AutomaticStatus.SAVED, add(AutomaticCandidate.Note("SEMIS", "Autre détail")).status)
        val current = state().notes.single { it.id != older.id }
        assertNotNull(store().putNote(state().version, current.value.copy(pinned = true), current.id))
        assertNotNull(store().putNote(state().version, Note("Semis", "Note de Marie")))
        val proposal = MultiNoteStore.managementSuggestions(state()).single()
        assertEquals(older.id, proposal.id)
        assertEquals(ManagementReason.SIMILAR, proposal.reason)
        assertEquals("Première version", proposal.preview)
        assertEquals("Autre détail", proposal.relatedPreview)
        assertTrue(state().notes.none { it.value.archived })
        assertFalse(store().archiveSuggested(state().version, current.id))
        assertTrue(store().pause(state().version))
        assertFalse(store().archiveSuggested(proposal.version, proposal.id))
        val latest = MultiNoteStore.managementSuggestions(state()).single()
        assertTrue(store().archiveSuggested(latest.version, latest.id))
        assertEquals(3, state().notes.size)
        assertEquals(listOf(older.id), state().notes.filter { it.value.archived }.map { it.id })
        assertTrue(MultiNoteStore.managementSuggestions(state()).isEmpty())
        val archived = state().notes.single { it.id == older.id }
        assertNotNull(store().putNote(state().version, archived.value.copy(archived = false), archived.id))
        assertTrue(state().notes.none { it.value.archived })
    }

    @Test fun onlyCompletedUnpinnedAutomaticTasksAreProposedAndActiveIsProtected() {
        optIn()
        val first = TaskCard("Serre", "Plans faits", "Mesurer la largeur")
        val second = TaskCard("Semis", "Préparation", "Choisir les graines")
        assertEquals(AutomaticStatus.SAVED, add(AutomaticCandidate.Task(first)).status)
        assertEquals(AutomaticStatus.SAVED, add(AutomaticCandidate.Task(second)).status)
        val firstEntry = state().tasks.single { it.value.card == first }
        val secondEntry = state().tasks.single { it.value.card == second }
        assertNotNull(store().putTask(state().version, firstEntry.value.copy(status = Status.DONE), firstEntry.id))
        assertNotNull(store().putTask(state().version, secondEntry.value.copy(status = Status.ACTIVE), secondEntry.id))
        assertNotNull(store().putTask(state().version,
            Task(TaskCard("Manuel", "Préparé", "Tester"), Status.DONE)))
        val suggestion = MultiNoteStore.managementSuggestions(state()).single()
        assertEquals(firstEntry.id, suggestion.id)
        assertEquals(ManagementKind.TASK, suggestion.kind)
        assertEquals(ManagementReason.COMPLETED, suggestion.reason)
        assertEquals("Plans faits\nMesurer la largeur", suggestion.preview)
        assertFalse(store().archiveSuggested(state().version, secondEntry.id))
        assertTrue(store().archiveSuggested(suggestion.version, suggestion.id))
        assertTrue(state().tasks.single { it.id == firstEntry.id }.value.archived)
        assertEquals(Status.ACTIVE, state().tasks.single { it.id == secondEntry.id }.value.status)
    }
}
