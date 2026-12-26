package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorRecognitionUseCoreTest{
    private val p=NexusCorpusProtocol
    private val source="a".repeat(64);private val identity="CH000123"
    private val sourceRef=JSONObject().put("namespace","12345678-1234-1234-1234-123456789abc")
        .put("revision","b".repeat(64)).put("manifestChunk","c".repeat(64)).put("object","profile").put("localIdentity","local identity")
    private fun review(agreed:Boolean):JSONObject{
        val candidate=JSONObject().put("identity",identity).put("status","compared-inferred").put("measuredQuantityCount",5).put("character",sourceRef)
        return JSONObject().put("schema","nexus.native-recognition-owner-review/1").put("authority","local-owner-review-observation")
            .put("canonicalWrite",false).put("independentAcceptance",false).put("learningAuthorized",false).put("choice","propose-candidate")
            .put("sha256",source).put("bytes",10).put("nativeSource",JSONObject().put("sha256",source).put("size",10))
            .put("namespace","e08").put("revision","native").put("event","event")
            .put("taskCheckpoint",JSONObject().put("recoveredActualBytes",true).put("newExecution",false).put("checkpoint","exact"))
            .put("subject",JSONObject().put("subject","aperture"))
            .put("candidate",JSONObject().put("identity",identity).put("candidateDigest",NexusNativeRecognitionReview.digest(candidate)).put("evidence",candidate))
            .put("decision",JSONObject().put("identity",if(agreed)identity else "CH000124").put("status","identified-inferred").put("complete",true))
    }
    private fun teaching(receipt:JSONObject)=JSONObject().put("schema","nexus.e08-region-review-teaching/1")
        .put("namespace","e08").put("revision","native").put("source",source).put("aperture","aperture")
        .put("term",identity).put("positive",true).put("canonicalWrite",false).put("reviewReceipt",NexusNativeRecognitionReview.digest(receipt)).put("event","event")
        .put("sourceSupport",JSONObject().put("schema","nexus.reviewed-source-region/1").put("sourceSha256",source).put("aperture","aperture")
            .put("actualOriginalSupport",true).put("claimsCanonicalTruth",false).put("sourcePixelCount",100).put("runDigest","d".repeat(64)))
    @Test fun ownerReviewedActualComparedIdentityAndDisjointSourceAreRequired(){
        val receipt=review(true);val teaching=teaching(receipt)
        val evidence=checkNotNull(NexusCreatorRecognitionUseCore.bind(receipt,teaching))
        val local=JSONObject().put("canonicalForm","local identity")
        val custody=JSONArray().put(JSONObject().put("source","e".repeat(64)))
        val verified=checkNotNull(NexusCreatorRecognitionUseCore.qualify(evidence,local,custody))
        assertTrue(verified.getBoolean("verifiedPositiveUse"));assertFalse(verified.getBoolean("identityEstablished"));assertFalse(verified.getBoolean("causalUtilityEstablished"))
        assertNull(NexusCreatorRecognitionUseCore.qualify(evidence,local,JSONArray().put(JSONObject().put("source",source))))
        assertNull(NexusCreatorRecognitionUseCore.qualify(evidence,JSONObject().put("canonicalForm","wrong"),custody))
        teaching.getJSONObject("sourceSupport").put("sourceSha256","f".repeat(64))
        assertNull(NexusCreatorRecognitionUseCore.bind(receipt,teaching))
    }
    @Test fun ownerCorrectionOfDifferentInferenceIsDiagnosticNotPositive(){
        val receipt=review(false)
        val evidence=checkNotNull(NexusCreatorRecognitionUseCore.bind(receipt,teaching(receipt)))
        val result=checkNotNull(NexusCreatorRecognitionUseCore.qualify(evidence,JSONObject().put("canonicalForm","local identity"),
            JSONArray().put(JSONObject().put("source","e".repeat(64)))))
        assertTrue(result.getBoolean("diagnosticFailure"));assertFalse(result.getBoolean("verifiedPositiveUse"))
    }
}
