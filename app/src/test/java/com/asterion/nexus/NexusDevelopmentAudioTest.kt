package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDevelopmentAudioTest{
    private val p=NexusCorpusProtocol
    private val source=p.digest("long recording")
    private val pin=NexusPrivateReviewSource.Binding("integrated","1".repeat(64),
        "ec16ff62-da2b-491f-b58d-e8b947969a02","E06","2".repeat(64),"1".repeat(64),200)
    private fun recording():JSONObject{
        val data=JSONObject().put("schema",NexusDevelopmentAudio.SCHEMA).put("source",source)
            .put("sampleRate",24000).put("bytes",48000044).put("frames",12000000)
        val row=JSONObject().put("purpose","novel").put("brief","speak").put("argument",JSONArray())
            .put("notes",JSONArray()).put("source",source).put(NexusDevelopmentAudio.FIELD,data)
        return row.put("caseId",NexusPairedDecision.caseId(row))
    }
    @Test fun descriptorsNeverAffectTheSeedOrGrantOtherPaths(){
        val row=recording()
        val id=row.getString("caseId")
        val instruction=p.copy(row).apply{remove(NexusDevelopmentAudio.FIELD);remove("source")}
        assertEquals(id,NexusPairedDecision.caseId(instruction))
        val suite=JSONObject().put("automatic",true).put("cases",JSONArray().put(row))
            .put("policy",NexusPairedDecision.policy).put("observationPolicy",NexusPairedDecision.structure)
        val resources=JSONObject().put("read_bytes",100000000L).put("work",2000000000L)
        val grant=checkNotNull(NexusDevelopmentAudio.opening(pin,suite,resources))
        assertEquals(pin.sha,grant.getString("producer"))
        assertEquals(source,grant.getJSONObject("cases").getJSONObject(id).getString("source"))
        assertFalse(grant.toString().contains("pcm16le"))
        assertTrue(runCatching{NexusDevelopmentAudio.opening(pin,suite,resources.put("read_bytes",48000044L))}.isFailure)
        row.getJSONObject(NexusDevelopmentAudio.FIELD).put("path","other")
        assertTrue(runCatching{NexusDevelopmentAudio.validate("E06",row)}.isFailure)
    }
    @Test fun deliveredMeasurementsMustMatchTheFrozenClockAndDuration(){
        val row=recording()
        val details=p.copy(row.getJSONObject(NexusDevelopmentAudio.FIELD)).put("case",row.getString("caseId"))
            .put("exportedSamples",11999996)
        val observation=JSONObject().put("details",details).put("errors",JSONObject().put("durationSamples",4))
        NexusDevelopmentAudio.verify("E06",row,observation)
        assertTrue(runCatching{NexusDevelopmentAudio.verify("E05",row,observation)}.isFailure)
        details.put("sampleRate",8000)
        assertTrue(runCatching{NexusDevelopmentAudio.verify("E06",row,observation)}.isFailure)
        details.put("sampleRate",24000).put("exportedSamples",12000000)
        assertTrue(runCatching{NexusDevelopmentAudio.verify("E06",row,observation)}.isFailure)
    }
    @Test fun projectedReceiptPreservesPhysicalClockAndRejectsChangedExtent(){
        val row=recording()
        val details=p.copy(row.getJSONObject(NexusDevelopmentAudio.FIELD)).put("case",row.getString("caseId"))
            .put("exportedSamples",11999996).put("renderedRate",48000)
            .put("renderedChannels",1).put("renderedFrames",23999991)
            .put("comparisonProjection","voice-reference-clock-observation/1")
        val observation=JSONObject().put("details",details).put("errors",JSONObject().put("durationSamples",4))
        NexusDevelopmentAudio.verify("E06",row,observation)
        details.put("renderedFrames",23999993)
        assertTrue(runCatching{NexusDevelopmentAudio.verify("E06",row,observation)}.isFailure)
        details.put("renderedFrames",23999991).put("renderedRate",44100)
        assertTrue(runCatching{NexusDevelopmentAudio.verify("E06",row,observation)}.isFailure)
        details.put("renderedRate",48000).put("renderedChannels",3)
        assertTrue(runCatching{NexusDevelopmentAudio.verify("E06",row,observation)}.isFailure)
    }
}
