package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceConditionReadbackTest{
    private val source=JSONObject().put("profile","K01").put("namespace","fictional-test-receiver")
        .put("revision","a".repeat(64)).put("sha256","b".repeat(64)).put("manifestChunk","c".repeat(64)).put("bytes",512)
    private val evidence=JSONArray(listOf("d".repeat(64),"e".repeat(64)))
    private val knowledge=JSONArray().put(JSONObject().put("evidence",evidence))
    private fun exact()=JSONObject().put("vocalConditionReadback",JSONObject()
        .put("schema",NexusVoiceConditionReadback.POLICY).put("source",NexusCorpusProtocol.copy(source))
        .put("evidence",JSONArray(evidence.toString())).put("canonicalIdentity",JSONObject.NULL))

    @Test fun exactConditionedPhraseNeedsNativeReadbackNotAnInputNote(){
        NexusVoiceConditionReadback.requirePhrase(exact(),source,knowledge)
        for(bad in listOf(JSONObject(),JSONObject().put("knowledge",knowledge),exact().put("vocalConditionReadback",JSONObject()))){
            assertTrue(runCatching{NexusVoiceConditionReadback.requirePhrase(bad,source,knowledge)}.isFailure)
        }
    }
    @Test fun differentInputFrozenEvidenceAndPerceptualIdentityClaimsFail(){
        for(change in listOf<(JSONObject)->Unit>(
            {it.getJSONObject("source").put("sha256","f".repeat(64))},
            {it.getJSONArray("evidence").put(0,"f".repeat(64))},
            {it.put("canonicalIdentity","A name is not proven")},
            {it.remove("canonicalIdentity")}
        )){
            val reply=exact()
            change(reply.getJSONObject("vocalConditionReadback"))
            assertTrue(runCatching{NexusVoiceConditionReadback.requirePhrase(reply,source,knowledge)}.isFailure)
        }
    }
    @Test fun incompatibleRuntimeCannotFallBackBeforeRendering(){
        assertTrue(runCatching{NexusVoiceConditionReadback.requirePolicy(JSONObject())}.isFailure)
        assertTrue(runCatching{NexusVoiceConditionReadback.requirePolicy(JSONObject().put("vocalConditionReadbackPolicy","other"))}.isFailure)
        NexusVoiceConditionReadback.requirePolicy(JSONObject().put("vocalConditionReadbackPolicy",NexusVoiceConditionReadback.POLICY))
    }
}
