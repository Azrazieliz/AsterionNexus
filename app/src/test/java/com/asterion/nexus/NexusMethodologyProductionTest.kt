package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMethodologyProductionTest {
    @Test fun exactContextContainsActiveGraphNotUnverifiedCompletion() {
        val selected=listOf(JSONObject().put("profile","K02"),JSONObject().put("profile","K01"))
        val task=NexusMethodologyProduction.input("E03",selected,JSONObject().put("themeVersion","V1"))
        val facts=task.getJSONObject("facts")
        assertEquals("E03",facts.getString("executable"))
        assertEquals("production",facts.getString("phase"))
        assertEquals(1,facts.getInt("selectedCharacterCount"))
        assertEquals(0,task.getJSONArray("completed").length())
        assertFalse(facts.has("material"))
        val sha=NexusCorpusProtocol.digest("actual owner source")
        val report=JSONObject("""{"schema":"asterion.methodology-procedure-plan/1","scope":"task-state","receiverModified":false,"canonicalTruth":false,"independentlyAccepted":false,"procedures":[{"procedure":"Surface","procedureSourceSpan":[0,3],"strictEdges":[["inspect","refine"]],"scheduleFrontiers":[["inspect"],["refine"]],"readyUnderKnownFacts":["inspect"],"blockedByUnconfirmedPredecessors":{"refine":["inspect"]},"conditionStates":[{"condition":"material is glass","state":"unknown-condition"}],"unresolvedConditions":true,"cycleOrDependentSteps":[],"conditionalScheduleComplete":false,"executionEstablished":false}]}""")
            .put("sourceSha256",sha)
        val pins=JSONObject().put("profile","K02").put("revision","exact")
        val context=NexusMethodologyProduction.context(report,pins,task,sha)
        val procedure=context.getJSONArray("procedures").getJSONObject(0)
        assertEquals("inspect",procedure.getJSONArray("readyUnderKnownFacts").getString(0))
        assertTrue(procedure.getBoolean("unresolvedConditions"))
        assertFalse(context.getBoolean("executionEstablished"))
        assertEquals(NexusCorpusProtocol.digest(report),context.getString("nativePlanDigest"))
        try {
            NexusMethodologyProduction.context(report,pins,task,NexusCorpusProtocol.digest("other source"))
            fail("Wrong source must not be treated as an actual signed procedure result")
        }catch(_:IllegalArgumentException){}
    }
}
