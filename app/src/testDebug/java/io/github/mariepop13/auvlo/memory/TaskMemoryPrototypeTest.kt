package io.github.mariepop13.auvlo.memory

import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Change
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.HistoryItem
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Result
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Status
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Task
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Update
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Version
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.VirtualFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class TaskMemoryPrototypeTest {
    @get:Rule val folder = TemporaryFolder()
    private fun store(slot: String = "fixture_a") = TaskMemoryPrototype(folder.root.toPath(), slot)
    private fun seed(base: Version) = Update(base, "u1",
        Change(listOf(Task("t1", Status.ACTIVE))), Change(listOf(VirtualFile("f1", "t1", "Fixture note"))),
        Change(listOf(HistoryItem("i1", "f1", "Blue sample is ready"))))

    @Test fun freshStoreRecoversMetadataAndFetchesBodyOnlyInHistory() {
        store().configure(true)
        val old = store().snapshot()!!.version
        assertEquals(Result.SAVED, store().update(seed(old)))
        val fresh = store()
        val snapshot = fresh.snapshot()!!
        assertEquals(1L, snapshot.version.revision)
        assertEquals(listOf(Task("t1", Status.ACTIVE)), snapshot.tasks)
        assertEquals(listOf(VirtualFile("f1", "t1", "Fixture note")), snapshot.files)
        assertFalse(snapshot.toString().contains("Blue sample"))
        assertEquals("Blue sample is ready", fresh.history(snapshot.version, "f1", 0, 1)!!.single().body)
        assertTrue(fresh.history(snapshot.version, "f1", 1, 1)!!.isEmpty())
        assertNull(fresh.history(old, "f1", 0, 1))
        assertNull(fresh.history(snapshot.version, "f1", 0, 20))
    }

    @Test fun staleConflictingAndDanglingChangesDoNotRewrite() {
        store().configure(true)
        val first = seed(store().snapshot()!!.version)
        assertEquals(Result.SAVED, store().update(first))
        val path = folder.root.toPath().resolve("fixture_a.json")
        val saved = Files.readAllBytes(path)
        assertEquals(Result.REPEATED, store().update(first))
        assertEquals(Result.REJECTED, store().update(first.copy(items = Change())))
        assertEquals(Result.REJECTED, store().update(first.copy(id = "u2")))
        val current = store().snapshot()!!.version
        assertEquals(Result.REJECTED, store().update(Update(current, "u2", tasks = Change(delete = listOf("t1")))))
        assertArrayEquals(saved, Files.readAllBytes(path))
        assertEquals(Result.SAVED, store().update(Update(current, "u2", Change(delete = listOf("t1")),
            Change(delete = listOf("f1")), Change(delete = listOf("i1")))))
        assertTrue(store().snapshot()!!.tasks.isEmpty())
    }

    @Test fun accountIsolationPauseResumeAndClearInvalidateOldEpoch() {
        assertNull(store().snapshot())
        store().configure(true)
        val old = seed(store().snapshot()!!.version)
        assertEquals(Result.SAVED, store().update(old))
        val previous = store().snapshot()!!.version
        store("fixture_b").configure(true)
        assertNull(store("fixture_b").history(previous, "f1", 0, 1))
        assertEquals(Result.REJECTED, store("fixture_b").update(old))
        store().configure(false)
        assertNull(store().snapshot())
        assertNull(store().history(previous, "f1", 0, 1))
        store().configure(true)
        assertEquals(1, store().snapshot()!!.tasks.size)
        assertEquals(Result.REJECTED, store().update(old))
        store().clear()
        assertTrue(store().snapshot()!!.tasks.isEmpty())
        assertEquals(Result.REJECTED, store().update(old))
    }

    @Test fun changedRevisionRequiresRestartFromPageZero() {
        val memory = store()
        memory.configure(true)
        val first = seed(memory.snapshot()!!.version)
        assertEquals(Result.SAVED, memory.update(first.copy(items = Change(listOf(
            HistoryItem("i1", "f1", "First before update"),
            HistoryItem("i2", "f1", "Second before update")
        )))))
        val a = memory.snapshot()!!.version
        assertEquals("First before update", memory.history(a, "f1", 0, 1)!!.single().body)
        assertEquals(Result.SAVED, memory.update(Update(a, "u2", items = Change(listOf(
            HistoryItem("i1", "f1", "First after update"),
            HistoryItem("i2", "f1", "Second after update")
        )))))
        val fresh = store()
        assertNull(fresh.history(a, "f1", 1, 1))
        val b = fresh.snapshot()!!.version
        assertNotEquals(a, b)
        assertEquals("First after update", fresh.history(b, "f1", 0, 1)!!.single().body)
        assertEquals("Second after update", fresh.history(b, "f1", 1, 1)!!.single().body)
        assertTrue(fresh.history(b, "f1", 2, 1)!!.isEmpty())
    }

    @Test fun invalidArchiveIsNotReadOrOverwrittenByUpdates() {
        store().configure(true)
        val update = seed(store().snapshot()!!.version)
        val path = folder.root.toPath().resolve("fixture_a.json")
        val bogus = ByteArray(33_000)
        Files.write(path, bogus)
        assertNull(store().snapshot())
        assertEquals(Result.REJECTED, store().update(update))
        assertArrayEquals(bogus, Files.readAllBytes(path))
    }
}
