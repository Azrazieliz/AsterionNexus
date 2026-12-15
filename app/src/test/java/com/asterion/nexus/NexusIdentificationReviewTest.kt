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
    @Test fun noRosterNeverInfersUnknownAppearanceOrAbsence(){
        val form=NexusReviewQuestionnaire("E08",true)
        val fields=mapOf("family" to "independent","request" to "inspect","brief" to "observe","after" to "scene.png")
        val one=fields+("instances" to "010\n010")
        val many=fields+("instances" to "010\n020")
        assertEquals(listOf("spatial-single","-","010/010","scene.png"),form.encode("Spatial · one subject",one).drop(3))
        assertEquals(listOf("spatial-group","-","010/020","scene.png"),form.encode("Spatial · group",many).drop(3))
        assertTrue(runCatching{form.encode("Spatial · one subject",many)}.isFailure)
        assertTrue(runCatching{form.encode("Spatial · group",one)}.isFailure)
        assertTrue(runCatching{form.encode("Spatial · no subjects",fields)}.isFailure)
        assertEquals(listOf("spatial-empty","-","00/00","scene.png"),
            form.encode("Spatial · no subjects",fields+("negative" to "No visible subjects")).drop(3))
        assertTrue(runCatching{NexusIdentificationReview.target("spatial-single","CH-1","01/00")}.isFailure)
    }

    @Test fun rosterFreeQualificationRequiresBothExactResolversAndThreeSeparateConditions(){
        fun arm()=JSONObject().put("operators",JSONArray()).put("comparisonEvidence",JSONArray())
            .put("dependencies",JSONObject().put("E07","a".repeat(64)))
        val edition=JSONObject().put("baseline",arm()).put("candidate",arm())
        fun row(label:String,grid:String)=JSONObject().put("source",label).put("imageProjection","projection-$label")
            .put("target",NexusIdentificationReview.target(label,"-",grid))
        val rows=JSONArray().put(row("spatial-single","01/00")).put(row("spatial-group","01/02"))
        fun fails()=assertTrue(runCatching{NexusIdentificationReview.verify(rows,edition)}.isFailure)
        fails()
        rows.put(row("spatial-empty","00/00"))
        NexusIdentificationReview.verify(rows,edition)
        for(side in listOf("baseline","candidate")){
            edition.getJSONObject(side).getJSONObject("dependencies").put("K07:catalog","b".repeat(64))
            fails()
            edition.put(side,arm())
            edition.getJSONObject(side).getJSONArray("comparisonEvidence").put("previous")
            fails()
            edition.put(side,arm())
            edition.getJSONObject(side).getJSONArray("operators").put(JSONObject().put("model",JSONObject().put("identity","A")))
            fails()
            edition.put(side,arm())
        }
        rows.put(row("unknown-appearance","01/00"))
        fails()
    }
    @Test fun rejectUnqualifiableComparisonDefaultsBeforeLearning(){
        fun names(vararg ids:String)=JSONArray().apply{
            for(id in ids)put(JSONObject().put("model",JSONObject().put("identity",id)))
        }
        fun refused(a:JSONArray,b:JSONArray)=assertTrue(runCatching{NexusIdentificationReview.requirePair(a,b)}.isFailure)
        NexusIdentificationReview.requirePair(names(),names())
        NexusIdentificationReview.requirePair(names(),names("A","B"))
        NexusIdentificationReview.requirePair(names("A","B"),names("B","A","C"))
        refused(names(),names("A"))
        refused(names(),names("A","A"))
        refused(names("A","B"),names())
        refused(names("A","B"),names("B","C"))
        val changed=names("A","B")
        changed.getJSONObject(0).put("taxonomy",JSONObject().put("association","exact").put("revision","new"))
        refused(names("A","B"),changed)
        NexusIdentificationReview.requirePair(changed,changed)
    }
}
