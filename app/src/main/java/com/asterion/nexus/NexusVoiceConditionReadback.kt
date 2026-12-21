package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Old Voice runtimes must not silently produce a generic WAV for a
 * signed task whose selected acoustic evidence was required. */
internal object NexusVoiceConditionReadback{
    const val POLICY="asterion.e06.vocal-condition-readback/1"
    private val p=NexusCorpusProtocol

    fun requirePolicy(inspect:JSONObject){
        require(inspect.opt("vocalConditionReadbackPolicy")==POLICY){
            "This Voice edition needs the matching runtime to verify the selected vocal evidence."
        }
    }
    fun requirePhrase(reply:JSONObject,source:JSONObject,knowledge:JSONArray){
        val row=reply.optJSONObject("vocalConditionReadback")
        require(row!=null&&row.keys().asSequence().toSet()==setOf("schema","source","evidence","canonicalIdentity")&&
            row.get("schema")==POLICY&&p.same(row.getJSONObject("source"),source)&&row.get("canonicalIdentity")==JSONObject.NULL&&
            knowledge.length()==1&&p.canonical(row.getJSONArray("evidence"))==p.canonical(knowledge.getJSONObject(0).getJSONArray("evidence"))){
            "The native Voice output did not confirm the exact selected vocal evidence. No generic WAV was substituted."
        }
    }
}
