package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeSelectedAttributeReviewTest{
    @Test fun explicitVisibleAttributeReviewProducesOnlySelectedActualLearningExample(){
        val original=NexusNativeRecognitionReview.Original("b".repeat(64),"a".repeat(64),91)
        val witness=JSONObject().put("task","task").put("checkpoint","actual").put("stage",0)
            .put("recoveredActualBytes",true).put("newExecution",false)
        val source=JSONObject().put("sha256",original.sha256).put("size",original.bytes)
        val subject=JSONObject().put("subject","region").put("region",0).put("hasDecision",false)
            .put("families",JSONArray(listOf("eyes","hair")))
        val eyes=JSONObject().put("family","eyes").put("status","accepted").put("visibility","visible")
            .put("applicability","applicable").put("values",JSONArray(listOf("EC01")))
        val hair=JSONObject(eyes.toString()).put("family","hair").put("values",JSONArray(listOf("HC01")))
        val prefix="/payload/interpretations/0/subjects/0"
        val features=JSONObject().put("shape",JSONArray(listOf(1,1,2))).put("values",JSONArray(listOf(0.1,0.9)))
        val review=NexusNativeRecognitionReview("ns","rev"){q->
            when(q.getString("method")){
                "derivativeTask"->JSONObject().put("namespace","ns").put("revision","rev").put("published",false)
                    .put("taskCheckpoint",witness).put("outputs",JSONArray(listOf(JSONObject().put("object","actual")
                        .put("namespace","ns").put("revision","rev").put("outputView",false))))
                "nativeRecognitionCorrection"->JSONObject().put("namespace","ns").put("revision","rev").put("object","actual")
                    .put("reading",0).put("readingCount",1).put("scope","actual-retained-alternative-selection")
                    .put("subjects",JSONArray(listOf(subject))).put("next",JSONObject.NULL)
                "nativeQuery"->{
                    val path=q.getString("pointer")
                    val value=when(path){
                        "/payload/role"->"executable.results"
                        "/payload/canonical_write","$prefix/canonical_write"->false
                        "/payload/source"->source
                        "$prefix/identity"->"region"
                        "$prefix/region"->0
                        "$prefix/observations"->JSONObject().put("eyes",eyes).put("hair",hair)
                        "/payload/observations/features"->features
                        else->null
                    }
                    JSONObject().put("namespace","ns").put("revision","rev").put("complete",true)
                        .put("records",if(value==null)JSONArray() else JSONArray(listOf(JSONObject().put("id","actual")
                            .put("pointer",path).put("present",true).put("value",value))))
                }
                "nativeRecognitionConcepts"->JSONObject().put("embedding",JSONArray(listOf(0.1,0.9)))
                else->error("unexpected request")
            }
        }
        val output=review.outputs(NexusNativeRecognitionReview.Task("task","Fixture"),original).single()
        val decision=review.decision(output,0,review.subjects(output,0,0).page.items.single())
        val shown=NexusNativeRecognitionReview.digest(eyes)
        for(positive in listOf(true,false)){
            val receipt=review.reviewAttribute(original,decision,"eyes","EC01",positive,shown,"test",100)
            val actual=review.attributeTeaching(original,decision,receipt).single()
            assertEquals("EC01",actual.getString("term"));assertEquals(positive,actual.getBoolean("positive"))
            assertEquals(original.sha256,actual.getString("source"));assertEquals(original.sourceKey,actual.getString("sourceLocation"))
            assertFalse(actual.getBoolean("canonicalWrite"));assertFalse(receipt.getBoolean("learningAuthorized"))
        }
        val term=JSONObject().put("schema","nexus.signed-k07-subject-term/1").put("namespace","actual-K07")
            .put("revision","c".repeat(64)).put("sha256","d".repeat(64)).put("entryDigest","e".repeat(64))
            .put("term","SP9000").put("family","SP").put("name","New subject trait").put("scope","subject").put("canonicalWrite",false)
        for(positive in listOf(true,false)){
            val receipt=review.reviewTaxonomyTerm(original,decision,term,positive,"new-term-test",100)
            val actual=review.taxonomyTeaching(original,decision,receipt,term).single()
            assertEquals("SP9000",actual.getString("term"));assertEquals(positive,actual.getBoolean("positive"))
            assertEquals(term.toString(),actual.getJSONObject("taxonomyTermPin").toString())
            assertFalse(receipt.getJSONObject("selectedTaxonomyTeaching").getBoolean("claimsNativeObservation"))
            val stale=JSONObject(term.toString()).put("revision","f".repeat(64))
            assertTrue(runCatching{review.taxonomyTeaching(original,decision,receipt,stale)}.isFailure)
            val wrongScope=JSONObject(term.toString()).put("scope","image")
            assertTrue(runCatching{review.taxonomyTeaching(original,decision,receipt,wrongScope)}.isFailure)
        }
        assertTrue(review.teaching(original,decision,review.review(original,decision,"confirm-observation",null)).isEmpty())
        assertTrue(runCatching{review.reviewAttribute(original,decision,"eyes","HC01",true,shown,"test",100)}.isFailure)
        val prior=review.reviewAttribute(original,decision,"eyes","EC01",true,shown,"test",100)
        eyes.put("visibility","hidden")
        assertTrue(review.observedAttributeTerms("eyes",eyes).isEmpty())
        assertTrue(runCatching{review.attributeTeaching(original,decision,prior)}.isFailure)
    }
}
