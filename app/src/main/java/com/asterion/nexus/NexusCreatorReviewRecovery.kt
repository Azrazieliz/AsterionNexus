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

    /** The app may have durably retained the entire verified outcome just
     * before it could sign the local delivery cursor. Recover neither a
     * different allocation (for example an imported review), nor a reserve
     * that has not been started. The caller must reverify both statements. */
    fun canRejoin(state:JSONObject):Boolean{
        val remaining=state.opt("remaining")
        return state.optString("schema")=="nexus.phone-qualification/1"&&state.optString("phase") in recoverable&&
            !state.optBoolean("reservedOnly")&&state.opt("routeIfQualified")==false&&
            (remaining is Int||remaining is Long)&&(remaining as Number).toLong()>=0L&&
            digest.matches(state.optString("allocation"))
    }

    fun retainedReply(state:JSONObject,stored:JSONObject,ledger:String):JSONObject?{
        if(!canRejoin(state))return null
        val q=state.getJSONObject("request")
        if(q.optString("profile")!="E09"||q.optString("operation")!="phoneReview"||!q.has("edition"))return null
        require(q.getString("ledger")==ledger)
        val diagnostic=stored.getJSONObject("diagnosis")
        val envelope=diagnostic.getJSONObject("envelope")
        val through=envelope.getJSONObject("body").getJSONObject("review").getJSONObject("body")
        val allocation=through.getString("allocation")
        if(allocation!=state.getString("allocation"))return null
        val target=q.getJSONObject("target")
        val exact=diagnostic.getJSONObject("verification")
        val reviewDigest=exact.getString("reviewDigest")
        fun samePins(proof:JSONObject){
            require(proof.getString("profile")=="E09"&&proof.getString("issuer")==q.getString("evaluatorNamespace")&&
                proof.getString("namespace")==target.getString("namespace")&&proof.get("published")==false&&
                proof.getString("reviewDigest")==reviewDigest)
            for(name in listOf("candidate","baseline","candidateSha256","baselineSha256")){
                val pin=target.getString(name)
                require(digest.matches(pin)&&proof.getString(name)==pin)
            }
        }
        require(exact.getString("schema")=="asterion.verified-learning-diagnosis/1"&&digest.matches(reviewDigest)&&
            exact.get("qualificationRequired")==true)
        samePins(exact)
        val qualified=stored.optJSONObject("qualification")
        val eligible=through.getJSONObject("decision").getString("status")=="eligible_for_authorized_atomic_promotion"
        require(eligible==(qualified!=null))
        return JSONObject().put("schema","asterion.independent-outcome/1").put("published",false)
            .put("diagnosis",envelope).put("reviewDigest",reviewDigest).apply{
                if(qualified!=null){
                    val proof=qualified.getJSONObject("verification")
                    require(proof.getString("schema")=="asterion.verified-competence/1"&&
                        proof.getString("activation")=="whole_revision"&&
                        proof.getString("contractDigest")==exact.getString("contractDigest"))
                    samePins(proof)
                    val certificate=qualified.getJSONObject("certificate")
                    require(certificate.getJSONObject("body").getString("allocation")==allocation)
                    put("profile",certificate)
                }
            }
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
