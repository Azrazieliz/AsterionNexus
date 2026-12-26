package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Exact singleton aperture of the same completed signed E08 task and
 * submission model. An empty retained array is also a completed result.
 * Grouped or differently bound observations must still be independently
 * evaluated on the actual pooled subject embedding. */
internal object NexusE08RetainedProposalReuse {
    fun singletons(groups:JSONArray,source:String):Map<Int,JSONArray>{
        val retained=linkedMapOf<Int,JSONArray>()
        for(i in 0 until groups.length()){
            val group=groups.optJSONObject(i)?:continue
            val regions=group.optJSONArray("regions")?:continue
            val members=group.optJSONArray("members")?:continue
            if(regions.length()!=1||members.length()!=1||
                group.optJSONObject("source")?.optString("sha256")!=source)continue
            val region=regions.optInt(0,-1);if(region<0)continue
            val member=members.optJSONObject(0)?:continue
            val subject=member.optString("identity")
            if(subject.isBlank()||member.optInt("region",-1)!=region)continue
            val proposals=member.optJSONArray("reviewedConceptProposals")?:continue
            val rows=JSONArray()
            var exact=true
            for(j in 0 until proposals.length()){
                val row=proposals.optJSONObject(j)
                if(row==null||row.optString("subject")!=subject||row.optInt("region",-1)!=region||
                    row.optString("scope")!="subject"||row.opt("calibrated")!=false||
                    row.optString("status") !in setOf("learned-concept-proposal","learned-positive-retrieval")){
                    exact=false;break
                }
                rows.put(JSONObject(row.toString()).put("subjectIndex",i))
            }
            if(exact)retained[i]=rows
        }
        return retained
    }
}
