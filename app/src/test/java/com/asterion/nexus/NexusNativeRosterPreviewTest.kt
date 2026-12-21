package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeRosterPreviewTest {
    private val grant="a".repeat(64)
    private fun frontier(id:String,revision:String="exact-"+id,count:Long=21L)=
        JSONObject().put("inventory",JSONObject().put("inventoryId",id)).put("snapshotId","snapshot-"+id)
            .put("admission",JSONObject().put("revision",revision).put("digest","b".repeat(64)).put("count",count))
    private fun actual(id:String,snapshot:String,revision:String="exact-"+id,count:Long=21L)=JSONObject().put("complete",true)
        .put("inventoryId",id).put("snapshotId",snapshot).put("revision",revision).put("digest","b".repeat(64)).put("count",count)
    private fun construction()=JSONObject().put("pictures",frontier("production")).put("alternate recipe",frontier("production"))
    private fun separate()=JSONObject().put("development",JSONObject().put("assessment",frontier("dev")))
        .put("sealed",JSONObject().put("protected",frontier("sealed")))

    @Test fun reviewedExtentsUseRealDurableReceiptsAndDoNotCountAReusedRecipeTwice(){
        val reads=mutableListOf<Pair<String,String>>()
        val checked=NexusCorpusPartition.reviewAdmissions(construction(),separate(),true,{}) { id,snapshot ->
            reads.add(id to snapshot)
            actual(id,snapshot)
        }
        val result=NexusNativeRosterReview.projection(grant,checked)
        assertEquals(21L,result.construction)
        assertEquals(21L,result.development)
        assertEquals(21L,result.sealed)
        assertEquals(listOf("production","production","dev","sealed"),reads.map{it.first})
        assertEquals(result,NexusNativeRosterReview.projection(grant,checked.reversed()))
        assertThrows(IllegalArgumentException::class.java){
            result.requireSame(NexusNativeRosterReview.projection("c".repeat(64),checked))
        }
    }

    @Test fun declarationCannotSubstituteUnretainedBytesOrAnotherClock(){
        val production=construction()
        for(bad in listOf(
            actual("production","snapshot-production",revision="different-even-with-same-digest"),
            actual("wrong-inventory","snapshot-production"),actual("production","wrong-snapshot"),
            actual("production","snapshot-production",count=20L),
            actual("production","snapshot-production").put("complete",false))){
            assertThrows(NexusCorpusProtocol.Denied::class.java){
                NexusCorpusPartition.reviewAdmissions(production,separate(),true,{}){id,snapshot->
                    if(id=="production")bad else actual(id,snapshot)
                }
            }
        }
        val allowed=NexusNativeRosterReview.projection(grant,
            NexusCorpusPartition.reviewAdmissions(production,separate(),true,{},::actualForReadback))
        val next=NexusNativeRosterReview.projection(grant,
            NexusCorpusPartition.reviewAdmissions(production,separate(),true,{},::actualForReadback).map{
                if(it.role=="sealed")it.copy(revision="other-frozen-revision") else it
            })
        assertThrows(IllegalArgumentException::class.java){allowed.requireSame(next)}
    }

    private fun actualForReadback(id:String,snapshot:String)=actual(id,snapshot)

    @Test fun noFreshReviewWithoutSeparateEvidenceAndCancelledCheckCannotContinue(){
        for(wrong in listOf(JSONObject(),JSONObject().put("development",JSONObject()),
            separate().put("sealed",JSONObject().put("same",frontier("dev"))),
            separate().put("development",JSONObject().put("construction",frontier("production"))))){
            assertThrows(NexusCorpusProtocol.Denied::class.java){
                NexusCorpusPartition.reviewAdmissions(construction(),wrong,true,{},::actualForReadback)
            }
        }
        var probes=0
        assertThrows(IllegalStateException::class.java){
            NexusCorpusPartition.reviewAdmissions(construction(),separate(),true,{check(probes==0)}){id,snapshot->
                probes++
                actual(id,snapshot)
            }
        }
        assertEquals(1,probes)
    }
}
