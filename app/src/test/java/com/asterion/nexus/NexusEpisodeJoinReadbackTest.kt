package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusEpisodeJoinReadbackTest {
    @Test fun reorderedFramesAreAssignedByPresentationTimeNotDecodeOrder() {
        val clocks=NexusEpisodeJoinReadback.Clocks(listOf(1000L,2000L,500L))
        listOf(-1L,0L,2_990_000L,990_000L,3_000_000L,1_000_000L,3_500_000L).forEach {
            clocks.observe(it,true)
        }
        val result=clocks.finish(listOf(false,false,false),1L)
        assertEquals(990_000L,result.first().lastFrame)
        assertEquals(1_000_000L,result[1].firstFrame)
        assertEquals(2_990_000L,result[1].lastFrame)
        assertEquals(3_000_000L,result.last().firstFrame)
        assertEquals(3_000_000L,result.last().lastFrame)
    }
    @Test fun representativeFirstAndLastFramesCannotHideAMissingMiddleClip() {
        val clocks=NexusEpisodeJoinReadback.Clocks(listOf(1000L,1000L,1000L))
        clocks.observe(0L,true)
        clocks.observe(2_000_000L,true)
        assertTrue(runCatching{clocks.finish(listOf(false,false,false),1L)}.isFailure)
        clocks.observe(1_000_000L,true)
        assertTrue(runCatching{clocks.finish(listOf(false,true,false),100_000L)}.isFailure)
        clocks.observe(1_000_000L,false)
        assertEquals(3,clocks.finish(listOf(false,true,false),100_000L).size)
    }
    @Test fun journalPinsUseTheRendererOrderAndMustNameTheSameLocations() {
        val ids=listOf("f".repeat(64),"a".repeat(64))
        val locations=listOf(10L,14L)
        fun row(indices:List<Int>)=JSONObject().put("source_locations",JSONArray(indices.map{
            JSONObject().put("sha256",ids[it]).put("location",locations[it])
        }))
        val direct=row(listOf(0,1))
        val encoded=row(listOf(1,0))
        NexusEpisodeJoinReview.requireLocations(direct,ids,locations,false)
        NexusEpisodeJoinReview.requireLocations(encoded,ids,locations,true)
        NexusEpisodeJoinReview.requireLocations(JSONObject(),ids,emptyList(),false)
        assertTrue(runCatching{NexusEpisodeJoinReview.requireLocations(direct,ids,locations,true)}.isFailure)
        assertTrue(runCatching{NexusEpisodeJoinReview.requireLocations(encoded,ids,locations.reversed(),true)}.isFailure)
        assertTrue(runCatching{NexusEpisodeJoinReview.requireLocations(JSONObject(),ids,locations,false)}.isFailure)
    }

    @Test fun reopenedJournalRejectsDiscontinuousOrUnobservedJoin() {
        val rows=JSONArray()
        val clips=JSONArray()
        for(i in 0..1) {
            val start=i*1_000_000L
            rows.put(JSONObject().put("output_from_us",start).put("output_until_us",start+1_000_000L)
                .put("first_frame_us",start).put("last_frame_us",start+950_000L))
            clips.put(JSONObject().put("sha256",i.toString().repeat(64))
                .put("start_ms",1000L).put("end_ms",2000L).put("audio_track",-1))
        }
        val receipt=JSONObject().put("clips",clips).put("reopened_intervals",rows)
            .put("join_validation",NexusEpisodeJoinReadback.METHOD).put("duration_ms",2000L).put("mute",true)
        assertEquals(2,NexusEpisodeJoinReview.intervals(receipt,true).size)
        clips.getJSONObject(1).put("sha256","0".repeat(64))
        assertTrue(runCatching { NexusEpisodeJoinReview.intervals(receipt,true) }.isFailure)
        clips.getJSONObject(1).put("sha256","1".repeat(64))
        rows.getJSONObject(1).put("output_from_us",1_000_010L)
        assertTrue(runCatching { NexusEpisodeJoinReview.intervals(receipt,true) }.isFailure)
        rows.getJSONObject(1).put("output_from_us",1_000_000L).put("last_frame_us",2_000_000L)
        assertTrue(runCatching { NexusEpisodeJoinReview.intervals(receipt,true) }.isFailure)
    }
}
