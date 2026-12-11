package com.asterion.nexus

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class NexusNativeResearchContinuationTest {
    private val objective=NexusNativeResearchContinuation.Objective("add-series","Example","en")
    private val scope=NexusNativeResearchContinuation.Scope("research-id","producer","a".repeat(64),objective)
    private fun report(phase:String,sequence:Long)=JSONObject()
        .put("protocol","asterion.native-research/1").put("run",scope.run).put("producer",scope.namespace)
        .put("producerRevision",scope.revision).put("phase",phase).put("sequence",sequence)
        .put("objective",objective.json()).put("submission",JSONObject.NULL).put("researchComplete",false)
        .put("canonicalWrite",false).put("externalCanonicalWrite",false).put("proposal",JSONObject().put("candidates",JSONArray()))
    @Test fun investigationStopsAtActualOwnerReviewAndNeverSubmits(){
        val calls=mutableListOf<String>()
        val receipts=mutableListOf<JSONObject>()
        val result=NexusNativeResearchContinuation.run(scope,false,{true},{q->
            val op=q.getString("operation");calls.add(op)
            when(calls.size){
                1->report("investigating",2)
                2->{assertEquals(2L,q.getLong("expectedSequence"));report("awaiting-host",3)}
                3->{assertEquals(3L,q.getLong("expectedSequence"));report("review",4)}
                else->error("Owner approval boundary crossed")
            }
        }){receipts.add(it);true}
        assertEquals(listOf("inspect","advance","advance"),calls)
        assertEquals(NexusNativeContinuation.End.BOUNDARY,result.end)
        assertTrue(result.receipt.getBoolean("reviewReady"))
        assertFalse(result.receipt.getBoolean("researchComplete"))
        assertFalse(result.receipt.getBoolean("authoritativeLiveState"))
        assertEquals(3,receipts.size)
    }
    @Test fun alreadySubmittedOrApprovedJournalNeverAdvancesAutomatically(){
        for(phase in listOf("review","submitted","approved","admitting","admitted","complete","cancelled")){
            var calls=0
            val result=NexusNativeResearchContinuation.run(scope,false,{true},{q->
                calls++;assertEquals("inspect",q.getString("operation"));report(phase,1)
            }){true}
            assertEquals(1,calls);assertEquals(NexusNativeContinuation.End.BOUNDARY,result.end)
        }
    }
    @Test fun uncertainStartInspectsBeforeRecreatingOnlyMissingExactRun(){
        val calls=mutableListOf<String>()
        NexusNativeResearchContinuation.startOrInspect(scope,true){q->
            calls.add(q.getString("operation"));report("review",7)
        }
        assertEquals(listOf("inspect"),calls);calls.clear()
        NexusNativeResearchContinuation.startOrInspect(scope,true){q->
            val op=q.getString("operation");calls.add(op)
            if(op=="inspect")throw IOException("E_UNAVAILABLE: actual research checkpoint")
            assertEquals("Example",q.getString("reference"));report("investigating",1)
        }
        assertEquals(listOf("inspect","start"),calls);calls.clear()
        assertTrue(runCatching{NexusNativeResearchContinuation.startOrInspect(scope,true){q->
            calls.add(q.getString("operation"));throw IOException("E_INTEGRITY: damaged checkpoint")
        }}.isFailure)
        assertEquals(listOf("inspect"),calls)
    }
    @Test fun boundedActivationsAndSequenceChecksPreserveCurrentRun(){
        var n=0L
        val result=NexusNativeResearchContinuation.run(scope,false,{true},{report("investigating",n++)}){true}
        assertEquals(17L,n);assertEquals(NexusNativeContinuation.End.CONTINUE,result.end)
        assertTrue(runCatching{scope.check(report("review",1).put("producerRevision","b".repeat(64)))}.isFailure)
        assertTrue(runCatching{scope.check(report("review",1).put("objective",objective.json().put("reference","Other")))}.isFailure)
        assertTrue(runCatching{scope.request("submit")}.isFailure)
    }
    @Test fun onlyActualNativeCancellationIsReported(){
        var n=0
        val result=NexusNativeResearchContinuation.run(scope,true,{true},{q->
            if(n++==0)report("review",2) else {
                assertEquals("cancel",q.getString("operation"));report("cancelled",3)
            }
        }){true}
        assertEquals(NexusNativeContinuation.End.CANCELLED,result.end)
        assertTrue(runCatching{NexusNativeResearchContinuation.run(scope,true,{true},{report("approved",1)}){true}}.isFailure)
    }
    private fun submitted(phase:String,sequence:Long)=report(phase,sequence).put("submission",JSONObject()
        .put("body",JSONObject().put("protocol","asterion.research-owner-submission/1").put("ownerAuthorized",true)
            .put("run",scope.run).put("producer",scope.namespace).put("revision",scope.revision))
        .put("proof",JSONObject().put("signature","native proof fixture")))
    @Test fun explicitReviewedLearningStopsBeforeCanonicalAdmission(){
        val first=submitted("submitted",2);val pin=checkNotNull(NexusNativeResearchContinuation.submissionPin(first))
        val calls=mutableListOf<String>()
        val result=NexusNativeResearchContinuation.runReviewed(scope,"learn",pin,{true},{q->
            val op=q.getString("operation");calls.add(op)
            if(op=="inspect")first else submitted("approved",3)
        }){true}
        assertEquals(listOf("inspect","advance"),calls)
        assertEquals(NexusNativeContinuation.End.BOUNDARY,result.end)
        assertEquals("admit",NexusNativeResearchContinuation.reviewedAction(result.receipt))
        assertFalse(result.receipt.getBoolean("canonicalWrite"))
    }
    @Test fun separatelyAuthorizedAdmissionUsesOnlyFrozenSignedRoster(){
        val first=submitted("approved",3);val pin=checkNotNull(NexusNativeResearchContinuation.submissionPin(first))
        val calls=mutableListOf<String>()
        val result=NexusNativeResearchContinuation.runReviewed(scope,"admit",pin,{true},{q->
            val op=q.getString("operation");calls.add(op)
            when(calls.size){1->first;2->submitted("admitting",4).put("canonicalWrite",true)
                else->submitted("admitted",5).put("canonicalWrite",true).put("admission",JSONObject().put("constructionQueue",JSONObject()))}
        }){true}
        assertEquals(listOf("inspect","admit","admit"),calls)
        assertTrue(result.receipt.getBoolean("constructionQueueRetained"))
        assertTrue(result.receipt.getBoolean("canonicalWrite"))
        assertTrue(runCatching{NexusNativeResearchContinuation.runReviewed(scope,"admit","d".repeat(64),{true},{first}){true}}.isFailure)
    }

}
