package com.asterion.nexus

import org.json.JSONObject

/**
 * The signed operator journal, not a WorkManager locator, owns continuation.
 * An address is good for one slice. Rotation never renews consent, increases
 * the call allowance, or changes the sealed evidence generation.
 */
internal object NexusReviewDispatch {
    private val p=NexusCorpusProtocol
    private const val WEEK=7L*24*60*60*1000
    private val open=setOf("approved","reserved","observing","retired-before-exposure","adjudicating","reviewed")

    private fun bound(state:JSONObject,profile:String,sha:String):String?{
        if(state.optString("schema")!="nexus.phone-qualification/1"||state.optBoolean("reservedOnly")||
            !p.sha.matches(sha))return null
        val descriptor=state.optJSONObject("sealedRequest")
        val generation=if(descriptor!=null){
            if(state.optString("reviewProfile")!=profile||descriptor.optString("candidate")!=sha)return null
            descriptor.optString("generation")
        }else{
            val q=state.optJSONObject("request")?:return null
            if(q.optString("profile")!=profile||q.optJSONObject("target")?.optString("candidateSha256")!=sha)return null
            q.optString("generation")
        }
        val q=state.optJSONObject("request")
        if(q!=null&&(q.optString("generation")!=generation||q.optString("profile")!=profile||
            q.optJSONObject("target")?.optString("candidateSha256")!=sha))return null
        return generation.takeIf{p.sha.matches(it)}
    }

    fun authorized(state:JSONObject,profile:String,sha:String,address:String,now:Long):Boolean{
        if(!p.sha.matches(address)||state.optString("background")!=address)return false
        val generation=bound(state,profile,sha)?:return false
        val start=state.optLong("queuedAt",0L)
        return generation==state.optString("scheduledReview")&&start>0&&now>=start&&now-start<=WEEK
    }

    fun pending(state:JSONObject,profile:String,sha:String,now:Long):String?{
        if(!state.optBoolean("dispatchPending")||state.optString("phase") !in open||state.optInt("remaining")<=0)return null
        return state.optString("background").takeIf{authorized(state,profile,sha,it,now)}
    }

    /** predecessor == null only on a fresh, explicit owner queue action. */
    fun prepare(state:JSONObject,profile:String,sha:String,predecessor:String?,now:Long):String{
        val generation=checkNotNull(bound(state,profile,sha))
        require(state.getString("phase") in open&&state.getInt("remaining")>0&&now>0)
        if(predecessor==null)state.put("scheduledReview",generation).put("queuedAt",now)
        else require(authorized(state,profile,sha,predecessor,now)){"Background approval expired. Resume manually."}
        val next=p.digest(java.util.UUID.randomUUID().toString())
        state.put("background",next).put("dispatchPending",true)
        return next
    }

    fun revoke(state:JSONObject){
        for(k in listOf("background","scheduledReview","queuedAt","dispatchPending"))state.remove(k)
    }
}
