package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.*
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.Companion.GENERAL
import io.github.mariepop13.auvlo.skydive.TaskCard
import io.github.mariepop13.auvlo.skydive.TaskCardStore
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MultiNoteStoreTest {
    @get:Rule val root = TemporaryFolder()
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val card = TaskCard("Préparer la serre", "Plans dessinés", "Mesurer les fenêtres")
    private fun v2() = root.root.toPath().resolve("v2")
    private fun store(scope: String = a, space: UUID = GENERAL) = MultiNoteStore(v2(), scope, space)
    private fun state(s: MultiNoteStore = store()) = (s.read() as Read.Loaded).state

    @Test fun pausedLegacyMigratesOnceAndRemainsByteIntact() {
        val old = root.newFolder("legacy").toPath()
        val legacy = TaskCardStore(old, a)
        assertTrue(legacy.enable())
        assertTrue(legacy.edit(card))
        assertTrue(legacy.pause())
        val oldPath = old.resolve("auvlo-task-card-v1.txt")
        val bytes = Files.readAllBytes(oldPath)
        val s = store()
        assertFalse(store(b).migrateLegacy(old))
        assertFalse(store(space = UUID.randomUUID()).migrateLegacy(old))
        assertTrue(s.migrateLegacy(old))
        val loaded = state()
        assertEquals(Mode.PAUSED, loaded.mode)
        assertEquals(card, loaded.tasks.single().value.card)
        assertEquals(Recall(null, emptyList()), s.recall("serre"))
        assertTrue(store().migrateLegacy(old))
        assertEquals(loaded, state())
        assertTrue(s.clear(loaded.version))
        assertTrue(s.migrateLegacy(old))
        assertTrue(state().tasks.isEmpty())
        assertArrayEquals(bytes, Files.readAllBytes(oldPath))
    }

    @Test fun invalidV2BlocksFallbackAndUnwritableV2PreservesLegacy() {
        val old = root.newFolder("legacy").toPath()
        val legacy = TaskCardStore(old, a)
        assertTrue(legacy.enable())
        assertTrue(legacy.edit(card))
        val oldPath = old.resolve("auvlo-task-card-v1.txt")
        val bytes = Files.readAllBytes(oldPath)
        Files.writeString(v2(), "obstruction")
        assertFalse(store().migrateLegacy(old))
        assertArrayEquals(bytes, Files.readAllBytes(oldPath))
        Files.delete(v2())
        val dir = Files.createDirectories(v2().resolve(a))
        val path = dir.resolve("$GENERAL.json")
        Files.writeString(path, "{broken")
        assertEquals(Read.Invalid, store().read())
        assertFalse(store().migrateLegacy(old))
        assertFalse(store().enable())
        assertEquals("{broken", Files.readString(path))
        Files.delete(path)
        assertTrue(store().migrateLegacy(old))
    }

    @Test fun deterministicScopedRecallAndAccentInsensitiveSearch() {
        val s = store()
        assertTrue(s.enable())
        fun version() = state().version
        assertNotNull(s.putTask(version(), Task(card, Status.ACTIVE)))
        assertNull(s.putTask(version(), Task(card, Status.ACTIVE)))
        val note = s.putNote(version(), Note("Éclairage", "Le matin", listOf("serre")))!!
        assertNotNull(s.putNote(version(), Note("Éclairage d’essai", "Cyclique", archived = true)))
        assertNotNull(s.putNote(version(), Note("Toujours utile", "Carnet local", pinned = true)))
        assertEquals(listOf(note), s.searchNotes("ECLAIRAGE").map { it.id })
        assertEquals(2, s.searchNotes("eclairage", includeArchived = true).size)
        assertEquals(note, s.recall("éclairage").notes.first().id)
        assertEquals(card, s.recall("éclairage").task?.value?.card)
        assertEquals(Read.Missing, store(b).read())
        assertEquals(Read.Missing, store(space = UUID.randomUUID()).read())
        assertTrue(s.pause(version()))
        assertEquals(Recall(null, emptyList()), s.recall("éclairage"))
        assertEquals(listOf(note), s.searchNotes("éclairage").map { it.id })
    }

    @Test fun quotasAndInvalidInputDoNotChangePersistedState() {
        val s = store()
        assertTrue(s.enable())
        repeat(50) { i -> assertNotNull(s.putNote(state().version, Note("Note $i", "Contenu"))) }
        val before = state()
        assertNull(s.putNote(before.version, Note("Dépassement", "Contenu")))
        val id = before.notes.first().id
        assertNull(s.putNote(before.version, Note("Titre", "é".repeat(1025)), id))
        assertNull(s.putNote(before.version, Note("Titre", "texte\u202E inversé"), id))
        assertEquals(before, state())
        assertTrue(s.delete(before.version, id))
        assertNotNull(s.putNote(state().version, Note("Texte local", "Phrase un\nPhrase deux")))
    }

    @Test fun explicitPreviewEnableNeverSkipsWrongScopeLegacyOrRevivesClearedCard() {
        val old = root.newFolder("preview-legacy").toPath()
        val legacy = TaskCardStore(old, a)
        assertTrue(legacy.enable())
        assertTrue(legacy.edit(card))
        assertFalse(MultiNoteStore.enablePreview(store(b), old))
        assertTrue(MultiNoteStore.enablePreview(store(), old))
        assertEquals(card, state().tasks.single().value.card)
        assertTrue(store().disable(state().version))
        assertFalse(MultiNoteStore.enablePreview(store(), old))
        assertTrue(store().enable(state().version))
        assertTrue(state().tasks.isEmpty())
        assertEquals(card, legacy.state()?.card)
    }

    @Test fun taskSearchUsesAccentsAndKeepsArchivedEntriesOutByDefault() {
        val s = store()
        assertTrue(s.enable())
        val visible = s.putTask(state().version, Task(card))!!
        assertNotNull(s.putTask(state().version, Task(card, Status.DONE, archived = true)))
        assertEquals(listOf(visible), s.searchTasks("PREPARER").map { it.id })
        assertEquals(2, s.searchTasks("PREPARER", includeArchived = true).size)
    }

    @Test fun concurrentSameRevisionAndPriorEpochCannotOverwrite() {
        val s = store()
        assertTrue(s.enable())
        val first = state().version
        val pool = Executors.newFixedThreadPool(2)
        try {
            val calls = listOf("A", "B").map { title -> Callable {
                store().putNote(first, Note(title, "Contenu")) != null
            } }
            assertEquals(1, pool.invokeAll(calls).count { it.get() })
        } finally { pool.shutdownNow() }
        val beforeDisable = state().version
        assertTrue(s.disable(beforeDisable))
        assertTrue(s.enable(state().version))
        assertNull(s.putNote(first, Note("Ancien", "ABA")))
        assertNull(s.putNote(beforeDisable, Note("Ancien", "Périmé")))
        assertTrue(state().notes.isEmpty())
    }
}
