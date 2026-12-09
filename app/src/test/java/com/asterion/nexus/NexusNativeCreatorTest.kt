package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeCreatorTest {
    private val hash="a".repeat(64)
    private fun grant(allow:Boolean=true)=NexusNativeCreator.Grant(JSONObject(),"creator","target","K01",null,null,
        JSONObject().put("namespace","reviewer").put("revision",hash),
        JSONObject().put("publicationGrant",allow).put("obligations",JSONArray().put("profile_valid")),
        JSONObject(),JSONObject(),JSONObject(),hash,JSONObject())
    private fun reviewed()=JSONObject().put("phase","publication").put("revision",hash).put("published",false)
        .put("verification",JSONObject().put("independent",true).put("actualExecution",true).put("verifierNamespace","reviewer")
            .put("verifierRevision",hash).put("candidateRevision",hash).put("candidateSha256",hash)
            .put("witnesses",JSONObject().put("profile_valid",JSONObject().put("verdict","true"))))
    @Test fun explicitPublicationCannotBeOrdinaryAdvance(){
        val live=reviewed()
        assertTrue(runCatching{NexusNativeCreator.dispatch("advance",live,grant())}.isFailure)
        assertEquals("advance",NexusNativeCreator.dispatch("publish",live,grant()))
        assertTrue(runCatching{NexusNativeCreator.dispatch("publish",live,grant(false))}.isFailure)
        assertEquals("inspect",NexusNativeCreator.dispatch("inspect",live,grant(false)))
    }
    @Test fun uncertainOrChangedNativeStateRequiresInspection(){
        val live=reviewed().put("job","creator").put("producerRevision",hash).put("sequence",7)
        val prior=JSONObject().put("pending",JSONObject.NULL).put("receipt",JSONObject(live.toString()))
        NexusNativeCreator.requireObservedStep("publish",prior,live)
        assertTrue(runCatching{NexusNativeCreator.requireObservedStep("advance",null,live)}.isFailure)
        assertTrue(runCatching{NexusNativeCreator.requireObservedStep("publish",prior.put("pending","publish"),live)}.isFailure)
        NexusNativeCreator.requireObservedStep("inspect",prior,live)
        prior.put("pending",JSONObject.NULL)
        assertTrue(runCatching{NexusNativeCreator.requireObservedStep("advance",prior,live.put("sequence",8))}.isFailure)
    }
    @Test fun rejectedOrForeignReviewCannotPublish(){
        val live=reviewed()
        live.getJSONObject("verification").getJSONObject("witnesses").getJSONObject("profile_valid").put("verdict","false")
        assertTrue(runCatching{NexusNativeCreator.dispatch("publish",live,grant())}.isFailure)
        val foreign=reviewed()
        foreign.getJSONObject("verification").put("candidateRevision","b".repeat(64))
        assertTrue(runCatching{NexusNativeCreator.dispatch("publish",foreign,grant())}.isFailure)
        assertTrue(runCatching{NexusNativeCreator.dispatch("publish",reviewed().put("published",true),grant())}.isFailure)
    }
}
