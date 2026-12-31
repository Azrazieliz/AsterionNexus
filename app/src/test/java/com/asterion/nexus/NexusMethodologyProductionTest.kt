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

    @Test fun stageEvidenceAdvancesOnlyExactReadyOperationAndReevaluatesFacts(){
        val source="An actual source"
        val sha=NexusCorpusProtocol.digest(source)
        val span=JSONArray(listOf(0,2))
        val authority=JSONObject().put("profile","K02")
        val input=NexusMethodologyProduction.input("E01",listOf(authority),JSONObject())
        fun report(ready:String)=JSONObject().put("schema","asterion.methodology-procedure-plan/1")
            .put("scope","task-state").put("sourceSha256",sha).put("receiverModified",false)
            .put("canonicalTruth",false).put("independentlyAccepted",false)
            .put("procedures",JSONArray().put(JSONObject().put("procedure","actual")
                .put("procedureSourceSpan",span).put("strictEdges",JSONArray())
                .put("scheduleFrontiers",JSONArray()).put("readyUnderKnownFacts",JSONArray().put(ready))
                .put("blockedByUnconfirmedPredecessors",JSONObject()).put("conditionStates",JSONArray())
                .put("unresolvedConditions",false).put("cycleOrDependentSteps",JSONArray())
                .put("reportedCompletionConflicts",JSONArray()).put("conditionalScheduleComplete",true)
                .put("executionEstablished",false)))
        val exact=JSONObject().put("source",source).put("intent",JSONObject()).put("authority",authority).put("input",input)
        val tracker=NexusMethodologyProduction.VisualExecution(exact,NexusMethodologyProduction.context(report("foundation"),authority,input,sha))
        tracker.advance("identity-geometry",sha,100,50){actual->
            assertEquals(0,actual.getJSONArray("completed").length())
            assertEquals(5000L,actual.getJSONObject("facts").getLong("pixels"))
            report("foundation")
        }
        tracker.advance("foundation",sha,200,100){actual->
            assertEquals("foundation",actual.getJSONArray("completed").getJSONObject(0).getString("step"))
            report("material-light")
        }
        tracker.advance("material-light",sha,200,100){actual->
            assertEquals(2,actual.getJSONArray("completed").length())
            assertEquals("material-light",actual.getJSONObject("facts").getString("completedPhase"))
            report("fine-construction")
        }
        assertFalse(tracker.receipt().getBoolean("independentlyAccepted"))
        assertEquals(3,tracker.receipt().getJSONArray("stages").length())
    }

    @Test fun exactBoundContinuationReopensCompletedFactsAndRejectsChangedSource(){
        val source="A disposable procedure fixture"
        val sha=NexusCorpusProtocol.digest(source)
        val span=JSONArray(listOf(0,2))
        val authority=JSONObject().put("profile","K02")
        val input=NexusMethodologyProduction.input("E06",listOf(authority),JSONObject())
        fun report(vararg ready:String)=JSONObject().put("schema","asterion.methodology-procedure-plan/1")
            .put("scope","task-state").put("sourceSha256",sha).put("receiverModified",false)
            .put("canonicalTruth",false).put("independentlyAccepted",false)
            .put("procedures",JSONArray().put(JSONObject().put("procedure","actual")
                .put("procedureSourceSpan",span).put("strictEdges",JSONArray())
                .put("scheduleFrontiers",JSONArray()).put("readyUnderKnownFacts",JSONArray(ready.toList()))
                .put("blockedByUnconfirmedPredecessors",JSONObject()).put("conditionStates",JSONArray())
                .put("unresolvedConditions",false).put("cycleOrDependentSteps",JSONArray())
                .put("reportedCompletionConflicts",JSONArray()).put("conditionalScheduleComplete",true)
                .put("executionEstablished",false)))
        val exact=JSONObject().put("source",source).put("intent",JSONObject().put("procedures",JSONArray()
            .put(JSONObject().put("operationBindings",JSONArray().put(JSONObject().put("step","observe"))))))
            .put("authority",authority).put("input",input)
        val initial=NexusMethodologyProduction.context(report("observe"),authority,input,sha)
        val first=NexusMethodologyProduction.VisualExecution(exact,initial)
        val done=JSONArray().put(JSONObject().put("procedureSourceSpan",span).put("step","observe"))
        val actualFacts=NexusCorpusProtocol.copy(input.getJSONObject("facts")).put("measured",42)
        val roles=JSONObject().put("measured",JSONObject().put("native_type","native:integer"))
        fun result()=JSONObject().put("schema","asterion.methodology-bound-execution/1")
            .put("sourceSha256",sha).put("canonicalTruth",false).put("independentlyAccepted",false)
            .put("facts",actualFacts).put("factRoles",roles).put("completed",done)
            .put("steps",JSONArray().put(JSONObject().put("step","observe").put("observedCompletion",true)))
            .put("plan",report())
        first.runBindings{request->
            assertEquals(0,request.getJSONArray("completed").length())
            result()
        }
        val persisted=JSONObject(first.checkpoint().toString())
        val reopened=NexusMethodologyProduction.VisualExecution(exact,initial)
        reopened.restore(persisted)
        reopened.runBindings{request->
            assertEquals(1,request.getJSONArray("completed").length())
            assertEquals(42,request.getJSONObject("facts").getInt("measured"))
            assertTrue(NexusCorpusProtocol.same(request.getJSONObject("factRoles"),roles))
            result().put("steps",JSONArray())
        }
        assertEquals(1,reopened.receipt().getJSONArray("boundOperations").length())
        val changed=NexusCorpusProtocol.copy(exact).put("source","Changed fixture")
        try{
            NexusMethodologyProduction.VisualExecution(changed,initial).restore(persisted)
            fail("A different authored source must not restore prior completion")
        }catch(_:IllegalArgumentException){}
    }
}
