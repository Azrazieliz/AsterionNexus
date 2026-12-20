package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSignedSoundPlanTest {
    private val hash="d".repeat(64)
    private val pin=NexusPrivateReviewSource.Binding("knowledge",hash,"ns","K05","rev",hash,99)
    private fun task()=JSONObject().put("schema","asterion.knowledge-run/1").put("tool","E05")
        .put("instruction","A rising viola melody").put("bpm",84).put("beats",3).put("bars",2)
    @Test fun exactClockAndOnePhrase(){
        val t=requireNotNull(NexusSignedSound.task(task(),"E05",pin))
        assertEquals(84,t.bpm);assertEquals(3,t.beats);assertEquals(2,t.bars);assertEquals(t.direction,t.score)
        val explicit=requireNotNull(NexusSignedSound.task(task().put("score","Hold the viola on C"),"E05",pin))
        assertEquals("Hold the viola on C",explicit.score)
        assertNull(NexusSignedSound.task(task().put("tool","E06"),"E05",pin))
    }
    @Test fun noDroppedMaterialOrUnboundTiming(){
        for(bad in listOf(task().put("bpm",40.5),task().put("bpm",0),task().put("sections",2),
            task().put("score","First | second"),task().put("score",JSONArray()),task().put("originals",JSONArray().put("input")),
            task().put("notes",JSONArray().put(60)),task().apply{remove("beats")})){
            assertTrue(runCatching{NexusSignedSound.task(bad,"E05",pin)}.isFailure)
        }
    }
}
