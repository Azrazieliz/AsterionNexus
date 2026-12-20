package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSignedWritingPlanTest {
    private val hash="d".repeat(64)
    private val pin=NexusPrivateReviewSource.Binding("knowledge",hash,"ns","K01","rev",hash,100)
    private fun example()=JSONObject().put("schema","asterion.knowledge-run/1").put("tool","E07").put("instruction","Explain the crossing")
    @Test fun noInventedContinuation(){
        val t=requireNotNull(NexusSignedWriting.task(example(),"E07",pin))
        assertEquals("Explain the crossing",t.opening);assertTrue(t.directions.isEmpty())
        val wire=NexusWritingSequence.Plan(t.opening,t.directions,null,"").body()
        assertEquals(0,wire.getJSONArray("directions").length())
        val b=example().put("directions",JSONArray().put("Describe the arrival."))
        assertEquals(listOf("Describe the arrival."),NexusSignedWriting.task(b,"E07",pin)?.directions)
    }
    @Test fun noReinterpretationOfAuthoredTextOrOriginals(){
        val text=example().apply{remove("instruction");put("text","An authored passage.")}
        assertNull(NexusSignedWriting.task(text,"E07",pin))
        assertNull(NexusSignedWriting.task(example().put("tool","E03"),"E07",pin))
        for(bad in listOf(example().put("originals",JSONArray().put("source")),example().put("operation","edit"),
            example().put("text","Keep exact"),example().put("directions",JSONArray().put(7)))){
            assertTrue(runCatching{NexusSignedWriting.task(bad,"E07",pin)}.isFailure)
        }
    }
    @Test fun correctionBindsAnExactParentAndOneSection(){
        val parent=NexusWritingSequence.Parent("12345678-9abc-4def-8123-456789abcdef","output-0.txt",200,"a".repeat(64))
        val row=example().put("revisionOf",parent.json()).put("section",2)
        val t=requireNotNull(NexusSignedWriting.task(row,"E07",pin))
        assertEquals(NexusSignedWriting.Revision(parent,2),t.correction)
        assertTrue(t.directions.isEmpty())
        assertEquals("Explain the crossing",t.opening)
        for(bad in listOf(example().put("section",2),example().put("revisionOf",parent.json()),
            JSONObject(row.toString()).put("section","2"),JSONObject(row.toString()).put("section",0),
            JSONObject(row.toString()).put("directions",JSONArray().put("append")),
            JSONObject(row.toString()).put("revisionOf",parent.json().put("file","../wrong.txt")),
            JSONObject(row.toString()).put("revisionOf",parent.json().put("bytes","200")))){
            assertTrue(runCatching{NexusSignedWriting.task(bad,"E07",pin)}.isFailure)
        }
    }

}
