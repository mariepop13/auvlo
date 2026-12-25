package io.github.mariepop13.auvlo.skydive

import org.junit.Assert.assertEquals
import org.junit.Test

class SkydiveCutoffTest {
    @Test fun queuedFrameCannotTakeTheNewGenerationEvenAtTheSameResolution() {
        val beforeFold = SkydiveFrameEpoch(12, 100)
        val afterFold = SkydiveFrameEpoch(13, 200)
        val queuedFrame = 180L

        assertEquals(12L, beforeFold.forFrame(queuedFrame))
        assertEquals(-1L, afterFold.forFrame(queuedFrame))
        assertEquals(13L, afterFold.forFrame(201))
    }

    @Test fun aPausedDisplayAcceptsNoFrames() {
        val paused = SkydiveFrameEpoch()

        assertEquals(-1L, paused.forFrame(Long.MAX_VALUE))
    }
}
