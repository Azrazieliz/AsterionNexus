package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeProductionContinuationTest{
    private val id="action-test"
    private val spec="a".repeat(64)
    private fun report(status:String,stage:Long=0,specification:String=spec)=JSONObject()
        .put("protocol","asterion.action-task/1").put("canonicalPublication",false)
        .put("task",JSONObject().put("id",id).put("spec",specification).put("status",status)
            .put("stage",stage).put("checkpoint",if(stage==0L)"b".repeat(64) else "c".repeat(64)))
    @Test fun executionInspectsActualCompletion(){
        val requests=mutableListOf<String>();var done=false
        val result=NexusNativeProductionContinuation.run(id,spec,false,{true},{op->
            requests.add(op)
            if(op=="run"){done=true;JSONObject()}else report(if(done)"completed" else "queued",if(done)1L else 0L)
        }){true}
        assertEquals(NexusNativeContinuation.End.BOUNDARY,result.end)
        assertEquals(listOf("state","run","state"),requests)
    }
    @Test fun completedOutputIsNotCancelledByStoppingBackgroundWork(){
        val requests=mutableListOf<String>()
        val result=NexusNativeProductionContinuation.run(id,spec,true,{true},{op->requests.add(op);report("completed")}){true}
        assertEquals(NexusNativeContinuation.End.BOUNDARY,result.end)
        assertEquals(listOf("state"),requests)
    }
    @Test fun runningLeaseIsRecoveredOnlyByNativeRuntime(){
        val requests=mutableListOf<String>()
        val result=NexusNativeProductionContinuation.run(id,spec,false,{true},{op->requests.add(op);report("running")}){true}
        assertEquals(NexusNativeContinuation.End.WAITING,result.end)
        assertEquals(listOf("state","recover"),requests)
    }
    @Test fun changedSpecificationCannotAdvance(){
        val requests=mutableListOf<String>()
        assertTrue(runCatching{NexusNativeProductionContinuation.run(id,spec,false,{true},{op->
            requests.add(op);report("queued",specification="d".repeat(64))
        }){true}}.isFailure)
        assertEquals(listOf("state"),requests)
    }
    @Test fun supersededGenerationCannotAdvance(){
        val requests=mutableListOf<String>()
        val result=NexusNativeProductionContinuation.run(id,spec,false,{true},{op->requests.add(op);report("queued")}){false}
        assertEquals(NexusNativeContinuation.End.PAUSED,result.end)
        assertEquals(listOf("state"),requests)
    }
}
