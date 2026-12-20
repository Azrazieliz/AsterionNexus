package com.asterion.nexus

import org.json.JSONObject

/** Retrieval only. Nothing here changes the spent call allowance, grants
 * charging work, or substitutes a different signer, producer or allocation. */
internal object NexusCreatorReviewRecovery {
    private val digest=Regex("[0-9a-f]{64}")
    private val recoverable=setOf("observing","adjudicating","reviewed")

    fun eligible(state:JSONObject,profile:String):Boolean {
        val remaining=state.opt("remaining")
        return profile=="E09"&&state.optString("schema")=="nexus.phone-qualification/1"&&
            state.optString("phase") in recoverable&&!state.optBoolean("reservedOnly")&&
            (remaining is Int||remaining is Long)&&(remaining as Number).toLong()==0L&&
            digest.matches(state.optString("allocation"))
    }

    /** The caller already authenticated the signed review and current
     * producer lease. Use only its pins and the existing app-owned ledger.
     * The key descriptor, cases, flags and grant never enter this request. */
    fun request(state:JSONObject,profile:String,ledger:String):JSONObject?{
        if(!eligible(state,profile))return null
        val q=state.getJSONObject("request")
        if(q.getString("profile")!=profile||!q.has("edition")||q.getString("operation")!="phoneReview")return null
        require(q.getString("ledger")==ledger){"The review belongs to a different evaluator ledger."}
        val pinned=q.getJSONObject("target")
        val target=JSONObject().put("namespace",pinned.getString("namespace"))
        for(field in listOf("candidate","baseline","candidateSha256","baselineSha256")){
            val sha=pinned.getString(field)
            require(digest.matches(sha))
            target.put(field,sha)
        }
        val request=JSONObject().put("operation","phoneReviewOutcome").put("target",target)
            .put("allocation",state.getString("allocation")).put("ledger",ledger)
            .put("evaluatorNamespace",q.getString("evaluatorNamespace")).put("trustedKeys",q.getJSONObject("trustedKeys"))
            .put("budget",q.getJSONObject("budget"))
        for(key in listOf("revokedKeys","minimumEpochs"))if(q.has(key))request.put(key,q.get(key))
        return request
    }

    fun deliverable(state:JSONObject,reply:JSONObject):Boolean {
        val allocation=state.getString("allocation")
        if(reply.getString("schema")=="asterion.phone-review-outcome-status/1"){
            require(reply.getString("allocation")==allocation&&reply.getString("state")=="pending")
            return false
        }
        require(reply.getString("schema")=="asterion.independent-outcome/1"&&reply.get("published")==false&&
            reply.getJSONObject("diagnosis").getJSONObject("body").getJSONObject("review")
                .getJSONObject("body").getString("allocation")==allocation)
        return true
    }
}
