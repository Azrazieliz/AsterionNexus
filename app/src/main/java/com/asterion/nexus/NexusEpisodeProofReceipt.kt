package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Reopen all exact and decoded proof records before trusting a retained
 * automatic timeline. Exact-packet and decoded sources share one complement
 * and protect each other's surviving copies. */
internal object NexusEpisodeProofReceipt {
    const val METHOD="exact-av-repeat-v2"
    private const val EDITOR_METHOD="editor-retained-exact-av/1"
    const val MAX_REVIEW_CHARS=512*1024
    const val MAX_PLAN_BYTES=1024*1024
    fun exact(rows:JSONArray,durations:Map<String,Long>):NexusCombinedEpisodeTimeline.Exact{
        NexusEpisodeResources.rows(rows.length(),2048L,"Exact episode proof roster")
        NexusEpisodeResources.requireHeap(Math.multiplyExact(rows.toString().length.toLong(),8L),"Exact episode proof text")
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
    /** The timeline editor admits manual trims, not an unreviewed automatic
     * export. Keep packet witnesses for cuts made by Nexus independently of
     * later explicit user edits. Never treat a legacy decision name as proof. */
    fun forEditor(proofs:JSONArray):JSONArray = JSONArray().apply {
        for(i in 0 until proofs.length()) {
            val row=proofs.getJSONObject(i)
            require(row.getString("method")==METHOD)
            put(JSONObject(row.toString()).put("method",EDITOR_METHOD))
        }
    }

    fun requireValid(clips:List<NexusVideoExport.Clip>,durations:Map<String,Long>,rows:JSONArray,muted:Boolean,
                     ownerEdit:Boolean=false){
        NexusEpisodeResources.rows(rows.length(),2048L,"Episode review proof roster")
        NexusEpisodeResources.requireHeap(Math.multiplyExact(rows.toString().length.toLong(),8L),"Episode review proof text")
        val exactRows=JSONArray();val decoded=JSONArray();val reviewed=JSONArray()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            when(row.optString("method")){
                METHOD,EDITOR_METHOD->{
                    if(!muted){
                        val source=row.getString("source_sha");val witness=row.getString("retained_source_sha")
                        require(clips.any{it.sha==source}&&clips.filter{it.sha==source}.all{it.audioTrack==row.getInt("source_audio_track")}&&
                            clips.any{it.sha==witness}&&clips.filter{it.sha==witness}.all{it.audioTrack==row.getInt("retained_audio_track")})
                    }
                    if(row.getString("method")==EDITOR_METHOD){
                        require(ownerEdit) { "An editable timeline requires explicit export." }
                        reviewed.put(JSONObject(row.toString()).put("method",METHOD))
                    } else exactRows.put(row)
                }
                NexusSceneCutReceipt.OWNER_METHOD->{
                    require(ownerEdit){"A reviewed scene cannot authorize automatic export."}
                    if(row.has("guarded_check")){
                        val proof=row.getJSONObject("guarded_check")
                        require(proof.getLong("source_candidate_end_ms")<=durations.getValue(row.getString("source_sha")) &&
                            proof.getLong("retained_candidate_end_ms")<=durations.getValue(row.getString("retained_source_sha"))){
                            "Reviewed comparison extends beyond the original."
                        }
                    }
                }
                NexusSceneCutReceipt.DECODED_METHOD->decoded.put(row)
            }
        }
        if(reviewed.length()>0){
            require(exactRows.length()==0&&decoded.length()==0)
            val ranges=clips.map{NexusSceneCutPolicy.Range(it.sha,it.startMs,it.endMs)}
            val bindings=exact(reviewed,durations).bindings
            require(bindings.all{cut->
                ranges.any{it.sha==cut.removed.sha} &&
                    ranges.none{NexusSceneCutPolicy.overlaps(it,cut.removed)} &&
                    NexusSceneCutPolicy.contains(ranges,cut.witness)
            }){"A verified repeat lost its retained copy or a cut was changed. Restore that interval or reset to the full originals."}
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
