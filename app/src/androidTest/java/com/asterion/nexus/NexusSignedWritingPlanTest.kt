package com.asterion.nexus

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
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
}
