package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorMotionUseCoreTest {
    private val h="a".repeat(64)
    private val manifest="b".repeat(64)
    private val output="c".repeat(64)
    private val pin=NexusPrivateReviewSource.Binding("knowledge",h,"fictional-motion","K06",h,h,100)
    private fun source()=JSONObject().put("profile","K06").put("namespace",pin.namespace)
        .put("revision",pin.revision).put("sha256",pin.sha).put("manifestChunk",manifest)
    private fun receipt():JSONObject {
        val bank=JSONObject().put("bankSha256",h).put("actualLaws",JSONArray(listOf(source())))
            .put("absoluteRestScreenDisplacement",true).put("opticalFlowClaimed",false).put("frames",8).put("bytes",4096)
        val motion=JSONObject().put("schema","asterion.e04-general-affine-motion/1")
            .put("originalRestScalePreserved",true).put("observedJointSamples",16)
            .put("projectedSquaredErrorBefore",2.0).put("projectedSquaredErrorAfter",0.5).put("responsiveK06",bank)
        val native=JSONObject().put("schema","asterion.e04-general-rig-clip/1").put("sourceUnchanged",true)
            .put("qualityAccepted",false).put("fps",24).put("frames",8).put("bytes",2000)
            .put("sha256",h).put("sourceSha256",manifest).put("witness",JSONObject().put("motion",motion))
        fun shot(start:Int,end:Int)=JSONObject().put("frames",end-start).put("rgbaSha256",h).put("generalRig",
            JSONObject().put("schema","nexus.e04-general-rig-layer/1").put("native",JSONObject(native.toString()))
                .put("renderDigest",h).put("sha256",h).put("clipRange",JSONArray(listOf(start,end))))
        val result=JSONObject().put("qualityAccepted",false).put("exactTiming",true).put("fps",24).put("frames",8)
            .put("knowledge",JSONArray(listOf(source()))).put("encodedApngSha256",output).put("orderedRgbaSha256",h)
            .put("shotEvidence",JSONArray(listOf(shot(0,3),shot(3,8))))
        return JSONObject().put("profile","E04").put("nativeResult",result)
            .put("files",JSONArray(listOf(JSONObject().put("mime","image/apng").put("sha256",output).put("bytes",9000))))
    }
    @Test fun completeDeliveredRigEvidenceDoesNotBecomeQualityOrCausality(){
        val row=receipt()
        val result=checkNotNull(NexusCreatorMotionUseCore.measure(pin,manifest,row,h))
        assertTrue(result.getBoolean("verifiedPositiveUse"))
        assertFalse(result.getBoolean("productionQualityAccepted"))
        assertFalse(result.getBoolean("causalUtilityEstablished"))
        assertEquals(16L,result.getLong("actualJointSamples"))
        assertEquals(8,result.getInt("exactDeliveredFrames"))
        assertEquals(1,result.getJSONArray("actualRenderedClips").length())
    }
    @Test fun excludesWrongLawAndPartialClip(){
        val partial=receipt()
        val shot=partial.getJSONObject("nativeResult").getJSONArray("shotEvidence").getJSONObject(1)
        shot.getJSONObject("generalRig").put("clipRange",JSONArray(listOf(4,8)))
        assertNull(NexusCreatorMotionUseCore.measure(pin,manifest,partial,h))
        val mismatch=receipt()
        mismatch.getJSONObject("nativeResult").getJSONArray("shotEvidence").getJSONObject(0)
            .getJSONObject("generalRig").getJSONObject("native").getJSONObject("witness").getJSONObject("motion")
            .getJSONObject("responsiveK06").getJSONArray("actualLaws").getJSONObject(0).put("sha256",manifest)
        assertNull(NexusCreatorMotionUseCore.measure(pin,manifest,mismatch,h))
    }
}
