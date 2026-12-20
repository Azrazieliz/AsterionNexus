package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSignedVoicePlanTest {
    private val hash="d".repeat(64)
    private val rev="a".repeat(64)
    private val ns="12345678-9abc-4def-8123-456789abcdef"
    private val taskPin=NexusPrivateReviewSource.Binding("knowledge","b".repeat(64),ns,"K01",rev,"b".repeat(64),99)
    private val producer=NexusPrivateReviewSource.Binding("integrated",hash,ns,"E06",rev,hash,222)
    private fun task()=JSONObject().put("schema","asterion.knowledge-run/1").put("tool","E06")
        .put("text","Speak these | exact words.").put("producer",JSONObject().put("profile","E06").put("namespace",ns)
            .put("revision",rev).put("sha256",hash).put("bytes",222))
    @Test fun literalTextAndExactPinnedProducer(){
        val t=requireNotNull(NexusSignedVoice.task(task(),"E06",taskPin))
        assertEquals("Speak these | exact words.",t.text)
        assertEquals(t.text,NexusVoiceScript.rows(t.text,true).single().getString("text"))
        assertTrue(t.producer.matches(producer))
        assertFalse(t.producer.matches(producer.copy(revision="f".repeat(64))))
        assertFalse(t.producer.matches(producer.copy(bytes=223)))
        assertFalse(t.producer.matches(producer.copy(kind="pack")))
    }
    @Test fun studyLabelsAndAdditionalVoicesAreNotTasks(){
        assertNull(NexusSignedVoice.task(task().apply{remove("text");put("title","Voice study")},"E06",taskPin))
        assertNull(NexusSignedVoice.task(task().put("tool","E05"),"E06",taskPin))
        for(bad in listOf(task().apply{remove("producer")},task().put("voice","Other singer"),task().put("consent",true),
            task().put("originals",JSONArray().put("opaque")),task().put("text","Leading and trailing\n"),
            task().put("text"," words"),task().put("notes",JSONArray().put(1)))){
            assertTrue(runCatching{NexusSignedVoice.task(bad,"E06",taskPin)}.isFailure)
        }
    }
}
