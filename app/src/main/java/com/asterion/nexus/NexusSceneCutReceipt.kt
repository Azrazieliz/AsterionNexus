package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Reopen the same cut/witness bindings before any codec or publication work.
 * Version one receipts lacked witness bounds; do not silently certify them. */
internal object NexusSceneCutReceipt {
    const val METHOD="visual-edge-review-v2"
    const val OWNER_METHOD="visual-edge-review-v3"
    const val DECODED_METHOD="decoded-av-repeat-v1"
    fun decode(log:JSONArray):List<NexusSceneCutPolicy.Cut>{
        NexusEpisodeResources.rows(log.length(),2048L,"Scene proof roster")
        NexusEpisodeResources.requireHeap(Math.multiplyExact(log.toString().length.toLong(),8L),"Scene proof text")
        val result=ArrayList<NexusSceneCutPolicy.Cut>()
        for(i in 0 until log.length()){
            val row=log.getJSONObject(i)
            val method=row.optString("method")
            if(method=="visual-edge-review-v1")
                throw IllegalArgumentException("Historical scene review has no exact witness bounds; reset and review the retained timeline again")
            val owner=method==METHOD || method==OWNER_METHOD
            if(!owner&&method!=DECODED_METHOD)continue // Exact-packet automatic receipts retain their own policy.
            require(row.getString("decision")==if(owner)"OWNER_CUT" else "VERIFIED_REPEAT")
            val removed=NexusSceneCutPolicy.Range(row.getString("source_sha"),row.getLong("start_ms"),row.getLong("end_ms"))
            val witness=NexusSceneCutPolicy.Range(row.getString("retained_source_sha"),
                row.getLong("retained_start_ms"),row.getLong("retained_end_ms"))
            if(owner){
                if(method==OWNER_METHOD){
                    val muted=row.getBoolean("owner_muted")
                    val sourceTrack=row.getInt("source_audio_track")
                    val witnessTrack=row.getInt("retained_audio_track")
                    require(sourceTrack>=-1 && witnessTrack>=-1 &&
                        (!muted || (sourceTrack==-1 && witnessTrack==-1)))
                    require(row.getInt("source_ordinal")>=0 && row.getInt("retained_ordinal")>=0 &&
                        row.getInt("source_ordinal")!=row.getInt("retained_ordinal"))
                }
                val samples=row.getInt("matched_samples")
                val step=row.getLong("sample_interval_ms")
                val checked=row.has("guarded_check")
                if(checked){
                    val evidence=row.getJSONObject("guarded_check")
                    require(method==OWNER_METHOD && !row.getBoolean("owner_muted") &&
                        evidence.getString("method")==DECODED_METHOD && !evidence.has("guarded_check") &&
                        row.getInt("source_audio_track")==evidence.getInt("source_audio_track") &&
                        row.getInt("retained_audio_track")==evidence.getInt("retained_audio_track") &&
                        decode(JSONArray().put(evidence)).single()==NexusSceneCutPolicy.Cut(removed,witness)){
                        "The checked audio, frames or retained copy changed."
                    }
                }
                val margins=if(checked)2L*NexusDecodedSceneAgreement.GUARD_MS else 0L
                require(samples in 8..1000&&step in 1..5000&&
                    Math.multiplyExact(samples-1L,step)==Math.addExact(removed.end-removed.start,margins)){"Scene sample coverage changed"}
            }else{
                val guard=row.getLong("guard_ms")
                val step=row.getLong("visual_step_ms")
                require(guard==NexusDecodedSceneAgreement.GUARD_MS&&step==NexusDecodedSceneAgreement.FRAME_STEP_MS&&
                    row.getInt("audio_rate")==NexusDecodedSceneAgreement.RATE&&
                    row.getInt("source_audio_track")>=0&&row.getInt("retained_audio_track")>=0)
                require(removed.start>=guard&&witness.start>=guard&&
                    row.getLong("source_candidate_start_ms")==removed.start-guard&&
                    row.getLong("source_candidate_end_ms")==Math.addExact(removed.end,guard)&&
                    row.getLong("retained_candidate_start_ms")==witness.start-guard&&
                    row.getLong("retained_candidate_end_ms")==Math.addExact(witness.end,guard))
                val extent=removed.end-removed.start
                val blocks=extent/1000L;val active=row.getInt("audio_active_blocks")
                require(extent>=12000&&extent+2*guard<=180000&&
                    row.getInt("matched_visual_frames").toLong()==extent/step+1&&active>=12&&active<=blocks&&active*10L>=blocks*9L&&
                    row.getInt("audio_lag_samples") in -NexusDecodedSceneAgreement.MAX_LAG..NexusDecodedSceneAgreement.MAX_LAG&&
                    row.getDouble("audio_mean_correlation") in 0.97..1.0&&row.getDouble("audio_minimum_correlation") in 0.94..1.0&&
                    row.getDouble("visual_mean_error") in 0.0..6.0&&row.getDouble("visual_maximum_error") in 0.0..9.0){"Decoded scene proof does not cover the exact removed interval"}
            }
            result.add(NexusSceneCutPolicy.Cut(removed,witness))
        }
        return result
    }
    fun requireValid(timeline:List<NexusVideoExport.Clip>,log:JSONArray,muted:Boolean=false){
        val cuts=decode(log)
        if(cuts.isNotEmpty())require(NexusSceneCutPolicy.valid(timeline.map{
            NexusSceneCutPolicy.Range(it.sha,it.startMs,it.endMs)
        },cuts)){"An approved removed scene was reintroduced or its exact retained witness was removed. Restore the reviewed timeline or reset and review it again."}
        val order=timeline.filterIndexed{i,clip->i==0 || timeline[i-1].sha!=clip.sha}.map{it.sha}
        for(i in 0 until log.length()){
            val row=log.getJSONObject(i)
            if(row.optString("method")==OWNER_METHOD){
                require(order.distinct().size==order.size){"The reviewed episode order changed."}
                fun bound(key:String,ordinal:String,track:String):Boolean {
                    val sha=row.getString(key)
                    return order.getOrNull(row.getInt(ordinal))==sha &&
                        (muted || timeline.filter{it.sha==sha}.all{it.audioTrack==row.getInt(track)})
                }
                require(muted==row.getBoolean("owner_muted") &&
                    bound("source_sha","source_ordinal","source_audio_track") &&
                    bound("retained_source_sha","retained_ordinal","retained_audio_track")){
                    "Order or audio changed after scene review. Restore the reviewed settings or reset and inspect again."
                }
                continue
            }
            if(row.optString("method")!=DECODED_METHOD)continue
            val source=row.getString("source_sha")
            val witness=row.getString("retained_source_sha")
            val expectedSource=row.getInt("source_audio_track")
            val expectedWitness=row.getInt("retained_audio_track")
            require(!muted&&timeline.any{it.sha==source}&&timeline.filter{it.sha==source}.all{it.audioTrack==expectedSource}&&
                timeline.any{it.sha==witness&&it.startMs<=row.getLong("retained_start_ms")&&
                    it.endMs>=row.getLong("retained_end_ms")&&it.audioTrack==expectedWitness}){
                "Decoded repeat proof requires the actual retained audio track"
            }
        }
    }
    fun bind(row:JSONObject,cut:NexusSceneCutPolicy.Cut,method:String=METHOD):JSONObject=row.put("method",method)
        .put("source_sha",cut.removed.sha).put("start_ms",cut.removed.start).put("end_ms",cut.removed.end)
        .put("retained_source_sha",cut.witness.sha).put("retained_start_ms",cut.witness.start)
        .put("retained_end_ms",cut.witness.end)
}
