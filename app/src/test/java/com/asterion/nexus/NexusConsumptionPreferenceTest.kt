package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class NexusConsumptionPreferenceTest {
    private val p=NexusConsumptionPreference
    @Test fun deliberatePurposeIsScopedAndNotAssumedFromARevisit() {
        fun report(purpose:String,scope:Map<String,String>,stamp:Long)=NexusConsumptionPreference.Report("event-$stamp",purpose,scope,stamp)
        val appreciation=report(p.APPRECIATION,emptyMap(),1)
        val translation=report("translation",mapOf("task" to "translation"),2)
        assertEquals(appreciation,p.appreciation(listOf(appreciation,translation),emptyMap()))
        assertNull(p.appreciation(listOf(appreciation,translation),mapOf("task" to "translation")))
        assertNull(p.appreciation(listOf(report("inspection",emptyMap(),3)),emptyMap()))
        assertNull(p.appreciation(listOf(appreciation,report("reference",mapOf("project" to "art"),4),
            report(p.APPRECIATION,mapOf("purpose" to "leisure"),5)),mapOf("project" to "art","purpose" to "leisure")))
    }
    @Test fun weakPositiveTransferNeedsIndependentActualLaterOutcomes(){
        val trials=(1..30).map{i->NexusConsumptionPreference.Trial("group-$i","report-$i","later-$i","model",0.6,50,80)}
        val fit=p.fit(trials,"model",0.6)!!
        assertEquals(7.5,fit.offset,0.01);assertEquals(30,fit.cohorts)
        assertNull(p.fit(trials.take(4),"model",0.6))
        assertNull(p.fit(trials.map{it.copy(cohort="copy")},"model",0.6))
        assertNull(p.fit(trials.map{it.copy(feedback="same feedback")},"model",0.6))
        assertNull(p.fit(trials.map{it.copy(actual=20)},"model",0.6))
        assertNull(p.fit(trials,"other-model",0.6))
        assertNull(p.fit(trials,"model",0.9))
    }
    @Test fun signedOwnerTestimonyIsNotAPlaybackMarkerOrAScore(){
        val contract=NexusPreferencePeerContract
        val row=JSONObject().put("schema",contract.SCHEMA).put("domain","Books").put("eventId","123e4567-e89b-12d3-a456-426614174000")
            .put("expectedAuthority","123e4567-e89b-12d3-a456-426614174001").put("expectedRevision",8L).put("ownerConfirmed",true)
            .put("sha256","a".repeat(64)).put("action","return").put("purpose","translation").put("observedAt",100L)
        val result=contract.consumption(row,200L)
        assertEquals("translation",result.purpose);assertEquals("return",result.action)
        assertTrue(contract.CONSUMPTION in contract.operations)
        for(invalid in listOf(JSONObject(row.toString()).put("score",80),JSONObject(row.toString()).put("ownerConfirmed",false),
            JSONObject(row.toString()).put("action","auto-play"),JSONObject(row.toString()).put("purpose","assumed-appreciation"),
            JSONObject(row.toString()).apply{remove("expectedAuthority")},JSONObject(row.toString()).put("consumptionCorroboration","verified")))
            assertTrue(runCatching{contract.consumption(invalid,200L)}.isFailure)
    }
}
