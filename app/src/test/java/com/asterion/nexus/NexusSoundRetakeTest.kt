package com.asterion.nexus

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray

class NexusSoundRetakeTest{
    @Test fun keepsTheCumulativeClockRoundingRatherThanAssumingEqualSections(){
        val grid=NexusSoundRetake.boundaries(16000,127,1,4,4,30236)
        assertArrayEquals(longArrayOf(0,7559,15118,22677,30236),grid)
        val fractional=NexusSoundRetake.boundaries(16000,137,1,4,4,28029)
        assertArrayEquals(longArrayOf(0,7007,14015,21022,28029),fractional)
        check(runCatching{NexusSoundRetake.boundaries(16000,137,1,4,4,28028)}.isFailure)
        check(runCatching{NexusSoundRetake.boundaries(16000,137,1,4,3,28029)}.isFailure)
    }

    @Test fun onlyTheExactAuthorizedEditCanUseTheSeparateRetakeWav(){
        val origin=JSONObject().put("base","a".repeat(64)).put("replacement","b".repeat(64))
            .put("targetSection",1).put("replacementSection",2)
        val edition="c".repeat(64);val revision="d".repeat(64)
        val work=NexusCorpusProtocol.digest(JSONObject().put("policy",NexusSoundRetake.POLICY).put("origin",origin)
            .put("edition",edition).put("revision",revision).put("project","project"))
        val record=JSONObject().put("schema","nexus.sound-arrangement/3").put("productionProject","project")
            .put("executable",edition).put("revision",revision).put("audioWork",work).put("plan",JSONArray().put("rain"))
        check(!NexusSoundRetake.bound(record,edition,revision,"project"))
        record.put("nativeSoundRetake",origin.put("replacementPcm","e".repeat(64)))
        check(NexusSoundRetake.bound(record,edition,revision,"project"))
        check(runCatching{NexusSoundRetake.bound(record,edition,revision,"other")}.isFailure)
        origin.put("replacementSection",3)
        check(runCatching{NexusSoundRetake.bound(record,edition,revision,"project")}.isFailure)
    }
}
