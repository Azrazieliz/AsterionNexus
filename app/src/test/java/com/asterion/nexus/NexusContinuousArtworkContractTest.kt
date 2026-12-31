package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray

class NexusContinuousArtworkContractTest {
    @Test fun oldCandidateCountsDoNotAlterOrdinaryConstructionOrAllowance(){
        val plan=NexusArtworkPlan()
        val historical=plan.copy(candidates=7)
        val wire=plan.wire()
        assertEquals("continuous/1",wire.getString("creationProtocol"))
        assertFalse(wire.has("candidates"))
        assertEquals(wire.toString(),historical.wire().toString())
        val grid=NexusCanvasCapacity.Grid("fixture",64,64,"fixture-head")
        val current=NexusCanvasCapacity.Plan(grid,256,320,false,plan)
        val oldCount=NexusCanvasCapacity.Plan(grid,256,320,false,historical)
        assertEquals(current.windows,oldCount.windows)
        assertEquals(current.peak,oldCount.peak)
        assertEquals(1,NexusArtworkJobs.plan(wire).candidates)
        assertEquals(1,NexusArtworkJobs.plan(wire.put("candidates",7)).candidates)
    }

    @Test fun phaseOrderIsExactlyContinuousOwnerOrder(){
        assertEquals(listOf("foundation","identity-geometry","material-light","fine-construction","final-coherence"),
            NexusArtworkPlan.Phase.entries.map{it.wire})
    }

    @Test fun oldContinuousRequestIdentityIsUnchangedAndNewPlansEnableSameParentFusion(){
        val old=NexusArtworkPlan().wire().apply{remove("identityGlobalComposition")}
        assertFalse(NexusArtworkJobs.plan(old).identityGlobalComposition)
        assertEquals(NexusCorpusProtocol.canonical(old),NexusCorpusProtocol.canonical(NexusArtworkJobs.plan(old).wire()))
        assertTrue(NexusArtworkJobs.plan(NexusArtworkPlan().wire()).identityGlobalComposition)
    }
    @Test fun actualLocalGlobalReceiptBindsOneParentAndWholeField(){
        val parent="a".repeat(64);val projection="b".repeat(64)
        val view=JSONObject().put("schema",NexusArtworkGlobalField.SCHEMA)
            .put("parentRasterSha256",parent).put("projectionSha256",projection)
        val plans=JSONArray().put(JSONObject().put("digest","c".repeat(64)))
        val request=JSONObject().put("artworkOverview",view).put("artworkIdentityParent",parent)
            .put("artworkIdentityReferencePlans",plans)
        val proof=JSONObject().put("schema",NexusArtworkGlobalField.IDENTITY_COMPOSITION)
            .put("parentRasterSha256",parent).put("projectionSha256",projection)
            .put("planDigests",JSONArray().put("c".repeat(64))).put("wholeParentLatentSha256","d".repeat(64))
            .put("localCharacterConditioningExecuted",true).put("sameStateAndTime",true)
            .put("alignedGlobalFieldExecuted",true).put("canonicalIdentityEstablished",false)
        NexusArtworkGlobalField.verifyIdentityComposition(request,proof)
        assertFalse(NexusArtworkGlobalField.sameIdentityParent(view,"e".repeat(64)))
        assertTrue(runCatching{NexusArtworkGlobalField.verifyIdentityComposition(request,JSONObject(proof.toString()).put("sameStateAndTime",false))}.isFailure)
        view.put("parentRasterSha256","e".repeat(64))
        assertTrue(runCatching{NexusArtworkGlobalField.verifyIdentityComposition(request,proof)}.isFailure)
    }
    @Test fun physicalGlobalCompositionIsOptInForNewJobsAndOldIdentityIsPreserved(){
        val old=NexusArtworkPlan().wire().apply{remove("physicalGlobalComposition")}
        assertFalse(NexusArtworkJobs.plan(old).physicalGlobalComposition)
        assertEquals(NexusCorpusProtocol.canonical(old),NexusCorpusProtocol.canonical(NexusArtworkJobs.plan(old).wire()))
        assertTrue(NexusArtworkJobs.plan(NexusArtworkPlan().wire()).physicalGlobalComposition)
    }
    @Test fun physicalGlobalReceiptRequiresOneParentAndActuallyReportedPhysicalExecution(){
        val parent="a".repeat(64);val projection="b".repeat(64)
        val view=JSONObject().put("schema",NexusArtworkGlobalField.SCHEMA)
            .put("parentRasterSha256",parent).put("projectionSha256",projection)
        val detail=JSONObject().put("parentRasterSha256",parent)
        val request=JSONObject().put("artworkOverview",view).put("artworkPhysicalDetail",detail)
        val proof=JSONObject().put("schema",NexusArtworkGlobalField.PHYSICAL_COMPOSITION)
            .put("parentRasterSha256",parent).put("projectionSha256",projection).put("wholeParentLatentSha256","c".repeat(64))
            .put("sameStateAndTime",true).put("alignedGlobalFieldExecuted",true)
            .put("physicalSourceEncoderExecuted",true).put("physicalChangedLatentCodes",5)
        NexusArtworkGlobalField.verifyPhysicalComposition(request,proof)
        assertTrue(runCatching{NexusArtworkGlobalField.verifyPhysicalComposition(request,JSONObject(proof.toString()).put("physicalSourceEncoderExecuted",false))}.isFailure)
        // No visible physical aperture is a valid explicit abstention, not
        // a claim of changed physical detail.
        NexusArtworkGlobalField.verifyPhysicalComposition(request,JSONObject(proof.toString()).put("physicalSourceEncoderExecuted",false).put("physicalChangedLatentCodes",0))
        detail.put("parentRasterSha256","d".repeat(64))
        assertTrue(runCatching{NexusArtworkGlobalField.verifyPhysicalComposition(request,proof)}.isFailure)
    }

}
