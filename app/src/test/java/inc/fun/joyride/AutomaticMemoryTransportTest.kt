package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.*
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AutomaticMemoryTransportTest {
    private val version = MultiNoteStore.Version(UUID.randomUUID(), 1)
    private val scope = MultiNoteContextSelector.Scope("test", MultiNoteStore.GENERAL)
    private val note = """JOY_MEMORY_V2 {"kind":"note","title":"Synthetic","text":"The checklist has three items."}"""

    @Test fun onlyExpandedAutomaticConsentRaisesCaptureAttemptCapFromFourToTwelve() {
        for (expanded in listOf(false, true)) {
            val plan = MultiNoteContextSelector.AutomaticSelection(version, null, null, expanded)
            val gate = AutomaticMemoryCapture(AutomaticMemoryBroker.Request(scope, plan))
            gate.acknowledge(true)
            var saves = 0
            repeat(13) { index ->
                gate.capture(note.replace("three", index.toString()), true, index * 4_001L) { current, _ ->
                    saves++
                    MultiNoteStore.AutomaticSave(MultiNoteStore.AutomaticStatus.SAVED, current.copy(revision = current.revision + 1))
                }
            }
            assertEquals(if (expanded) 12 else 4, saves)
        }
    }

    @Test fun automaticSuccessIsQuietButFailuresAndManualFeedbackStayVisible() {
        assertFalse(showMemoryStartupReceipt(automatic = true, received = true))
        assertTrue(showMemoryStartupReceipt(automatic = true, received = false))
        assertTrue(showMemoryStartupReceipt(automatic = false, received = true))
        assertTrue(showMemoryStartupReceipt(automatic = false, received = false))
    }

    @Test fun launchProfilesRequireOnlyApplicableMemoryLock() {
        for (legacy in listOf(false, true)) {
            assertEquals(legacy, automaticMemoryControlsLocked(false, false, false, legacy))
            assertTrue(automaticMemoryControlsLocked(true, false, false, legacy))
            assertTrue(automaticMemoryControlsLocked(false, true, false, legacy))
            assertFalse(automaticMemoryControlsLocked(false, false, true, legacy))
        }
    }

    private fun textInk(text: String) = JSONObject().put("text", text)
        .put("xy", JSONArray().put(5).put(8)).put("size", 24)

    @Test fun labelAndInkShareGateAndNeverFallThroughToDrawing() {
        val reviewed = MultiNoteContextSelector.AutomaticSelection(version, null, null)
        val gate = AutomaticMemoryCapture(AutomaticMemoryBroker.Request(scope, reviewed))
        var writes = 0
        fun route(method: String, params: JSONObject, now: Long, current: Boolean = true) =
            routeAutomaticMemoryAnnotation(method, params, 10, 10) { text ->
                gate.capture(text, current, now) { _, _ ->
                    writes++
                    MultiNoteStore.AutomaticSave(MultiNoteStore.AutomaticStatus.SAVED, version.copy(revision = 2))
                }
            }
        assertEquals(false, route("skydive_ink", textInk(note), 0)) // missing scoped receipt
        gate.acknowledge(true)
        assertEquals(false, route("skydive_ink", textInk(note), 1, false))
        assertEquals(true, route("skydive_ink", textInk(note), 2))
        assertEquals(false, route("skydive_label", JSONObject().put("text", note), 4003))
        assertEquals(true, route("skydive_label", JSONObject().put("text", note.replace("three", "four")), 8004))
        assertEquals(false, route("skydive_ink", textInk(" JOY_MEMORY_V2 malformed"), 12005))
        assertEquals(2, writes)
    }

    @Test fun ordinaryMarkersClearAndPenKeepTheirBehaviorAndInvalidInkCannotSave() {
        fun route(method: String, params: JSONObject) =
            routeAutomaticMemoryAnnotation(method, params, 10, 10) { error("not eligible for capture") }
        assertNull(route("skydive_label", JSONObject().put("text", "Ordinary caption")))
        assertNull(route("skydive_ink", textInk("Ordinary caption")))
        assertNull(route("skydive_ink", JSONObject().put("clear", true)))
        assertNull(route("skydive_ink", JSONObject().put("xy", JSONArray().put(1).put(1).put(2).put(2))))
        assertNull(route("type_text", JSONObject().put("text", note)))
        assertEquals(false, route("skydive_ink", textInk(note).put("clear", true)))
        assertEquals(false, route("skydive_ink", textInk(note).put("xy", JSONArray().put(5).put(10))))
        assertEquals(false, route("skydive_ink", textInk(note).put("xy", JSONArray().put(5.5).put(8))))
        assertEquals(false, route("skydive_ink", textInk(note).put("size", 0)))
    }

    @Test fun strictAnnotationRejectsDuplicatesSecretsAndOversize() {
        assertNotNull(AutomaticMemoryAnnotation.parse(note))
        assertNull(AutomaticMemoryAnnotation.parse(note.replace("\"title\":", "\"title\":\"Other\",\"title\":")))
        assertNull(AutomaticMemoryAnnotation.parse(note.replace("three items.", "a password.")))
        assertNull(AutomaticMemoryAnnotation.parse(note.replace("three items.", "https://example.test")))
        assertNull(AutomaticMemoryAnnotation.parse(note.replace("three items.", "x".repeat(800))))
        assertNull(AutomaticMemoryAnnotation.parse(note + " trailing"))
        assertNull(AutomaticMemoryAnnotation.parse(note.replace("\"kind\":", "\"execute\":\"yes\",\"kind\":")))
    }

    @Test fun liveStartupReceiptAndCurrentGenerationRequiredNoRetryAfterStop() {
        val reviewed = MultiNoteContextSelector.AutomaticSelection(version, null, null)
        val gate = AutomaticMemoryCapture(AutomaticMemoryBroker.Request(scope, reviewed))
        assertFalse(gate.capture(note, true, 0) { _, _ -> error("not yet acknowledged") })
        gate.acknowledge(true)
        assertFalse(gate.capture(note, false, 0) { _, _ -> error("old generation") })
        val next = version.copy(revision = 2)
        assertTrue(gate.capture(note, true, 0) { current, _ ->
            assertEquals(version, current)
            MultiNoteStore.AutomaticSave(MultiNoteStore.AutomaticStatus.SAVED, next)
        })
        assertEquals(next, gate.version)
        assertFalse(gate.capture(note, true, 4_001) { _, _ -> error("exact duplicate") })
        assertFalse(gate.capture(note.replace("three", "four"), true, 8_002) { current, _ ->
            assertEquals(next, current)
            MultiNoteStore.AutomaticSave(MultiNoteStore.AutomaticStatus.REJECTED, null)
        })
        gate.close()
        gate.acknowledge(true)
        assertFalse(gate.capture(note, true, 50_000) { _, _ -> error("after stop") })
    }
}
