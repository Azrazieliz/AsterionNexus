package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusIdentificationReviewTest {
    @Test fun noSubjectIsExplicitAndAMixedFrameRequiresAVisibleGroupAndOneKnownID(){
        val form=NexusReviewQuestionnaire("E08",true)
        val values=mapOf("family" to "independent","request" to "look","brief" to "observe","after" to "operator.png")
        assertTrue(runCatching{form.encode("No subjects",values)}.isFailure)
        assertEquals(listOf("empty-scene","-","00/00","operator.png"),
            form.encode("No subjects",values+("negative" to "No visible subjects")).drop(3))
        val known=values+("identity" to "A")
        assertTrue(runCatching{form.encode("Known among unknowns",known+("instances" to "010\n010"))}.isFailure)
        assertEquals(listOf("mixed-roster","A","010/020","operator.png"),
            form.encode("Known among unknowns",known+("instances" to "010\n020")).drop(3))
        assertTrue(runCatching{NexusIdentificationReview.target("empty-scene","-","00/01")}.isFailure)
        assertTrue(runCatching{NexusIdentificationReview.target("mixed-roster","-","01/02")}.isFailure)
    }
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
        rows.put(row("C").put("target",NexusIdentificationReview.target("empty-scene","-","00/00")))
        rows.put(row("D").put("target",NexusIdentificationReview.target("mixed-roster","A","01/02")))
        assertTrue(runCatching{NexusIdentificationReview.verify(rows,experiment)}.isFailure)
        rows.put(row("E").put("target",NexusIdentificationReview.target("mixed-roster","B","01/02")))
        NexusIdentificationReview.verify(rows,experiment)
        rows.getJSONObject(0).put("imageProjection","development")
        assertTrue(runCatching{NexusIdentificationReview.verify(rows,experiment)}.isFailure)
    }
}
