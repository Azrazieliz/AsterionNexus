package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtistKnowledgeStatusTest {
    @Test fun missingAndPartialVocalKnowledgeAreNotCalledComplete() {
        val row=JSONObject().put("profile","K05").put("artistVoiceAvailable",false)
        assertTrue(NexusArtistKnowledgeStatus.label(row).contains("not established"))
        val voice=JSONObject().put("sampleCount",2).put("identityRealizationAvailable",false)
        row.put("artistVocalAvailability",voice)
        assertTrue(NexusArtistKnowledgeStatus.label(row).contains("identity mechanism not acquired"))
        voice.put("identityRealizationAvailable",true)
        assertTrue(NexusArtistKnowledgeStatus.label(row).contains("package incomplete"))
        voice.put("constructionComplete",true)
        assertTrue(NexusArtistKnowledgeStatus.label(row).contains("independent vocal quality not yet accepted"))
        voice.put("sampleCount",0)
        assertTrue(NexusArtistKnowledgeStatus.label(row).contains("package incomplete"))
    }
}
