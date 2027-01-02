package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWritingContinuityTest{
    private fun section(value:String)=JSONObject().put("literalSha256",value.repeat(64))
    @Test fun effectiveLiteralsRejoinEveryChangedPredecessorAndKeepUnselectedSections(){
        val first=section("a")
        val second=section("b")
        val third=section("c")
        val fourth=section("d")
        val revised=section("e")
        val carried=section("f")
        val receipt=JSONObject().put("sections",JSONArray(listOf(first,second,third,fourth)))
            .put("revisedSection",2).put("revisionResult",revised)
        assertEquals(listOf(first,revised,third,fourth),NexusWritingSequence.effectiveSections(receipt))
        val proof=JSONObject().put("section",3).put("originalSha256","c".repeat(64))
            .put("changeSha256","e".repeat(64)).put("priorEffectiveSha256","e".repeat(64)).put("result",carried)
        receipt.put("propagatedSections",JSONArray().put(proof))
        assertEquals(listOf(first,revised,carried,fourth),NexusWritingSequence.effectiveSections(receipt))
        proof.put("priorEffectiveSha256","b".repeat(64))
        assertThrows(IllegalArgumentException::class.java){NexusWritingSequence.effectiveSections(receipt)}
    }
    @Test fun unverifiedProposalCannotReplaceAnyDownstreamLiteralOnReopen(){
        val first=section("a");val original=section("b");val next=section("c");val revised=section("d");val draft=section("e")
        val impact=JSONObject().put("schema","nexus.writing-impact/2").put("decision","unresolved")
            .put("independentlyVerified",false).put("draftEligible",true)
        val row=JSONObject().put("section",3).put("originalSha256","c".repeat(64))
            .put("changeSha256","d".repeat(64)).put("priorEffectiveSha256","d".repeat(64))
            .put("result",next).put("pendingDraft",draft).put("impact",impact)
        val receipt=JSONObject().put("sections",JSONArray(listOf(first,original,next)))
            .put("revisedSection",2).put("revisionResult",revised).put("propagatedSections",JSONArray().put(row))
        assertEquals(listOf(first,revised,next),NexusWritingSequence.effectiveSections(receipt))
        row.put("result",draft)
        assertThrows(IllegalArgumentException::class.java){NexusWritingSequence.effectiveSections(receipt)}
        row.put("result",next);impact.put("draftEligible",false)
        assertThrows(IllegalArgumentException::class.java){NexusWritingSequence.effectiveSections(receipt)}
    }
    @Test fun selectedRevisionDoesNotImplicitlyCarryItsEffects(){
        val plan=NexusWritingSequence.Plan("A",listOf("B","C"),1,"Change it")
        assertFalse(plan.body().has("carryThrough"))
        assertEquals(3,plan.copy(through=3).body().getInt("carryThrough"))
        assertThrows(IllegalArgumentException::class.java){plan.copy(through=4).body()}
    }
}
