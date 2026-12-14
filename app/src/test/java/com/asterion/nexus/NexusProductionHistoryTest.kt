package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusProductionHistoryTest{
    private val subject="a".repeat(64)
    private val grant="b".repeat(64)
    private val certificate="c".repeat(64)
    private val receipt="d".repeat(64)
    private fun next(row:JSONObject?)=NexusProductionHistory.request(row,subject,grant,certificate,2)
    private fun reply(request:JSONObject,status:String)=JSONObject(request.toString()).put("schema","asterion.retired-production/1")
        .put("receipt",receipt).put("status",status).put("historical",true).put("cached",false).put("published",false)

    @Test fun finiteAuthenticatedChainDoesNotReturnTheCaseOrStartOver(){
        val first=checkNotNull(next(null))
        assertEquals(0,first.getInt("index"))
        val proof=NexusProductionHistory.verify(first,reply(first,"unchanged").put("errors","private").put("original","private"))
        assertFalse(proof.has("errors"))
        assertFalse(proof.has("original"))
        val second=checkNotNull(next(proof))
        assertEquals(1,second.getInt("index"))
        assertEquals(receipt,second.getString("previous"))
        assertNull(next(NexusProductionHistory.verify(second,reply(second,"interrupted"))))
        assertTrue(runCatching{next(proof.put("candidateSha256",certificate))}.isFailure)
        assertTrue(runCatching{NexusProductionHistory.verify(first,reply(first,"unchanged").put("published",true))}.isFailure)
        assertTrue(runCatching{NexusProductionHistory.verify(first,reply(first,"unchanged").put("index",1))}.isFailure)
    }

    @Test fun onlyAProtectedRegressionTriggersRestoration(){
        val check=checkNotNull(next(null))
        for(status in listOf("unchanged","changed","interrupted","incomplete","regression")){
            val proof=NexusProductionHistory.verify(check,reply(check,status))
            val result=JSONObject().put("summary","development result")
            assertEquals(status=="regression",NexusProductionHistory.record(result,proof))
            assertEquals(receipt,result.getJSONObject(NexusProductionHistory.FIELD).getString("receipt"))
            if(status=="regression")assertTrue(runCatching{next(proof)}.isFailure)
        }
    }
}
