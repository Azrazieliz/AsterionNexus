package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusResearchSourceAuthorityTest {
    private val now=1_000_000L
    private val id="12345678-1234-4234-8234-123456789abc"
    private fun row()=JSONObject().put("id",id)
        .put("query",JSONObject().put("collectionId","87654321-4321-4321-8321-cba987654321")
            .put("verifiedOnly",true).put("snapshotRequestId",id))
        .put("researchRightsReceipt","owner-research").put("constructionRightsReceipt",JSONObject.NULL)
        .put("expiresAtEpochMs",now+1000L)
    @Test fun researchDoesNotImplicitlyGrantConstruction(){
        val g=NexusResearchSourceAuthority.parse(row(),now)
        assertEquals(1,g.purposes.length())
        assertEquals("research",g.purposes.getString(0))
        assertFalse(g.pin().getBoolean("constructionAuthorized"))
        val other=NexusResearchSourceAuthority.parse(row().put("constructionRightsReceipt","owner-construction"),now)
        assertEquals("construct_owned_file",other.purposes.getString(1))
        assertTrue(other.pin().getBoolean("constructionAuthorized"))
    }
    @Test fun rejectsExpiredOrMismatchedQuery(){
        assertTrue(runCatching{NexusResearchSourceAuthority.parse(row().put("expiresAtEpochMs",now),now)}.isFailure)
        val mismatched=row()
        mismatched.getJSONObject("query").put("snapshotRequestId","87654321-4321-4321-8321-cba987654321")
        assertTrue(runCatching{NexusResearchSourceAuthority.parse(mismatched,now)}.isFailure)
    }
}
