package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMotionAcquiredEvidenceTest{
    @Test fun exactAcquiredWindowsKeepTheirOriginalClockAndRasterCustody(){
        val revision="a".repeat(64);val frame=JSONObject().put("sha256","b".repeat(64)).put("rasterSha256","c".repeat(64))
        val originals=JSONArray().put(frame)
        val row=JSONObject().put("startFrame",0).put("validFrames",1).put("clockHz",25)
            .put("sourceRasters",JSONArray().put(JSONObject(frame.toString()))).put("inputDigest","d".repeat(64)).put("outputDigest","e".repeat(64))
            .put("completeSearch",true).put("independentlyAccepted",false).put("acquiredAgreedFields",JSONObject().put("action","turn"))
        val report=JSONObject().put("schema","asterion.creator-acquired-motion-video/1").put("producerRevision",revision)
            .put("canonicalTruth",false).put("independentlyAccepted",false).put("physicalMotionEstablishedByInterpretation",false)
            .put("originalFrames",1).put("clockHz",25).put("windows",JSONArray().put(row))
        val motion=JSONObject().put("clockHz",25).put("correspondence",JSONObject().put("schema",NexusOriginalMotionRasters.TRANSPORT)
            .put("previewUsedAsEvidence",false).put("rasters",originals)).put("acquiredVideoInterpretation",report)
        val context=checkNotNull(NexusMotionAcquiredEvidence.context(motion,revision))
        assertEquals("turn",context.getJSONArray("windows").getJSONObject(0).getJSONObject("observedCandidateRoles").getString("action"))
        row.getJSONArray("sourceRasters").getJSONObject(0).put("rasterSha256","f".repeat(64))
        assertNull(NexusMotionAcquiredEvidence.context(motion,revision))
    }
}
