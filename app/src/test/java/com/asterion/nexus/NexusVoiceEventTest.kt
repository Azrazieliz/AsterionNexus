package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceEventTest {
    private val rev="a".repeat(64)
    private fun info()=JSONObject().put("revision",rev).put("phoneCapacity",32).put("maximumSamples",48000)
        .put("sampleRate",48000).put("textBytes",1900).put("inventory",JSONArray().put(
            JSONObject().put("language","en").put("id",1).put("symbol","e")))
    private fun event()=JSONObject().put("phoneId",1).put("language","en").put("symbol","e")
        .put("label","Breath").put("recordingSha256","b".repeat(64)).put("performanceEvidence","c".repeat(64))
        .put("waveformEvidence","d".repeat(64)).put("qualityVerified",false).put("startSample",400).put("endSample",3200)
    @Test fun noInferredExpressionAppearsFromAnOrdinaryPhone(){
        val snapshot=NexusVoiceInventory.read(info(),rev)
        assertNull(snapshot.phones.single().event)
    }
    @Test fun selectedExpressionUsesActualAcquiredTokenAndRetainsOwnerDirection(){
        val snapshot=NexusVoiceInventory.read(info().put("vocalEvents",JSONArray().put(event())),rev)
        val phone=snapshot.phones.single()
        assertEquals("Breath",phone.event?.label)
        val line=NexusVoiceScore.line(snapshot,"Breath",listOf(NexusVoiceScore.Pick(phone,null,null)),false)
        val choice=NexusVoiceDirections.EventChoice(1,line)
        val plan=NexusVoiceDirections.Direction("e".repeat(64),rev,"","Breath",true,"1",0,16,null,false,event=choice)
        assertEquals(plan,NexusVoiceDirections.from(plan.wire()))
        assertEquals(1,NexusVoiceScript.rows(choice.line,false).single().getJSONArray("phones").getInt(0))
    }
    @Test fun changedRosterOrUnsupportedClaimCannotBecomeAnExpression(){
        assertThrows(IllegalArgumentException::class.java){
            NexusVoiceInventory.read(info().put("vocalEvents",JSONArray().put(event().put("symbol","other"))),rev)
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusVoiceInventory.read(info().put("vocalEvents",JSONArray().put(event().put("qualityVerified",true))),rev)
        }
    }
}
