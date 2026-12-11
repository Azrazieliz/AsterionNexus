package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rejection cases only. No model, materialization, provider or output is
 * substituted for an empirical file or an independent benchmark. */
class NexusFirstPlanTest{
    @Test fun onlyTheSixteenExistingProfilesAreEligible(){
        assertEquals((1..7).map{"K0"+it}+(1..9).map{"E0"+it},NexusFirstPlan.profiles.toList())
    }
    @Test fun creatorCannotStartOrSkipAPredecessor(){
        assertTrue(runCatching{NexusFirstOrder.previous("E09",null)}.isFailure)
        val prior=JSONObject().put("profile","K06").put("namespace","556e91ce-e278-45f0-932b-1a8cfefc0915")
        for(key in listOf("revision","candidateSha256","manifestChunk","closureDigest"))prior.put(key,"f".repeat(64))
        assertTrue(runCatching{NexusFirstOrder.previous("E09",prior)}.isFailure)
        assertEquals(prior,NexusFirstOrder.previous("K07",prior))
        prior.put("profile","E08")
        assertEquals(prior,NexusFirstOrder.previous("E09",prior))
        prior.remove("candidateSha256")
        assertTrue(runCatching{NexusFirstOrder.previous("E09",prior)}.isFailure)
    }
    @Test fun executableMetadataIsNotAnOwnedProgram(){
        val bound=JSONObject().put("profile","E09").put("qualityAccepted",false)
            .put("selectorDigest","d".repeat(64)).put("modelRevision","c".repeat(64))
            .put("primaryOperations",JSONArray().put("run"))
        val root=JSONObject().put("type","asterion:profile").put("payload",JSONObject()
            .put("data",JSONObject().put("initialOwnedAcquisition",bound))
            .put("operations",JSONObject().put("run","local")))
        val records=JSONObject().put("objects",JSONObject().put("profile",root))
            .put("mechanisms",JSONObject().put("local",JSONObject().put("type","owned:program-closure")))
        assertTrue(runCatching{NexusFirstPlan.admitOwned("E09","profile",records,JSONObject(),emptyMap())}.isFailure)
    }
    @Test fun anEmptyKnowledgeDomainAndOperationListCannotBeSigned(){
        val root=JSONObject().put("type","asterion:profile").put("payload",JSONObject()
            .put("data",JSONObject().put("character",JSONObject())).put("operations",JSONObject()))
        val records=JSONObject().put("objects",JSONObject().put("profile",root))
        assertTrue(runCatching{NexusFirstPlan.admitOwned("K01","profile",records,JSONObject(),emptyMap())}.isFailure)
    }
    @Test fun privateK07FirstEditionIsNotAK07CreatorReviewGrant(){
        val namespace="556e91ce-e278-45f0-932b-1a8cfefc0915"
        val b=NexusPrivateReviewSource.Binding("first",NexusCorpusProtocol.digest(namespace),
            namespace,"K07","1".repeat(64),"2".repeat(64),900)
        NexusPrivateReviewSource.validate(b)
        for(altered in listOf(b.copy(kind="candidate"),b.copy(kind="published"),b.copy(profile="K08"),
            b.copy(key="0".repeat(64)),b.copy(bytes=0))){
            assertTrue(runCatching{NexusPrivateReviewSource.validate(altered)}.isFailure)
        }
    }
}
