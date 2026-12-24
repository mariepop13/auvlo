package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.*
import io.github.mariepop13.auvlo.skydive.TaskCard
import io.github.mariepop13.auvlo.skydive.MultiNoteContextSelector
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AuvieTaskManagementStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val account = "a".repeat(64)
    private val space = MultiNoteStore.GENERAL
    private val initial = TaskCard("Serre", "Plan dessiné", "Vérifier le budget")
    private fun store() = MultiNoteStore(temporary.root.toPath(), account, space)
    private fun state() = (store().read() as Read.Loaded).state
    private fun configure() {
        assertTrue(store().enable())
        assertTrue(store().setAutomaticMemory(state().version, true))
    }
    private fun mutate(candidate: AutomaticCandidate, version: Version = state().version,
        scopedAccount: String = account, scopedSpace: UUID = space, current: () -> Boolean = { true }) =
        store().applyAutomaticCandidate(scopedAccount, scopedSpace, version, candidate, current)
    private fun operation(action: TaskOperation, previous: TaskCard = initial,
        progress: String? = null, next: String? = null) = AutomaticCandidate.TaskMutation(previous, action, progress, next)
    private fun enableManagement() = assertTrue(store().setTaskManagementEnabled(state().version, true))
    private fun addTask(card: TaskCard = initial) =
        assertEquals(AutomaticStatus.SAVED, mutate(AutomaticCandidate.Task(card)).status)
    private fun reject(candidate: AutomaticCandidate, version: Version = state().version) =
        assertEquals(AutomaticStatus.REJECTED, mutate(candidate, version).status)
    private fun apply(candidate: AutomaticCandidate) =
        assertEquals(AutomaticStatus.SAVED, mutate(candidate).status)

    @Test fun manualSharingAndEditingHaveSeparateRevocablePermissions() {
        configure()
        val scope = MultiNoteContextSelector.Scope(account, space)
        fun selection() = requireNotNull(MultiNoteContextSelector.automaticSelection(store(), scope))
        val id = requireNotNull(store().putTask(state().version, Task(initial)))
        assertNotNull(store().putNote(state().version, Note("Private", "Manual note")))
        assertNull(selection().context)
        assertFalse(store().setManageManualTasks(state().version, true))
        assertTrue(store().setShareManualTasks(state().version, true))
        assertFalse(store().setManageManualTasks(state().version, true))
        enableManagement()
        val shared = selection()
        assertEquals(listOf(id), shared.request?.taskIds)
        assertTrue(requireNotNull(shared.context).notes.isEmpty())
        assertEquals(listOf(0), shared.readOnlyTaskIndices)
        reject(operation(TaskOperation.COMPLETE))
        assertTrue(store().setManageManualTasks(state().version, true))
        assertTrue(selection().readOnlyTaskIndices.isEmpty())
        reject(operation(TaskOperation.COMPLETE), shared.version)
        apply(operation(TaskOperation.UPDATE, progress = initial.progress + "; Budget prêt", next = "Acheter"))
        val entry = state().tasks.single()
        assertFalse(entry.automatic)
        assertEquals(id, entry.id)
        assertTrue(store().setShareManualTasks(state().version, false))
        assertNull(selection().context)
        assertFalse(state().manageManualTasks)
        assertTrue(store().setShareManualTasks(state().version, true))
        reject(operation(TaskOperation.COMPLETE, entry.value.card))
        assertTrue(store().setManageManualTasks(state().version, true))
        apply(operation(TaskOperation.COMPLETE, entry.value.card))
        assertNull(selection().context)
        apply(operation(TaskOperation.ARCHIVE, entry.value.card))
        assertTrue(state().tasks.single().value.archived)
        assertTrue(store().setTaskManagementEnabled(state().version, false))
        assertFalse(state().manageManualTasks)
        assertTrue(state().shareManualTasks)
        assertTrue(store().setAutomaticMemory(state().version, false))
        assertFalse(state().shareManualTasks)
    }

    @Test fun separateConsentDefaultsOffAndRevokesOnAutomaticOffClearDisable() {
        assertTrue(store().enable())
        assertFalse(store().setTaskManagementEnabled(state().version, true))
        assertTrue(store().setAutomaticMemory(state().version, true))
        addTask()
        assertFalse(state().taskManagementEnabled)
        reject(operation(TaskOperation.COMPLETE))
        enableManagement()
        assertTrue(state().taskManagementEnabled)
        assertTrue(store().pause(state().version))
        assertTrue(state().taskManagementEnabled)
        reject(operation(TaskOperation.COMPLETE))
        assertTrue(store().setTaskManagementEnabled(state().version, false))
        assertFalse(store().setTaskManagementEnabled(state().version, true))
        assertTrue(store().enable(state().version))
        enableManagement()
        assertTrue(store().setAutomaticMemory(state().version, false))
        assertFalse(state().taskManagementEnabled)
        assertTrue(store().setAutomaticMemory(state().version, true))
        enableManagement()
        assertTrue(store().clear(state().version))
        assertFalse(state().taskManagementEnabled)
        assertTrue(store().setAutomaticMemory(state().version, true))
        enableManagement()
        assertTrue(store().disable(state().version))
        assertFalse(state().taskManagementEnabled)
    }

    @Test fun updatePreservesExactPriorProgressGoalPinStatusAndProvenance() {
        configure()
        addTask()
        enableManagement()
        val entry = state().tasks.single()
        assertNotNull(store().putTask(state().version, entry.value.copy(pinned = true, status = Status.ACTIVE), entry.id))
        val before = state()
        reject(operation(TaskOperation.UPDATE, progress = "Plan effacé", next = "Mesurer"))
        reject(operation(TaskOperation.UPDATE, progress = "Plan dessiné;", next = "Mesurer"))
        reject(operation(TaskOperation.UPDATE, progress = initial.progress, next = initial.next))
        reject(operation(TaskOperation.UPDATE, progress = initial.progress + "; Mot de passe", next = "password: example"))
        reject(operation(TaskOperation.UPDATE, next = "Mesurer"))
        reject(operation(TaskOperation.COMPLETE, next = "Mesurer"))
        assertEquals(before, state())
        val updated = initial.copy(progress = initial.progress + "; Fenêtres mesurées", next = "Poser les cadres")
        val result = mutate(operation(TaskOperation.UPDATE, progress = updated.progress, next = updated.next))
        assertEquals(AutomaticStatus.SAVED, result.status)
        assertEquals(result.version, state().version)
        val after = state().tasks.single()
        assertEquals(entry.id, after.id)
        assertEquals(updated, after.value.card)
        assertEquals(Status.ACTIVE, after.value.status)
        assertTrue(after.value.pinned)
        assertTrue(after.automatic)
        reject(operation(TaskOperation.COMPLETE))
        apply(operation(TaskOperation.COMPLETE, updated))
        reject(operation(TaskOperation.ARCHIVE, updated))
        assertEquals(Status.DONE, state().tasks.single().value.status)
        assertFalse(state().tasks.single().value.archived)
    }

    @Test fun exactUniqueCurrentScopeAndLiveSessionAreRequired() {
        configure()
        addTask()
        enableManagement()
        val prior = state().version
        val complete = operation(TaskOperation.COMPLETE)
        assertEquals(AutomaticStatus.REJECTED, mutate(complete, scopedAccount = "b".repeat(64)).status)
        assertEquals(AutomaticStatus.REJECTED, mutate(complete, scopedSpace = UUID.randomUUID()).status)
        assertEquals(AutomaticStatus.REJECTED, mutate(complete, current = { false }).status)
        var checks = 0
        assertEquals(AutomaticStatus.REJECTED, mutate(complete, current = { ++checks == 1 }).status)
        reject(operation(TaskOperation.COMPLETE, initial.copy(goal = "serre")))
        val manualDuplicate = requireNotNull(store().putTask(state().version, Task(initial)))
        reject(complete)
        assertTrue(store().delete(state().version, manualDuplicate))
        reject(complete, prior)
        val automatic = state().tasks.single()
        assertNotNull(store().putTask(state().version, automatic.value.copy(card = initial.copy(next = "Édité par moi")), automatic.id))
        assertFalse(state().tasks.single().automatic)
        reject(operation(TaskOperation.COMPLETE, initial.copy(next = "Édité par moi")))
    }

    @Test fun archiveOnlyDoneUnpinnedAndCanBeReversedLocally() {
        configure()
        addTask()
        enableManagement()
        reject(operation(TaskOperation.ARCHIVE))
        apply(operation(TaskOperation.COMPLETE))
        reject(operation(TaskOperation.COMPLETE))
        apply(operation(TaskOperation.ARCHIVE))
        reject(operation(TaskOperation.ARCHIVE))
        val archived = state().tasks.single()
        assertTrue(archived.value.archived)
        assertEquals(initial, archived.value.card)
        assertNotNull(store().putTask(state().version, archived.value.copy(archived = false), archived.id))
        assertFalse(state().tasks.single().value.archived)
    }

    @Test fun explicitCombinedActionCompletesActiveTaskAndArchivesItAtomically() {
        configure()
        addTask()
        enableManagement()
        val active = state().tasks.single()
        assertNotNull(store().putTask(state().version, active.value.copy(status = Status.ACTIVE, pinned = true), active.id))
        reject(operation(TaskOperation.COMPLETE_ARCHIVE))
        val pinned = state().tasks.single()
        assertNotNull(store().putTask(state().version, pinned.value.copy(pinned = false), pinned.id))
        val before = state().version
        apply(operation(TaskOperation.COMPLETE_ARCHIVE))
        assertEquals(before.revision + 1, state().version.revision)
        val completed = state().tasks.single()
        assertEquals(Status.DONE, completed.value.status)
        assertTrue(completed.value.archived)
        assertEquals(initial, completed.value.card)
    }
}
