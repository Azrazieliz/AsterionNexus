package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeContinuationTest {
    private fun acquisition(sequence:Long,phase:String="acquisition")=JSONObject()
        .put("protocol","asterion.native-corpus-acquisition/1").put("sequence",sequence).put("phase",phase)
        .put("status",if(phase in setOf("complete","cancelled","rejected"))phase else "active")
    private fun creator(sequence:Long,phase:String,published:Boolean=false)=JSONObject()
        .put("protocol","asterion.native-creator/1").put("sequence",sequence).put("phase",phase).put("published",published)
    @Test fun lostResponseIsInspectedBeforeAdvancingTheRetainedNativeSequence(){
        var signed=4L;val calls=mutableListOf<String>()
        fun invoke(op:String):JSONObject{
            calls+=op
            if(op=="advance")signed++
            if(op=="advance"&&signed==5L)throw java.io.IOException("Lost after native checkpoint")
            return acquisition(signed,if(signed==6L)"complete" else "acquisition")
        }
        assertTrue(runCatching{NexusNativeContinuation.run(false,false,{true},::invoke){true}}.isFailure)
        assertEquals(5L,signed)
        val result=NexusNativeContinuation.run(false,false,{true},::invoke){true}
        assertEquals(listOf("inspect","advance","inspect","advance"),calls)
        assertEquals(6L,signed);assertEquals(NexusNativeContinuation.End.BOUNDARY,result.end)
    }
    @Test fun ownerPauseAtReceiptPreventsTheNextSlice(){
        val calls=mutableListOf<String>()
        val result=NexusNativeContinuation.run(false,false,{true},{op->calls+=op;acquisition(1)}){false}
        assertEquals(listOf("inspect"),calls);assertEquals(NexusNativeContinuation.End.PAUSED,result.end)
    }
    @Test fun noProgressBacksOffRatherThanLooping(){
        val calls=mutableListOf<String>()
        val result=NexusNativeContinuation.run(false,false,{true},{op->calls+=op;acquisition(1)}){true}
        assertEquals(listOf("inspect","advance"),calls);assertEquals(NexusNativeContinuation.End.WAITING,result.end)
    }
    @Test fun activationBudgetContinuesTheSameJobWithoutInventingCompletion(){
        val calls=mutableListOf<String>()
        val result=NexusNativeContinuation.run(false,false,{false},{op->calls+=op;acquisition(8)}){true}
        assertEquals(listOf("inspect"),calls);assertEquals(NexusNativeContinuation.End.CONTINUE,result.end)
    }
    @Test fun backgroundCreatorStopsBeforeNewPublication(){
        val calls=mutableListOf<String>();var seq=3L
        val result=NexusNativeContinuation.run(true,false,{true},{op->
            calls+=op;if(op=="advance")seq++
            creator(seq,if(seq==3L)"review" else "publication")
        }){true}
        assertEquals(listOf("inspect","advance"),calls)
        assertEquals("publication",result.receipt.getString("phase"))
        assertFalse(result.receipt.getBoolean("published"));assertEquals(NexusNativeContinuation.End.BOUNDARY,result.end)
    }
    @Test fun cancellationSuccessRequiresActualNativeCancellation(){
        for(cancelled in listOf(true,false)){
            val calls=mutableListOf<String>()
            val result=NexusNativeContinuation.run(true,true,{true},{op->
                calls+=op;creator(4,if(op=="cancel"&&cancelled)"cancelled" else "complete",!cancelled)
            }){true}
            assertEquals(listOf("inspect","cancel"),calls)
            assertEquals(if(cancelled)NexusNativeContinuation.End.CANCELLED else NexusNativeContinuation.End.BOUNDARY,result.end)
        }
    }
    @Test fun staleWorkerCannotRevivePausedOrSupersededGeneration(){
        val record=JSONObject().put("generation",3L).put("state","running")
        assertTrue(NexusNativeAcquisitionJobs.active(record,3))
        assertFalse(NexusNativeAcquisitionJobs.active(record,2))
        for(state in listOf("paused","blocked","boundary","cancelled")){
            record.put("state",state);assertFalse(NexusNativeAcquisitionJobs.active(record,3))
        }
    }
    @Test fun recoveryOnlyRequeuesExactActiveHostActivations(){
        val record=JSONObject().put("id","a".repeat(64)).put("family","b".repeat(64))
            .put("generation",3L).put("mode","advance")
        for(state in listOf("queued","running","waiting")){
            record.put("state",state)
            assertTrue(NexusNativeAcquisitionJobs.recoverable(record))
            assertTrue(NexusNativeAcquisitionJobs.recoverable(JSONObject(record.toString()).put("mode","cancel")))
            assertTrue(NexusNativeAcquisitionJobs.recoverable(JSONObject(record.toString()).put("mode","start")))
        }
        for(state in listOf("paused","blocked","boundary","cancelled","withdrawn","unknown")){
            assertFalse(NexusNativeAcquisitionJobs.recoverable(JSONObject(record.toString()).put("state",state)))
        }
        record.put("state","queued")
        assertFalse(NexusNativeAcquisitionJobs.recoverable(JSONObject(record.toString()).put("generation",0L)))
        assertFalse(NexusNativeAcquisitionJobs.recoverable(JSONObject(record.toString()).put("family","invalid")))
        assertFalse(NexusNativeAcquisitionJobs.recoverable(JSONObject(record.toString()).put("mode","publish")))
        assertFalse(NexusNativeAcquisitionJobs.recoverable(JSONObject(record.toString()).put("unreadable",true)))
    }
    @Test fun onlyUndispatchedStartCanBeWithdrawnWithoutNativeCancellation(){
        val start=JSONObject().put("mode","start").put("startAttempted",false)
        assertTrue(NexusNativeAcquisitionJobs.canWithdrawStart(start))
        assertFalse(NexusNativeAcquisitionJobs.canWithdrawStart(JSONObject(start.toString()).put("startAttempted",true)))
        assertFalse(NexusNativeAcquisitionJobs.canWithdrawStart(JSONObject().put("mode","start")))
        assertFalse(NexusNativeAcquisitionJobs.canWithdrawStart(JSONObject(start.toString()).put("mode","advance")))
    }
    @Test fun preparationRecoveryRetainsOnlyActiveExactSelections(){
        val j=JSONObject().put("id","job").put("collection","source").put("inventoryKey","inventory")
            .put("snapshotRequestId","snapshot").put("generation",1L)
        for(state in listOf("queued","running")){
            j.put("state",state);assertTrue(NexusNativePreparation.recoverable(j))
        }
        for(state in listOf("paused","blocked","prepared","cancelled")){
            j.put("state",state);assertFalse(NexusNativePreparation.recoverable(j))
        }
        j.put("state","queued");j.remove("snapshotRequestId");assertFalse(NexusNativePreparation.recoverable(j))
    }
    @Test fun batchOnlyResumesExplicitlySelectedDistinctNativeFamilies(){
        fun job(id:Char,family:Char,state:String,mode:String="advance")=JSONObject()
            .put("id",id.toString().repeat(64)).put("family",family.toString().repeat(64))
            .put("state",state).put("mode",mode)
        val a=job('a','1',"paused");val b=job('b','2',"blocked");val other=job('c','1',"paused")
        val terminal=job('d','3',"boundary");val cancelling=job('e','4',"waiting","cancel")
        val rows=listOf(a,b,other,terminal,cancelling)
        fun select(vararg ids:JSONObject)=NexusNativeAcquisitionJobs.batchRoster(rows,ids.map{it.getString("id")},"resume")
        assertEquals(listOf(a,b),select(a,b))
        assertTrue(runCatching{select(a,other)}.isFailure)
        assertTrue(runCatching{select(a,a)}.isFailure)
        assertTrue(runCatching{select(terminal)}.isFailure)
        assertTrue(runCatching{select(cancelling)}.isFailure)
        assertTrue(runCatching{select()}.isFailure)
        assertTrue(NexusNativeAcquisitionJobs.batchEligible(cancelling,"pause"))
        assertFalse(NexusNativeAcquisitionJobs.batchEligible(terminal,"pause"))
    }
    @Test fun retainedOpeningOnlyReusesIdenticalOwnerConfiguration(){
        val pin="a".repeat(64)
        val j=JSONObject().put("kind","acquisition").put("grantPin",pin).put("mode","advance").put("state","paused")
        assertTrue(NexusNativeAcquisitionJobs.reusableOpening(j,pin))
        assertFalse(NexusNativeAcquisitionJobs.reusableOpening(j,"b".repeat(64)))
        assertFalse(NexusNativeAcquisitionJobs.reusableOpening(JSONObject(j.toString()).put("kind","creator"),pin))
        assertFalse(NexusNativeAcquisitionJobs.reusableOpening(JSONObject(j.toString()).put("mode","cancel"),pin))
        assertFalse(NexusNativeAcquisitionJobs.reusableOpening(JSONObject(j.toString()).put("state","withdrawn"),pin))
        assertFalse(NexusNativeAcquisitionJobs.reusableOpening(JSONObject(j.toString()).put("unreadable",true),pin))
        assertEquals("E09-"+pin+".asterion",NexusNativeMigration.exactWorkingName("E09",pin))
        assertTrue(runCatching{NexusNativeMigration.exactWorkingName("E09","latest")}.isFailure)
        assertTrue(runCatching{NexusNativeMigration.exactWorkingName("K01",pin)}.isFailure)
    }
    @Test fun publicGrantChangesCannotRetargetBackgroundAuthority(){
        val admission=NexusNativeTaskOptions.Admission(JSONObject().put("trustedKeys",JSONObject().put("owner","public")),
            JSONObject().put("work",10),4096,8192,16384)
        val g=NexusNativeAcquisition.Grant(admission,"source","a".repeat(64),JSONObject().put("rights","one"),
            JSONObject().put("selection","exact"),"job",JSONObject().put("objective","original"),64,4096,8192,16384,1,
            JSONObject().put("development","frozen"))
        val pin=NexusNativeAcquisitionJobs.grantPin(g)
        val changes=listOf(g.copy(job="other"),g.copy(namespace="another"),g.copy(revision="b".repeat(64)),
            g.copy(trust=admission.copy(maximumScratchWriteBytes=32768)),
            g.copy(trust=admission.copy(accelerationQualifications=JSONObject().put("new","authority"))),
            g.copy(configuration=JSONObject().put("rights","two")),g.copy(request=JSONObject().put("objective","changed")),
            g.copy(evaluationBindings=JSONObject().put("development","new")),g.copy(pageSize=128),g.copy(originals=2))
        changes.forEach{assertNotEquals(pin,NexusNativeAcquisitionJobs.grantPin(it))}
        assertEquals(pin,NexusNativeAcquisitionJobs.grantPin(g.copy()))
    }
}
