package io.github.mariepop13.auvlo.skydive

import io.github.mariepop13.auvlo.skydive.DisplayTransition.State
import org.junit.Assert.*
import org.junit.Test

class DisplayTransitionTest {
    @Test fun repeatedGeometryChangesRestartTheStableInterval() {
        val gate = DisplayTransition()
        assertFalse(gate.pending)
        gate.begin(100)
        gate.begin(300)
        assertEquals(State.WAIT, gate.check(350, true, false, true))
        assertTrue(gate.pending)
        assertEquals(State.WAIT, gate.check(549, true, false, true))
        assertEquals(State.READY, gate.check(550, true, false, true))
        assertFalse(gate.pending)
        gate.begin(600)
        assertEquals(State.WAIT, gate.check(601, true, false, true))
    }

    @Test fun lockScreenOffOrProjectionLossTakePrecedenceOverSettling() {
        for (now in listOf(110L, 900L)) {
            for ((interactive, locked, active) in listOf(
                Triple(true, true, true), Triple(false, false, true), Triple(true, false, false)
            )) {
                val gate = DisplayTransition()
                gate.begin(100)
                assertEquals(State.STOP, gate.check(now, interactive, locked, active))
                assertTrue(gate.pending)
            }
        }
    }

    @Test fun changingAspectRatioChangesCaptureEvenWithoutRotation() {
        val cover = SkydiveVideo.captureSize(1200, 2000)
        val inner = SkydiveVideo.captureSize(1700, 1900)
        assertNotEquals(cover, inner)
        assertEquals(cover, SkydiveVideo.captureSize(1200, 2000))
        assertEquals(inner.second to inner.first, SkydiveVideo.captureSize(1900, 1700))
    }
}
