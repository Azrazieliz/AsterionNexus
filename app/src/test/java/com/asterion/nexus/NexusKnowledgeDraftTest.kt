package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusKnowledgeDraftTest {
    private fun row() = JSONObject().put("namespace", "8ca9636e-793e-43bc-91c3-776a17a50ca3")
        .put("profile", "K06").put("revision", "c".repeat(64)).put("sha256", "d".repeat(64))
        .put("bytes", 1234L).put("manifestChunk", "e".repeat(64)).put("project", "scope")

    @Test fun rejoinUsesExactFileNotRevisionOrPosition() {
        val choice = NexusStudyChoice.from(row())
        assertEquals(choice, NexusStudyChoice.from(row().put("selected", false)))
        for (different in listOf(
            row().put("manifestChunk", "a".repeat(64)), row().put("sha256", "b".repeat(64)),
            row().put("project", "other"), row().put("bytes", 1235L), row().put("profile", "K01")
        )) assertNotEquals(choice, NexusStudyChoice.from(different))
    }

    @Test fun motionRegionsRequireTheSameDocumentOriginalAndProjection() {
        val uri = "content://example/A"
        val rgba = "deadbeef".repeat(32 * 32)
        val digest = "d".repeat(64)
        val pin = NexusKnowledgeDraft.Regions(uri, digest, NexusCorpusProtocol.digest(rgba), 0x4012)
        assertEquals(0x4012, pin.reopen(uri, digest, rgba).mask)
        assertTrue(runCatching { pin.reopen(uri + "2", digest, rgba) }.isFailure)
        assertTrue(runCatching { pin.reopen(uri, "a".repeat(64), rgba) }.isFailure)
        assertTrue(runCatching { pin.reopen(uri, digest, rgba.reversed()) }.isFailure)
    }
}
