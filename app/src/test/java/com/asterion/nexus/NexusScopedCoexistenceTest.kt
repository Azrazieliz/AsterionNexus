package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Pure scope classification, never a substitute for the independent
 * evaluator proof checks and exact file reopening in the identity lease. */
class NexusScopedCoexistenceTest{
    private val a="a".repeat(64)
    private val b="b".repeat(64)
    private val r="c".repeat(64)
    private val s="d".repeat(64)

    private fun contract(profile:String,role:String,scoped:Boolean):JSONObject{
        val domain=checkNotNull(NexusMeasuredProduction.domain(profile))
        val component=JSONObject().put("before",r).put("after",s).put("uses",JSONArray()).put("independentlyRoutable",scoped)
        val capability=JSONObject().put("components",JSONArray().put(role)).put("requirement","improve").put("critical",true)
            .put("metrics",JSONArray().put(domain.metric)).put("exactChecks",JSONArray().put(domain.check))
            .put("conditions",JSONArray(domain.conditions))
        return JSONObject().put("profile",profile).put("activation",if(scoped)"scoped_components" else "whole_revision")
            .put("baselineSha256",a).put("candidateSha256",b).put("baseline",r).put("candidate",s)
            .put("components",JSONObject().put(role,component)).put("capabilities",JSONObject().put(role,capability))
            .put("dependenciesBefore",JSONObject().apply{if(!scoped)put("E07",a)})
            .put("dependenciesAfter",JSONObject().apply{if(!scoped)put("E07",if(profile=="E07")b else a)})
    }

    @Test fun everyExternalChangeAndBroaderRouteNeedsSeparateReview(){
        for(profile in (1..9).map{"E0$it"}){
            val role=if(profile=="E09")NexusCreatorReview.ROLE else NexusJointActivation.operation(profile)
            val record=contract(profile,role,false)
            assertTrue(NexusScopedCoexistence.measured(profile,record))
            record.getJSONObject("dependenciesAfter").put("K01:subject",s)
            assertFalse(NexusScopedCoexistence.measured(profile,record))
            record.getJSONObject("dependenciesBefore").put("K01:subject",s)
            assertTrue(NexusScopedCoexistence.measured(profile,record))
            record.getJSONObject("dependenciesAfter").put("E07",r)
            assertFalse(NexusScopedCoexistence.measured(profile,record))
            val broad=contract(profile,role,false)
            broad.getJSONObject("capabilities").getJSONObject(role).getJSONArray("conditions").put("other")
            assertFalse(NexusScopedCoexistence.measured(profile,broad))
        }
    }

    @Test fun coexistenceCannotRebaseTheOriginalCertificate(){
        val role="semantic-entailment"
        val original=contract("E07",role,true)
        val proof=JSONObject().put("issuer","authority").put("digest","statement-digest")
            .put("body",JSONObject().put("contract",original).put("reviewDigest","review").put("allocation","allocation"))
        val verified=NexusCorpusProtocol.copy(original).put("issuer","authority").put("reviewDigest","review")
            .put("certificateDigest","envelope-digest").put("scope",JSONArray().put(role))
        val route=JSONObject().put("baseline",a).put("candidate",b).put("allocation","allocation")
            .put("review","review").put("certificate","envelope-digest")
        fun fits(base:String)=NexusScopedCoexistence.fixed("E07",role,base,route,proof,verified)
        assertTrue(fits(a))
        assertFalse(fits(s))
        route.put("certificate","statement-digest")
        assertFalse(fits(a))
        route.put("certificate","envelope-digest")
        original.getJSONObject("dependenciesAfter").put("K01:subject",s)
        assertFalse(fits(a))
    }
}
