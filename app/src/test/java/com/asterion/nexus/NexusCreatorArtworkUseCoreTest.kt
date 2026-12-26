package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorArtworkUseCoreTest{
    private val p=NexusCorpusProtocol
    private val scene=JSONObject().put("schema",NexusArtworkPhysicalReference.SOURCE)
        .put("scene",JSONObject().put("materials",JSONArray())).put("camera",JSONObject()).put("transport",JSONObject()).put("display",JSONObject())
    private val authority=JSONObject().put("profile","K03").put("namespace","theme").put("revision","a".repeat(64))
        .put("version","selected").put("physicalSourceSha256",p.digest(scene))
    private val raw="b".repeat(64);private val other="c".repeat(64);private val png="d".repeat(64);private val physicalProjection="e".repeat(64)
    private val sourceReceipt=JSONObject().put("schema",NexusArtworkPhysicalReference.RECEIPT).put("source",authority)
        .put("producerRevision","native").put("artworkHead","head").put("samplingComplete",true)
        .put("geometry","actual-authored-triangles").put("projectionSha256",physicalProjection)
        .put("empiricalAcceptance","pending").put("artisticAcceptance","unreviewed").toString()
    private val view=JSONObject().put("schema",NexusArtworkPhysicalReference.VIEW).put("physicalSourceSha256",p.digest(scene))
        .put("physicalReceiptSha256",p.digest(sourceReceipt)).put("physicalReceiptWire",sourceReceipt).put("projectionSha256",physicalProjection)
    private fun observation(raster:String,error:Double,support:String="f".repeat(64))=JSONObject()
        .put("schema",NexusArtworkPhysicalReference.FEEDBACK).put("source",authority).put("producerRevision","native").put("artworkHead","head")
        .put("candidateRasterSha256",raster).put("candidateProjectionSha256","1".repeat(64))
        .put("physicalProjectionSha256",physicalProjection).put("physicalReceiptSha256",p.digest(sourceReceipt))
        .put("sourceFeatureKey","2".repeat(64)).put("supportSha256",support).put("actualCommonProjectionCells",12)
        .put("excludedAuthoredSubjects",0).put("observedMaterialIdentity",false).put("artisticAcceptance","unreviewed")
        .put("levels",JSONArray().put(JSONObject().put("scale",1).put("channels",2).put("observedBlocks",3).put("observedLinks",1)
            .put("cellResidual",error).put("relationResidual",error)))
    private fun record(error:Double=.2,otherError:Double=.4,support:String="f".repeat(64))=JSONObject()
        .put("schema","nexus.progressive-canvas/6").put("artisticAcceptance","unreviewed").put("canvasWork","3".repeat(64))
        .put("revision","native").put("artworkHead","head").put("width",4).put("height",4)
        .put("encodedSha256",png).put("artworkFullRaster",JSONObject().put("rgbaSha256",raw))
        .put("progressivePng",JSONObject().put("schema","nexus.canvas-png-roundtrip/1").put("encodedSha256",png)
            .put("rgbaSha256",raw).put("bytes",100).put("width",4).put("height",4))
        .put("artworkFinalPhysicalObservedAppearance",observation(raw,error))
        .put("artworkPhases",JSONArray().put(JSONObject().put("candidates",JSONArray()
            .put(JSONObject().put("rasterSha256",other).put("physicalObservedAppearance",observation(other,otherError,support)).put("authoredPhysicalField",view)))))
    @Test fun exactRetainedRasterAndIndependentSceneAreRequired(){
        val record=record()
        val publication=JSONObject().put("schema","nexus.canvas-publication/1").put("work",record.getString("canvasWork"))
            .put("bytes",100).put("record",record)
        assertTrue(NexusCreatorArtworkUseCore.publication(record,publication,png,100))
        assertFalse(NexusCreatorArtworkUseCore.publication(record,publication,"4".repeat(64),100))
        val proof=checkNotNull(NexusCreatorArtworkUseCore.physical(record,authority,scene))
        assertEquals(1,proof.getInt("comparableGains"));assertTrue(proof.getBoolean("verifiedPositiveUse"))
        assertFalse(proof.getBoolean("productionQualityAccepted"));assertFalse(proof.getBoolean("causalUtilityEstablished"))
        assertNull(NexusCreatorArtworkUseCore.physical(record,authority,p.copy(scene).put("camera",JSONObject().put("position",1))))
        record.getJSONArray("artworkPhases").getJSONObject(0).getJSONArray("candidates").getJSONObject(0).remove("authoredPhysicalField")
        assertNull(NexusCreatorArtworkUseCore.physical(record,authority,scene))
    }
    @Test fun incompatibleSupportCannotBuyImprovementAndRegressionIsDiagnostic(){
        assertNull(NexusCreatorArtworkUseCore.physical(record(support="6".repeat(64)),authority,scene))
        val proof=checkNotNull(NexusCreatorArtworkUseCore.physical(record(.5,.2),authority,scene))
        assertEquals(1,proof.getInt("comparableRegressions"));assertFalse(proof.getBoolean("verifiedPositiveUse"));assertTrue(proof.getBoolean("diagnosticFailure"))
    }
}
