package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusEpisodeFallbackPolicyTest {
    private fun layout(w:Double,h:Double,channels:Int=2,rate:Int=48000,stageable:Boolean=true)=
        NexusEpisodeFallbackPolicy.Layout(w,h,4_000_000,channels,rate,stageable)

    @Test fun heterogeneousDisplayKeepsMainAudioAndUsesLargestCanvas(){
        val p=NexusEpisodeFallbackPolicy.profile(listOf(layout(1280.0,720.0),layout(1920.0,1080.0)))!!
        assertEquals(1920,p.width);assertEquals(1080,p.height)
        assertFalse(p.mute);assertTrue(p.omitOtherTracks)
        assertEquals(2,p.requiredAudioChannels);assertEquals(48000,p.requiredAudioRate)
    }
    @Test fun unavailableCoherentAudioUsesApprovedMuteNotManualProfileReview(){
        for(second in listOf(layout(1920.0,1080.0,0,0),layout(1920.0,1080.0,2,44100),
            layout(1920.0,1080.0,2,48000,false))){
            val p=NexusEpisodeFallbackPolicy.profile(listOf(layout(1280.0,720.0),second))!!
            assertTrue(p.mute);assertEquals(0,p.requiredAudioChannels);assertEquals(0,p.requiredAudioRate)
        }
    }
    @Test fun retainedPlanPreservesExactEpisodeOrderAndCutEvidence(){
        val ids=listOf("a".repeat(64),"b".repeat(64))
        val rows=JSONArray().put(JSONObject().put("sha256",ids[0]).put("duration_ms",100000)
            .put("start_ms",0).put("end_ms",90000).put("audio_track",1).put("decision","exact_repeated_edge"))
            .put(JSONObject().put("sha256",ids[1]).put("duration_ms",100000)
                .put("start_ms",0).put("end_ms",100000).put("audio_track",2).put("decision","keep_unproven"))
        val raw=JSONObject().put("schema","nexus-episode-transcode/1").put("identity","assembly-v2:Series:"+ids.joinToString(","))
            .put("profile",JSONObject().put("width",1920).put("height",1080).put("bitrate",4000000)
                .put("mute",false).put("channels",2).put("rate",48000)).put("clips",rows)
        val plan=NexusEpisodeFallback.decode(raw,"Series",ids)
        assertEquals(ids,plan.clips.map{it.sha});assertEquals(90000L,plan.clips[0].endMs)
        assertEquals(2,plan.clips[1].audioTrack)
        assertTrue(runCatching{NexusEpisodeFallback.decode(raw,"Series",ids.reversed())}.isFailure)
        rows.getJSONObject(0).put("decision","keep_unproven")
        assertTrue(runCatching{NexusEpisodeFallback.decode(raw,"Series",ids)}.isFailure)
    }
    @Test fun retainedMultiIntervalPlanPreservesColdOpenAndRejectsOverlap(){
        val ids=listOf("a".repeat(64),"b".repeat(64),"c".repeat(64))
        fun row(id:String,ranges:List<Pair<Long,Long>>)=JSONObject().put("sha256",id).put("duration_ms",100000)
            .put("audio_track",1).put("decision",if(ranges.sumOf{it.second-it.first}<100000)"exact_repeated_segments" else "keep_unproven")
            .put("keep",JSONArray().apply{ranges.forEach{(a,b)->put(JSONObject().put("start_ms",a).put("end_ms",b))}})
        val rows=JSONArray().put(row(ids[0],listOf(0L to 90000L,98000L to 100000L)))
            .put(row(ids[1],listOf(0L to 5000L,15000L to 90000L,98000L to 100000L)))
            .put(row(ids[2],listOf(0L to 4000L,14000L to 100000L)))
        val raw=JSONObject().put("schema","nexus-episode-transcode/2").put("identity","assembly-v2:Series:"+ids.joinToString(","))
            .put("profile",JSONObject().put("width",1920).put("height",1080).put("bitrate",4000000)
                .put("mute",false).put("channels",2).put("rate",48000)).put("clips",rows)
        val clips=NexusEpisodeFallback.decode(raw,"Series",ids).clips
        assertEquals(listOf(ids[0],ids[0],ids[1],ids[1],ids[1],ids[2],ids[2]),clips.map{it.sha})
        assertEquals(5000L,clips[2].endMs);assertEquals(15000L,clips[3].startMs)
        rows.getJSONObject(1).getJSONArray("keep").getJSONObject(1).put("start_ms",4000)
        assertTrue(runCatching{NexusEpisodeFallback.decode(raw,"Series",ids)}.isFailure)
    }

}
