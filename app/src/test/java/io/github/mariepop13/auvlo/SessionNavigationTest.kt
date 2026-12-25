package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.SessionNavigation
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionNavigationTest {
    @Test fun quickSettingsLeavesTheForegroundAppAlone() {
        val navigation = SessionNavigation.resolve("", true)
        assertEquals(SessionNavigation.KEEP_CURRENT, navigation)
        navigation.onStart { error("The tile must not press Home") }
    }

    @Test fun regularStartWidgetAndScriptedLaunchKeepHome() {
        for ((task, flag) in listOf("" to false, "example" to false, "example" to true)) {
            var calls = 0
            SessionNavigation.resolve(task, flag).onStart { calls++; true }
            assertEquals(1, calls)
        }
    }

    @Test(expected = IllegalStateException::class)
    fun normalStartStillStopsIfHomeFails() {
        SessionNavigation.resolve("", false).onStart { false }
    }
}
