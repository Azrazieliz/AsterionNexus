package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusIndependentVoiceExpressionTest {
    private val source="a".repeat(64)
    private fun phone(id:Int,label:String,start:Long,end:Long)=NexusVoiceInventory.Phone(
        "en",id,"event-$id",NexusVoiceInventory.Event(label,source,start,end))
    private fun acquired(vararg phones:NexusVoiceInventory.Phone)=NexusVoiceInventory.Snapshot(
        12,48000,48000,phones.toList(),128)
    private fun history(phones:List<Int>,finished:Boolean=true)=NexusIndependentVoiceExpression.History(phones,finished)
    @Test fun developsUntriedTransitionsAfterAllSingleEventsHaveBeenCompleted(){
        val inventory=acquired(phone(1,"breath",0,200),phone(2,"sigh",220,540))
        val singles=listOf(history(listOf(1)),history(listOf(2)))
        val first=NexusIndependentVoiceExpression.select(inventory,singles,"seed")!!
        assertEquals(2,first.size);assertEquals(setOf(1,2),first.toSet())
        val script=NexusIndependentVoiceExpression.script(inventory,first)
        val rows=NexusVoiceScript.rows(script,false)
        assertEquals(first,rows.map{it.getJSONArray("phones").getInt(0)})
        val other=NexusIndependentVoiceExpression.select(inventory,singles+history(first),"seed")!!
        assertEquals(first.reversed(),other)
        val longer=NexusIndependentVoiceExpression.select(inventory,singles+history(first)+history(other),"seed")!!
        assertEquals(3,longer.size)
        assertNotEquals(longer[0],longer[1]);assertNotEquals(longer[1],longer[2])
    }
    @Test fun failedOrUnseenContentDoesNotBecomeACompletedCreativeSource(){
        val inventory=acquired(phone(1,"breath",0,200),phone(2,"sigh",220,540))
        assertEquals(listOf(2),NexusIndependentVoiceExpression.select(inventory,listOf(history(listOf(1),false)),"seed"))
        assertNull(NexusIndependentVoiceExpression.select(inventory,listOf(history(listOf(1),false),history(listOf(2),false)),"seed"))
        assertNull(NexusIndependentVoiceExpression.select(acquired(phone(1,"breath",0,200)),listOf(history(listOf(1))),"seed"))
        assertThrows(IllegalStateException::class.java){NexusIndependentVoiceExpression.script(inventory,listOf(9))}
    }
    @Test fun retainedSpeechTimelineMustActuallyConsumeEachPlannedPhone(){
        val row=JSONObject().put("timeline",JSONObject().put("end",200).put("segments",JSONArray()
            .put(JSONObject().put("phone",2).put("start",0).put("end",200))))
        NexusIndependentVoiceExpression.verifyPhrase(row,2)
        assertThrows(IllegalArgumentException::class.java){NexusIndependentVoiceExpression.verifyPhrase(row,1)}
        val timeline=JSONObject().put("chain","b".repeat(64))
        val receipt=JSONObject().put("originalExpressionPhones",JSONArray(listOf(2,1))).put("phraseTimeline",timeline)
            .put("originalExpressionTimelineDigest",NexusCorpusProtocol.digest(timeline))
        NexusIndependentVoiceExpression.verifyRetained(receipt,listOf(2,1))
        assertThrows(IllegalArgumentException::class.java){NexusIndependentVoiceExpression.verifyRetained(receipt,listOf(1,2))}
    }
}
