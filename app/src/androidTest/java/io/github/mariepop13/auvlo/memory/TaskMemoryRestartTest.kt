package io.github.mariepop13.auvlo.memory

import androidx.test.platform.app.InstrumentationRegistry
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Change
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.HistoryItem
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Result
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Status
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Task
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.Update
import io.github.mariepop13.auvlo.memory.TaskMemoryPrototype.VirtualFile
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

/** Run the two methods as separate instrumentation invocations with the same fresh run token. */
class TaskMemoryRestartTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun directory(): java.nio.file.Path {
        val requestedToken = InstrumentationRegistry.getArguments().getString("memoryFixtureRun")
        assumeTrue("Run this fixture explicitly with memoryFixtureRun", requestedToken != null)
        val token = checkNotNull(requestedToken)
        check(context.packageName == "io.github.mariepop13.auvlo.debug") { "Requires Auvlo Dev" }
        require(Regex("[a-z0-9]{12,32}").matches(token))
        return context.noBackupFilesDir.toPath().resolve("task-memory-restart-fixtures").resolve(token)
    }

    @Test fun seedFixtureInFirstInvocation() {
        val directory = directory()
        Files.createDirectories(directory.parent)
        Files.createDirectory(directory)
        directory.resolve("first-pid.txt").toFile().writeText(android.os.Process.myPid().toString())
        val memory = TaskMemoryPrototype(directory, "fixture_a")
        memory.configure(true)
        val base = memory.snapshot()!!.version
        assertEquals(Result.SAVED, memory.update(Update(base, "seed",
            Change(listOf(Task("task", Status.ACTIVE))),
            Change(listOf(VirtualFile("note", "task", "Synthetic note"))),
            Change(listOf(HistoryItem("entry", "note", "The violet sample is ready"))))))
    }

    @Test fun verifyFixtureInSecondInvocation() {
        val directory = directory()
        assertTrue("Run the seed method first", Files.isRegularFile(directory.resolve("fixture_a.json")))
        val firstPid = directory.resolve("first-pid.txt").toFile().readText().toInt()
        assertNotEquals("Expected a different Android process", firstPid, android.os.Process.myPid())
        val memory = TaskMemoryPrototype(directory, "fixture_a")
        val snapshot = checkNotNull(memory.snapshot())
        assertEquals(1L, snapshot.version.revision)
        assertEquals("task", snapshot.tasks.single().id)
        assertEquals("note", snapshot.files.single().id)
        assertFalse(snapshot.toString().contains("violet"))
        assertEquals("The violet sample is ready",
            memory.history(snapshot.version, "note", 0, 1)!!.single().body)
        val other = TaskMemoryPrototype(directory, "fixture_b")
        assertNull(other.snapshot())
        assertNull(other.history(snapshot.version, "note", 0, 1))

        memory.configure(false)
        assertNull(TaskMemoryPrototype(directory, "fixture_a").snapshot())
        assertNull(memory.history(snapshot.version, "note", 0, 1))
        memory.configure(true)
        val resumed = memory.snapshot()!!
        assertNotEquals(snapshot.version, resumed.version)
        assertEquals("The violet sample is ready",
            memory.history(resumed.version, "note", 0, 1)!!.single().body)
        memory.clear()
        assertTrue(TaskMemoryPrototype(directory, "fixture_a").snapshot()!!.tasks.isEmpty())
        assertNull(memory.history(resumed.version, "note", 0, 1))
        // This test never launches an Activity, binds a service or invokes any action.
        Files.delete(directory.resolve("fixture_a.json"))
        Files.delete(directory.resolve("first-pid.txt"))
        Files.delete(directory)
    }
}
