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
    @Test fun exactStructuralProjectionDoesNotGrantIndependentAcceptance() {
        val revision="a".repeat(64);val manifest="b".repeat(64)
        val row=JSONObject().put("profile","K05").put("manifestChunk",manifest)
            .put("qualityAccepted",false)
        val voice=JSONObject().put("identityRealizationAvailable",true).put("playbackAvailable",true)
            .put("attributedSampleCount",1).put("constructionComplete",false)
        val report=JSONObject().put("profile","K05").put("revision",revision).put("state","structurally-admissible")
            .put("vocalAvailability",voice).put("incompleteCapabilities",org.json.JSONArray())
        NexusArtistKnowledgeStatus.merge(row,NexusArtistKnowledgeStatus.capabilities(report,revision,manifest))
        assertTrue(NexusArtistKnowledgeStatus.hasOperator(row))
        assertFalse(NexusArtistKnowledgeStatus.hasEnvelope(row))
        assertFalse(row.getBoolean("qualityAccepted"))
        assertFalse(row.has("independentCreatorAdmitted"))
        voice.put("attributedSampleCount",2)
        assertTrue(NexusArtistKnowledgeStatus.hasEnvelope(row))
        row.put("manifestChunk","c".repeat(64))
        assertFalse(NexusArtistKnowledgeStatus.hasOperator(row))
        assertFalse(NexusArtistKnowledgeStatus.hasEnvelope(row))
    }
}
