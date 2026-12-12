package com.asterion.nexus

import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorConstructionTest {
    private val p = NexusCorpusProtocol
    private val c = NexusCreatorConstruction
    private val parent = NexusCreatorOperator.Source("bbd37822-120f-4690-8d15-c4f71fc25fce",
        "E07",p.digest("selection"),p.digest("original"),p.digest("basis"))
    private val link = NexusCreatorConstruction.Source(parent,p.digest("request"),p.digest("operator"))

    @Test fun changingEitherAncestorChangesTheIndependentStudy() {
        assertEquals(4,java.util.UUID.fromString(link.job).version())
        assertNotEquals(parent.child,link.job)
        assertEquals(link.job,link.copy().job)
        for (next in listOf(link.copy(parent = parent.copy(requestSha = p.digest("different"))),
            link.copy(operatorDigest = p.digest("different")),link.copy(operatorRequest = p.digest("different")))) {
            assertNotEquals(link.approval,next.approval)
            assertNotEquals(link.job,next.job)
        }
        assertTrue(runCatching { link.copy(operatorDigest = "other") }.isFailure)
    }

    /** Structural checker only: no synthetic descriptor is admitted as a
     * measured trace, a learned mechanism or an actual first edition. */
    @Test fun sharedWriterCheckRejectsFractionalWidthsAndSubstitutedReferences() {
        val key = "test.weight"
        val id = p.digest("kind-6 digest")
        val ref = JSONObject().put("chunk",id).put("kind",6).put("bytes",8)
        val chunk = JSONObject().put("expectedDigest",id).put("expectedSha256",p.digest("raw")).put("kind",6).put("length",8)
        val owned = JSONObject().put("dtype","<f4").put("shape",JSONArray().put(2)).put("chunks",JSONArray().put(ref))
            .put("bytes",8).put("sha256",p.digest("raw"))
        val row = JSONObject().put("updates",1).put("evidence",JSONArray().put("test")).put("objectives",JSONArray().put("loss"))
        fun check(desc: JSONObject = owned, used: JSONObject = desc, span: JSONObject = chunk, history: JSONObject = row) =
            NexusCreatorWeights.check(JSONObject().put("parameters",JSONObject().put("slot",p.copy(used).put("owned_name",key))),
                JSONObject().put(key,history),JSONObject().put(key,desc)) { span }
        assertEquals(setOf(key),check())
        assertTrue(runCatching { check(desc = p.copy(owned).put("shape",JSONArray().put(2.5))) }.isFailure)
        assertTrue(runCatching { check(used = p.copy(owned).put("sha256",p.digest("different"))) }.isFailure)
        assertTrue(runCatching { check(span = p.copy(chunk).put("expectedDigest",p.digest("different"))) }.isFailure)
        assertTrue(runCatching { check(span = p.copy(chunk).put("expectedSha256",p.digest("different"))) }.isFailure)
        assertTrue(runCatching { check(span = p.copy(chunk).put("length",4)) }.isFailure)
        assertTrue(runCatching { check(history = p.copy(row).put("updates",0)) }.isFailure)
        assertTrue(runCatching { check(history = p.copy(row).put("objectives",JSONArray())) }.isFailure)
    }

    @Test fun matchingRequiresEveryRealOrderedSampleAndTheSameEnrollment() {
        val temp = Files.createTempDirectory("creator-linked-sequence").toFile().canonicalFile
        try {
            val text = "{\"subject\":\"A distinct neutral document to generate a signed row set from bytes\"}"
            val author = NexusCreatorCurriculum(link.job,"E09",link.approval,1)
            author.add(link.operatorDigest) { n,emit -> NexusCreatorExamples.text(p.utf8(text),true,n,emit) }
            val corpus = NexusCreatorConstruction.Corpus(author.request(),"a".repeat(28),"b".repeat(64),p.digest("test"))
            val stage = NexusCreatorSpans(temp).stage(corpus.request) {}
            val stored = JSONObject(p.canonical(stage))
            assertTrue(c.matches(corpus,stored))
            fun alter(body: (JSONObject) -> Unit) = assertFalse(c.matches(corpus,p.copy(stored).also(body)))
            alter { it.getJSONObject("proposal").getJSONObject("acquisition").put("steps",8) }
            alter { it.getJSONArray("samples").getJSONObject(0).put("sampleSha256",p.digest("other")) }
            alter { it.getJSONArray("samples").getJSONObject(5).getJSONArray("evidence").put(0,p.digest("different")) }
            val prefix = c.compare(corpus,"b".repeat(7) + "a".repeat(57))
            assertEquals(7,prefix.prefix)
            assertTrue(runCatching { c.compare(corpus,"a".repeat(63)) }.isFailure)
        } finally { temp.deleteRecursively() }
    }
}
