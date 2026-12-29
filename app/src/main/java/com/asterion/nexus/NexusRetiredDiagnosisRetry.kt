package com.asterion.nexus

import android.os.OperationCanceledException
import org.json.JSONObject

/** The historical retry only reopens the exact, previously unreadable retained
 * receipt. No model-package reopen, evaluator invocation or activation grant. */
internal object NexusRetiredDiagnosisRetry {
    const val LIMIT=2
    private const val BASE_DELAY=60_000L
    private const val MAX_DELAY=6*60*60_000L
    private val sha=Regex("[0-9a-f]{64}")
    enum class State(val wire:String){
        UNREADABLE("unreadable"), MISSING("missing"), AUTHORITY_HELD("authority-held"),
        NOT_RETAINED("not-retained"), LIVE("live")
    }
    sealed class Result {
        data class Verified(val receipt:JSONObject):Result()
        data class Held(val state:State):Result()
    }
    data class Deferred(val attempts:Int,val nextRetry:Long)
    fun defer(now:Long,attempts:Int):Deferred{
        require(now>=0&&attempts>=0)
        val delay=minOf(MAX_DELAY,BASE_DELAY shl attempts.coerceAtMost(16))
        return Deferred((attempts.toLong()+1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            if(now>Long.MAX_VALUE-delay)Long.MAX_VALUE else now+delay)
    }
    fun inspect(profile:String,trial:String,retained:Boolean,live:Boolean,
                load:()->JSONObject?,same:(Any,Any)->Boolean,authority:(JSONObject)->Unit):Result{
        require(profile.matches(Regex("E0[1-9]"))&&sha.matches(trial))
        if(live)return Result.Held(State.LIVE) // existing live observer owns intervention
        if(!retained)return Result.Held(State.NOT_RETAINED)
        return try{
            val record=load()?:return Result.Held(State.MISSING)
            val checked=record.getJSONObject("verification")
            require(checked.getString("schema")=="asterion.verified-learning-diagnosis/1"&&
                checked.getString("candidateSha256")==trial&&checked.getString("profile")==profile&&
                checked.optBoolean("qualificationRequired")&&!checked.optBoolean("published"))
            require(listOf("baselineSha256","diagnosisDigest","reviewDigest","contractDigest").all{sha.matches(checked.getString(it))})
            val envelope=record.getJSONObject("envelope")
            val body=envelope.getJSONObject("body")
            val review=body.getJSONObject("review")
            val result=body.getJSONObject("result")
            require(envelope.getString("domain")=="learning-diagnosis"&&review.getString("domain")=="independent-review"&&
                body.getString("schema")=="asterion.learning-diagnosis/1"&&result.getString("schema")=="asterion.learning-diagnosis-result/1")
            require(listOf(envelope.getString("digest"),review.getString("digest")).all(sha::matches))
            require(checked.getString("issuer")==envelope.getString("issuer")&&checked.getString("namespace")==body.getString("namespace")&&
                checked.getString("profile")==body.getString("profile")&&checked.getString("reviewDigest")==body.getString("reviewDigest")&&
                checked.getString("contractDigest")==body.getString("contractDigest"))
            // A restored historical verification must still be a projection
            // of its retained signed result. No new signature/evaluator run
            // is claimed; the original exact native admission happened at
            // attachment and current evaluator enrollment is checked below.
            for(key in listOf("profile","baseline","candidate","baselineSha256","candidateSha256","contractDigest",
                "findings","unknowns","actions","qualificationRequired","published"))require(same(checked.get(key),result.get(key)))
            require(same(result,review.getJSONObject("body").getJSONObject("diagnosis")))
            // Corrupt envelope structure is unreadable, distinct from an
            // otherwise readable receipt whose evaluator is not current.
            for(statement in listOf(envelope,review)){
                require(statement.getString("issuer").isNotBlank()&&statement.getJSONObject("proof").getString("publicKey").isNotBlank())
            }
            try{authority(envelope)}catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){return Result.Held(State.AUTHORITY_HELD)}
            Result.Verified(checked)
        }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){Result.Held(State.UNREADABLE)}
    }
}
