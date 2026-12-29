package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusGeometryReferenceRepairTest {
    private val group="a".repeat(64)
    private fun digest(n:Int)=n.toString(16).padStart(64,'0')
    private fun source(n:Int,canonical:Boolean=false)=JSONObject().put("characterSha256",group).put("sourceResourceSha256",digest(n))
        .put("projectionSha256",digest(n+100)).put("sourceRole",if(canonical)"signed-canonical" else "signed-original-reference-custody")
        .put("revision","r1").put("namespace","signed-character")
    private fun studio(sources:List<JSONObject>,checked:Set<Int>,improved:Boolean=false):JSONObject{
        val observed=JSONObject().put("state",if(improved)"reference-reprojection-improved-candidate" else "original-learned-proposal-retained")
            .put("reason","insufficient-measured-and-independently-checked-camera-views")
            .put("worldCalibrationEstablished",false).put("independentGeometryVerified",false)
            .put("views",JSONArray(sources.mapIndexed{i,s->JSONObject().put("view",i).put("source",JSONObject(s.toString()))
                .put("camera",JSONObject().put("state",if(i in checked)"fitted" else "unresolved")).put("disjointShapeAnchors",if(i in checked)4 else 0)}))
        if(improved)observed.put("originalFitRmsSigma",4.0).put("fitRmsSigma",2.0).put("originalHeldoutRmsSigma",5.0).put("heldoutRmsSigma",3.0)
            .put("heldoutViewExcludedFromShapeFit",true).put("exactCrossComponentFaceContactIncidencePreserved",true)
        val omitted=JSONObject().put("characterSha256",group).put("sourceSha256",digest(9)).put("projectionSha256",digest(109))
            .put("sourceRole","signed-original-reference-custody").put("decision","lower-measured-coverage").put("usedInFinalReferenceTensor",false)
        return JSONObject().put("inputDigest",digest(201)).put("canonicalAppearanceReferences",JSONArray(sources))
            .put("referenceCoverageDecisions",JSONArray().put(omitted)).put("acquiredReferenceFitWitness",JSONObject().put("inputDigest",digest(201)).put("observed",observed))
    }
    private fun before()=studio(listOf(source(1,true),source(2),source(3)),setOf(0,1))
    @Test fun onlyActualFailedViewAndExistingDistinctSignedSourceCanNominate() {
        val plan=checkNotNull(NexusGeometryReferenceRepair.plan(before()))
        assertEquals(2,plan.getInt("replace"));assertEquals(digest(9),plan.getString("replacementSha"))
        assertFalse(plan.getBoolean("externalAcquisition"));assertFalse(plan.getBoolean("canonicalWrite"))
        assertTrue(NexusGeometryReferenceRepair.matches(0,source(1,true),plan))
        assertTrue(NexusGeometryReferenceRepair.matches(2,source(9),plan))
        assertFalse(NexusGeometryReferenceRepair.matches(2,source(3),plan))
        assertFalse(NexusGeometryReferenceRepair.matches(0,source(2),plan))
        val other=before();other.getJSONArray("referenceCoverageDecisions").getJSONObject(0).put("characterSha256","b".repeat(64))
        assertNull(NexusGeometryReferenceRepair.plan(other))
        val duplicate=before();duplicate.getJSONArray("referenceCoverageDecisions").getJSONObject(0).put("projectionSha256",digest(102))
        assertNull(NexusGeometryReferenceRepair.plan(duplicate))
    }
    @Test fun cannotAuthorizeReferenceFromMissingMetadataOrCanonicalFailure() {
        val unknown=before();unknown.remove("acquiredReferenceFitWitness");assertNull(NexusGeometryReferenceRepair.plan(unknown))
        val sourceMismatch=before();sourceMismatch.getJSONObject("acquiredReferenceFitWitness").getJSONObject("observed").getJSONArray("views").getJSONObject(2)
            .getJSONObject("source").put("sourceResourceSha256",digest(22));assertNull(NexusGeometryReferenceRepair.plan(sourceMismatch))
        assertNull(NexusGeometryReferenceRepair.plan(studio(listOf(source(1,true),source(2),source(3)),setOf(1,2))))
        val insufficient=studio(listOf(source(1,true),source(2),source(3)),setOf(0));assertNull(NexusGeometryReferenceRepair.plan(insufficient))
    }
    @Test fun onlyNewCheckedReplacementAndRealHeldoutFitCanQualify() {
        val plan=checkNotNull(NexusGeometryReferenceRepair.plan(before()))
        val candidate=studio(listOf(source(1,true),source(2),source(9)),setOf(0,1,2),true)
        assertTrue(NexusGeometryReferenceRepair.useful(plan,candidate))
        assertFalse(NexusGeometryReferenceRepair.useful(plan,studio(listOf(source(1,true),source(2),source(9)),setOf(0,2),true)))
        assertFalse(NexusGeometryReferenceRepair.useful(plan,studio(listOf(source(1,true),source(2),source(9)),setOf(0,1,2),false)))
        assertFalse(NexusGeometryReferenceRepair.useful(plan,studio(listOf(source(1,true),source(2),source(7)),setOf(0,1,2),true)))
        candidate.getJSONObject("acquiredReferenceFitWitness").getJSONObject("observed").put("heldoutRmsSigma",5.0)
        assertFalse(NexusGeometryReferenceRepair.useful(plan,candidate))
    }
}
