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
