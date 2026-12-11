package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class NexusInitialBaselinesTest {
    private val B = NexusInitialBaselines
    private fun roster() = B.profiles.keys.mapIndexed { n, profile ->
        val pin = (n + 1).toString(16).padStart(64, '0')
        JSONObject().put("profile", profile).put("namespace", "00000000-0000-0000-0000-" + n.toString().padStart(12, '0'))
            .put("revision", pin).put("manifestChunk", pin).put("closureDigest", pin).put("candidateSha256", pin)
    }

    @Test fun canonicalOrderIsPortableAndCarriesNoAuthority() {
        val files = roster()
        val doc = B.manifest(files)
        val wire = B.canonical(doc)
        assertTrue(wire.startsWith("""{"files":[{"candidateSha256":"""))
        assertTrue(wire.endsWith(""""schema":"asterion.initial-owned-baselines/1"}"""))
        assertEquals(B.digest(doc), NexusCorpusProtocol.digest(wire))
        assertEquals(files.size, B.rows(doc).size)
        assertTrue(runCatching { B.manifest(files.reversed()) }.isFailure)
        assertTrue(runCatching { B.manifest(files.dropLast(1)) }.isFailure)
        for (bad in listOf("path", "trust", "signed", "qualityAccepted", "model")) {
            val rows = roster()
            rows.first().put(bad, true)
            assertTrue(runCatching { B.manifest(rows) }.isFailure)
        }
        for (bad in listOf("namespace", "candidateSha256")) {
            val rows = roster()
            rows.last().put(bad, rows.first().get(bad))
            assertTrue(runCatching { B.manifest(rows) }.isFailure)
        }
    }

    @Test fun exactReceiverPinPrecedesTrustOrFileAccess() {
        val doc = B.manifest(roster())
        val denial = runCatching { B.plan(doc, "0".repeat(64), JSONObject(), emptyList()) }.exceptionOrNull()
        assertTrue(denial?.message?.contains("independently supplied") == true)
    }

    @Test fun copyIsBoundedAndChecksEndOfStream() {
        val bytes = ByteArray(65537) { 42 }
        val out = ByteArrayOutputStream()
        val measured = NexusBaselineDocuments.copy(ByteArrayInputStream(bytes), out, bytes.size.toLong()) {}
        assertArrayEquals(bytes, out.toByteArray())
        assertEquals(bytes.size.toLong(), measured.second)
        val short = ByteArrayOutputStream()
        assertTrue(runCatching {
            NexusBaselineDocuments.copy(ByteArrayInputStream(bytes), short, 65536L) {}
        }.isFailure)
        assertEquals(65536, short.size())
        assertTrue(runCatching {
            NexusBaselineDocuments.copy(ByteArrayInputStream(bytes), null, 100000L) { error("cancel") }
        }.isFailure)
    }
}
