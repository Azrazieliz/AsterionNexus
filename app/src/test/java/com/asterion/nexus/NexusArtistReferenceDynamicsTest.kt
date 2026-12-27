package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtistReferenceDynamicsTest {
    @Test fun directsBroadRelativeEnergyFromIndependentOriginalsWithoutARecordingOrScore(){
        val roots=setOf("a".repeat(64),"b".repeat(64),"c".repeat(64))
        val report=JSONObject().put("schema","asterion.creator-artist-dynamics-synthesis/1").put("fitExcludedHoldout",true)
            .put("artistIdentityEstablished",false).put("canonicalTruth",false).put("sourceAudioPreserved",true)
            .put("fitSources",JSONArray(roots.toList().take(2))).put("withheldSource",roots.last())
            .put("metrics",JSONArray().put(JSONObject().put("metric","medianRelativeRms").put("fitMedian",0.25)
                .put("fitObservedRange",JSONArray(listOf(0.20,0.30))).put("heldValue",0.35)))
        val compact=checkNotNull(NexusArtistReferenceDynamics.compact(report,roots))
        assertTrue(compact.getJSONArray("dynamics").getJSONObject(0).getBoolean("withheldOutsideRange"))
        assertFalse(compact.has("score"));assertFalse(compact.has("waveform"))
        val brief="Original atmospheric sound."
        val conditioned=NexusArtistReferenceDynamics.condition(brief,compact,1024)
        assertTrue(conditioned.startsWith(brief));assertTrue(conditioned.contains("relative energy only"))
        assertTrue(conditioned.contains("middle 0.25"));assertEquals(brief,NexusArtistReferenceDynamics.condition(brief,compact,32))
        report.put("withheldSource",roots.first());assertNull(NexusArtistReferenceDynamics.compact(report,roots))
    }
}
