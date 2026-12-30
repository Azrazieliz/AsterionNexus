package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAuxiliaryIntentContractTest {
    private val pin="a".repeat(64)
    private fun definition(kind:String,mode:String,scope:JSONObject)=JSONObject().put("kind",kind).put("mode",mode).put("scope",scope)
    @Test fun exactExistingProducerScopesNeverGrantNewAcquisitionOrResearch(){
        val acquisition=definition("acquisition","maintenance",JSONObject().put("module","Audio").put("target","registered:actual-id").put("pin",pin))
        assertEquals("registered:actual-id",NexusIntentContract.definition(acquisition).scope.getString("target"))
        assertTrue(runCatching{NexusIntentContract.definition(JSONObject(acquisition.toString()).put("mode","recurring"))}.isFailure)
        assertTrue(runCatching{NexusIntentContract.definition(JSONObject(acquisition.toString()).apply{getJSONObject("scope").put("query","new download")})}.isFailure)
        val research=definition("research","once",JSONObject().put("target","b".repeat(64)).put("pin",pin))
        assertEquals("research",NexusIntentContract.definition(research).kind)
        assertTrue(runCatching{NexusIntentContract.definition(JSONObject(research.toString()).apply{getJSONObject("scope").remove("pin")})}.isFailure)
    }
    @Test fun localAndNativeLearningScopesAreDistinguished(){
        val local=definition("learning","once",JSONObject().put("profile","E03").put("source","local")
            .put("target","123e4567-e89b-12d3-a456-426614174000").put("pin",pin))
        assertEquals("local",NexusIntentContract.definition(local).scope.getString("source"))
        assertTrue(runCatching{NexusIntentContract.definition(JSONObject(local.toString()).apply{getJSONObject("scope").put("profile","E01")})}.isFailure)
        val native=definition("learning","once",JSONObject().put("profile","E08").put("source","native").put("target","c".repeat(64)).put("pin",pin))
        assertEquals("native",NexusIntentContract.definition(native).scope.getString("source"))
        assertTrue(runCatching{NexusIntentContract.definition(JSONObject(native.toString()).apply{getJSONObject("scope").put("pin","unverified")})}.isFailure)
        assertTrue(runCatching{NexusIntentContract.definition(JSONObject(native.toString()).apply{getJSONObject("scope").put("profile","K07")})}.isFailure)
    }
    @Test fun explicitLocalRequestCannotGrantAnExternalOrNativeCorpus(){
        val request=definition("learning","once",JSONObject().put("profile","E09").put("source","local-request"))
        assertEquals("local-request",NexusIntentContract.definition(request).scope.getString("source"))
        assertTrue(runCatching{NexusIntentContract.definition(JSONObject(request.toString()).apply{getJSONObject("scope").put("profile","E05")})}.isFailure)
        assertTrue(runCatching{NexusIntentContract.definition(JSONObject(request.toString()).apply{getJSONObject("scope").put("url","https://example.com")})}.isFailure)
        assertTrue(runCatching{NexusIntentContract.definition(JSONObject(request.toString()).put("mode","recurring"))}.isFailure)
    }
    @Test fun typedAmbitionDirectionIsNotTruncated(){
        val direction="An independent original direction. ".repeat(100)
        val spec=NexusAmbitionInterests.Spec("E07",direction,null)
        assertEquals(direction,spec.wire().getString("direction"))
    }
}
