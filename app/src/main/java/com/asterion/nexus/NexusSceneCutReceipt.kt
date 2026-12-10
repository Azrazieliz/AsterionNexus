package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Reopen the same cut/witness bindings before any codec or publication work.
 * Version one receipts lacked witness bounds; do not silently certify them. */
internal object NexusSceneCutReceipt {
    const val METHOD="visual-edge-review-v2"
    fun decode(log:JSONArray):List<NexusSceneCutPolicy.Cut>{
        require(log.toString().length<=128*1024){"Review log too large"}
        val result=ArrayList<NexusSceneCutPolicy.Cut>()
        for(i in 0 until log.length()){
            val row=log.getJSONObject(i)
            val method=row.optString("method")
            if(method=="visual-edge-review-v1")
                throw IllegalArgumentException("Historical scene review has no exact witness bounds; reset and review the retained timeline again")
            if(method!=METHOD)continue // Existing exact-packet automatic receipts retain their own policy.
            require(row.getString("decision")=="OWNER_CUT")
            val removed=NexusSceneCutPolicy.Range(row.getString("source_sha"),row.getLong("start_ms"),row.getLong("end_ms"))
            val witness=NexusSceneCutPolicy.Range(row.getString("retained_source_sha"),
                row.getLong("retained_start_ms"),row.getLong("retained_end_ms"))
            val samples=row.getInt("matched_samples")
            val step=row.getLong("sample_interval_ms")
            require(samples in 8..1000&&step in 1..5000&&
                Math.multiplyExact(samples-1L,step)==removed.end-removed.start){"Scene sample coverage changed"}
            result.add(NexusSceneCutPolicy.Cut(removed,witness))
        }
        return result
    }
    fun requireValid(timeline:List<NexusVideoExport.Clip>,log:JSONArray){
        val cuts=decode(log)
        if(cuts.isNotEmpty())require(NexusSceneCutPolicy.valid(timeline.map{
            NexusSceneCutPolicy.Range(it.sha,it.startMs,it.endMs)
        },cuts)){"An approved removed scene was reintroduced or its exact retained witness was removed. Restore the reviewed timeline or reset and review it again."}
    }
    fun bind(row:JSONObject,cut:NexusSceneCutPolicy.Cut):JSONObject=row.put("method",METHOD)
        .put("source_sha",cut.removed.sha).put("start_ms",cut.removed.start).put("end_ms",cut.removed.end)
        .put("retained_source_sha",cut.witness.sha).put("retained_start_ms",cut.witness.start)
        .put("retained_end_ms",cut.witness.end)
}
