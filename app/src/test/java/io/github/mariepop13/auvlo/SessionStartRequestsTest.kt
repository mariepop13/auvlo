package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.SessionStartRequests.Source
import io.github.mariepop13.auvlo.SessionStartRequests.Step
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class SessionStartRequestsTest {
    private var time = 1_000L
    private var serial = 0
    private val requests = SessionStartRequests({ time }) { "start-" + ++serial }

    @Test fun homeWidgetAndTileCanOnlyReserveOneConcurrentStart() {
        val executor = Executors.newFixedThreadPool(Source.entries.size)
        val begin = CountDownLatch(1)
        try {
            val contenders = Source.entries.map { source ->
                executor.submit<SessionStartRequests.Request?> {
                    check(begin.await(2, TimeUnit.SECONDS))
                    requests.begin(source)
                }
            }
            begin.countDown()
            val winner = contenders.mapNotNull { it.get(2, TimeUnit.SECONDS) }.single()
            assertTrue(requests.isAt(winner.id, Step.REVIEW))
            assertNull(requests.begin(winner.source))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun concurrentDeliveriesCanClaimTheSameHandoffOnlyOnce() {
        val id = review(Source.HOME)
        assertTrue(requests.advance(id, Step.CONTROLS, Step.PROJECTION))
        assertTrue(requests.advance(id, Step.PROJECTION, Step.HANDOFF))
        val executor = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        try {
            val deliveries = List(4) {
                executor.submit<SessionStartRequests.Request?> {
                    check(start.await(2, TimeUnit.SECONDS))
                    requests.claim(id)
                }
            }
            start.countDown()
            assertEquals(id, deliveries.mapNotNull { it.get(2, TimeUnit.SECONDS) }.single().id)
            requests.cancel(id)
            assertTrue(requests.isAt(id, Step.ACTIVE))
            requests.finish(id)
            assertNull(requests.claim(id))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun textLaunchConsumesTheGrantAndCannotResumeAfterThePeerEnds() {
        val id = review(Source.HOME)
        assertTrue(requests.advance(id, Step.CONTROLS, Step.PROJECTION))
        assertFalse(requests.advance(id, Step.CONTROLS, Step.PROJECTION))
        assertTrue(requests.advance(id, Step.PROJECTION, Step.HANDOFF))
        assertEquals(Source.HOME, requests.claim(id)?.source)
        assertFalse(requests.advance(id, Step.PROJECTION, Step.HANDOFF))
        assertNull(requests.claim(id))
        assertNull(requests.begin(Source.TILE))
        requests.finish(id)
        assertNull(requests.claim(id))
        val intentional = review(Source.TILE)
        assertNotEquals(id, intentional)
        assertTrue(requests.advance(intentional, Step.CONTROLS, Step.PROJECTION))
    }

    @Test fun voiceLaunchRequiresItsOwnMicrophoneAndProjectionResults() {
        val id = review(Source.WIDGET)
        assertTrue(requests.advance(id, Step.CONTROLS, Step.MICROPHONE))
        assertFalse(requests.advance(id, Step.PROJECTION, Step.HANDOFF))
        assertTrue(requests.advance(id, Step.MICROPHONE, Step.PROJECTION))
        assertFalse(requests.advance(id, Step.MICROPHONE, Step.PROJECTION))
        assertTrue(requests.advance(id, Step.PROJECTION, Step.HANDOFF))
        assertEquals(Source.WIDGET, requests.claim(id)?.source)
    }

    @Test fun aCancelledOrRecreatedOwnerCannotUseALatePermissionResult() {
        val id = review(Source.HOME)
        assertTrue(requests.advance(id, Step.CONTROLS, Step.MICROPHONE))
        requests.cancel(id)
        val replacement = review(Source.TILE)
        assertTrue(requests.advance(replacement, Step.CONTROLS, Step.PROJECTION))
        assertFalse(requests.advance(id, Step.MICROPHONE, Step.PROJECTION))
        assertFalse(requests.advance(id, Step.PROJECTION, Step.HANDOFF))
        requests.cancel(id)
        assertTrue(requests.isAt(replacement, Step.PROJECTION))
        requests.cancel(replacement)
        assertNull(requests.claim(replacement))
    }

    @Test fun expiryRejectsOldProjectionAndDelayedServiceDelivery() {
        val first = checkNotNull(requests.begin(Source.HOME))
        assertTrue(requests.advance(first.id, Step.REVIEW, Step.CONTROLS))
        assertTrue(requests.advance(first.id, Step.CONTROLS, Step.PROJECTION))
        time = first.expiresAt
        assertFalse(requests.advance(first.id, Step.PROJECTION, Step.HANDOFF))
        val second = review(Source.HOME)
        assertTrue(requests.advance(second, Step.CONTROLS, Step.PROJECTION))
        assertTrue(requests.advance(second, Step.PROJECTION, Step.HANDOFF))
        time += 10_000
        assertNull(requests.claim(second))
        assertNotNull(requests.begin(Source.WIDGET))
    }

    @Test fun stoppingAnOlderSessionDoesNotReleaseANewerHandoff() {
        val first = review(Source.HOME)
        assertTrue(requests.advance(first, Step.CONTROLS, Step.PROJECTION))
        assertTrue(requests.advance(first, Step.PROJECTION, Step.HANDOFF))
        assertNotNull(requests.claim(first))
        time += 200_000
        assertNull(requests.begin(Source.TILE))
        requests.finish(first)
        val second = review(Source.TILE)
        assertTrue(requests.advance(second, Step.CONTROLS, Step.PROJECTION))
        assertTrue(requests.advance(second, Step.PROJECTION, Step.HANDOFF))
        requests.finish(first)
        assertNotNull(requests.claim(second))
    }

    private fun review(source: Source): String = checkNotNull(requests.begin(source)).id.also {
        assertTrue(requests.advance(it, Step.REVIEW, Step.CONTROLS))
    }
}
