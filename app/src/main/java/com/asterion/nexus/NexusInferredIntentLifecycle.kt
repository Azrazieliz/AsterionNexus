package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** An automatically suspended inference can return only within its actual
 * prior scope and authority. This never treats an owner pause as consent. */
internal object NexusInferredIntentLifecycle {
    fun mayReconsider(row:JSONObject,authority:String):Boolean{
        val evidence=row.optJSONObject("evidence")?:return false
        return row.optString("kind")=="creative"&&row.optString("origin")=="inferred"&&
            row.optString("desired")=="inferred-hold"&&row.optString("phase")=="evidence-withdrawn"&&
            authority.isNotBlank()&&evidence.optString("knowledgeAuthority")==authority
    }
    fun restore(row:JSONObject,authority:String,evidenceRevision:Long,profileBusy:Boolean):Boolean{
        if(profileBusy||!mayReconsider(row,authority))return false
        val confirmation=row.optJSONObject("latestConfirmation")?:return false
        if(confirmation.optString("knowledgeAuthority")!=authority||confirmation.optLong("revision",-1)!=evidenceRevision||
            evidenceRevision!=row.optLong("checkedEvidenceRevision",-2)||
            !sameScope(row.getJSONObject("evidence").getJSONObject("conclusion"),confirmation.getJSONObject("conclusion")))return false
        row.put("desired","active").put("phase","paused").put("due",0L)
        row.put("restoredInference",JSONObject().put("knowledgeAuthority",authority).put("evidenceRevision",evidenceRevision)
            .put("generation",row.getLong("generation")).put("ownerApprovalRecorded",false))
        return true
    }
    fun sameScope(prior:JSONObject,next:JSONObject):Boolean{
        // Keep exact term, qualifying context, and interaction relationships.
        // A broad replacement for a narrow exception, or a singleton for a
        // matched combination, cannot silently resume the former brief.
        fun relationships(q:JSONObject):List<String>{
            val rows=q.optJSONArray("relationships")?:JSONArray()
            return (0 until rows.length()).map{NexusCorpusProtocol.canonical(rows.getJSONObject(it))}.sorted()
        }
        return listOf("role","key","value").all{prior.optString(it)==next.optString(it)}&&
            NexusCorpusProtocol.same(prior.optJSONObject("context")?:JSONObject(),next.optJSONObject("context")?:JSONObject())&&
            relationships(prior)==relationships(next)
    }
}
