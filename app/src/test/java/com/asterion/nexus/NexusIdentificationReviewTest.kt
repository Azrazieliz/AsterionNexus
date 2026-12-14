package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusIdentificationReviewTest {
    @Test fun unknownIsNotAnAbsentSubjectOrAnInferredIdentity(){
        val form=NexusReviewQuestionnaire("E08",true)
        val fields=mapOf("family" to "held","request" to "inspect","brief" to "visible",
            "instances" to "0110\n0000","after" to "held.png")
        assertEquals(listOf("unknown-appearance","-","0110/0000","held.png"),form.encode("Unknown appearance",fields).drop(3))
        assertTrue(runCatching{form.encode("Known appearance",fields)}.isFailure)
        assertTrue(runCatching{form.encode("Several subjects",fields)}.isFailure)
        assertEquals("multiple-instances",form.encode("Several subjects",fields+("instances" to "0110\n0220"))[3])
        assertTrue(runCatching{form.encode("Unknown appearance",fields+("instances" to "001?\n0010"))}.isFailure)
    }
    @Test fun doNotBorrowACharacterOriginalOrLeaveAnAlternativeUnobserved(){
        fun rule(id:String)=JSONObject().put("model",JSONObject().put("identity",id))
        fun arm(rules:JSONArray)=JSONObject().put("operators",rules).put("comparisonEvidence",JSONArray().put("development"))
        val experiment=JSONObject().put("baseline",arm(JSONArray().put(rule("A"))))
            .put("candidate",arm(JSONArray().put(rule("A")).put(rule("B"))))
        fun row(id:String)=JSONObject().put("source",id).put("imageProjection","independent-$id")
            .put("target",NexusIdentificationReview.target("known-appearance",id,"010/010"))
        val rows=JSONArray().put(row("A"))
        assertTrue(runCatching{NexusIdentificationReview.verify(rows,experiment)}.isFailure)
        rows.put(row("B"))
        NexusIdentificationReview.verify(rows,experiment)
        rows.getJSONObject(0).put("imageProjection","development")
        assertTrue(runCatching{NexusIdentificationReview.verify(rows,experiment)}.isFailure)
    }
}
