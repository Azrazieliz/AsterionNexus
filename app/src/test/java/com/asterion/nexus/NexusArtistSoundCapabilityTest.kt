package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtistSoundCapabilityTest {
    @Test fun recognizesTypedNativeScoreInputRatherThanRoleName() {
        val inputs=JSONObject()
            .put("nativeScore",JSONObject().put("semantic_id","asterion:e05/brief"))
            .put("authoredPlan",JSONObject().put("semantic_id","asterion:sound/score"))
        assertEquals(listOf("authoredPlan"),NexusArtistSoundCapability.scoreRoles(JSONObject().put("inputs",inputs)))
    }
    @Test fun waveformEditionAndMissingContractAreNotScoreProducers() {
        val inputs=JSONObject().put("brief",JSONObject().put("semantic_id","asterion:e05/brief"))
            .put("nativeScore",JSONObject().put("semantic_id","asterion:e05/conditioning"))
        assertTrue(NexusArtistSoundCapability.scoreRoles(JSONObject().put("inputs",inputs)).isEmpty())
        assertTrue(NexusArtistSoundCapability.scoreRoles(JSONObject()).isEmpty())
    }
}
