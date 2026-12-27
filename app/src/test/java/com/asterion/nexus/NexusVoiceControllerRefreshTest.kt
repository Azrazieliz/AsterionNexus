package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceControllerRefreshTest{
    private val p=NexusCorpusProtocol
    @Test fun sameTerminalOnlyAndFrozenIndependentCases(){
        val baseline="a".repeat(64);val revision="b".repeat(64)
        val prior=JSONObject().put("job","job").put("profile","E06").put("requestSha256","c".repeat(64))
            .put("checkpointSha256","d".repeat(64)).put("approvalBinding","e".repeat(64))
            .put("complete",true).put("lineageComplete",true).put("directVoiceOnly",true)
            .put("comparison","f".repeat(64)).put("acquiredRoots",JSONArray().put("f".repeat(64)))
        val suite=JSONObject().put("baseline",baseline).put("automatic",true).put("policy",NexusPairedDecision.policy)
            .put("cases",JSONArray().put(JSONObject().put(NexusDevelopmentAudio.FIELD,JSONObject()).put("argument",JSONArray()).put("notes",JSONArray())))
        val journal=p.copy(prior).put(NexusVoiceControllerRefresh.FIELD,NexusVoiceControllerRefresh.record(baseline,revision,prior,suite))
        assertTrue(NexusVoiceControllerRefresh.matches(journal,baseline,revision,prior,suite))
        assertEquals(p.digest(suite),NexusVoiceControllerRefresh.comparison(journal))
        assertFalse(NexusVoiceControllerRefresh.matches(p.copy(journal).put("checkpointSha256","1".repeat(64)),baseline,revision,prior,suite))
        assertFalse(NexusVoiceControllerRefresh.matches(p.copy(journal).put("acquiredRoots",JSONArray().put("1".repeat(64))),baseline,revision,prior,suite))
        assertFalse(NexusVoiceControllerRefresh.matches(journal,baseline,"1".repeat(64),prior,suite))
        assertFalse(NexusVoiceControllerRefresh.matches(journal,baseline,revision,prior,p.copy(suite).put("automatic",false)))
        assertEquals("f".repeat(64),NexusVoiceControllerRefresh.comparison(prior))
    }
}
