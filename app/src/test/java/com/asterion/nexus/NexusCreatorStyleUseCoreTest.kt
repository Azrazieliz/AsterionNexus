package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorStyleUseCoreTest {
    private val source="1".repeat(64);private val output="2".repeat(64);private val teaching="3".repeat(64);private val receiptSha="4".repeat(64)
    private fun law()=JSONObject().put("measurementLearning",JSONObject().put("kind","style-contour")
        .put("units","normalized-luma-code-gradient-energy").put("productionWitness",JSONObject()
            .put("schema","asterion.k04-production-raster-witness/1").put("metric","cell-luma-gradient-energy")
            .put("controlRole","independent-held-out").put("controlSha256",source)
            .put("teachingRoots",JSONArray(listOf(teaching))).put("maximumAbsoluteDifference",0.125)))
    private fun descriptor(second:Boolean=false)=JSONObject().put("fields",JSONObject().put("contour",law())
        .apply{if(second)put("fineContour",law())})
    private fun receipt()=JSONObject().put("schema","nexus.generated-content/1").put("profile","E01")
        .put("files",JSONArray().put(JSONObject().put("mime","image/png").put("sha256",output)))
    private fun survey(sha:String,coverage:String,energy:Double)=JSONObject().put("schema","asterion.raster-survey/1")
        .put("sha256",sha).put("coverageDigest",coverage).put("width",16).put("height",16).put("edge",8)
        .put("covered",256).put("windows",4).put("cells",JSONArray(List(16){
            JSONArray(listOf(1.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,energy,0.0,0.0,0.0))}))
    private fun witness(energy:Double)=JSONObject().put("schema","asterion.k04-production-raster-witness/1")
        .put("receiptSha256",receiptSha).put("field","contour").put("output",survey(output,"5".repeat(64),energy))
        .put("control",survey(source,"6".repeat(64),0.25))
    private fun compare(d:JSONObject,w:JSONObject)=NexusCreatorStyleUseCore.compare(d,receipt(),receiptSha,JSONArray().put(w))
    @Test fun genuineIndependentSurveyAgreementAndOutcome(){
        val proof=compare(descriptor(),witness(0.375)).single()
        assertTrue(proof.getBoolean("verifiedPositiveUse"));assertFalse(proof.getBoolean("diagnosticFailure"))
        assertFalse(proof.getBoolean("productionQualityAccepted"));assertFalse(proof.getBoolean("causalUtilityEstablished"))
        val bad=compare(descriptor(),witness(0.5)).single()
        assertFalse(bad.getBoolean("verifiedPositiveUse"));assertTrue(bad.getBoolean("diagnosticFailure"))
        assertEquals(0.25,bad.getJSONArray("measuredFields").getJSONObject(0).getDouble("maximumObservedDifference"),0.0)
    }
    @Test fun partialEvidenceDoesNotBuyPriority(){
        val proof=compare(descriptor(true),witness(0.25)).single()
        assertFalse(proof.getBoolean("verifiedPositiveUse"));assertFalse(proof.getBoolean("diagnosticFailure"))
        assertEquals(1,proof.getInt("unresolvedFields"))
    }
    @Test fun forgedAndNonindependentWitnessesExcluded(){
        val bad=witness(0.25);bad.getJSONObject("output").put("covered",255)
        assertTrue(compare(descriptor(),bad).isEmpty())
        val same=witness(0.25);same.getJSONObject("control").put("coverageDigest","5".repeat(64))
        assertTrue(compare(descriptor(),same).isEmpty())
        val contaminated=descriptor();contaminated.getJSONObject("fields").getJSONObject("contour")
            .getJSONObject("measurementLearning").getJSONObject("productionWitness").put("teachingRoots",JSONArray(listOf(teaching,source)))
        assertTrue(compare(contaminated,witness(0.25)).isEmpty())
        assertTrue(compare(descriptor(),witness(0.25).put("receiptSha256",teaching)).isEmpty())
    }
    @Test fun conflictingEvidenceIsNotSilentlySelected(){
        assertTrue(NexusCreatorStyleUseCore.compare(descriptor(),receipt(),receiptSha,
            JSONArray().put(witness(0.25)).put(witness(0.5))).isEmpty())
    }
}
