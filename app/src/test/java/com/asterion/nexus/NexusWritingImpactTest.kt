package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class NexusWritingImpactTest {
    private fun observed(label:String)=NexusWritingImpact.Prediction(label,"a".repeat(64),listOf(1.0,0.0,0.0))
    @Test fun changesOnlyObservedContradictionAndDoesNotInventPrivateFacts(){
        assertEquals(NexusWritingImpact.Decision.REVISE,NexusWritingImpact.decide(observed("entailed"),observed("contradicted")))
        assertEquals(NexusWritingImpact.Decision.PRESERVE,NexusWritingImpact.decide(observed("entailed"),observed("entailed")))
        assertEquals(NexusWritingImpact.Decision.UNRESOLVED,NexusWritingImpact.decide(observed("unknown"),observed("contradicted")))
        assertEquals(NexusWritingImpact.Decision.UNRESOLVED,NexusWritingImpact.decide(observed("entailed"),null))
        assertFalse(NexusWritingImpact.evidence(observed("entailed"),observed("contradicted")).getBoolean("independentlyVerified"))
        assertEquals("unresolved",NexusWritingImpact.evidence(observed("entailed"),observed("contradicted")).getString("decision"))
    }
    @Test fun exactRevisionClassCollapseCannotClaimConsistencyOrRewrite(){
        val digest="a".repeat(64)
        val labels=listOf("entailed","contradicted","unknown")
        fun report(collapse:Boolean)=JSONObject().put("schema","nexus.initial-writing-held-originals/1")
            .put("revision",digest).put("sourceCourse",digest).put("total",labels.size)
            .put("scope","independent public-domain literal entailment")
            .put("observations",JSONArray(labels.map{expected->JSONObject().put("family",expected)
                .put("expected",expected).put("actual",if(collapse)"entailed" else expected)
                .put("sourceSha256",digest).put("outputDigest",digest)}))
        assertFalse(NexusWritingImpact.discrimination(report(true),digest))
        assertFalse(NexusWritingImpact.discrimination(report(false),"b".repeat(64)))
        assertTrue(NexusWritingImpact.discrimination(report(false),digest))
        assertEquals("unresolved",NexusWritingImpact.evidence(observed("entailed"),observed("entailed"),false).getString("decision"))
        val draft=NexusWritingImpact.evidence(observed("entailed"),observed("contradicted"),true)
        assertEquals("unresolved",draft.getString("decision"))
        assertEquals("affected",draft.getString("predictedDecision"))
        assertTrue(draft.getBoolean("draftEligible"))
        assertFalse(draft.getBoolean("independentlyVerified"))
        val unrelated=report(false);unrelated.getJSONArray("observations").getJSONObject(0).put("sourceSha256","b".repeat(64))
        assertFalse(NexusWritingImpact.discrimination(unrelated,digest))
    }
}
