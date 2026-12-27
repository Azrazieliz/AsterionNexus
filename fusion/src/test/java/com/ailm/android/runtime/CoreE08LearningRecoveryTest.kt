package com.ailm.android.runtime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreE08LearningRecoveryTest{
    @Test fun recognitionReceiptAloneDoesNotProveVisualAcquisition(){
        assertFalse(CoreE08LearningRecovery.complete(null,false,false,true))
        assertFalse(CoreE08LearningRecovery.complete(null,true,false,true))
        assertTrue(CoreE08LearningRecovery.complete(null,true,false,false)) // byte-identical duplicate
        val projection=JSONObject().put("learningAllowed",true).put("groupCount",1)
            .put("image",JSONArray(listOf(0.1,0.9))).put("subjects",JSONArray(listOf(JSONObject().put("embedding",JSONArray(listOf(0.2,0.8))))))
        assertFalse(CoreE08LearningRecovery.complete(projection,true,false,true))
        assertTrue(CoreE08LearningRecovery.complete(projection,true,true,true))
        projection.put("learningAllowed",false)
        assertFalse(CoreE08LearningRecovery.complete(projection,true,true,true))
        projection.put("learningAllowed",true).put("image",JSONObject.NULL).put("subjects",JSONArray())
        assertTrue(CoreE08LearningRecovery.complete(projection,false,false,true))
        val cancelledViews=JSONArray(listOf(JSONObject().put("embedding",JSONArray(listOf(1.0,0.0))),
            JSONObject().put("embedding",JSONArray(listOf(-1.0,0.0)))))
        projection.put("subjects",cancelledViews).put("groupCount",2)
        assertTrue(CoreE08LearningRecovery.complete(projection,false,false,true)) // no eligible pooled direction
    }
    @Test fun exactProjectedFeatureDigestDoesNotMergeSmallRealVariation(){
        val a=CoreE08LearningRecovery.exactFeatureDigest(doubleArrayOf(1.0,0.0))
        assertEquals(a,CoreE08LearningRecovery.exactFeatureDigest(doubleArrayOf(1.0,-0.0)))
        assertNotEquals(a,CoreE08LearningRecovery.exactFeatureDigest(doubleArrayOf(1.0,Double.MIN_VALUE)))
        assertNotEquals(a,CoreE08LearningRecovery.exactFeatureDigest(doubleArrayOf(1.0,0.0,0.0)))
        assertNotEquals(a,CoreE08LearningRecovery.exactFeatureDigest(doubleArrayOf(0.0,1.0)))
    }
    @Test fun recoveredFeaturesAreBoundToPriorReceiptSourceAndRealCheckpoint(){
        val hash="a".repeat(64);val proof="b".repeat(64)
        val checkpoint=JSONObject().put("task","task").put("checkpoint","actual").put("stage",2)
            .put("recoveredActualBytes",true).put("newExecution",false)
        val old=JSONObject().put("original",JSONObject().put("sha256",hash)).put("task","task")
            .put("object","actual-object").put("checkpoint",checkpoint)
        val features=JSONObject().put("learningAllowed",true).put("groupCount",0).put("subjects",JSONArray())
        val recovered=JSONObject().put("schema","nexus.e08-retained-feature-recovery/1").put("priorProof",proof)
            .put("sourceSha256",hash).put("task","task").put("object","actual-object").put("checkpoint",JSONObject(checkpoint.toString()))
            .put("features",features).put("canonicalWrite",false)
        assertSame(features,CoreE08LearningRecovery.verify(old,proof,recovered))
        recovered.getJSONObject("checkpoint").put("newExecution",true)
        assertTrue(runCatching{CoreE08LearningRecovery.verify(old,proof,recovered)}.isFailure)
        recovered.getJSONObject("checkpoint").put("newExecution",false)
        recovered.put("sourceSha256","c".repeat(64))
        assertTrue(runCatching{CoreE08LearningRecovery.verify(old,proof,recovered)}.isFailure)
    }
}
