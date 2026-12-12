package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorSequenceTest {
    private val p = NexusCorpusProtocol
    private val id = "bbd37822-120f-4690-8d15-c4f71fc25fce"
    private val binding = p.digest("synthetic host")
    private val digest = p.digest("synthetic progress")
    private val revision = p.digest("synthetic enrollment")
    private val prompt = "A quiet morning ☀"

    @Test fun queriesArePlainBoundedUtf8AndNeverSilentlyReplaced() {
        for (invalid in listOf("", " \t\r", "å".repeat(257), "\ud800", "A\u0000B", "abc\u202e", "x\u061c"))
            assertFalse(NexusCreatorCore.validSequenceText(invalid))
        for (valid in listOf(prompt,"å".repeat(256),"A\r\nB\tC","語り","🌄"))
            assertTrue(NexusCreatorCore.validSequenceText(valid))
    }

    private fun response() = JSONObject().put("schema","asterion.initial-native-continuation/1")
        .put("job",id).put("profile","E07").put("approvalBinding",binding)
        .put("digest",digest).put("requestSha256",revision).put("promptSha256",p.digest(prompt))
        .put("byteCount",4).put("step",16).put("generated","🌄").put("topProbability",.03)
        .put("qualityVerified",false).put("accepted",false).put("canonicalWrite",false)
        .put("packageCreated",false).put("acquisitionPerformed",false)
    private fun inspect(row: JSONObject) =
        NexusCreatorSequence.check(p.utf8(p.canonical(row)), id, "E07", binding, digest, revision, prompt)

    @Test fun noAuthorityOrStaleSelectionCanEnterAResult() {
        assertEquals("🌄", inspect(response()).getString("generated"))
        assertEquals("    ", inspect(response().put("generated","    ")).getString("generated"))
        for ((key, replacement) in mapOf("job" to "other", "profile" to "E09", "digest" to binding,
            "approvalBinding" to revision, "requestSha256" to digest, "promptSha256" to digest, "step" to 12,
            "accepted" to true, "qualityVerified" to true, "acquisitionPerformed" to true,
            "canonicalWrite" to true, "packageCreated" to true, "generated" to "\u202e ",
            "topProbability" to -1.0, "byteCount" to 2))
            assertTrue(key,runCatching { inspect(response().put(key,replacement)) }.isFailure)
        assertTrue(runCatching { inspect(response().put("generated","a".repeat(65)).put("byteCount",65)) }.isFailure)
    }

    @Test fun onlyStoredOwnedSequenceProgramsAreCandidatesForNativeInvocation() {
        val text = "{\"subject\":\"A sufficiently long synthetic sentence\"}"
        for (profile in listOf("E07","E09")) {
            val author = NexusCreatorCurriculum(id,profile,binding,1)
            author.add(p.digest(text)) { n,emit -> NexusCreatorExamples.text(p.utf8(text),profile == "E09",n,emit) }
            val demonstration = author.request()
            assertFalse(NexusCreatorSequence.eligible(demonstration,profile))
            val selection = demonstration.put("schema", NexusCreatorSpans.SCHEMA)
            assertTrue(NexusCreatorSequence.eligible(selection,profile))
            assertFalse(NexusCreatorSequence.eligible(selection,if (profile=="E07") "E09" else "E07"))
            selection.getJSONObject("proposal").getJSONObject("architecture")
                .getJSONObject("source").put("sequenceRoot","other")
            assertFalse(NexusCreatorSequence.eligible(selection,profile))
        }
    }
}
