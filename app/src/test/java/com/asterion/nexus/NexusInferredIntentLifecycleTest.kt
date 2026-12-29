package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusInferredIntentLifecycleTest {
    private val authority="6cba3ea4-aeac-47b6-b8fa-047c4e7fd42e"
    private fun held()=JSONObject().put("kind","creative").put("origin","inferred").put("desired","inferred-hold")
        .put("phase","evidence-withdrawn").put("evidence",JSONObject().put("knowledgeAuthority",authority))
    private fun conclusion()=JSONObject().put("role","composition").put("key","composition").put("value","empty square")
        .put("kind","matched-context-contrast").put("context",JSONObject().put("purpose","creation").put("medium","illustration"))
        .put("relationships",JSONArray().put(JSONObject().put("role","mood").put("key","mood").put("value","silence")))
    @Test fun onlyAutomaticHoldWithFinishedPauseAndSameAuthorityCanReenter(){
        assertTrue(NexusInferredIntentLifecycle.mayReconsider(held(),authority))
        assertFalse(NexusInferredIntentLifecycle.mayReconsider(held(),"replacement-authority"))
        assertFalse(NexusInferredIntentLifecycle.mayReconsider(held().put("origin","explicit"),authority))
        assertFalse(NexusInferredIntentLifecycle.mayReconsider(held().put("desired","paused"),authority))
        assertFalse(NexusInferredIntentLifecycle.mayReconsider(held().put("desired","cancelled"),authority))
        assertFalse(NexusInferredIntentLifecycle.mayReconsider(held().put("phase","pause-pending"),authority))
    }
    @Test fun freshMatchingProofResumesSameGenerationWithoutOwnerApproval(){
        val row=held().put("generation",7L).put("workId","retained-work").put("checkedEvidenceRevision",11L)
        row.getJSONObject("evidence").put("conclusion",conclusion())
        row.put("latestConfirmation",JSONObject().put("knowledgeAuthority",authority).put("revision",11L).put("conclusion",conclusion()))
        assertFalse(NexusInferredIntentLifecycle.restore(row,authority,11L,true))
        assertFalse(NexusInferredIntentLifecycle.restore(row,authority,12L,false))
        assertEquals("inferred-hold",row.getString("desired"))
        assertTrue(NexusInferredIntentLifecycle.restore(row,authority,11L,false))
        assertEquals("active",row.getString("desired"))
        assertEquals("paused",row.getString("phase"))
        assertEquals("retained-work",row.getString("workId"))
        assertEquals(7L,row.getLong("generation"))
        assertFalse(row.getJSONObject("restoredInference").getBoolean("ownerApprovalRecorded"))
        assertFalse(NexusInferredIntentLifecycle.restore(row,authority,11L,false))
    }
    @Test fun exactScopeMayReceiveNewEvidenceButNoDifferentInterpretation(){
        val old=conclusion().put("revision",2)
        val current=conclusion().put("revision",10).put("confidence",0.8)
        assertTrue(NexusInferredIntentLifecycle.sameScope(old,current))
        assertFalse(NexusInferredIntentLifecycle.sameScope(old,conclusion().put("value","busy streets")))
        assertFalse(NexusInferredIntentLifecycle.sameScope(old,conclusion().put("context",JSONObject().put("purpose","creation"))))
        assertFalse(NexusInferredIntentLifecycle.sameScope(old,conclusion().put("kind","owner-feature").put("relationships",JSONArray())))
        assertFalse(NexusInferredIntentLifecycle.sameScope(old,conclusion().put("relationships",JSONArray().put(JSONObject().put("role","mood").put("key","mood").put("value","anger")))))
    }
}
