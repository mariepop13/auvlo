package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.MultiNoteContextSelector as Selector
import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.*
import io.github.mariepop13.auvlo.skydive.AutomaticMemoryBroker
import io.github.mariepop13.auvlo.skydive.AutomaticMemoryCapture
import io.github.mariepop13.auvlo.skydive.TaskCard
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MemoryStartTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = Selector.Scope("a".repeat(64), MultiNoteStore.GENERAL)
    private val store by lazy { MultiNoteStore(temporary.root.toPath(), scope.account, scope.space) }
    private fun state() = (store.read() as Read.Loaded).state
    private fun review() = MemoryStart.Automatic(scope, requireNotNull(Selector.automaticSelection(store, scope)))

    @Before fun setup() {
        assertTrue(store.enable())
        assertTrue(store.setAutomaticMemory(state().version, true))
        assertTrue(store.setTaskManagementEnabled(state().version, true))
    }

    @Test fun shortcutDefaultsToNoMemoryAndDoesNotGrantLibraryPermissions() {
        val before = state()
        assertEquals(Shortcut.WITHOUT_MEMORY, before.shortcut)
        assertTrue(store.setShortcut(before.version, Shortcut.MEMORY_ONLY))
        assertEquals(before.copy(version = state().version, shortcut = Shortcut.MEMORY_ONLY), state())
        assertFalse(store.setShortcut(before.version, Shortcut.MEMORY_AND_CONTROLS))
        assertNotNull(store.putNote(state().version, Note("Private", "Manual")))
        assertEquals(Shortcut.MEMORY_ONLY, state().shortcut)
        assertTrue(review().reviewed.context?.notes.isNullOrEmpty())
    }

    @Test fun changingShortcutInvalidatesPendingSessionAndDoesNotCrossAccounts() {
        assertTrue(store.setShortcut(state().version, Shortcut.MEMORY_AND_CONTROLS))
        val selection = review()
        assertEquals(Shortcut.MEMORY_AND_CONTROLS, state().shortcut)
        assertFalse(selection.matches(MultiNoteStore(temporary.root.toPath(), "b".repeat(64), scope.space)))
        assertTrue(store.setShortcut(state().version, Shortcut.MEMORY_ONLY))
        assertFalse(selection.matches(store))
        assertTrue(store.setShortcut(state().version, Shortcut.WITHOUT_MEMORY))
        assertTrue(state().automaticMemory)
    }

    @Test fun shortcutConsentCannotReturnAfterRevocationOrPause() {
        assertTrue(store.setShortcut(state().version, Shortcut.MEMORY_AND_CONTROLS))
        assertTrue(store.setAutomaticMemory(state().version, false))
        assertEquals(Shortcut.REVIEW, state().shortcut)
        assertFalse(store.setShortcut(state().version, Shortcut.MEMORY_ONLY))
        assertTrue(store.setAutomaticMemory(state().version, true))
        assertEquals(Shortcut.REVIEW, state().shortcut)
        assertTrue(store.setShortcut(state().version, Shortcut.MEMORY_ONLY))
        assertTrue(store.grantFullAccess(state().version))
        assertEquals(Shortcut.REVIEW, state().shortcut)
        assertTrue(store.setShortcut(state().version, Shortcut.MEMORY_AND_CONTROLS))
        assertTrue(store.pause(state().version))
        assertFalse(store.setShortcut(state().version, Shortcut.MEMORY_AND_CONTROLS))
        assertTrue(store.enable(state().version))
        assertEquals(Shortcut.REVIEW, state().shortcut)
    }

    @Test fun disablingLibraryLeavesNoAutomaticShortcutAndAllowsExplicitReset() {
        assertTrue(store.setShortcut(state().version, Shortcut.MEMORY_ONLY))
        assertTrue(store.disable(state().version))
        assertEquals(Shortcut.REVIEW, state().shortcut)
        assertFalse(store.setShortcut(state().version, Shortcut.MEMORY_AND_CONTROLS))
        assertTrue(store.setShortcut(state().version, Shortcut.WITHOUT_MEMORY))
        assertEquals(Mode.DISABLED, state().mode)
        assertEquals(Shortcut.WITHOUT_MEMORY, state().shortcut)
    }

    @Test fun onlyReviewedMemoryCanOfferSessionControls() {
        assertTrue(review().canRequestDeviceControls())
        assertFalse(MemoryStart.Suppress.canRequestDeviceControls())
        val sample = MemoryStart.Original(scope.account, null, "sample", false)
        assertFalse(sample.canRequestDeviceControls())
        val card = io.github.mariepop13.auvlo.skydive.TaskCardState(
            io.github.mariepop13.auvlo.skydive.TaskCardMode.ENABLED, null)
        assertTrue(sample.copy(card = card, sample = null).canRequestDeviceControls())
    }

    @Test fun fullAccessIsOneRevisionAndCustomRevocationInvalidatesReview() {
        assertTrue(store.setAutomaticMemory(state().version, false))
        val before = state()
        assertTrue(store.grantFullAccess(before.version))
        val after = state()
        assertEquals(before.copy(version = before.version.copy(revision = before.version.revision + 1),
            automaticMemory = true, shareManualTasks = true, taskManagementEnabled = true,
            manageManualTasks = true), after)
        assertTrue(after.fullAccess)
        val reviewed = review()
        assertTrue(store.setManageManualTasks(after.version, false))
        assertFalse(state().fullAccess)
        assertTrue(state().shareManualTasks && state().taskManagementEnabled)
        assertFalse(reviewed.matches(store))
        assertFalse(store.grantFullAccess(after.version))
        assertFalse(state().manageManualTasks)
    }

    @Test fun fullAccessRefusesPausedAndDisabledLibrariesAndKeepsLimits() {
        assertTrue(store.setExpandedAutomaticMemory(state().version, true))
        assertTrue(store.pause(state().version))
        val paused = state()
        assertFalse(store.grantFullAccess(paused.version))
        assertEquals(paused, state())
        assertTrue(store.enable(paused.version))
        assertTrue(store.grantFullAccess(state().version))
        assertTrue(state().expandedAutomaticMemory)
        assertTrue(store.disable(state().version))
        assertFalse(store.grantFullAccess(state().version))
        assertFalse(state().fullAccess)
    }

    @Test fun fullAccessKeepsManualNotesPrivateAndRestrictedTasksReadOnly() {
        val card = TaskCard("Garden", "Watered", "Read `plan`")
        assertNotNull(store.putNote(state().version, Note("Map", "West gate", pinned = true)))
        assertNotNull(store.putTask(state().version, Task(card, pinned = true)))
        assertTrue(store.grantFullAccess(state().version))
        val start = review()
        val context = requireNotNull(start.reviewed.context)
        assertTrue(context.notes.isEmpty())
        assertEquals("Garden", context.tasks.single().goal)
        assertFalse(start.canEdit(0))
        assertTrue(store.setShareManualTasks(state().version, false))
        assertFalse(state().manageManualTasks)
        assertNull(review().reviewed.context)
    }

    @Test fun enablingLibraryFromStartDoesNotGrantSharingOrEditing() {
        val local = MultiNoteStore(temporary.newFolder().toPath(), scope.account, scope.space)
        val legacy = temporary.newFolder().toPath()
        assertTrue(MultiNoteStore.enablePreview(local, legacy))
        fun checkPrivate() {
            val saved = (local.read() as Read.Loaded).state
            assertEquals(Mode.ENABLED, saved.mode)
            assertFalse(saved.automaticMemory || saved.expandedAutomaticMemory)
            assertFalse(saved.taskManagementEnabled || saved.shareManualTasks || saved.manageManualTasks)
            assertNull(Selector.automaticSelection(local, scope))
        }
        checkPrivate()
        assertTrue(local.disable((local.read() as Read.Loaded).state.version))
        assertTrue(local.enable((local.read() as Read.Loaded).state.version))
        checkPrivate()
    }

    @Test fun editLabelsFollowExactlyTheDeliveredOrderAndRevocationInvalidatesThePreview() {
        val seed = TaskCard("Garden", "Watered", "Plant seeds")
        assertEquals(AutomaticStatus.SAVED, store.applyAutomaticCandidate(scope.account, scope.space,
            state().version, AutomaticCandidate.Task(seed)) { true }.status)
        assertNotNull(store.putTask(state().version, Task(seed.copy(goal = "Balcony"), pinned = true)))
        assertTrue(store.setShareManualTasks(state().version, true))
        val start = review()
        assertTrue(start.matches(store))
        assertEquals(listOf("Balcony", "Garden"), start.reviewed.context!!.tasks.map { it.goal })
        assertFalse(start.canEdit(0))
        assertTrue(start.canEdit(1))
        assertFalse(start.canEdit(2))
        assertTrue(store.setManageManualTasks(state().version, true))
        assertFalse(start.matches(store))
        val expandedRights = review()
        assertTrue(expandedRights.canEdit(0))
        assertTrue(store.setTaskManagementEnabled(state().version, false))
        assertFalse(expandedRights.matches(store))
        assertFalse(review().canEdit(1))
        assertTrue(store.setShareManualTasks(state().version, false))
        assertEquals(listOf("Garden"), review().reviewed.context!!.tasks.map { it.goal })
    }

    @Test fun comparisonSymbolsAreEditableButFilteredCodeRemainsReadOnly() {
        val safe = TaskCard("Budget 100 $", "Prix vérifié", "Acheter l’article")
        val other = safe.copy(goal = "Café & thé", next = "Comparer les prix")
        assertNotNull(store.putTask(state().version, Task(other)))
        assertTrue(store.setShareManualTasks(state().version, true))
        assertTrue(store.setManageManualTasks(state().version, true))
        val id = requireNotNull(store.putTask(state().version, Task(safe)))
        for (card in listOf(safe.copy(goal = "Budget < 100 $"),
            safe.copy(progress = "Total > 50 $"), safe.copy(next = "Lire `prix`"))) {
            assertNotNull(store.putTask(state().version, Task(card), id))
            val start = review()
            val first = start.reviewed.context!!.tasks.first()
            assertEquals(card, TaskCard(first.goal, first.progress, first.next))
            val restricted = card.next.contains('`')
            assertEquals(restricted, 0 in start.reviewed.readOnlyTaskIndices)
            assertEquals(!restricted, start.canEdit(0))
            assertTrue(start.canEdit(1))
            assertTrue(start.matches(store))
        }
        assertNotNull(store.putTask(state().version, Task(safe), id))
        assertTrue(review().canEdit(0))
    }

    @Test fun referencesTargetTheRightBudgetAndExpireBetweenSessions() {
        val card = TaskCard("Budget < 100 $", "Total > 50 $", "Viser < 90 $")
        val other = card.copy(goal = "Budget 100 $")
        assertNotNull(store.putTask(state().version, Task(other)))
        val id = requireNotNull(store.putTask(state().version, Task(card)))
        assertTrue(store.setShareManualTasks(state().version, true))
        assertTrue(store.setManageManualTasks(state().version, true))
        fun session() = AutomaticMemoryCapture(AutomaticMemoryBroker.Request(scope, review().reviewed))
            .apply { acknowledge(true) }
        val old = session()
        val expired = requireNotNull(old.taskRefs.first())
        old.close()
        val live = session()
        val ref = requireNotNull(live.taskRefs.first())
        assertNotEquals(expired, ref)
        assertNotEquals(ref, live.taskRefs.last())
        fun send(kind: String, key: String, now: Long, extra: String = "") =
            live.capture("""AUVLO_MEMORY_V2 {"kind":"$kind","ref":"$key"$extra}""", true, now) { v, action ->
                store.applyAutomaticCandidate(scope.account, scope.space, v, action) { true }
            }
        assertFalse(send("task_complete", expired, 0))
        assertTrue(send("task_update", ref, 4001, ""","append":"Prix confirmé" """))
        assertTrue(send("task_complete", ref, 8002))
        assertTrue(send("task_archive", ref, 12003))
        val result = state().tasks.single { it.id == id }.value
        assertEquals(card.copy(progress = card.progress + "; Prix confirmé"), result.card)
        assertEquals(Status.DONE, result.status)
        assertTrue(result.archived)
        assertEquals(Task(other), state().tasks.single { it.id != id }.value)
    }

    @Test fun explicitReviewIsBoundToExactTextAndCannotSurviveAnEdit() {
        val id = requireNotNull(store.putNote(state().version, Note("Map", "West gate")))
        assertNull(review().reviewed.context)
        assertFalse(review().canEdit(0))
        val request = Selector.Request(scope, state().version, listOf(id), emptyList())
        val context = requireNotNull(Selector.fromStore(store, request))
        val start = MemoryStart.Manual(request, context)
        assertTrue(start.canRequestDeviceControls())
        assertTrue(start.matches(store))
        assertFalse(start.copy(reviewed = context.copy(serialized = "{}")).matches(store))
        assertNotNull(store.putNote(state().version, Note("Map", "East gate"), id))
        assertFalse(start.matches(store))
    }

    @Test fun changedScopePausedLibraryAndUnreviewedRightsCannotLaunchAutomaticMemory() {
        val start = review()
        assertFalse(start.copy(scope = scope.copy(account = "b".repeat(64))).matches(store))
        assertFalse(start.copy(reviewed = start.reviewed.copy(manageTasks = false)).matches(store))
        assertTrue(store.pause(state().version))
        assertFalse(start.matches(store))
        assertTrue(store.enable(state().version))
        assertFalse(start.matches(store))
    }
}
