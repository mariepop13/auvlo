package io.github.mariepop13.auvlo.localimage

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalEngineFailureTest {
    @Test fun nativeFailureCodesKeepTheirMeaningWithoutLeakingDetails() {
        val reason = LocalEngineFailure.fromWire("MODEL_FORMAT")
        assertEquals(LocalEngineFailure.MODEL_FORMAT, reason)
        assertEquals("MODEL_FORMAT", LocalEngineUnavailable(reason).message)
        assertEquals(LocalEngineFailure.SERVICE, LocalEngineFailure.fromWire("unexpected"))
    }

    @Test fun conversationEnvelopePreservesAValidStatus() {
        val envelope = """{"role":"assistant","content":[{"type":"text","text":"{\"status\":\"PENDING\",\"evidence\":\"CLEAR\"}"}]}"""
        assertEquals(ChosenReading.Estimate(Status.PENDING), readChosenStatus(unpackLocalImageResponse(envelope)))
    }

    @Test fun malformedOrNonTextOutputAbstains() {
        val image = """{"content":[{"type":"image","blob":"data"}]}"""
        val oversized = """{"content":[{"type":"text","text":"${"a".repeat(129)}"}]}"""
        for (envelope in listOf("not json", image, oversized)) {
            assertEquals(ChosenReading.Abstained, readChosenStatus(unpackLocalImageResponse(envelope)))
        }
    }
}
