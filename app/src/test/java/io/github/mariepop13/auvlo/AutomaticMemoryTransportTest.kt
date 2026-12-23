package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.*
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AutomaticMemoryTransportTest {
    private val version = MultiNoteStore.Version(UUID.randomUUID(), 1)
    private val scope = MultiNoteContextSelector.Scope("test", MultiNoteStore.GENERAL)
    private val note = """AUVLO_MEMORY_V2 {"kind":"note","title":"Synthetic","text":"The checklist has three items."}"""

    private fun taskMarker(kind: String, goal: String, progress: String, next: String,
                           replacement: Pair<String, String>? = null): String {
        val data = JSONObject().put("kind", kind).put("goal", goal)
            .put("oldprogress", progress).put("oldnext", next)
        if (replacement != null) data.put("progress", replacement.first).put("next", replacement.second)
        return AutomaticMemoryAnnotation.PREFIX + data.toString()
    }

    @Test fun comparisonSymbolsAreAllowedOnlyInPreviouslyStoredText() {
        val safe = TaskCard("Budget 100 $", "Déjà payé", "Lire le reçu")
        for (card in listOf(safe, safe.copy(goal = "Budget < 100 $"),
            safe.copy(progress = "Total > 50 $"), safe.copy(next = "Lire `prix`"),
            safe.copy(goal = "Check password"))) {
            val marker = taskMarker("task_complete", card.goal, card.progress, card.next)
            assertEquals(card == safe, AutomaticMemoryAnnotation.parse(marker) != null)
            assertEquals(card.goal != "Check password" && !card.next.contains('`'), AutomaticMemoryAnnotation.canReference(card))
        }
    }

    @Test fun referenceUpdatesRejectUnsafeOrRepeatedInput() {
        val context = MultiNoteContextSelector.Context(version, emptyList(),
            listOf(MultiNoteContextSelector.TaskExcerpt("Seed", "Started", "Review")), "{}")
        val capture = AutomaticMemoryCapture(AutomaticMemoryBroker.Request(scope,
            MultiNoteContextSelector.AutomaticSelection(version, null, context, expanded = true, manageTasks = true)))
        capture.acknowledge(true)
        val ref = requireNotNull(capture.taskRefs.single())
        val marker = """AUVLO_MEMORY_V2 {"kind":"task_update","ref":"$ref","append":"Checked"}"""
        fun rejected(label: String, time: Long) = assertFalse(capture.capture(label, true, time) { _, _ -> error("unexpected save") })
        rejected(marker.replace("Checked", "<code>"), 0)
        rejected(marker.replace("Checked", "password"), 4000)
        rejected(taskMarker("task_complete", "Seed", "Started", "Review"), 8000)
        val rejectedStep = marker.dropLast(1) + ""","next":"Too long for this card"}"""
        assertFalse(capture.capture(rejectedStep, true, 12000) { _, _ ->
            MultiNoteStore.AutomaticSave(MultiNoteStore.AutomaticStatus.REJECTED, null)
        })
        assertTrue(capture.capture(marker, true, 16000) { v, _ ->
            MultiNoteStore.AutomaticSave(MultiNoteStore.AutomaticStatus.SAVED, v.copy(revision = v.revision + 1))
        })
        rejected(marker, 20000)
    }

    @Test fun readOnlyManualTaskDoesNotReachWriteback() {
        val context = MultiNoteContextSelector.Context(version, emptyList(),
            listOf(MultiNoteContextSelector.TaskExcerpt("Seed", "Started", "Review")), "{}")
        val capture = AutomaticMemoryCapture(AutomaticMemoryBroker.Request(scope,
            MultiNoteContextSelector.AutomaticSelection(version, null, context,
                manageTasks = true, readOnlyTaskIndices = listOf(0))))
        capture.acknowledge(true)
        assertEquals(listOf<String?>(null), capture.taskRefs)
        val marker = taskMarker("task_complete", "Seed", "Started", "Review")
        assertFalse(capture.capture(marker, true, 0) { _, _ -> error("read-only task") })
    }

    @Test fun mutationTargetsOnlyExactRecalledOrNewlySavedTaskAndTracksUpdates() {
        val context = MultiNoteContextSelector.Context(version, emptyList(),
            listOf(MultiNoteContextSelector.TaskExcerpt("Seed", "Started", "Review")), "{}")
        fun gate(manage: Boolean) = AutomaticMemoryCapture(AutomaticMemoryBroker.Request(scope,
            MultiNoteContextSelector.AutomaticSelection(version, null, context, expanded = true, manageTasks = manage)))
        val allowed = gate(true)
        val ref = requireNotNull(allowed.taskRefs.single())
        val update = """AUVLO_MEMORY_V2 {"kind":"task_update","ref":"$ref","append":"Checked","next":"Publish"}"""
        val denied = gate(false).apply { acknowledge(true) }
        assertFalse(denied.capture(update, true, 0) { _, _ -> error("no opt-in") })
        assertFalse(allowed.capture(update, true, 0) { _, _ -> error("no receipt") })
        allowed.acknowledge(true)
        var saves = 0
        val save: (MultiNoteStore.Version, MultiNoteStore.AutomaticCandidate) -> MultiNoteStore.AutomaticSave = { before, _ ->
            saves++
            MultiNoteStore.AutomaticSave(MultiNoteStore.AutomaticStatus.SAVED, before.copy(revision = before.revision + 1))
        }
        assertFalse(allowed.capture(update, false, 1, save = save))
        assertFalse(allowed.capture(taskMarker("task_complete", "Unknown", "Started", "Review"), true, 2, save = save))
        assertTrue(allowed.capture(update, true, 4004, save = save))
        assertFalse(allowed.capture(taskMarker("task_complete", "Seed", "Started", "Review"), true, 8006, save = save))
        assertTrue(allowed.capture("""AUVLO_MEMORY_V2 {"kind":"task_complete_archive","ref":"$ref"}""", true, 12008, save = save))
        assertFalse(allowed.capture(taskMarker("task_archive", "Seed", "Started; Checked", "Publish"), true, 16010, save = save))
        val newTask = """AUVLO_MEMORY_V2 {"kind":"task","goal":"Another","progress":"Started","next":"Review"}"""
        assertTrue(allowed.capture(newTask, true, 20012, save = save))
        assertFalse(allowed.capture(taskMarker("task_archive", "Another", "Started", "Review"), true, 24014, save = save))
        assertTrue(allowed.capture(taskMarker("task_complete", "Another", "Started", "Review"), true, 28016, save = save))
        assertTrue(allowed.capture(taskMarker("task_archive", "Another", "Started", "Review"), true, 32018, save = save))
        assertFalse(allowed.capture(update, true, 36019, save = save))
        assertEquals(5, saves)
        assertNull(AutomaticMemoryAnnotation.parse(taskMarker("task_complete", "Seed", "Started", "Review", "invalid" to "invalid")))
        assertNull(AutomaticMemoryAnnotation.parse(taskMarker("task_update", "Seed", "Started", "Review")))
    }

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
        assertEquals(false, route("skydive_ink", textInk(" AUVLO_MEMORY_V2 malformed"), 12005))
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
