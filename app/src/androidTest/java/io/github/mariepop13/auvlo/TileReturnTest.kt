package io.github.mariepop13.auvlo

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mariepop13.auvlo.SessionStartRequests.Step
import io.github.mariepop13.auvlo.skydive.SkydiveForeground
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test

class TileReturnTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun tileIsPrivateAndSeparateFromTheLauncher() {
        val pm = context.packageManager
        val tile = pm.getActivityInfo(ComponentName(context, TileStartActivity::class.java), 0)
        val main = pm.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        assertFalse(tile.exported)
        assertNotEquals(main.taskAffinity, tile.taskAffinity)
        assertTrue(tile.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
        assertEquals(0, tile.flags and ActivityInfo.FLAG_NO_HISTORY)
    }

    // Exercise task navigation on a signed-out fixture. No projection token or service can be used.
    @Test fun simulatedCancelReturnsToSameNeutralScreen() = checkReturn(Activity.RESULT_CANCELED)
    @Test fun simulatedApprovalWhileSignedOutReturnsWithoutSharing() = checkReturn(Activity.RESULT_OK)

    private fun checkReturn(result: Int) {
        assumeFalse(context.getSharedPreferences("account", Context.MODE_PRIVATE).contains("session"))
        assumeFalse(SkydiveForeground.active != null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var previous: MainActivity
            val monitor = instrumentation.addMonitor(TileStartActivity::class.java.name, null, false)
            try {
                scenario.onActivity {
                    previous = it
                    checkNotNull(TileStartActivity.startAction(it).pendingIntent).send()
                }
                val tile = checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 5000))
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    assertNotEquals(previous.taskId, tile.taskId)
                    MainActivity::class.java.getDeclaredField("pendingStart").apply {
                        isAccessible = true
                        setBoolean(tile, true)
                    }
                    val request = checkNotNull(sessionStartRequests.begin(SessionStartRequests.Source.TILE))
                    MainActivity::class.java.getDeclaredField("startRequest").apply {
                        isAccessible = true
                        set(tile, request)
                    }
                    assertTrue(sessionStartRequests.advance(request.id, Step.REVIEW, Step.CONTROLS))
                    assertTrue(sessionStartRequests.advance(request.id, Step.CONTROLS, Step.PROJECTION))
                    val data = if (result == Activity.RESULT_OK) Intent() else null
                    (tile as MainActivity).handleProjectionResult("stale", result, data)
                    assertFalse(tile.isFinishing)
                    assertTrue(sessionStartRequests.isAt(request.id, Step.PROJECTION))
                    tile.handleProjectionResult(request.id, result, data)
                    assertFalse(sessionStartRequests.isAt(request.id, Step.PROJECTION))
                    assertTrue(tile.isFinishing)
                }
                val end = SystemClock.uptimeMillis() + 5000
                var focused = false
                while (!focused && SystemClock.uptimeMillis() < end) {
                    instrumentation.runOnMainSync { focused = previous.hasWindowFocus() }
                    if (!focused) SystemClock.sleep(50)
                }
                assertTrue(focused)
                scenario.onActivity { assertSame(previous, it) }
                assertNull(SkydiveForeground.active)
            } finally {
                instrumentation.removeMonitor(monitor)
            }
        }
    }
}
