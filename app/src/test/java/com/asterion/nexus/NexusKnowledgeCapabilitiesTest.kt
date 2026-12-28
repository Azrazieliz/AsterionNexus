package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusKnowledgeCapabilitiesTest{
    private fun row()=JSONObject().put("namespace","example").put("revision","new")
        .put("profile","K02").put("sha256","exact").put("manifestChunk","signed")
    private fun summary()=row().put("schema","nexus.knowledge-capabilities/1")
        .put("exports",JSONArray().put("methodology.evaluate-written"))
        .put("signedDependencies",JSONArray()).put("fields",JSONObject()
            .put("writtenSourceSha256","observed").put("writtenRuleCount",7).put("writtenPolicyInspected",true).put("sourceProcedureInspected",true))
    @Test fun exactMetadataRecoveryDoesNotAdmitOrAccept(){
        val observed=NexusKnowledgeCapabilities.apply(row().put("qualityAccepted",false),summary())
        assertTrue(NexusKnowledgeCapabilities.current(observed))
        assertEquals(7,observed.getInt("writtenRuleCount"))
        assertFalse(observed.has("independentCreatorAdmitted"))
        assertFalse(observed.has("creatorReviewDigest"))
        assertFalse(observed.has("canonicalAssociation"))
        assertFalse(observed.getBoolean("qualityAccepted"))
        observed.put("revision","later")
        assertFalse(NexusKnowledgeCapabilities.current(observed))
    }
    @Test fun staleMetadataCannotDescribeANewerEdition(){
        val old=row().put("writtenSourceSha256","old-source").put("writtenRuleCount",99)
        val restored=NexusKnowledgeCapabilities.apply(old,summary())
        assertEquals("observed",restored.getString("writtenSourceSha256"))
        assertThrows(IllegalArgumentException::class.java){
            NexusKnowledgeCapabilities.apply(row().put("sha256","other"),summary())
        }
    }
}
