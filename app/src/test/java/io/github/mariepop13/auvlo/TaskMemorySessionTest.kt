package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.TaskCardMode
import io.github.mariepop13.auvlo.skydive.TaskCardState
import io.github.mariepop13.auvlo.skydive.TaskCardStore
import io.github.mariepop13.auvlo.skydive.TaskMemoryAccess
import io.github.mariepop13.auvlo.skydive.TaskMemorySession
import org.junit.Assert.*
import org.junit.Test

class TaskMemorySessionTest {
    @Test fun deniedSessionsCannotUnlockEvenWithReceiptOrLegacyApproval() {
        for (memory in listOf(false, true)) {
            val gate = TaskMemorySession(memory, controlsRequested = true, controlsAllowed = false)
            assertFalse(gate.acknowledge(true))
            assertFalse(gate.canUnlock)
            assertFalse(gate.unlock())
            for (action in listOf("click", "drag", "type_text", "press_key", "scroll"))
                assertFalse(gate.mayDispatch(action))
            assertTrue(gate.mayDispatch("skydive_label"))
            assertTrue(gate.mayDispatch("skydive_ink"))
        }
    }

    @Test fun controlsRequireCurrentAccountAndExplicitApproval() {
        assertEquals(DeviceControls.ASK, DeviceControls.parse(null))
        assertEquals(DeviceControls.ASK, DeviceControls.parse("unknown"))
        for (mode in DeviceControls.entries) {
            assertFalse(mode.permits(true, "old", "new"))
            assertFalse(mode.permits(true, null, null))
            assertFalse(mode.permits(false, "a", "a"))
            assertEquals(mode != DeviceControls.NEVER, mode.permits(true, "a", "a"))
        }
    }

    private val text = "MEMORY_CARD_V1\nGoal: Plan a model train\nProgress: Chose the track\nNext: Compare layouts"
    @Test fun originalMemoryRequiresReviewAndAnEligibleVoiceStart() {
        assertTrue(TaskMemoryAccess.shouldReadOriginal(reviewed = true, voice = true,
            suppressed = false, requestedOtherMemory = false))
        assertFalse(TaskMemoryAccess.shouldReadOriginal(reviewed = false, voice = true,
            suppressed = false, requestedOtherMemory = false))
        assertFalse(TaskMemoryAccess.shouldReadOriginal(reviewed = true, voice = false,
            suppressed = false, requestedOtherMemory = false))
        assertFalse(TaskMemoryAccess.shouldReadOriginal(reviewed = true, voice = true,
            suppressed = true, requestedOtherMemory = false))
        assertFalse(TaskMemoryAccess.shouldReadOriginal(reviewed = true, voice = true,
            suppressed = false, requestedOtherMemory = true))
    }

    @Test fun startApprovalRequiresReceiptAndExpiresWithSession() {
        val session = TaskMemorySession(true, controlsRequested = true)
        assertFalse(session.unlock())
        assertFalse(session.mayDispatch("click"))
        assertTrue(session.acknowledge(true))
        assertTrue(session.unlock())
        assertTrue(session.mayDispatch("click"))
        assertFalse(session.acknowledge(true))
        val next = TaskMemorySession(true)
        assertFalse(next.acknowledge(true))
        assertFalse(next.mayDispatch("click"))
    }

    @Test fun failedReceiptConsumesStartApproval() {
        val session = TaskMemorySession(true, controlsRequested = true)
        assertFalse(session.acknowledge(false))
        assertFalse(session.unlock())
        assertFalse(session.acknowledge(true))
        assertFalse(session.mayDispatch("type_text"))
    }

    @Test fun receiptIsNotAnAuthorizationForActions() {
        val session = TaskMemorySession(true)
        assertFalse(session.mayDispatch("type_text"))
        assertFalse(session.mayDispatch("press_key"))
        assertFalse(session.mayDispatch("click"))
        assertTrue(session.mayDispatch("skydive_ink"))
        assertFalse(session.unlock())
        session.acknowledge(false)
        assertFalse(session.unlock())
        session.acknowledge(true)
        assertTrue(session.canUnlock)
        assertFalse(session.mayDispatch("click"))
        assertTrue(session.unlock())
        assertTrue(session.mayDispatch("click"))
        assertFalse(session.unlock())
        assertTrue(TaskMemorySession(false).mayDispatch("click"))
    }

    @Test fun capturesOnlyValidRenderedActiveStateAndRevocationBlocksLaterWrites() {
        val session = TaskMemorySession(true)
        val enabled = TaskCardState(TaskCardMode.ENABLED, null)
        val paused = enabled.copy(mode = TaskCardMode.PAUSED)
        var writes = 0
        val save: (String) -> Boolean = { writes++; true }
        assertNull(session.capture(text, false, enabled, 0, save))
        assertNull(session.capture(text, true, paused, 0, save))
        assertNull(session.capture("ordinary annotation", true, enabled, 0, save))
        assertNull(session.capture(text, true, enabled.copy(card = TaskCardStore.parseAnnotation(text)), 0, save))
        assertEquals(true, session.capture(text, true, enabled, 0, save))
        assertNull(session.capture(text, true, enabled, 1000, save))
        assertEquals(true, session.capture(text, true, enabled, 5001, save))
        session.revokeCapture()
        assertNull(session.capture(text, true, enabled, 15000, save))
        assertNull(TaskMemorySession(false).capture(text, true, enabled, 0, save))
        assertEquals(2, writes)
    }

    @Test fun writeAttemptsAreBoundedEvenIfStorageFails() {
        val session = TaskMemorySession(true)
        val enabled = TaskCardState(TaskCardMode.ENABLED, null)
        repeat(8) {
            assertEquals(false, session.capture(text, true, enabled, it * 6000L) { false })
        }
        assertNull(session.capture(text,true,enabled, 60000) { true })
    }
}
