package com.asterion.nexus

import org.json.JSONObject
import org.json.JSONArray

/** Exact owner-approved intake has at most two distinct native operations:
 * a signed source-declared Series allocation and the subsequent Character
 * association. Each native commit recomputes its own CAS preview. */
internal object NexusK07IntakePlan {
    class SeriesCommitted(cause:Exception):java.io.IOException("Series saved; exact Character intake remains pending",cause)
    fun complete(initial:JSONObject?=null,preview:()->JSONObject,commit:(String)->JSONObject,
                 current:()->Unit={}):JSONObject{
        current()
        var next=initial?:preview()
        var seriesCommitted=false
        try{
            if(next.optString("state")=="ready-series"){
                current()
                val actual=commit(next.getString("preview"))
                require(actual.optBoolean("published")&&actual.optString("intakeStage")=="series-admitted"){
                    "The signed local series was not committed"
                }
                seriesCommitted=true
                current()
                next=preview()
            }
            if(next.optString("state")!="ready")return next
            current()
            return commit(next.getString("preview"))
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(error:Exception){if(seriesCommitted)throw SeriesCommitted(error) else throw error}
    }
    /** A live signed K07 association is current only for the exact selected
     * K01 source revision and its still-unresolved taxonomy terms. */
    fun currentAssociation(source:JSONObject,rows:JSONArray,nowRegistered:(String)->Boolean):Boolean{
        if(rows.length()!=1)return false
        val row=rows.optJSONObject(0)?:return false
        val target=row.optJSONObject("character")?:return false
        if(row.optString("associationStatus")!="associated"||
            !listOf("namespace","revision","object","manifestChunk","localIdentity").all{key->
                source.optString(key).isNotBlank()&&target.optString(key)==source.optString(key)})return false
        val unresolved=target.optJSONArray("unresolvedTaxonomyIds")
        return unresolved==null||(0 until unresolved.length()).none{nowRegistered(unresolved.getString(it))}
    }
    fun retryable(error:Exception):Boolean{
        if(error is SeriesCommitted)return true
        val message=error.message.orEmpty()
        return listOf("E_STALE","E_RESOURCE","E_BUDGET","E_IO","E_UNAVAILABLE","E_PENDING",
            "reopen-required","temporarily unavailable").any{message.contains(it,ignoreCase=true)}
    }
}
