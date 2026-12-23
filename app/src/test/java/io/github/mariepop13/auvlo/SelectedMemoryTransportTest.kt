package io.github.mariepop13.auvlo

import io.github.mariepop13.auvlo.skydive.SelectedMemoryTransport
import org.junit.Assert.*
import org.junit.Test

class SelectedMemoryTransportTest {
    @Test fun closeBeforeNativeSendDoesNotTransmit() {
        val selected = SelectedMemoryTransport("nonce", "synthetic")
        assertTrue(selected.enqueue { true })
        assertEquals("synthetic", selected.consume("nonce") { it })
        selected.close()
        assertFalse(selected.send("nonce") { error("revoked") })
    }

    @Test fun revocationAtFinalValidationAndNonceMismatchDoNotTransmit() {
        val selected = SelectedMemoryTransport("nonce", "synthetic")
        assertTrue(selected.enqueue { true })
        assertNull(selected.consume("wrong") { error("wrong nonce") })
        assertEquals("synthetic", selected.consume("nonce") { it })
        assertFalse(selected.send("nonce") { false })
        assertFalse(selected.send("nonce") { error("no retry") })
    }

    @Test fun validSelectionCanBeConsumedAndSentOnlyOnce() {
        val selected = SelectedMemoryTransport("nonce", "synthetic")
        assertTrue(selected.enqueue { true })
        assertFalse(selected.enqueue { error("already enqueued") })
        assertEquals("synthetic", selected.consume("nonce") { it })
        assertNull(selected.consume("nonce") { error("already consumed") })
        assertFalse(selected.send("wrong") { error("wrong nonce") })
        assertTrue(selected.send("nonce") { true })
        assertFalse(selected.send("nonce") { error("already sent") })
    }
}
