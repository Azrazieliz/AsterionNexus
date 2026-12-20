package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorReviewRecoveryTest {
    private val first="a".repeat(64)
    private val second="b".repeat(64)
    private val job="c".repeat(64)
    private val ledger="/private/independent-review/ledger"
    private fun state()=JSONObject().put("schema","nexus.phone-qualification/1")
        .put("remaining",0).put("phase","observing").put("allocation",job)
        .put("request",JSONObject().put("operation","phoneReview").put("profile","E09")
            .put("edition",JSONObject()).put("ledger",ledger).put("evaluatorNamespace","owner")
            .put("trustedKeys",JSONObject()).put("budget",JSONObject()).put("evaluationGrant",true)
            .put("executionAuthorized",true).put("signingKeyFile","must not propagate").put("cases",JSONArray())
            .put("target",JSONObject().put("namespace","producer").put("candidate",first)
                .put("baseline",second).put("candidateSha256",first).put("baselineSha256",second)
                .put("candidateFile","must not propagate")))

    @Test fun exhaustedReviewBuildsOnlyTheExactReadOnlyRequest(){
        val state=state()
        val request=checkNotNull(NexusCreatorReviewRecovery.request(state,"E09",ledger))
        assertEquals("phoneReviewOutcome",request.getString("operation"))
        assertEquals(job,request.getString("allocation"))
        assertEquals(first,request.getJSONObject("target").getString("candidateSha256"))
        for(key in listOf("executionAuthorized","evaluationGrant","signingKeyFile","cases","edition"))
            assertFalse(request.has(key))
        assertFalse(request.getJSONObject("target").has("candidateFile"))
        assertEquals(0,state.getInt("remaining"))
        assertTrue(runCatching{NexusCreatorReviewRecovery.request(state,"E09","/a substitute ledger")}.isFailure)
    }

    @Test fun noNewReviewOrUnstartedReservedReviewCanUseReceiptRecovery(){
        for(invalid in listOf(state().put("phase","reserved"),state().put("reservedOnly",true),
            state().put("phase","withdrawn"),state().put("remaining",1),state().put("allocation",""),
            state().put("remaining",0.0))){
            assertNull(NexusCreatorReviewRecovery.request(invalid,"E09",ledger))
        }
        assertNull(NexusCreatorReviewRecovery.request(state(),"E08",ledger))
        val scoped=state()
        scoped.getJSONObject("request").remove("edition")
        assertNull(NexusCreatorReviewRecovery.request(scoped,"E09",ledger))
    }

    @Test fun pendingStartsNothingAndOnlyTheExactSignedOutcomeEntersTheExistingVerifier(){
        val pending=JSONObject().put("schema","asterion.phone-review-outcome-status/1").put("state","pending")
            .put("allocation",job)
        assertFalse(NexusCreatorReviewRecovery.deliverable(state(),pending))
        assertTrue(runCatching{NexusCreatorReviewRecovery.deliverable(state(),pending.put("allocation",first))}.isFailure)
        val review=JSONObject().put("body",JSONObject().put("allocation",job))
        val exact=JSONObject().put("schema","asterion.independent-outcome/1").put("published",false)
            .put("diagnosis",JSONObject().put("body",JSONObject().put("review",review)))
        assertTrue(NexusCreatorReviewRecovery.deliverable(state(),exact))
        review.getJSONObject("body").put("allocation",second)
        assertTrue(runCatching{NexusCreatorReviewRecovery.deliverable(state(),exact)}.isFailure)
    }
    private fun archived(qualifying:Boolean):JSONObject{
        val digest="d".repeat(64)
        val basis=JSONObject().put("profile","E09").put("issuer","owner").put("namespace","producer").put("published",false)
            .put("reviewDigest",digest).put("candidate",first).put("baseline",second)
            .put("candidateSha256",first).put("baselineSha256",second).put("contractDigest","e".repeat(64))
        val review=JSONObject().put("allocation",job).put("decision",JSONObject().put("status",
            if(qualifying)"eligible_for_authorized_atomic_promotion" else "keep_baseline"))
        val envelope=JSONObject().put("body",JSONObject().put("review",JSONObject().put("body",review)))
        val exact=JSONObject(basis.toString()).put("schema","asterion.verified-learning-diagnosis/1").put("qualificationRequired",true)
        return JSONObject().put("diagnosis",JSONObject().put("envelope",envelope).put("verification",exact)).apply{
            if(qualifying)put("qualification",JSONObject().put("certificate",JSONObject().put("body",JSONObject().put("allocation",job)))
                .put("verification",JSONObject(basis.toString()).put("schema","asterion.verified-competence/1").put("activation","whole_revision")))
        }
    }

    @Test fun exactAlreadyAttachedReviewCanFinishLocalDeliveryWithoutSpendingAnyCalls(){
        for(remaining in listOf(0,5))for(qualifying in listOf(false,true)){
            val approved=state().put("remaining",remaining).put("routeIfQualified",false)
            val exact=checkNotNull(NexusCreatorReviewRecovery.retainedReply(approved,archived(qualifying),ledger))
            assertTrue(NexusCreatorReviewRecovery.deliverable(approved,exact))
            assertEquals(qualifying,exact.has("profile"))
            assertEquals(remaining,approved.getInt("remaining"))
            assertEquals("observing",approved.getString("phase"))
            for(key in listOf("cases","signingKeyFile","executionAuthorized","budget","trustedKeys"))assertFalse(exact.has(key))
        }
    }

    @Test fun retainedReviewCannotSubstituteASignerAnAllocationOrAScopedQualification(){
        val approved=state().put("routeIfQualified",false)
        assertNull(NexusCreatorReviewRecovery.retainedReply(approved,archived(true).apply{
            getJSONObject("diagnosis").getJSONObject("envelope").getJSONObject("body")
               .getJSONObject("review").getJSONObject("body").put("allocation",first)
        },ledger))
        for(field in listOf("issuer","baselineSha256","candidateSha256")){
            val changed=archived(true).apply{getJSONObject("diagnosis").getJSONObject("verification").put(field,"other")}
            assertThrows(IllegalArgumentException::class.java){NexusCreatorReviewRecovery.retainedReply(approved,changed,ledger)}
        }
        val scoped=archived(true).apply{getJSONObject("qualification").getJSONObject("verification").put("activation","scoped_components")}
        assertThrows(IllegalArgumentException::class.java){NexusCreatorReviewRecovery.retainedReply(approved,scoped,ledger)}
        assertNull(NexusCreatorReviewRecovery.retainedReply(state().put("routeIfQualified",false).put("reservedOnly",true),archived(true),ledger))
        assertNull(NexusCreatorReviewRecovery.retainedReply(state().put("routeIfQualified",false).put("phase","withdrawn"),archived(true),ledger))
    }

}
