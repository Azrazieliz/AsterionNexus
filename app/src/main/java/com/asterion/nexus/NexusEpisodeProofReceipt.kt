package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Reopen all exact and decoded proof records before trusting a retained
 * automatic timeline. Exact-packet and decoded sources share one complement
 * and protect each other's surviving copies. */
internal object NexusEpisodeProofReceipt {
    const val METHOD="exact-av-repeat-v2"
    const val MAX_REVIEW_CHARS=512*1024
    const val MAX_PLAN_BYTES=1024*1024
    fun exact(rows:JSONArray,durations:Map<String,Long>):NexusCombinedEpisodeTimeline.Exact{
        require(rows.length()<=400&&rows.toString().length<=MAX_REVIEW_CHARS)
        val proofs=ArrayList<NexusCombinedEpisodeTimeline.Proof>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            require(row.getString("method")==METHOD&&row.getString("decision")=="VERIFIED_REPEAT")
            require(row.getInt("source_audio_track")>=0&&row.getInt("retained_audio_track")>=0)
            proofs.add(NexusCombinedEpisodeTimeline.Proof(row.getString("source_sha"),
                row.getLong("source_start_us"),row.getLong("source_end_us"),row.getString("retained_source_sha"),
                row.getLong("retained_start_us"),row.getLong("retained_end_us")))
        }
        return NexusCombinedEpisodeTimeline.exact(durations,proofs)
    }
    fun requireValid(clips:List<NexusVideoExport.Clip>,durations:Map<String,Long>,rows:JSONArray,muted:Boolean){
        require(rows.length()<=600&&rows.toString().length<=MAX_REVIEW_CHARS)
        val exactRows=JSONArray();val decoded=JSONArray()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            when(row.optString("method")){
                METHOD->{
                    if(!muted){
                        val source=row.getString("source_sha");val witness=row.getString("retained_source_sha")
                        require(clips.any{it.sha==source}&&clips.filter{it.sha==source}.all{it.audioTrack==row.getInt("source_audio_track")}&&
                            clips.any{it.sha==witness}&&clips.filter{it.sha==witness}.all{it.audioTrack==row.getInt("retained_audio_track")})
                    }
                    exactRows.put(row)
                }
                NexusSceneCutReceipt.DECODED_METHOD->decoded.put(row)
            }
        }
        if(exactRows.length()==0&&decoded.length()==0)return
        val baseline=exact(exactRows,durations)
        val cuts=NexusSceneCutReceipt.decode(decoded)
        // Reopened original durations, not just receipt metadata, must
        // accommodate the complete guarded comparison on both sources.
        require(cuts.all{cut->cut.removed.sha in durations&&cut.witness.sha in durations&&
            Math.addExact(cut.removed.end,NexusDecodedSceneAgreement.GUARD_MS)<=durations.getValue(cut.removed.sha)&&
            Math.addExact(cut.witness.end,NexusDecodedSceneAgreement.GUARD_MS)<=durations.getValue(cut.witness.sha)}){"Decoded proof extends beyond a reopened original"}
        val expected=NexusCombinedEpisodeTimeline.combined(baseline,cuts,durations)
        require(expected==clips.map{NexusSceneCutPolicy.Range(it.sha,it.startMs,it.endMs)}){"Episode plan contains an unexplained cut or missing witness"}
        NexusSceneCutReceipt.requireValid(clips,decoded,muted)
    }
}
