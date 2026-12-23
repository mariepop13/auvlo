package io.github.mariepop13.auvlo.skydive

import io.github.mariepop13.auvlo.skydive.DiscreetCursorIdle.Companion.IDLE_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscreetCursorIdleTest {
    @Test fun disabledCursorNeverArmsIdleTimer() {
        val idle = DiscreetCursorIdle(enabled = false)

        assertNull(idle.remainingMs(0L))
        idle.activity(100L, 500L)
        assertNull(idle.remainingMs(101L))
        assertNull(idle.remainingMs(2_500L))
    }

    @Test fun timerExpiresAtBoundaryAndNeverReturnsNegativeTime() {
        val idle = DiscreetCursorIdle(enabled = true)
        val start = 300L

        assertNull(idle.remainingMs(start))
        idle.activity(start)
        assertEquals(1_500L, IDLE_MS)
        assertEquals(IDLE_MS, idle.remainingMs(start))
        assertEquals(1L, idle.remainingMs(start + IDLE_MS - 1L))
        assertEquals(0L, idle.remainingMs(start + IDLE_MS))
        assertEquals(0L, idle.remainingMs(start + IDLE_MS + 1L))
    }

    @Test fun shorterOverlappingActivityCannotShortenTheLaterDeadline() {
        val idle = DiscreetCursorIdle(enabled = true)

        idle.activity(100L, 900L)
        idle.activity(200L)
        assertEquals(2_300L, idle.remainingMs(200L))
        assertEquals(1L, idle.remainingMs(2_499L))
    }

    @Test fun newActivityExtendsDeadlineAndNegativeDurationCountsAsZero() {
        val idle = DiscreetCursorIdle(enabled = true)

        idle.activity(100L)
        idle.activity(200L, 900L)
        assertEquals(2_400L, idle.remainingMs(200L))
        idle.activity(3_000L, -100L)
        assertEquals(IDLE_MS, idle.remainingMs(3_000L))
    }

    @Test fun resetDisarmsTimerAndNextActivityStartsFresh() {
        val idle = DiscreetCursorIdle(enabled = true)

        idle.activity(100L, 2_000L)
        idle.reset()
        assertNull(idle.remainingMs(200L))
        idle.activity(201L)
        assertEquals(IDLE_MS, idle.remainingMs(201L))
    }
}
