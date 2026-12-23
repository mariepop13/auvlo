package io.github.mariepop13.auvlo.memory

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.*
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AutomaticMemoryManagementAndroidTest {
    @Test fun storeInitializesOnAndroidAndCoalescesEquivalentUnicodeWhitespace() {
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val directory = Files.createTempDirectory(testContext.cacheDir.toPath(), "memory-management-fixture-")
        val account = "a".repeat(64)
        val space = MultiNoteStore.GENERAL
        try {
            val store = MultiNoteStore(directory, account, space)
            fun state() = (store.read() as Read.Loaded).state
            assertTrue(store.enable())
            assertTrue(store.setAutomaticMemory(state().version, true))
            fun add(title: String, body: String) =
                store.applyAutomaticCandidate(account, space, state().version,
                    AutomaticCandidate.Note(title, body)) { true }
            assertEquals(AutomaticStatus.SAVED, add("Éclairage", "Prêt\u00A0à démarrer.").status)
            assertEquals(AutomaticStatus.DUPLICATE, add("E\u0301CLAIRAGE", "Prêt\nà démarrer.").status)
            assertEquals("Prêt\u00A0à démarrer.", state().notes.single().value.text)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
