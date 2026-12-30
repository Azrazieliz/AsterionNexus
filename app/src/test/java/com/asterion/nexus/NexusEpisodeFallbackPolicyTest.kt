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
    @Test fun heterogeneousAudioNegotiatesARealExportFormat(){
        val p=NexusEpisodeFallbackPolicy.profile(listOf(layout(1280.0,720.0,1,44100),
            layout(1920.0,1080.0,2,48000)))!!
        assertFalse(p.mute);assertEquals(2,p.requiredAudioChannels);assertEquals(48000,p.requiredAudioRate)
    }
    @Test fun homogeneousSurroundPreservesEveryMainChannel(){
        val p=NexusEpisodeFallbackPolicy.profile(listOf(layout(1280.0,720.0,6,48000),
            layout(1920.0,1080.0,6,96000)))!!
        assertEquals(6,p.requiredAudioChannels);assertEquals(96000,p.requiredAudioRate)
        assertFalse(p.mute);assertTrue(p.omitOtherTracks)
    }
    @Test fun onlyVideoOnlySourcesCanProduceAnAutomaticSilentResult(){
        val silent=layout(1280.0,720.0,0,0)
        val p=NexusEpisodeFallbackPolicy.profile(listOf(silent,silent))!!
        assertTrue(p.mute);assertEquals(0,p.requiredAudioChannels);assertEquals(0,p.requiredAudioRate)
        for(second in listOf(silent,layout(1920.0,1080.0,6,48000),layout(1920.0,1080.0,2,48000,false)))
            assertNull(NexusEpisodeFallbackPolicy.profile(listOf(layout(1280.0,720.0),second)))
    }
    @Test fun reviewedVisualCutCannotSilentlyChangeDubOrWitnessOrder(){
        val a="1".repeat(64); val b="2".repeat(64)
        val cut=NexusSceneCutPolicy.Cut(NexusSceneCutPolicy.Range(b,0,14000),
            NexusSceneCutPolicy.Range(a,1000,15000))
        val row=NexusSceneCutReceipt.bind(JSONObject().put("decision","OWNER_CUT")
            .put("matched_samples",8).put("sample_interval_ms",2000)
            .put("source_ordinal",1).put("retained_ordinal",0)
            .put("source_audio_track",6).put("retained_audio_track",2)
            .put("owner_muted",false),cut,NexusSceneCutReceipt.OWNER_METHOD)
        val clips=listOf(NexusVideoExport.Clip(a,0,30000,2),NexusVideoExport.Clip(b,14000,30000,6))
        val log=JSONArray().put(row)
        NexusSceneCutReceipt.requireValid(clips,log)
        assertTrue(runCatching{NexusSceneCutReceipt.requireValid(clips.reversed(),log)}.isFailure)
        assertTrue(runCatching{NexusSceneCutReceipt.requireValid(clips,log,true)}.isFailure)
        assertTrue(runCatching{NexusSceneCutReceipt.requireValid(listOf(clips.first().copy(audioTrack=1),clips.last()),log)}.isFailure)
        assertTrue(runCatching{NexusSceneCutReceipt.requireValid(listOf(clips.first(),clips.last().copy(audioTrack=1)),log)}.isFailure)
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
        assertTrue(runCatching { NexusEpisodeFallback.requireAutomaticProof(plan) }.exceptionOrNull()
            is NexusEpisodeFallback.ProfileReviewRequired)
        assertEquals(ids,plan.clips.map{it.sha});assertEquals(90000L,plan.clips[0].endMs)
        assertEquals(2,plan.clips[1].audioTrack)
        assertTrue(runCatching{NexusEpisodeFallback.decode(raw,"Series",ids.reversed())}.isFailure)
        rows.getJSONObject(0).put("decision","keep_unproven")
        assertTrue(runCatching{NexusEpisodeFallback.decode(raw,"Series",ids)}.isFailure)
    }
    @Test fun decodedOnlyExportRequiresTheWholeWitnessPreservingTimeline(){
        val a="a".repeat(64);val b="b".repeat(64)
        val cut=NexusSceneCutPolicy.Cut(NexusSceneCutPolicy.Range(b,20000L,40000L),
            NexusSceneCutPolicy.Range(a,20000L,40000L))
        val guard=NexusDecodedSceneAgreement.GUARD_MS
        val step=NexusDecodedSceneAgreement.FRAME_STEP_MS
        val row=NexusSceneCutReceipt.bind(JSONObject().put("decision","VERIFIED_REPEAT")
            .put("guard_ms",guard).put("visual_step_ms",step)
            .put("audio_rate",NexusDecodedSceneAgreement.RATE)
            .put("source_audio_track",1).put("retained_audio_track",1)
            .put("source_candidate_start_ms",20000L-guard).put("source_candidate_end_ms",40000L+guard)
            .put("retained_candidate_start_ms",20000L-guard).put("retained_candidate_end_ms",40000L+guard)
            .put("matched_visual_frames",20000L/step+1).put("audio_active_blocks",20)
            .put("audio_lag_samples",0).put("audio_mean_correlation",1.0)
            .put("audio_minimum_correlation",1.0).put("visual_mean_error",0.0)
            .put("visual_maximum_error",0.0),cut,NexusSceneCutReceipt.DECODED_METHOD)
        val rows=JSONArray().put(row)
        val durations=linkedMapOf(a to 100000L,b to 100000L)
        val baseline=NexusCombinedEpisodeTimeline.exact(durations,emptyList())
        val complete=NexusCombinedEpisodeTimeline.combined(baseline,listOf(cut),durations)
            .map{NexusVideoExport.Clip(it.sha,it.start,it.end,1)}
        NexusEpisodeProofReceipt.requireValid(complete,durations,rows,false)
        val unexplained=complete.mapIndexed{i,clip->if(i==0)
            NexusVideoExport.Clip(clip.sha,10000L,clip.endMs,clip.audioTrack) else clip}
        assertTrue(runCatching{NexusEpisodeProofReceipt.requireValid(unexplained,durations,rows,false)}.isFailure)
        val short=linkedMapOf(a to (40000L+guard-1),b to 100000L)
        assertTrue(runCatching{NexusEpisodeProofReceipt.requireValid(complete,short,rows,false)}.isFailure)
        val owner=NexusSceneCutReceipt.bind(JSONObject().put("decision","OWNER_CUT")
            .put("source_audio_track",1).put("retained_audio_track",1)
            .put("source_ordinal",1).put("retained_ordinal",0).put("owner_muted",false)
            .put("matched_samples",15).put("sample_interval_ms",2000).put("guarded_check",row),
            cut,NexusSceneCutReceipt.OWNER_METHOD)
        val reviewed=JSONArray().put(owner)
        NexusSceneCutReceipt.requireValid(complete,reviewed)
        NexusEpisodeProofReceipt.requireValid(complete,durations,reviewed,false,true)
        assertTrue(runCatching{NexusEpisodeProofReceipt.requireValid(complete,durations,reviewed,false)}.isFailure)
        assertTrue(runCatching{NexusEpisodeProofReceipt.requireValid(complete,short,reviewed,false,true)}.isFailure)
        row.put("source_audio_track",2)
        assertTrue(runCatching{NexusSceneCutReceipt.requireValid(complete,reviewed)}.isFailure)
        row.put("source_audio_track",1)
        owner.remove("guarded_check")
        assertTrue(runCatching{NexusSceneCutReceipt.requireValid(complete,reviewed)}.isFailure)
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


    @Test fun editingCannotInvalidateAPacketWitnessOrAuthorizeAutomaticChanges() {
        val a="1".repeat(64); val b="2".repeat(64)
        val durations=linkedMapOf(a to 100000L,b to 100000L)
        val proof=JSONObject().put("method",NexusEpisodeProofReceipt.METHOD).put("decision","VERIFIED_REPEAT")
            .put("source_sha",b).put("source_start_us",10000000L).put("source_end_us",30000000L)
            .put("retained_source_sha",a).put("retained_start_us",10000010L).put("retained_end_us",30000010L)
            .put("source_audio_track",2).put("retained_audio_track",1)
        val log=NexusEpisodeProofReceipt.forEditor(JSONArray().put(proof))
        val clips=listOf(NexusVideoExport.Clip(a,3000L,90000L,1),NexusVideoExport.Clip(b,0L,10000L,2),
            NexusVideoExport.Clip(b,30000L,100000L,2))
        NexusEpisodeProofReceipt.requireValid(clips,durations,log,false,true)
        assertTrue(runCatching { NexusEpisodeProofReceipt.requireValid(clips,durations,log,false) }.isFailure)
        for(broken in listOf(
            clips.first().copy(endMs=30000L),clips.first().copy(startMs=15000L),
            clips.first().copy(audioTrack=3))) {
            assertTrue(runCatching { NexusEpisodeProofReceipt.requireValid(listOf(broken)+clips.drop(1),durations,log,false,true) }.isFailure)
        }
        val reintroduced=clips.dropLast(1)+clips.last().copy(startMs=29000)
        assertTrue(runCatching { NexusEpisodeProofReceipt.requireValid(reintroduced,durations,log,false,true) }.isFailure)
    }
}
