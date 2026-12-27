package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** A selected K02's signed source-owned procedure is evaluated against
 * observed task facts, not copied as an inactive description. Its named
 * semantic steps are not native operation handles; no one claims execution. */
internal object NexusMethodologyProduction {
    private val p=NexusCorpusProtocol
    const val OPERATION="methodology.plan-procedure"

    fun input(profile:String,selected:List<JSONObject>,context:JSONObject):JSONObject {
        require(profile in setOf("E01","E02","E03","E04"))
        // Only facts actually known before the constructor runs. Missing
        // actor, lighting, action, geometry or material facts stay unknown.
        val facts=JSONObject().put("executable",profile).put("phase","production")
            .put("knowledgeProfiles",JSONArray(selected.map{it.getString("profile")}.distinct().sorted()))
            .put("selectedCharacterCount",selected.count{it.getString("profile")=="K01"})
        context.optString("themeVersion").takeIf{it.isNotBlank()}?.let{facts.put("themeVersion",it)}
        return JSONObject().put("facts",facts).put("completed",JSONArray())
    }

    fun context(native:JSONObject,authority:JSONObject,input:JSONObject,digest:String):JSONObject {
        require(native.getString("schema")=="asterion.methodology-procedure-plan/1"&&
            native.getString("sourceSha256")==digest&&native.getString("scope")=="task-state"&&
            !native.getBoolean("receiverModified")&&!native.getBoolean("canonicalTruth")&&
            !native.getBoolean("independentlyAccepted"))
        val rows=native.getJSONArray("procedures")
        val procedures=JSONArray()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            require(!row.getBoolean("executionEstablished"))
            // Source-derived edges, current ready actions and unresolved
            // guards feed the real learned construction context. These are
            // conditional relations; never treat scheduling as execution.
            val projected=JSONObject()
            for(key in listOf("procedure","procedureSourceSpan","strictEdges","scheduleFrontiers",
                "readyUnderKnownFacts","blockedByUnconfirmedPredecessors","conditionStates",
                "unresolvedConditions","cycleOrDependentSteps","conditionalScheduleComplete","executionEstablished")){
                projected.put(key,row.get(key))
            }
            procedures.put(projected)
        }
        return JSONObject().put("schema","nexus.production-methodology-procedure/1")
            .put("operation",OPERATION).put("authority",authority).put("sourceSha256",digest)
            .put("observedTaskFacts",input.getJSONObject("facts"))
            .put("nativePlanDigest",p.digest(native)).put("procedures",procedures)
            .put("executionEstablished",false).put("canonicalTruth",false)
    }
}
