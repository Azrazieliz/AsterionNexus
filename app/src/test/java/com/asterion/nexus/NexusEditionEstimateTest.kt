package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray

class NexusEditionEstimateTest{
    private val mib=1L shl 20
    private fun progress():JSONObject{
        val hash="a".repeat(64)
        val span=JSONObject().put("bytes",128).put("sha256","b".repeat(64)).put("nativeDigest","c".repeat(64))
        val tensor=JSONObject().put("sha256",hash).put("shape",JSONArray().put(8).put(8)).put("dtype","f32le")
            .put("bytes",256).put("nativeSpans",JSONArray().put(span).put(span))
        val p=JSONObject().put("tensor",tensor).put("first",JSONObject().put("bytes",512))
            .put("second",JSONObject().put("bytes",512))
        return JSONObject().put("checkpoint",JSONObject().put("parameters",JSONObject().put("p",p)))
            .put("tensorSha256",JSONObject().put("p",hash))
    }
    @Test fun signedExtentsPreserveLogicalRepeatsButExcludeOptimizerHistory(){
        val record=progress()
        val measured=NexusEditionEstimate.measure(record,150,300){}
        assertEquals(NexusEditionEstimate.Tensors(256,2,128,450),measured)
        record.getJSONObject("checkpoint").getJSONObject("parameters").getJSONObject("p")
            .getJSONObject("tensor").getJSONArray("nativeSpans").getJSONObject(0).put("bytes",120)
        assertTrue(runCatching{NexusEditionEstimate.measure(record,150,300){}}.isFailure)
    }
    @Test fun oneLargeEditionDoesNotNeedItsLogicalLengthInRam(){
        val weights=NexusEditionEstimate.Tensors(10L shl 30,10240,mib,mib)
        val resolver=NexusEditionEstimate.Tensors(30*mib,30,mib,128L*1024)
        val parent=17*mib
        val grant=NexusEditionEstimate.suggest(weights+resolver,parent,10*mib,400*mib,25L shl 30)
        assertTrue(grant.source>weights.weights+resolver.weights)
        assertTrue(grant.candidate>=grant.source+parent)
        assertTrue(grant.memory<=300*mib)
        assertEquals(grant.workCeiling,grant.work)
        assertTrue(runCatching{NexusEditionEstimate.suggest(weights,parent,10*mib,400*mib,8L shl 30)}.isFailure)
    }
    @Test fun newAutomaticCreationUsesMeasuredPackageAndLiveHeadroom(){
        val measured=NexusPhoneBudget.Edition(64*mib,128*mib,memory=192*mib)
        val small=NexusEditionEstimate.automaticCreationLimits(measured,2L shl 30)
        val large=NexusEditionEstimate.automaticCreationLimits(measured,8L shl 30)
        assertEquals(measured.source,small.source)
        assertEquals(measured.memory,small.memory)
        assertTrue(small.candidate>=measured.candidate)
        assertTrue(small.work>measured.work)
        assertTrue(large.output>small.output&&large.scratch>small.scratch&&large.work>small.work)
        assertTrue(large.peak+large.output+large.scratch<=8L shl 30)
        assertTrue(runCatching{NexusEditionEstimate.automaticCreationLimits(measured,100*mib)}.isFailure)
    }
    @Test fun measuredApprovalsCannotSilentlyFollowADifferentParentOrInterpreter(){
        val pins=NexusEditionEstimate.Basis("E03","head","earlier","writing")
        pins.checkSource("E03","head","writing");pins.checkParent("earlier")
        assertTrue(runCatching{pins.checkSource("E03","head","other")}.isFailure)
        assertTrue(runCatching{pins.checkParent(null)}.isFailure)
        assertTrue(runCatching{pins.checkParent("new")}.isFailure)
    }
}
