package io.github.mariepop13.auvlo.localimage

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalImageServiceTest {
    @Test fun importedGemmaReadsPendingThroughIsolatedService() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realLocalModel") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val model = File(context.filesDir, MODEL_NAME)
        assertTrue("Import the verified Gemma 4 E2B model before running this test", model.isFile)
        val fixtureStarted = SystemClock.elapsedRealtime()
        val fixture = instrumentation.context.assets.open("localimage/pending.png").use { it.readBytes() }
        Log.i("AuvloLocalTiming", "fixture_read_ms=${SystemClock.elapsedRealtime() - fixtureStarted}")
        val reading = runBlocking {
            withContext(Dispatchers.Main) {
                LocalImageReader(context).use { reader ->
                    reader.read(model, fixture, profile = true)
                }
            }
        }
        assertEquals(ChosenReading.Estimate(Status.PENDING), reading)
    }

    @Test fun importedGemmaReusesEngineAcrossIndependentPendingReads() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("realLocalModel") == "true" &&
            arguments.getString("benchmarkWarmEngine") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val model = File(context.filesDir, MODEL_NAME)
        assertTrue("Import the verified Gemma 4 E2B model before running this test", model.isFile)
        val fixture = instrumentation.context.assets.open("localimage/pending.png").use { it.readBytes() }
        runBlocking {
            withContext(Dispatchers.Main) {
                LocalImageReader(context).use { reader ->
                    for (expectedReuse in listOf(false, true)) {
                        var engineReused: Boolean? = null
                        val reading = reader.read(model, fixture, profile = true) { engineReused = it }
                        assertEquals(ChosenReading.Estimate(Status.PENDING), reading)
                        assertEquals("Unexpected engine reuse", expectedReuse, engineReused)
                    }
                }
            }
        }
    }

    @Test fun invalidModelIsAnEngineFailureRatherThanAnUnclearStatus() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = File.createTempFile("invalid-gemma-", ".litertlm", context.cacheDir)
        try {
            fixture.writeText("fictional invalid model")
            val failure = assertThrows(LocalEngineUnavailable::class.java) {
                runBlocking {
                    withContext(Dispatchers.Main) {
                        LocalImageReader(context).use { reader ->
                            reader.read(fixture, byteArrayOf(1, 2, 3), profile = true)
                        }
                    }
                }
            }
            assertTrue(
                "LiteRT must reach model initialization, got ${failure.reason}",
                failure.reason in setOf(LocalEngineFailure.MODEL_FORMAT, LocalEngineFailure.INITIALIZATION),
            )
        } finally {
            fixture.delete()
        }
    }
}
