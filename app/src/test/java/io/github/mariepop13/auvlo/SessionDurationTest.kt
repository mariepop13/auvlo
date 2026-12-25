package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.SessionDuration
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionDurationTest {
    @Test fun warnsOneMinuteBeforeEachLocalLimit() {
        for (minutes in listOf(10, 20, 30)) {
            assertEquals(minutes * 60_000L, SessionDuration.expiryDelayMs(minutes))
            assertEquals((minutes - 1) * 60_000L, SessionDuration.warningDelayMs(minutes))
        }
    }
    @Test fun invalidSettingsUseTenMinutes() {
        for (invalid in listOf(-1, 0, 15, 60, Int.MAX_VALUE))
            assertEquals(600_000L, SessionDuration.expiryDelayMs(invalid))
    }
}
