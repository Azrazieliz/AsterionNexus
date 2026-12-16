package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorResumeTest {
    private val p = NexusCorpusProtocol
    private val id = "46bf01fa-3fe8-41af-a1e6-77a1fdb35451"
    private val job = "597cf288-cf7e-4771-abb3-541812c23a0d"
    private val documents = List(4) { "content://local/selected-$it" }
    private val source = NexusCreatorResume.Source(p.digest("owner"), p.digest("sheet"),
        p.digest("binding"), documents.map { p.digest(it) })
    private val address = NexusCreatorResume.Address(id, job, p.digest("parent"), p.digest("acquisition"))
    private val request = p.digest("request")
    private val refinement = p.digest("refinement")

    @Test fun noSilentSubstituteForLostReadAccess() {
        assertEquals(documents, NexusCreatorResume.resolve(source.documents,
            (documents.reversed() + "unrelated").asSequence()))
        for (bad in listOf(documents.drop(1), documents + documents.first(),
            documents.drop(1) + "content://different/selected-0"))
            assertTrue(runCatching { NexusCreatorResume.resolve(source.documents, bad.asSequence()) }.isFailure)
    }

    @Test fun bindingAndPredecessorCannotMoveAcrossForegroundRechecks() {
        val record = NexusCreatorResume.record(address, request, refinement, source)
        assertFalse(record.toString().contains("selected-"))
        assertEquals(source, NexusCreatorResume.verify(record, address, request, refinement, source.binding))
        for (key in listOf("request", "refinement", "producer", "origin", "binding", "identity", "job", "profile")) {
            val changed = p.copy(record).put(key, p.digest("changed"))
            assertTrue(runCatching { NexusCreatorResume.verify(changed, address, request, refinement, source.binding) }.isFailure)
        }
        assertTrue(runCatching {
            NexusCreatorResume.verify(p.copy(record).put("background", true), address, request, refinement, source.binding)
        }.isFailure)
    }

    @Test fun personalMotionCannotBeReinterpretedAsAnImportedSheet() {
        val docs=documents+"content://local/last"
        val local=source.copy(documents=docs.map { p.digest(it) })
        assertEquals(docs,NexusCreatorResume.resolve(local.documents,docs.reversed().asSequence()))
        val record=NexusCreatorResume.record(address,request,refinement,local)
        val external=NexusCreatorResume.record(address,request,refinement,source)
        assertNotEquals(record.getString("schema"),external.getString("schema"))
        assertEquals(local,NexusCreatorResume.verify(record,address,request,refinement,local.binding))
        for(switched in listOf(p.copy(record).put("schema",external.getString("schema")),
                p.copy(external).put("schema",record.getString("schema"))))
            assertTrue(runCatching { NexusCreatorResume.verify(switched,address,request,refinement,source.binding) }.isFailure)
    }

    @Test fun onlyAnInterruptedForegroundJobCanBeOffered() {
        fun state(phase: String) = JSONObject().put("profile", "E09").put("identity", id)
            .put("revisions", JSONArray().put(address.producer))
            .put("learning", JSONObject().put("job", job).put("state", phase))
        for (phase in listOf("paused", "failed", "interrupted"))
            assertEquals(job, NexusCreatorResume.address(state(phase), false)?.job)
        for (phase in listOf("running", "learned", "ready"))
            assertNull(NexusCreatorResume.address(state(phase), false))
        assertEquals(job, NexusCreatorResume.address(state("running"), true)?.job)
        assertNull(NexusCreatorResume.address(state("paused").put("candidates", JSONArray().put("unresolved")), false))
        assertNull(NexusCreatorResume.address(state("interrupted").put("acquisition", JSONObject().put("job", job)), false))
        assertTrue(runCatching { NexusCreatorResume.address(state("paused").put("profile", "E07"), false) }.isFailure)
    }
}
