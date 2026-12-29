package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusProjectRigDonorTest {
    private val proof=JSONObject().put("frames",192).put("fps",24).put("targetModel","a".repeat(64))
        .put("clipSha256","b".repeat(64)).put("ordinal",7).put("sourceTracks",2)
    private fun native():JSONObject{
        val channels=JSONArray((1..2).map{JSONObject().put("originalCurveClockQualified",true).put("sourceNode",it).put("targetNode",it+2).put("path","rotation")})
        val law=JSONObject().put("schema","asterion.e04-authored-structural-retarget/1").put("targetSha256",proof.getString("targetModel"))
            .put("donorSha256",proof.getString("clipSha256")).put("originalClipOrdinal",7)
            .put("originalSeconds",JSONArray(listOf(0.0,191.0/24))).put("unresolvedOriginalChannels",JSONArray()).put("transferredChannels",channels)
            .put("jointCorrespondences",JSONArray().put(JSONObject())).put("actualCheckedSkinSamples",192)
            .put("editableContinuity",JSONObject().put("sourceCurveAndSkinCompared",true).put("serializedKeysAndInterpolationVerified",true).put("sampledFallbackTracks",0))
            .put("originalGeometryMaterialAndBindPreserved",true).put("unmappedTargetJointsRetained",true)
            .put("sourceAuthoredMotion",true).put("independentCaptureClaimed",false).put("rasterIkUsed",false).put("independentMotionQualityVerified",false)
        return JSONObject().put("schema","asterion.e04-general-rig-clip/1").put("sourceSha256",proof.getString("targetModel"))
            .put("frames",192).put("fps",24).put("sourceUnchanged",true).put("qualityAccepted",false)
            .put("witness",JSONObject().put("motion",law))
    }
    @Test fun exactCrossBodyClockAndAllChannelsRequired(){
        val observed=native()
        assertTrue(NexusProjectRigDonor.nativeAccepted(proof,observed))
        val law=observed.getJSONObject("witness").getJSONObject("motion")
        law.getJSONArray("originalSeconds").put(1,8.0)
        assertFalse(NexusProjectRigDonor.nativeAccepted(proof,observed))
        law.getJSONArray("originalSeconds").put(1,191.0/24)
        law.getJSONArray("unresolvedOriginalChannels").put(JSONObject())
        assertFalse(NexusProjectRigDonor.nativeAccepted(proof,observed))
    }
    @Test fun partialSkinOrDiscreteFallbackNotFullNativeTransfer(){
        val observed=native();val law=observed.getJSONObject("witness").getJSONObject("motion")
        law.put("actualCheckedSkinSamples",191)
        assertFalse(NexusProjectRigDonor.nativeAccepted(proof,observed))
        law.put("actualCheckedSkinSamples",192);law.getJSONObject("editableContinuity").put("sampledFallbackTracks",1)
        assertFalse(NexusProjectRigDonor.nativeAccepted(proof,observed))
    }
}
