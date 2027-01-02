package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusFirstVisualProductionProofTest {
    private val job="1".repeat(64);private val candidate="2".repeat(64);private val revision="3".repeat(64)
    private val independent="4".repeat(64);private val work="5".repeat(64)
    private val p=NexusCorpusProtocol
    private fun request()=NexusFirstVisualProductionProof.request(job,"E01",candidate,revision,independent,"actual-acquired-head",8,8,true,
        NexusArtworkPlan(preference=null,observeLatentPreference=false).continuousWire())
    private fun receipt():JSONObject{
        val chain=JSONArray();var prior="6".repeat(64)
        NexusArtworkPlan.Phase.entries.forEachIndexed{i,phase->
            val raster="789ab"[i].toString().repeat(64)
            val row=JSONObject().put("phase",phase.wire).put("rasterSha256",raster).put("construction",JSONObject().put("actualNativeFixture",true))
            if(i>0)row.put("parentRasterSha256",prior).put("state","constructed")
            prior=raster;chain.put(row)
        }
        return JSONObject().put("initialPrivateProduction",NexusFirstVisualProductionProof.SCHEMA).put("privateArtworkReviewJob",job)
            .put("executable",candidate).put("revision",revision).put("canvasWork",work).put("seed",p.digest(NexusFirstVisualProductionProof.seed(job,candidate,independent)))
            .put("brief","").put("rules",JSONArray()).put("artworkCreationProtocol","continuous/1").put("artisticAcceptance","unreviewed")
            .put(NexusArtworkCoherence.FIELD,NexusArtworkCoherence.SCHEMA).put(NexusCanvasProjection.TRANSFER_FIELD,NexusCanvasProjection.LINEAR)
            .put("artworkPlan",request().getJSONObject("plan")).put("artworkHead",request().getString("head"))
            .put("artworkPhases",chain).put("artworkFullRaster",JSONObject().put("width",8).put("height",8).put("pixels",64).put("visible",40).put("rgbaSha256",prior))
            .put("width",8).put("height",8).put("encodedSha256","f".repeat(64))
    }
    private fun observe(r:JSONObject)=NexusFirstVisualProductionProof.observe(job,"E01",candidate,revision,independent,work,request(),r)
    private fun refused(mutate:(JSONObject)->Unit){val changed=receipt();mutate(changed);assertTrue(runCatching{observe(changed)}.isFailure)}
    @Test fun exactContinuousOutputIsOnlyPrivateTechnicalEvidence(){
        val proof=observe(receipt());assertTrue(proof.getBoolean("continuousNativeOriginalReopened"));assertEquals(40L,proof.getLong("visiblePixels"))
        for(key in listOf("activationAuthorized","published","independentArtisticAcceptance","generalArtisticQualityEstablished","semanticIdentityEstablished"))assertFalse(proof.getBoolean(key))
        assertTrue(p.same(proof,observe(receipt())))
    }
    @Test fun missingOrCorruptedContinuousProductionCannotPass(){
        refused{it.remove("initialPrivateProduction")};refused{it.getJSONArray("artworkPhases").remove(4)}
        refused{it.getJSONArray("artworkPhases").getJSONObject(3).put("parentRasterSha256","e".repeat(64))}
        refused{it.getJSONArray("artworkPhases").getJSONObject(2).put("state","retained-preceding-state")}
        refused{it.getJSONObject("artworkFullRaster").put("visible",0)};refused{it.getJSONObject("artworkFullRaster").put("rgbaSha256","e".repeat(64))}
    }
    @Test fun noPromptPreferenceWinnerOrUnearnedApproval(){
        refused{it.put("brief","unrelated generated prompt")};refused{it.getJSONArray("rules").put("teacher")}
        refused{it.put("artworkRawWinner",JSONObject())};refused{it.put("artisticAcceptance","approved")}
        refused{it.getJSONObject("artworkPlan").put("preferenceObservation","native-encoder/1")}
        refused{it.put("seed","a".repeat(64))};refused{it.remove(NexusCanvasProjection.TRANSFER_FIELD)}
    }
    private fun legacyCourse()=JSONObject().put("profile","E01").put("phase","complete").put("initialPreparation",true)
        .put("id","11a7f68b-e76b-4203-8db5-2149fab2a5af").put("nativeJob",job).put("localFutureEnabled",true)
        .put("candidateRetainedAsNumericalParent",true).put("neutralVisualObservation",JSONObject()
            .put("schema","nexus.initial-public-visual-observation/1").put("candidate",candidate).put("revision",revision)
            .put("localReconstructionNonRegression",true).put("wholeCompositionAndNativeDetail",true)
            .put("activationAuthorized",false).put("generalArtisticQualityEstablished",false).put("semanticIdentityEstablished",false))
    @Test fun onlyExactEligibleLegacyCompletionMayAddMissingTrial(){
        fun eligible(row:JSONObject=legacyCourse(),source:Boolean=false,future:Boolean=true)=NexusFirstVisualProductionProof.legacyPending(row,"E01",source,future)
        assertTrue(eligible());assertFalse(eligible(source=true));assertFalse(eligible(future=false))
        for(phase in listOf("paused","blocked","testing"))assertFalse(eligible(legacyCourse().put("phase",phase)))
        assertFalse(eligible(legacyCourse().put("localFutureEnabled",false)))
        assertFalse(eligible(legacyCourse().put("initialPreparation",false)))
        assertFalse(eligible(legacyCourse().put("candidateRetainedAsNumericalParent",false)))
        assertFalse(eligible(legacyCourse().put("neutralVisualInitialProduction",JSONObject())))
        assertFalse(eligible(legacyCourse().put("neutralVisualProductionIntent",JSONObject())))
        assertFalse(eligible(legacyCourse().apply{getJSONObject("neutralVisualObservation").put("localReconstructionNonRegression",false)}))
        assertFalse(eligible(legacyCourse().apply{getJSONObject("neutralVisualObservation").put("activationAuthorized",true)}))
    }

    @Test fun committedIntentRecoversOnlySameActiveUnfinishedWork(){
        val row=legacyCourse().put("phase","testing")
        row.put("neutralVisualProductionIntent",JSONObject().put("schema",NexusFirstVisualProductionProof.SCHEMA)
            .put("job",job).put("candidate",candidate).put("numericalObservation",p.digest(row.getJSONObject("neutralVisualObservation"))))
        fun pending()=NexusFirstVisualProductionProof.retainedPending(row,"E01",false,true)
        assertTrue(pending());assertFalse(NexusFirstVisualProductionProof.legacyPending(row,"E01",false,true))
        assertFalse(NexusFirstVisualProductionProof.retainedPending(row,"E01",true,true))
        row.put("phase","blocked");assertFalse(pending());row.put("phase","paused");assertFalse(pending());row.put("phase","testing")
        row.getJSONObject("neutralVisualObservation").put("candidate",revision);assertFalse(pending())
    }

    @Test fun signedRequestPreventsSilentGridHeadOrPlanReselection(){
        val first=request();assertTrue(p.same(first,observe(receipt()).getJSONObject("request")))
        refused{it.put("artworkHead","new-head")};refused{it.put("width",16)}
        refused{it.getJSONObject("artworkPlan").remove("globalContextFusion")}
        val changed=first.put("seed","a".repeat(64))
        assertTrue(runCatching{NexusFirstVisualProductionProof.observe(job,"E01",candidate,revision,independent,work,changed,receipt())}.isFailure)
    }

}
