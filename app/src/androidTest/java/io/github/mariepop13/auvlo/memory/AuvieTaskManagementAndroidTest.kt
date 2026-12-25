package io.github.mariepop13.auvlo.memory

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.*
import io.github.mariepop13.auvlo.skydive.TaskCard
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AuvieTaskManagementAndroidTest {
    @Test fun exactAuvieTaskUpdateAndArchiveRoundTripOnAndroid() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "auvie-task-management-fixture-")
        val account = "b".repeat(64)
        val space = MultiNoteStore.GENERAL
        val original = TaskCard("Préparer la serre", "Mesures prises", "Comparer les prix")
        try {
            fun store() = MultiNoteStore(directory, account, space)
            fun state() = (store().read() as Read.Loaded).state
            fun apply(candidate: AutomaticCandidate) =
                store().applyAutomaticCandidate(account, space, state().version, candidate) { true }
            assertTrue(store().enable())
            assertTrue(store().setAutomaticMemory(state().version, true))
            assertEquals(AutomaticStatus.SAVED, apply(AutomaticCandidate.Task(original)).status)
            assertEquals(AutomaticStatus.REJECTED,
                apply(AutomaticCandidate.TaskMutation(original, TaskOperation.COMPLETE_ARCHIVE)).status)
            assertTrue(store().setTaskManagementEnabled(state().version, true))
            val updated = original.copy(progress = "Mesures prises; Prix vérifiés", next = "Installer les cadres")
            assertEquals(AutomaticStatus.SAVED,
                apply(AutomaticCandidate.TaskMutation(original, TaskOperation.UPDATE, updated.progress, updated.next)).status)
            assertEquals(AutomaticStatus.REJECTED,
                apply(AutomaticCandidate.TaskMutation(original, TaskOperation.COMPLETE)).status)
            assertEquals(AutomaticStatus.SAVED,
                apply(AutomaticCandidate.TaskMutation(updated, TaskOperation.COMPLETE_ARCHIVE)).status)
            val stored = state().tasks.single()
            assertEquals(updated, stored.value.card)
            assertEquals(Status.DONE, stored.value.status)
            assertTrue(stored.value.archived)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
