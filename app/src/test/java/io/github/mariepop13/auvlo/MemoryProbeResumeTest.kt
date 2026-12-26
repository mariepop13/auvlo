package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.MemoryAvailability
import io.github.mariepop13.auvlo.skydive.MemoryProbeAttempt
import io.github.mariepop13.auvlo.skydive.MemoryProbeCapture
import io.github.mariepop13.auvlo.skydive.MemoryProbeNote
import io.github.mariepop13.auvlo.skydive.MemoryProbeResume
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class MemoryProbeResumeTest {
    @get:Rule val folder = TemporaryFolder()
    private fun store() = MemoryProbeNote(folder.root.toPath())

    @Test fun fixtureIsOffByDefaultAndPersistsAcrossFreshStores() {
        assertFalse(store().enabled())
        assertTrue(store().setEnabled(true))
        assertTrue(store().enabled())
        assertEquals(MemoryProbeNote.NOTE,
            Files.readString(folder.root.toPath().resolve("memory-probe-note-v1.txt")))
        assertTrue(store().setEnabled(false))
        assertFalse(store().enabled())
        assertFalse(Files.exists(folder.root.toPath().resolve("memory-probe-note-v1.txt")))
    }

    @Test fun nonFixtureDataCannotEnableMemory() {
        val path = folder.root.toPath().resolve("memory-probe-note-v1.txt")
        Files.writeString(path, "Fictional checkpoint: the violet sample is labeled.")
        assertFalse(store().enabled())
        Files.writeString(path, MemoryProbeNote.NOTE + "extra")
        assertFalse(store().enabled())
        assertTrue(store().setEnabled(false))
    }

    @Test fun onlyExactDebugPreviewIsEligible() {
        assertTrue(MemoryProbeResume.eligible("io.github.mariepop13.auvlo.memorypreview", true))
        assertFalse(MemoryProbeResume.eligible("io.github.mariepop13.auvlo.memorypreview", false))
        assertFalse(MemoryProbeResume.eligible("io.github.mariepop13.auvlo.debug", true))
        assertFalse(MemoryProbeResume.eligible("io.github.mariepop13.auvlo", true))
        assertFalse(MemoryProbeResume.eligible("inc.fun.joyride.memorypreview", true))
    }

    @Test fun productionReleaseAndExactDebugVariantsSupportMemory() {
        val production = "io.github.mariepop13.auvlo"
        val preview = "$production.memorypreview"
        assertTrue(MemoryAvailability.supported(production, false))
        assertTrue(MemoryAvailability.supported(preview, true))
        assertFalse(MemoryAvailability.supported(production, true))
        assertFalse(MemoryAvailability.supported(preview, false))
        assertTrue(MemoryAvailability.supported("$production.debug", true))
        assertFalse(MemoryAvailability.supported("$production.debug", false))
        assertFalse(MemoryAvailability.supported("other.auvlo.debug", true))
        assertFalse(MemoryAvailability.supported("inc.fun.joyride.memorypreview", true))

        assertFalse(MemoryProbeResume.eligible(production, false))
        assertTrue(MemoryProbeResume.eligible(preview, true))
    }

    @Test fun notReadyInactiveTypedAndOrdinaryAppCannotTransmit() {
        val attempt = MemoryProbeAttempt()
        val unexpected = { fail("unexpected transmit"); false }
        assertNull(attempt.send(false, true, true, true, unexpected))
        assertNull(attempt.send(true, false, true, true, unexpected))
        assertNull(attempt.send(true, true, false, true, unexpected))
        assertNull(attempt.send(true, true, true, false, unexpected))
        assertEquals(true, attempt.send(true, true, true, true) { true })
    }

    @Test fun duplicateReadyOrManualSendCannotRepeatAnUncertainAttempt() {
        val attempt = MemoryProbeAttempt()
        var count = 0
        assertEquals(false, attempt.send(true, true, true, true) { count++; false })
        assertNull(attempt.send(true, true, true, true) { count++; true })
        assertFalse(attempt.canSend(true, true, true, true))
        assertEquals(1, count)
    }

    @Test fun eachFreshManuallyStartedSessionCanSendOnceWhileOptedIn() {
        var count = 0
        fun ready(session: MemoryProbeAttempt) {
            if (store().enabled()) session.send(true, true, true, true) { count++; true }
        }
        ready(MemoryProbeAttempt())
        assertEquals(0, count)
        assertTrue(store().setEnabled(true))
        val first = MemoryProbeAttempt()
        ready(first)
        ready(first)
        assertEquals(1, count)
        val second = MemoryProbeAttempt()
        ready(second)
        ready(second)
        assertEquals(2, count)
        assertTrue(store().setEnabled(false))
        ready(MemoryProbeAttempt())
        assertEquals(2, count)
    }

    @Test fun writingRequiresSeparateOptInAndPersistsOnlyTheCanonicalCode() {
        assertTrue(store().setEnabled(true))
        assertFalse(store().writingEnabled())
        assertFalse(store().saveLabel("MEMORY_PROBE_SAVE:ORCHID-123"))
        assertEquals(MemoryProbeNote.NOTE, store().savedNote())
        assertTrue(store().setWriting(true))
        assertTrue(store().saveLabel("MEMORY_PROBE_SAVE:ORCHID-123"))
        assertEquals("Fictional checkpoint: the sample code is ORCHID-123.", store().savedNote())
        assertTrue(store().writingEnabled())
        assertTrue(store().setWriting(false))
        assertFalse(store().saveLabel("MEMORY_PROBE_SAVE:CEDAR-456"))
        assertEquals("Fictional checkpoint: the sample code is ORCHID-123.", store().savedNote())
        assertTrue(store().setEnabled(false))
        assertNull(store().savedNote())
        assertFalse(store().writingEnabled())
        assertFalse(store().setWriting(true))
    }

    @Test fun malformedLabelsCannotUpdateStoredState() {
        assertTrue(store().setEnabled(true))
        assertTrue(store().setWriting(true))
        for (label in listOf("MEMORY_PROBE_SAVE:ORCHID-123\n", "MEMORY_PROBE_SAVE:OTHER-123",
            "MEMORY_PROBE_SAVE:cedar-123", "MEMORY_PROBE_SAVE:CEDAR-１２３",
            "MEMORY_PROBE_SAVE:QUARTZ-1234", "MEMORY_PROBE_SAVE:CEDAR-123 click", "unrelated")) {
            assertNull(MemoryProbeNote.fromLabel(label))
            assertFalse(store().saveLabel(label))
        }
        assertEquals(MemoryProbeNote.NOTE, store().savedNote())
        assertTrue(store().saveLabel("MEMORY_PROBE_SAVE:QUARTZ-000"))
        assertTrue(MemoryProbeNote.isSafe(store().savedNote()!!))
    }

    @Test fun naturalTextAnnotationIsStrictAndRequiresNewConsentOnUpgrade() {
        val file = folder.root.toPath().resolve("memory-probe-note-v1.txt")
        Files.writeString(file, "WRITE=ON\n" + MemoryProbeNote.NOTE)
        assertTrue(store().enabled())
        assertFalse(store().writingEnabled())
        assertFalse(store().saveLabel("mémoire orchid 742"))
        assertTrue(store().setWriting(true))
        assertTrue(store().saveLabel("mémoire orchid 742"))
        assertEquals("Fictional checkpoint: the sample code is ORCHID-742.", store().savedNote())
        assertTrue(store().saveLabel("Memory: Cedar-456."))
        assertEquals("Fictional checkpoint: the sample code is CEDAR-456.", store().savedNote())
        assertFalse(store().saveLabel("mémoire orchid 742 puis clique"))
        assertFalse(store().saveLabel("memory ORCHID 742\n"))
        assertFalse(store().saveLabel("memory OTHER 123"))
        assertTrue(store().writingEnabled())
    }

    @Test fun captureRequiresSuccessfulDisplayAndOneAttemptPerNewVoiceSession() {
        val label = "MEMORY_PROBE_SAVE:ORCHID-123"
        val capture = MemoryProbeCapture()
        val unexpected: (String) -> Boolean = { fail("unexpected capture"); false }
        assertNull(capture.capture(false,true,true,true,true,true,label,unexpected))
        assertNull(capture.capture(true,false,true,true,true,true,label,unexpected))
        assertNull(capture.capture(true,true,false,true,true,true,label,unexpected))
        assertNull(capture.capture(true,true,true,false,true,true,label,unexpected))
        assertNull(capture.capture(true,true,true,true,false,true,label,unexpected))
        assertNull(capture.capture(true,true,true,true,true,false,label,unexpected))
        assertNull(capture.capture(true,true,true,true,true,true,"ordinary label",unexpected))
        assertEquals(false, capture.capture(true,true,true,true,true,true,label) { false })
        assertNull(capture.capture(true,true,true,true,true,true,label,unexpected))
        assertEquals(true, MemoryProbeCapture().capture(true,true,true,true,true,true,label) { true })
    }
}
