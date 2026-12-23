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
    private fun page(total:Int,start:Int=0):JSONObject{
        val end=minOf(start+16,total)
        return base().put("entries",org.json.JSONArray((start until end).map { ordinal->
            JSONObject().put("ordinal",ordinal).put("identity","entry-"+ordinal)
                .put("status",if(ordinal==17||total<=2)"unavailable" else "unchanged")
        })).put("after",if(start==end)JSONObject.NULL else end-1).put("complete",end==total)
    }

    @Test fun missingEvidenceRemainsIncomplete(){
        val current=inspect(counts=JSONObject().put("unavailable",2))
        val result=NexusNativeCollectionContinuation.run(scope,false,{true},{q->
            when(q.getString("operation")){
                "inspect"->JSONObject(current.toString())
                "sweep"->base().put("maintenanceRequired",true).put("approvedSubsetComplete",false)
                "list"->page(2)
                else->error("unexpected")
            }
        },{true})
        assertTrue(result.receipt.getBoolean("incomplete"))
        assertFalse(result.receipt.getBoolean("approvedSubsetComplete"))
    }
    @Test fun exactReadOnlyNextPageSurfacesThePreviouslyUnreachableRetry(){
        val admitted=scope.copy(count=19)
        val native=inspect(19,counts=JSONObject().put("unchanged",18).put("unavailable",1)).put("expected",19)
        val calls=mutableListOf<String>()
        fun invoke(query:JSONObject):JSONObject{
            val op=query.getString("operation")
            calls.add(op)
            assertEquals(admitted.run,query.getString("run"))
            return when(op){
                "inspect"->JSONObject(native.toString())
                "list"->{
                    assertEquals(16,query.getInt("limit"))
                    page(19,if(query.has("after"))query.getInt("after")+1 else 0)
                }
                else->error("unexpected operation "+op)
            }
        }
        val first=NexusNativeCollectionContinuation.readPage(admitted,null,::invoke)
        assertFalse(first.retryable("entry-17"))
        assertEquals(15L,first.next)
        val second=NexusNativeCollectionContinuation.readPage(admitted,first.next,::invoke)
        assertTrue(second.retryable("entry-17"))
        assertFalse(second.retryable("entry-16"))
        assertFalse(second.retryable("entry-999"))
        assertNotEquals(first.pin,second.pin)
        assertNull(second.next)
        assertEquals(listOf("inspect","list","inspect","inspect","list","inspect"),calls)
        val receipt=JSONObject(native.toString()).put("incomplete",true).put("entryPage",second.raw)
            .put("entryPageStartAfter",first.next)
        val job=JSONObject().put("kind","collection").put("state","blocked").put("mode","advance")
            .put("job",admitted.run).put("receipt",receipt)
        assertEquals(second.pin,NexusNativeCollectionContinuation.reviewedPage(job).pin)
        job.put("state","running")
        assertThrows(IllegalArgumentException::class.java){NexusNativeCollectionContinuation.reviewedPage(job)}
    }
    @Test fun staleOrMisboundPagesCannotBecomeTheReviewSelection(){
        val admitted=scope.copy(count=19)
        val native=inspect(19).put("expected",19)
        val wrongOrdinal=page(19,16).also{it.getJSONArray("entries").getJSONObject(0).put("ordinal",1)}
        for(bad in listOf(page(19,16).put("run","different"),page(19,16).put("after",19),
            page(19,16).put("complete",false),wrongOrdinal)){
            assertThrows(IllegalArgumentException::class.java){
                NexusNativeCollectionContinuation.readPage(admitted,15L){q->
                    if(q.getString("operation")=="inspect")native else bad
                }
            }
        }
        var inspected=0
        assertThrows(IllegalArgumentException::class.java){
            NexusNativeCollectionContinuation.readPage(admitted,15L){q->
                if(q.getString("operation")=="list")page(19,16)
                else JSONObject(native.toString()).also{if(++inspected>1)it.put("approvedSubsetComplete",true)}
            }
        }
    }

    @Test fun anInterruptedOpeningKeepsItsExactRecoveryFrontier(){
        val active=inspect(counts=JSONObject().put("active",2))
        val prior=JSONObject(active.toString()).put("recoveryAfter",0L)
        val snapshots=mutableListOf<JSONObject>()
        val first=NexusNativeCollectionContinuation.run(scope,false,{false},{q->
            assertEquals("inspect",q.getString("operation"));JSONObject(active.toString())
        },{snapshots.add(JSONObject(it.toString()));true},prior=prior)
        assertEquals(NexusNativeContinuation.End.CONTINUE,first.end)
        assertEquals(0L,snapshots.single().getLong("recoveryAfter"))
        assertEquals(0L,first.receipt.getLong("recoveryAfter"))
        var recovered=false
        val second=NexusNativeCollectionContinuation.run(scope,false,{!recovered},{q->
            when(q.getString("operation")){
                "inspect"->if(recovered)inspect() else JSONObject(active.toString())
                "recover"->{
                    assertEquals(0L,q.getLong("after"));recovered=true
                    base().put("complete",true).put("after",1L)
                }
                else->error("unexpected operation")
            }
        },{true},prior=snapshots.single())
        assertTrue(recovered)
        assertFalse(second.receipt.has("recoveryAfter"))
    }
    @Test fun recoveryNeverResumesAnOrdinalFromAnotherCollection(){
        val current=inspect(counts=JSONObject().put("active",2))
        val prior=JSONObject(current.toString()).put("recoveryAfter",0L).put("run","different-run")
        assertThrows(IllegalArgumentException::class.java){
            NexusNativeCollectionContinuation.run(scope,false,{true},{q->
                assertEquals("inspect",q.getString("operation"));JSONObject(current.toString())
            },{true},prior=prior)
        }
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
    @Test fun publishedCharacterRetentionResumesExactCensusWithoutConstruction(){
        val complete=inspect(complete=true).put("sweepRevision","c".repeat(64)).put("approvedResearchIdentities","d".repeat(64))
        val retained=mutableListOf<String>()
        var cursor:JSONObject?=null
        val calls=mutableListOf<String>()
        fun invoke(q:JSONObject):JSONObject{
            val op=q.getString("operation");calls.add(op)
            return when(op){
                "inspect"->JSONObject(complete.toString())
                "list"->page(2,if(q.has("after"))q.getInt("after")+1 else 0).also{page->
                    val entries=page.getJSONArray("entries")
                    for(i in 0 until entries.length())entries.getJSONObject(i).put("status","associated")
                }
                "inspectEntry"->base().put("identity",q.getString("identity")).put("independentlyAdmitted",true)
                else->error("Retained files may not execute "+op)
            }
        }
        fun retain(value:JSONObject){retained.add(value.getString("identity"))}
        val first=NexusNativeCollectionContinuation.retainPublished(scope,JSONObject(complete.toString()),null,{retained.isEmpty()},::invoke,::retain,
            {cursor=JSONObject(it.toString());true})
        assertEquals(NexusNativeContinuation.End.CONTINUE,first.end)
        assertEquals(listOf("entry-0"),retained)
        assertEquals(0L,cursor!!.getLong("retainedAfter"))
        assertFalse(cursor!!.getBoolean("publishedKnowledgeRetained"))
        val second=NexusNativeCollectionContinuation.retainPublished(scope,JSONObject(complete.toString()),cursor,{true},::invoke,::retain,{true})
        assertEquals(NexusNativeContinuation.End.BOUNDARY,second.end)
        assertEquals(listOf("entry-0","entry-1"),retained)
        assertTrue(second.receipt.getBoolean("publishedKnowledgeRetained"))
        assertEquals(2L,second.receipt.getLong("retainedCharacterFiles"))
        assertTrue(calls.all{it in setOf("list","inspectEntry","inspect")})
        // A new native census must restart the readback instead of skipping
        // an ordinal that may now name a newer independently admitted file.
        retained.clear();complete.put("sweepRevision","e".repeat(64))
        NexusNativeCollectionContinuation.retainPublished(scope,JSONObject(complete.toString()),cursor,{true},::invoke,::retain,{true})
        assertEquals(listOf("entry-0","entry-1"),retained)
    }
    @Test fun wholePopulationClaimAndMismatchedCountsAreRejected(){
        for(report in listOf(inspect().put("populationComplete",true),
            inspect().put("counts",JSONObject().put("associated",1)),
            inspect().put("run","another"))){
            try{scope.inspect(report);fail("Invalid scope accepted")}catch(_:IllegalArgumentException){}
        }
    }
}
