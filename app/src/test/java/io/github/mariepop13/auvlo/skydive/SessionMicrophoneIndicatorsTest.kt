package io.github.mariepop13.auvlo.skydive

import io.github.mariepop13.auvlo.skydive.SessionMicrophone.Indicator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionMicrophoneIndicatorsTest {
    private class Harness {
        val requested = mutableListOf<Boolean>()
        val pending = ArrayDeque<() -> Unit>()
        val changes = mutableListOf<Indicator>()
        val mic = SessionMicrophone(record = { enabled, applied ->
            requested.add(enabled)
            pending.addLast(applied)
        }, status = {}, indicatorsChanged = ::recordIndicator)

        private fun recordIndicator() {
            changes.add(mic.indicator)
        }

        fun applyNext() = pending.removeFirst().invoke()
    }

    @Test fun indicatorStaysTransitionalUntilCaptureChangeApplies() {
        val h = Harness()
        assertEquals(Indicator.OFF, h.mic.indicator)

        h.mic.connect()
        assertEquals(listOf(true), h.requested)
        assertEquals(Indicator.STARTING, h.mic.indicator)
        assertEquals(Indicator.STARTING, h.changes.last())
        h.applyNext()
        assertEquals(Indicator.ACTIVE, h.mic.indicator)
        assertEquals(Indicator.ACTIVE, h.changes.last())

        h.mic.mute(true)
        assertEquals(listOf(true, false), h.requested)
        assertEquals(Indicator.MUTING, h.mic.indicator)
        assertEquals(Indicator.MUTING, h.changes.last())
        h.applyNext()
        assertEquals(Indicator.MUTED, h.mic.indicator)
        assertEquals(Indicator.MUTED, h.changes.last())

        h.mic.mute(false)
        assertEquals(listOf(true, false, true), h.requested)
        assertEquals(Indicator.STARTING, h.mic.indicator)
        assertEquals(Indicator.STARTING, h.changes.last())
        h.applyNext()
        assertEquals(Indicator.ACTIVE, h.mic.indicator)
        assertEquals(Indicator.ACTIVE, h.changes.last())
    }

    @Test fun muteBeforeConnectionShowsMutedWithoutRequestingRecording() {
        val h = Harness()
        h.mic.mute(true)
        assertEquals(Indicator.MUTED, h.mic.indicator)
        h.mic.connect()
        assertEquals(Indicator.MUTED, h.mic.indicator)
        assertTrue(h.requested.isEmpty())
    }

    @Test fun applyingAnEarlierStartDoesNotClaimItIsActiveWhenMuteIsPending() {
        val h = Harness()
        h.mic.connect()
        h.mic.mute(true)
        assertEquals(Indicator.MUTING, h.mic.indicator)
        h.applyNext()
        assertEquals(Indicator.MUTING, h.mic.indicator)
        h.applyNext()
        assertEquals(Indicator.MUTED, h.mic.indicator)
        assertTrue(Indicator.ACTIVE !in h.changes)
    }

    @Test fun applyingAnEarlierMuteDoesNotClaimItIsMutedWhenUnmuteIsPending() {
        val h = Harness()
        h.mic.connect()
        h.applyNext()
        h.mic.mute(true)
        h.mic.mute(false)
        h.applyNext()
        assertEquals(Indicator.STARTING, h.mic.indicator)
        h.applyNext()
        assertEquals(Indicator.ACTIVE, h.mic.indicator)
        assertTrue(Indicator.MUTED !in h.changes)
    }
}
