package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeCollectionContinuationTest {
    private val taxonomy=JSONObject().put("namespace","K07").put("revision","a".repeat(64))
    private val scope=NexusNativeCollectionContinuation.Scope("collection-test","E09","b".repeat(64),taxonomy,2)
    private fun base()=JSONObject().put("protocol","asterion.native-collection/1").put("run","collection-test")
    private fun inspect(entries:Int=2,enumerated:Boolean=true,counts:JSONObject=JSONObject().put("associated",entries),
        complete:Boolean=false,status:String="active")=base().put("producer","E09").put("producerRevision","b".repeat(64))
        .put("taxonomy",taxonomy).put("status",status).put("entries",entries).put("enumerated",enumerated)
        .put("expected",2).put("counts",counts).put("approvedSubsetComplete",complete).put("populationComplete",false)
    @Test fun onlyActualNativeSweepCompletesApprovedSubset(){
        val calls=mutableListOf<String>()
        var swept=false
        val result=NexusNativeCollectionContinuation.run(scope,false,{true},{q->
            val op=q.getString("operation");calls.add(op)
            when(op){
                "inspect"->inspect(complete=swept)
                "sweep"->{swept=true;base().put("approvedSubsetComplete",true)}
                else->error(op)
            }
        },{true})
        assertEquals(listOf("inspect","sweep","inspect"),calls)
        assertEquals(NexusNativeContinuation.End.BOUNDARY,result.end)
        assertTrue(result.receipt.getBoolean("approvedSubsetComplete"))
        assertFalse(result.receipt.getBoolean("populationComplete"))
    }
    @Test fun missingEvidenceRemainsIncomplete(){
        val current=inspect(counts=JSONObject().put("unavailable",2))
        val result=NexusNativeCollectionContinuation.run(scope,false,{true},{q->
            when(q.getString("operation")){
                "inspect"->JSONObject(current.toString())
                "sweep"->base().put("maintenanceRequired",true).put("approvedSubsetComplete",false)
                "list"->base().put("entries",org.json.JSONArray()).put("complete",true)
                else->error("unexpected")
            }
        },{true})
        assertTrue(result.receipt.getBoolean("incomplete"))
        assertFalse(result.receipt.getBoolean("approvedSubsetComplete"))
    }
    @Test fun cancellationNeedsNativeReadback(){
        val result=NexusNativeCollectionContinuation.run(scope,true,{true},{q->
            inspect(status=if(q.getString("operation")=="cancel")"cancelled" else "active")
        },{true})
        assertEquals(NexusNativeContinuation.End.CANCELLED,result.end)
    }
    @Test fun lostHostGenerationStopsBeforeNativeAdvance(){
        val result=NexusNativeCollectionContinuation.run(scope,false,{true},{q->
            assertEquals("inspect",q.getString("operation"));inspect()
        },{false})
        assertEquals(NexusNativeContinuation.End.PAUSED,result.end)
    }
    @Test fun enumerationIsBoundedAndExact(){
        var pages=0
        val result=NexusNativeCollectionContinuation.run(scope,false,{pages<2},{q->
            when(q.getString("operation")){
                "inspect"->inspect(0,false,JSONObject())
                "enumerate"->{pages++;inspect(pages,pages==2,JSONObject().put("pending",pages))}
                else->error("unexpected")
            }
        },{true})
        assertEquals(NexusNativeContinuation.End.CONTINUE,result.end)
        assertEquals(2,result.receipt.getInt("entries"))
    }
    @Test fun wholePopulationClaimAndMismatchedCountsAreRejected(){
        for(report in listOf(inspect().put("populationComplete",true),
            inspect().put("counts",JSONObject().put("associated",1)),
            inspect().put("run","another"))){
            try{scope.inspect(report);fail("Invalid scope accepted")}catch(_:IllegalArgumentException){}
        }
    }
}
