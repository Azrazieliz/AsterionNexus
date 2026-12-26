package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkPhysicalReferenceTest {
    @Test fun physicalCaptureRequiresActualAuthoredSceneAndRetainsExactAuthority(){
        val authority=JSONObject().put("profile","K03").put("namespace","asterion:K03/material").put("revision","aa".repeat(32))
            .put("sha256","bb".repeat(32)).put("manifestChunk","cc".repeat(32)).put("version","v1").put("constructionDigest","dd".repeat(32))
        val scene=JSONObject("""{"physicalScene":{"schema":"asterion.theme-radiometric-scene/1","scene":{"lengthUnit":"m","spectralUnit":"per-nm","triangles":[{}],"materials":[{"kind":"dielectric"},{"kind":"conductor"}],"media":[{}],"pointLights":[{}]},"camera":{"sensorWidth":1,"sensorHeight":1},"transport":{"schema":"asterion.transport/1"},"display":{"encoding":"sRGB","exposure":1,"toneMapping":"linear"}}}""")
        val source=checkNotNull(NexusArtworkPhysicalReference.capture(scene,authority))
        assertTrue(NexusArtworkPhysicalReference.unchanged(source,scene))
        val summary=NexusArtworkPhysicalReference.summary(source)
        assertEquals(1,summary.getInt("triangles"));assertEquals("[\"conductor\",\"dielectric\"]",summary.getJSONArray("materialKinds").toString())
        assertNull(NexusArtworkPhysicalReference.capture(JSONObject().put("material","glass"),authority))
        val changed=JSONObject(scene.toString());changed.getJSONObject("physicalScene").getJSONObject("camera").put("sensorWidth",2)
        assertFalse(NexusArtworkPhysicalReference.unchanged(source,changed))
        val raw=ByteArray(16);val sha=NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
        val receipt=JSONObject().put("schema",NexusArtworkPhysicalReference.RECEIPT).put("source",source.getJSONObject("authority"))
            .put("producerRevision","r").put("artworkHead","E02").put("canvas",JSONArray(listOf(8,4))).put("projectionResolution",JSONArray(listOf(2,2)))
            .put("fitted",JSONArray(listOf(0,0,2,1))).put("projectionSha256",sha).put("samplingComplete",true)
            .put("geometry","actual-authored-triangles").put("empiricalAcceptance","pending").put("artisticAcceptance","unreviewed")
        val wire=receipt.toString()
        val result=JSONObject().put("schema",NexusArtworkPhysicalReference.VIEW).put("physicalSourceSha256",source.getJSONObject("authority").getString("physicalSourceSha256"))
            .put("physicalReceiptWire",wire).put("physicalReceiptSha256",NexusCorpusProtocol.digest(wire)).put("projectionSha256",sha)
            .put("width",2).put("height",2).put("fitted",JSONArray(listOf(0,0,2,1))).put("rgba",NexusCorpusProtocol.hex(raw))
        assertSame(result,NexusArtworkPhysicalReference.verify(source,result,"r","E02",8,4))
        result.put("rgba","ff"+result.getString("rgba").drop(2))
        assertTrue(runCatching{NexusArtworkPhysicalReference.verify(source,result,"r","E02",8,4)}.isFailure)
    }
    @Test fun physicalDetailRequiresActualSensorGrantAndExactRegisteredReceipt(){
        val authority=JSONObject().put("profile","K03").put("namespace","asterion:K03/material").put("revision","aa".repeat(32))
            .put("sha256","bb".repeat(32)).put("manifestChunk","cc".repeat(32)).put("version","v1").put("constructionDigest","dd".repeat(32))
        val scene=JSONObject("""{"physicalScene":{"schema":"asterion.theme-radiometric-scene/1","scene":{},"camera":{"sensorWidth":1,"sensorHeight":1},"transport":{"schema":"asterion.transport/1","maximumExtent":[4,4],"maximumRasterPixels":64},"display":{}}}""")
        val source=checkNotNull(NexusArtworkPhysicalReference.capture(scene,authority))
        assertEquals(listOf(2,0,8,8),NexusArtworkPhysicalReference.fitted(source,12,8));assertTrue(NexusArtworkPhysicalReference.detailAdmitted(source,12,8))
        val seed="ee".repeat(32)
        val actual=JSONObject().put("schema",NexusArtworkPhysicalReference.DETAIL).put("source",source.getJSONObject("authority"))
            .put("producerRevision","r").put("artworkHead","E02").put("seed",seed).put("canvas",JSONArray(listOf(12,8))).put("window",JSONArray(listOf(0,0,4,4)))
            .put("fittedSensor",JSONArray(listOf(2,0,8,8))).put("clip",JSONArray(listOf(2,0,2,4))).put("actualSensorOrigin",JSONArray(listOf(0,0)))
            .put("coveredPixels",8).put("sampleCountRange",JSONArray(listOf(2,3))).put("samplingComplete",true).put("sourceProjectionSha256","ff".repeat(32))
            .put("changedLatentCells",2).put("changedLatentCodes",4).put("nativeSourceEncoderExecuted",true).put("establishedMaterialIdentity",false).put("artisticAcceptance","unreviewed")
        assertSame(actual,NexusArtworkPhysicalReference.verifyDetail(source,actual,"r","E02",seed,12,8,0,0,4,4))
        actual.put("actualSensorOrigin",JSONArray(listOf(1,0)))
        assertTrue(runCatching{NexusArtworkPhysicalReference.verifyDetail(source,actual,"r","E02",seed,12,8,0,0,4,4)}.isFailure)
        scene.getJSONObject("physicalScene").getJSONObject("transport").remove("maximumRasterPixels")
        val other=checkNotNull(NexusArtworkPhysicalReference.capture(scene,authority))
        assertFalse(NexusArtworkPhysicalReference.detailAdmitted(other,12,8));assertTrue(NexusArtworkPhysicalReference.detailAdmitted(other,6,4))
    }

    @Test fun physicalFeedbackRequiresSameSourceSupportAndNoTradeAcrossObservedScales(){
        fun observation(a:Double,b:Double,support:String="aa".repeat(32))=JSONObject().put("sourceFeatureKey","bb".repeat(32)).put("supportSha256",support)
            .put("levels",JSONArray().put(JSONObject().put("scale",1).put("channels",2).put("observedBlocks",4).put("observedLinks",2).put("cellResidual",a).put("relationResidual",a))
                .put(JSONObject().put("scale",2).put("channels",2).put("observedBlocks",2).put("observedLinks",1).put("cellResidual",b).put("relationResidual",b)))
        val old=observation(2.0,2.0)
        assertEquals(-1,NexusArtworkPhysicalReference.compareFeedback(observation(1.0,2.0),old))
        assertEquals(1,NexusArtworkPhysicalReference.compareFeedback(observation(3.0,2.0),old))
        assertNull(NexusArtworkPhysicalReference.compareFeedback(observation(1.0,3.0),old))
        assertNull(NexusArtworkPhysicalReference.compareFeedback(observation(1.0,2.0,"cc".repeat(32)),old))
    }

}
