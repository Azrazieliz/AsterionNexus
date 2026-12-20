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
        assertEquals(84,t.bpm);assertEquals(3,t.beats);assertEquals(2,t.bars);assertEquals(listOf(t.direction),t.score)
        val explicit=requireNotNull(NexusSignedSound.task(task().put("score","Hold the viola on C"),"E05",pin))
        assertEquals(listOf("Hold the viola on C"),explicit.score)
        assertNull(NexusSignedSound.task(task().put("tool","E06"),"E05",pin))
    }
    @Test fun exactAuthoredSectionsAndClockSurviveInOrder(){
        val score="Intro in D minor\nViola answers in F\nReturn to D minor"
        val signed=task().put("score",score).put("sections",3)
            .put("learnedDefaults",JSONObject().put("sections",3).put("bpm",84))
        val t=requireNotNull(NexusSignedSound.task(signed,"E05",pin))
        assertEquals(listOf("Intro in D minor","Viola answers in F","Return to D minor"),t.score)
        assertEquals(score,t.score.joinToString("\n"))
        assertEquals(t.score,NexusSoundEstimate.sections(t.score,t.bpm,t.beats,t.bars).map{it.single()})
        assertEquals(t.score,requireNotNull(NexusSignedSound.task(JSONObject(signed.toString()).apply{
            remove("sections");remove("learnedDefaults")
        },"E05",pin)).score)
    }

    @Test fun unrepresentableAuthoredControlsAreRejectedRatherThanDropped(){
        for(score in listOf(" Intro\nCoda","Intro \nCoda","Intro\r\nCoda","Intro\n\nCoda",
            "Intro\nCoda\n","Intro\nCoda | Alt",List(129){"phrase"}.joinToString("\n"))){
            assertTrue(score,runCatching{NexusSignedSound.task(task().put("score",score),"E05",pin)}.isFailure)
        }
        assertTrue(runCatching{NexusSignedSound.task(task().put("instruction","First\nLast"),"E05",pin)}.isFailure)
        assertTrue(runCatching{NexusSignedSound.task(task().put("score","First\nLast").put("sections",3),"E05",pin)}.isFailure)
    }

    @Test fun noDroppedMaterialOrUnboundTiming(){
        for(bad in listOf(task().put("bpm",40.5),task().put("bpm",0),task().put("sections",2),
            task().put("score","First | second"),task().put("score",JSONArray()),task().put("originals",JSONArray().put("input")),
            task().put("notes",JSONArray().put(60)),task().apply{remove("beats")})){
            assertTrue(runCatching{NexusSignedSound.task(bad,"E05",pin)}.isFailure)
        }
    }
}
