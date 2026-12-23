package io.github.mariepop13.auvlo.memory

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AuvloVoiceAppendLoopbackTest {
    @Test fun exactReceiptCompletesOnce() = checkReceipt(true)
    @Test fun mismatchedReceiptNeverReplays() = checkReceipt(false)

    private fun checkReceipt(matches: Boolean): Unit = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            withContext(worker) {
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                fun asset(name: String) = context.assets.open("skydive/$name")
                    .bufferedReader().use { it.readText() }
                val code = listOf("commands", "android", "session", "peer")
                    .joinToString("\n") { name ->
                        asset("$name.mjs").lineSequence()
                            .filterNot { it.startsWith("import ") }
                            .joinToString("\n") { it.removePrefix("export ") }
                    }
                val engine = QuickJs.create(worker)
                val sent = mutableListOf<JSONObject>()
                val failures = mutableListOf<Boolean>()
                var current = ""
                var ready = 0
                try {
                    engine.function("randomUUID") { UUID.randomUUID().toString() }
                    engine.function("utf8Size") { (it[0] as String).toByteArray().size }
                    engine.function("takeMessage") { current }
                    engine.function("activate") { ready++; Unit }
                    engine.function("endCall") { failures.add(it[0] == true); Unit }
                    engine.function("sendMessage") { sent.add(JSONObject(it[0] as String)); Unit }
                    engine.function("alarm") { Unit }
                    engine.function("cancelAlarm") { Unit }
                    engine.function("dispatch") { error("Unexpected device dispatch") }
                    engine.evaluate<Unit>("const timing = " + asset("timing.json") + ";\n" + code +
                        "\nlet acceptedCount = 0, rejectedCount = 0; void 0;")
                    suspend fun post(type: String, value: Any) {
                        current = JSONObject().put("type", type).put("value", value).toString()
                        engine.evaluate<Unit>("pump(); void 0;")
                    }
                    post("start", JSONObject().put("id", "fixture").put("task", "").put("ink", false))
                    assertEquals(0, ready)
                    assertEquals(0, sent.size)
                    post("event", JSONObject().put("type", "session.created")
                        .put("session", JSONObject().put("id", "fixture")).toString())
                    assertEquals(1, ready)
                    assertEquals(0, sent.size)
                    val note = "Fictional checkpoint: the violet sample is ready. Context only."
                    val append = "session.append(" + JSONObject.quote(note) +
                        ").then(() => { acceptedCount++; }, () => { rejectedCount++; }); void 0;"
                    engine.evaluate<Unit>(append)
                    val submission = sent.single()
                    assertEquals("input.text.append", submission.getString("type"))
                    assertEquals(note, submission.getString("text"))
                    assertEquals("typed", submission.getString("source"))
                    assertTrue(engine.evaluate<Boolean>("acceptedCount === 0"))
                    val receipt = JSONObject().put("type", "input.accepted")
                        .put("delivery", "inference_transport")
                        .put("client_event_id", if (matches) submission.getString("event_id") else UUID.randomUUID().toString())
                        .put("submission_id", submission.getString("submission_id"))
                    post("event", receipt.toString())
                    if (matches) {
                        assertTrue(engine.evaluate<Boolean>("acceptedCount === 1 && rejectedCount === 0"))
                        assertTrue(failures.isEmpty())
                    } else {
                        assertTrue(engine.evaluate<Boolean>("acceptedCount === 0 && rejectedCount === 1"))
                        assertEquals(listOf(true), failures)
                        receipt.put("client_event_id", submission.getString("event_id"))
                        post("event", receipt.toString())
                        engine.evaluate<Unit>(append)
                        assertTrue(engine.evaluate<Boolean>("acceptedCount === 0 && rejectedCount === 2"))
                    }
                    assertEquals(1, sent.size)
                    assertEquals(1, ready)
                } finally {
                    engine.close()
                }
            }
        }
    }
}
