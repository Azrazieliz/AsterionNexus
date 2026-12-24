package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE09ArtworkAdmissionTest {
    private val model="a".repeat(64)
    private val sha="b".repeat(64)
    private val revision="c".repeat(64)
    private val descriptor=JSONObject().put("dtype","f32le").put("shape",JSONArray(listOf(2,3)))
        .put("bytes",24).put("sha256",sha).put("chunks",JSONArray().put(JSONObject().put("kind",6).put("chunk","d".repeat(64)).put("bytes",24)))
    private fun body(updates:Int=1)=JSONObject().put("origin","asterion-developed").put("acquisitionState","trained_candidate")
        .put("abi","asterion.native/1").put("effects",JSONArray()).put("acquiredAssets",JSONArray().put(JSONObject()
            .put("origin","asterion-developed").put("profile","E01").put("state","trained_candidate").put("model",model)
            .put("descriptor",JSONObject(descriptor.toString())).put("acquisition",JSONObject().put("updates",updates)
                .put("evidence",JSONArray().put("observed-original")).put("objectives",JSONArray().put("actual-loss")))))
    private fun program(d:JSONObject=descriptor)=JSONObject().put("field",JSONObject().put("parameters",JSONObject().put("parameter",d)))
    @Test fun acquiredHeadBindsActualProgramDescriptors(){
        assertEquals(model,NexusE09ArtworkAdmission.acquiredHead(body(),program()))
        assertTrue(runCatching{NexusE09ArtworkAdmission.acquiredHead(body(0),program())}.isFailure)
        val altered=JSONObject(descriptor.toString()).put("sha256","e".repeat(64))
        assertTrue(runCatching{NexusE09ArtworkAdmission.acquiredHead(body(),program(altered))}.isFailure)
        assertTrue(runCatching{NexusE09ArtworkAdmission.acquiredHead(body(),JSONObject())}.isFailure)
    }
    @Test fun realisticHeadCannotBeImportedAsAnimeOrViceVersa(){
        val real=JSONObject(body().toString())
        real.getJSONArray("acquiredAssets").getJSONObject(0).put("profile","E02")
        assertEquals(model,NexusE09ArtworkAdmission.acquiredHead(real,program(),"E02"))
        assertTrue(runCatching{NexusE09ArtworkAdmission.acquiredHead(real,program(),"E01")}.isFailure)
        assertTrue(runCatching{NexusE09ArtworkAdmission.acquiredHead(body(),program(),"E02")}.isFailure)
    }
    @Test fun soundHeadsPreserveTheirOwnAcquisitionIdentity(){
        val sound=JSONObject(body().toString())
        sound.getJSONArray("acquiredAssets").getJSONObject(0).put("profile","E05")
        assertEquals(model,NexusE09ArtworkAdmission.acquiredHead(sound,program(),"E05"))
        assertTrue(runCatching{NexusE09ArtworkAdmission.acquiredHead(sound,program(),"E04")}.isFailure)
        sound.getJSONArray("acquiredAssets").getJSONObject(0).getJSONObject("acquisition").put("updates",0)
        assertTrue(runCatching{NexusE09ArtworkAdmission.acquiredHead(sound,program(),"E05")}.isFailure)
    }
    @Test fun publicationCannotBeSubstitutedByPrivateRating(){
        val pin=NexusPrivateReviewSource.Binding("integrated",sha,"candidate","E01",revision,sha,24)
        val proof=JSONObject().put("schema","nexus.independently-published-artwork/1").put("namespace",pin.namespace)
            .put("revision",revision).put("candidateSha256",sha).put("bytes",24).put("routeDigest","f".repeat(64))
            .put("producerNamespace","creator").put("producerRevision","a".repeat(64)).put("verification",JSONObject()
                .put("independent",true).put("actualExecution",true).put("candidateRevision",revision).put("candidateSha256",sha)
                .put("verifierNamespace","independent").put("witnesses",JSONObject().put("profile_valid",JSONObject().put("verdict","true"))))
        NexusE09ArtworkAdmission.requirePublication(proof,pin)
        val unaccepted=JSONObject(proof.toString());unaccepted.getJSONObject("verification").put("independent",false)
        assertTrue(runCatching{NexusE09ArtworkAdmission.requirePublication(unaccepted,pin)}.isFailure)
        val other=JSONObject(proof.toString()).put("candidateSha256","f".repeat(64))
        assertTrue(runCatching{NexusE09ArtworkAdmission.requirePublication(other,pin)}.isFailure)
    }
}
