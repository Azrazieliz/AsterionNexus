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
        .put("sourceRecovery",JSONArray())
        .put("canonicalWrite",false).put("externalCanonicalWrite",false).put("proposal",JSONObject().put("candidates",JSONArray()))
    @Test fun retainedReviewMustMatchItsRunGrantObjectiveAndProducer(){
        val run="research-00000000-0000-4000-8000-000000000001"
        val grant="b".repeat(64)
        val family=NexusCorpusProtocol.digest("research:"+grant)
        val original=report("review",4).put("run",run)
        val job=JSONObject().put("kind","research").put("state","boundary").put("job",run)
            .put("grantPin",grant).put("family",family).put("id",NexusCorpusProtocol.digest(family+":"+run))
            .put("namespace",scope.namespace).put("revision",scope.revision).put("researchObjective",objective.json())
            .put("receipt",NexusNativeResearchContinuation.summary(original))
        assertTrue(NexusResearchReviewNotice.ready(job))
        assertEquals(job.getString("id"),NexusNativeJobPresentation.shelf(sequenceOf(job)).entries.single().id)
        fun copy()=JSONObject(job.toString())
        for((field,value) in listOf("run" to "different","producerRevision" to "d".repeat(64),
            "producer" to "elsewhere","phase" to "submitted","sequence" to "4","reviewReady" to "true",
            "authoritativeLiveState" to true,"submissionPin" to "c".repeat(64))){
            val other=copy();other.getJSONObject("receipt").put(field,value)
            assertFalse(field,NexusResearchReviewNotice.ready(other))
            assertEquals(field,0,NexusNativeJobPresentation.shelf(sequenceOf(other)).count)
        }
        assertFalse(NexusResearchReviewNotice.ready(copy().put("state","running")))
        assertFalse(NexusResearchReviewNotice.ready(copy().put("grantPin","f".repeat(64))))
        assertFalse(NexusResearchReviewNotice.ready(copy().put("researchObjective",objective.json().put("reference","Different"))))
        val update=copy().put("researchObjective",NexusNativeResearchContinuation.Objective("update-characters","SE0041","en").json())
        update.getJSONObject("receipt").put("objective",JSONObject().put("mode","update-characters")
            .put("seriesScope","SE0041").put("locale","en"))
        assertTrue(NexusResearchReviewNotice.ready(update))
        update.getJSONObject("receipt").getJSONObject("objective").put("seriesScope","SE0042")
        assertFalse(NexusResearchReviewNotice.ready(update))
    }
    @Test fun confirmationCannotBeRetargetedWithinTheSameJobOrAction(){
        val run="research-00000000-0000-4000-8000-000000000001"
        val grant="b".repeat(64)
        val family=NexusCorpusProtocol.digest("research:"+grant)
        val signed=submitted("approved",4).put("run",run)
        signed.getJSONObject("submission").getJSONObject("body").put("run",run)
        val job=JSONObject().put("kind","research").put("state","boundary").put("job",run)
            .put("grantPin",grant).put("family",family).put("id",NexusCorpusProtocol.digest(family+":"+run))
            .put("namespace",scope.namespace).put("revision",scope.revision).put("researchObjective",objective.json())
            .put("generation",1L).put("receipt",NexusNativeResearchContinuation.summary(signed))
        val choice=checkNotNull(NexusNativeResearchContinuation.reviewRequest(job))
        fun copy()=JSONObject(job.toString())
        choice.requireCurrent(copy())
        assertEquals("admit",choice.action)
        fun rejects(changed:JSONObject)=assertThrows(IllegalArgumentException::class.java){choice.requireCurrent(changed)}
        rejects(copy().put("state","running"))
        rejects(copy().put("generation",2))
        rejects(copy().put("generation","1"))
        for((field,value) in listOf("submissionPin" to "c".repeat(64),"phase" to "admitting","sequence" to 5)){
            val other=copy();other.getJSONObject("receipt").put(field,value)
            assertEquals(choice.action,NexusNativeResearchContinuation.reviewRequest(other)?.action)
            rejects(other)
        }
        val other=copy()
        other.getJSONObject("receipt").getJSONObject("objective").put("reference","Other")
        other.getJSONObject("researchObjective").put("reference","Other")
        rejects(other)
        val receipt=job.getJSONObject("receipt")
        receipt.put("submissionPin","c".repeat(64))
        rejects(job) // mutating the old JSONObject cannot mutate the owner's frozen request
    }
    @Test fun policyPickerCannotRebindConstructionToAnotherAdmittedQueue(){
        val run="research-00000000-0000-4000-8000-000000000001"
        val grant="b".repeat(64)
        val family=NexusCorpusProtocol.digest("research:"+grant)
        val signed=submitted("admitted",7).put("run",run).put("canonicalWrite",true)
            .put("admission",JSONObject().put("constructionQueue",JSONObject().put("proof","retained")))
        signed.getJSONObject("submission").getJSONObject("body").put("run",run)
        val job=JSONObject().put("kind","research").put("state","boundary").put("job",run)
            .put("grantPin",grant).put("family",family).put("id",NexusCorpusProtocol.digest(family+":"+run))
            .put("namespace",scope.namespace).put("revision",scope.revision).put("researchObjective",objective.json())
            .put("generation",1L).put("receipt",NexusNativeResearchContinuation.summary(signed))
        val selected=checkNotNull(NexusNativeResearchContinuation.constructionRequest(job))
        val restored=checkNotNull(NexusNativeResearchContinuation.ConstructionRequest.restore(selected.save()))
        assertNull(NexusNativeResearchContinuation.ConstructionRequest.restore(selected.id))
        fun copy()=JSONObject(job.toString())
        restored.requireCurrent(copy())
        assertThrows(IllegalArgumentException::class.java){restored.requireCurrent(copy().put("generation",2))}
        for((field,value) in listOf("constructionQueuePin" to "a".repeat(64),"submissionPin" to "d".repeat(64),
            "sequence" to 8,"constructionQueueRetained" to false,"phase" to "admitting")){
            val changed=copy();changed.getJSONObject("receipt").put(field,value)
            assertThrows(IllegalArgumentException::class.java){restored.requireCurrent(changed)}
        }
        job.getJSONObject("receipt").remove("constructionQueuePin")
        assertNull(NexusNativeResearchContinuation.constructionRequest(job))
    }
    @Test fun reviewNoticeNeedsRealRosterAndNoPriorSubmissionOrWrite(){
        assertFalse(NexusNativeResearchContinuation.reviewReady(report("review",4).put("proposal",JSONObject())))
        assertFalse(NexusNativeResearchContinuation.reviewReady(report("review",4).put("canonicalWrite",true)))
        assertFalse(NexusNativeResearchContinuation.reviewReady(report("review",4).put("externalCanonicalWrite",true)))
        assertFalse(NexusNativeResearchContinuation.reviewReady(submitted("review",4)))
        assertFalse(NexusNativeResearchContinuation.reviewReady(report("review",4).put("recoveryRequiresReplan","false")))
    }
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
    @Test fun signedOpeningCountsOnlyCurrentUndecidedAndBlocksMissingOriginals(){
        val live=report("review",9)
            .put("proposal",JSONObject().put("candidates",JSONArray().put(JSONObject().put("key","a"))
                .put(JSONObject().put("key","b")).put(JSONObject().put("key","c")).put(JSONObject().put("key","d"))))
            .put("decisions",JSONObject().put("a","include").put("b","exclude").put("c","undecided").put("old","include"))
            .put("staleSelections",JSONArray().put("old"))
            .put("placementDecision",JSONObject.NULL)
        scope.check(live)
        assertTrue(NexusNativeResearchContinuation.reviewReady(live))
        val shown=NexusNativeResearchContinuation.reviewAtOpening(live,false)
        assertTrue(shown.contains("2 of 4 undecided · 1 stale choices"))
        assertTrue(shown.contains("placement pending"))
        assertTrue(shown.contains("Inspection only"))
        live.getJSONArray("sourceRecovery").put("missing-original")
        assertFalse(NexusNativeResearchContinuation.summary(live).getBoolean("reviewReady"))
        assertTrue(NexusNativeResearchContinuation.reviewAtOpening(live,true).contains("Restore originals before review: 1"))
        live.remove("sourceRecovery")
        assertFalse(NexusNativeResearchContinuation.reviewReady(live))
        assertTrue(NexusNativeResearchContinuation.reviewAtOpening(live,true).contains("counts unavailable"))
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
