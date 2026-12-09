package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeRecognitionReviewTest {
    private val sha="a".repeat(64)
    private val original=NexusNativeRecognitionReview.Original("b".repeat(64),sha,91)
    @Test fun exactSourceAndCompletedCheckpointAreRequired(){
        val source=JSONObject().put("sha256",sha).put("size",91)
        assertTrue(NexusNativeRecognitionReview.sourceMatches(source,original))
        assertFalse(NexusNativeRecognitionReview.sourceMatches(JSONObject(source.toString()).put("size",90),original))
        val w=JSONObject().put("task","task").put("checkpoint","actual").put("stage",4).put("recoveredActualBytes",true).put("newExecution",false)
        val result=JSONObject().put("namespace","ns").put("revision","rev").put("published",false).put("taskCheckpoint",w)
        assertEquals("actual",NexusNativeRecognitionReview.witness(result,"task","ns","rev").getString("checkpoint"))
        assertTrue(runCatching{NexusNativeRecognitionReview.witness(result,"other","ns","rev")}.isFailure)
        w.put("newExecution",true)
        assertTrue(runCatching{NexusNativeRecognitionReview.witness(result,"task","ns","rev")}.isFailure)
    }
    @Test fun nativeEvidencePageCannotBeReboundToAnotherResult(){
        val descriptor=JSONObject().put("resource","resource").put("sha256",sha)
        val path="/interpretations/0/identifications/0/candidatePages/0"
        val selection=JSONObject().put("namespace","ns").put("revision","rev").put("object","actual").put("nativePath",path)
            .put("evidenceResource",JSONObject().put("object","resource").put("sha256",sha).put("pointer","/content/candidates"))
        val reply=JSONObject().put("schema","asterion.recognition-evidence-read/1").put("readOnly",true).put("selection",selection)
            .put("page",descriptor).put("value",JSONArray().put(JSONObject().put("identity","candidate").put("probability",0.7)))
        assertEquals("candidate",NexusNativeRecognitionReview.candidateRows(reply,descriptor,"ns","rev","actual",path).getJSONObject(0).getString("identity"))
        assertTrue(runCatching{NexusNativeRecognitionReview.candidateRows(reply,descriptor,"ns","rev","foreign",path)}.isFailure)
        selection.getJSONObject("evidenceResource").put("sha256","c".repeat(64))
        assertTrue(runCatching{NexusNativeRecognitionReview.candidateRows(reply,descriptor,"ns","rev","actual",path)}.isFailure)
    }
    @Test fun evidenceDigestPreservesValuesAndArrayOrderButNotObjectKeyOrder(){
        val a=JSONObject().put("b",2).put("a",JSONArray().put("x").put("y"))
        val b=JSONObject().put("a",JSONArray().put("x").put("y")).put("b",2)
        assertEquals(NexusNativeRecognitionReview.digest(a),NexusNativeRecognitionReview.digest(b))
        b.put("a",JSONArray().put("y").put("x"))
        assertNotEquals(NexusNativeRecognitionReview.digest(a),NexusNativeRecognitionReview.digest(b))
    }
}
