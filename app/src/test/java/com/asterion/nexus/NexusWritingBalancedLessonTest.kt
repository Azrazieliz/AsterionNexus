package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWritingBalancedLessonTest {
    @Test fun sameObservedPremiseHasThreeDistinctClaimsAndNoCreativePlanLeakage(){
        val rows=listOf(JSONObject().put("first","The lamp was dim.").put("second","The curtain moved."),
            JSONObject().put("first","風が止んだ。").put("second","扉が閉じた。"))
        val forms=NexusWritingNarrativeLesson.documents(rows,expanded=true,contrast=true)
        val continuity=forms[2].lines().chunked(3)
        assertEquals(6,continuity.size)
        for(group in continuity.groupBy{it[0]}.values){
            assertEquals(3,group.size);assertEquals(setOf("entailed","contradicted","unknown"),group.map{it[2]}.toSet())
            assertEquals(3,group.map{it[1]}.distinct().size)
        }
        val unknown=continuity.first{it[0].contains("The lamp")&&it[2]=="unknown"}
        assertFalse(unknown[0].contains("扉が閉じた。"));assertTrue(unknown[1].contains("扉が閉じた。"))
        val refs=listOf("one","two","three","four");val bytes=forms.map(NexusCorpusProtocol::utf8)
        val boundary=NexusWritingNarrativeLesson.CONTRAST_BOUNDARY+" Evidence "+"a".repeat(64)
        val pinned=NexusWritingIntake.inspect(refs,bytes,boundary)
        val asset=listOf(java.io.File("src/main/assets"),java.io.File("app/src/main/assets"))
            .map{java.io.File(it,NexusWritingIntake.ASSET)}.first{it.isFile}.readBytes()
        val request=NexusWritingIntake.request(asset,refs,bytes,boundary,pinned)
        assertEquals(6,pinned.records)
        for(i in 36 until 42){
            val row=request.getJSONArray("samples").getJSONObject(i)
            val values=row.getJSONObject("fields").getJSONObject("plan_tokens").getJSONArray("values")
            val expected=listOf(1)+NexusCorpusProtocol.utf8(NexusWritingNarrativeLesson.ENTAILMENT_ARGUMENT).map{(it.toInt()and 255)+8}+2
            assertEquals(expected,expected.indices.map(values::getInt));assertTrue((expected.size until values.length()).all{values.getInt(it)==0})
        }
    }
}
