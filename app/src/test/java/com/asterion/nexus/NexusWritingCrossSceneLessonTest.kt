package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWritingCrossSceneLessonTest {
    private fun row(first:String,second:String,origin:Long,root:String="a".repeat(64),projection:String="b".repeat(64)):JSONObject {
        val p=NexusCorpusProtocol;val mid=origin+p.utf8(first).size;val end=mid+p.utf8(second).size
        return JSONObject().put("source",JSONObject().put("originalSha256",root).put("projectionSha256",projection)
            .put("prefixStart",origin).put("targetStart",mid).put("targetEnd",end).put("prefixSha256",p.digest(first)).put("targetSha256",p.digest(second)))
            .put("prefix",first).put("target",second).put("first",first).put("second",second)
            .put("firstStart",origin).put("firstEnd",mid).put("secondStart",mid).put("secondEnd",end)
    }
    @Test fun exactEarlierStateCompetesWithLaterDistinctStateInActualRoleDocuments(){
        val earlier=row("A lamp stood nearby.","手紙を隠した。",0)
        val later=row("The visitor arrived.","The door remained open.",600)
        val proof=JSONObject().put("schema",NexusWritingNarrativeLesson.SCENE_SCHEMA)
            .put("account","11111111-1111-4111-8111-111111111111").put("approval","c".repeat(64))
            .put("foundation",JSONObject().put("checkpointSha256","d".repeat(64)))
            .put("rows",org.json.JSONArray(listOf(earlier,later)))
        val fields=NexusWritingLibraryTeacher.verify(proof)
        assertEquals("手紙を隠した。",fields[0].split('\n')[3])
        assertTrue(fields[0].split('\n')[2].contains("The visitor arrived."))
        assertTrue(fields[1].split('\n')[7].contains("手紙を隠した。"))
        assertEquals("手紙を隠した。",fields[3].split('\n')[4])
        assertEquals("contradicted",fields[2].split('\n')[5])
        val wrong=row("The visitor arrived.","The door remained open.",600,root="f".repeat(64))
        assertNull(NexusWritingNarrativeLesson.earlierScene(listOf(earlier,wrong),1))
        assertTrue(runCatching{NexusWritingLibraryTeacher.verify(proof.put("rows",org.json.JSONArray(listOf(earlier,wrong))))}.isFailure)
    }
}
