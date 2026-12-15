package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorReviewTest {
    private val form=NexusReviewQuestionnaire("E09",true)
    private val fields=mapOf("family" to "stone","request" to "study these alcoves","brief" to "alcoves",
        "consumerRequest" to "draw an atrium","consumerBrief" to "atrium","width" to "2048","height" to "1024",
        "after" to "atrium.png","study0" to "north.png","study1" to "east.png","study2" to "west.png")
    private fun decode(f:Map<String,String>)=NexusCreatorReview.row(form.encode("Unfamiliar composition",f))
    @Test fun productionStudyRequiresANonOverlappingReferenceAndExplicitConsumer(){
        val row=decode(fields)
        assertEquals("K03",row.getString("target"))
        assertEquals(NexusVisualReview.EMISSION,row.getString("canvasEmission"))
        assertFalse(row.getJSONObject("case").has("canvasEmission"))
        assertFalse(row.getJSONObject("consumer").has("canvasEmission"))
        assertEquals("unfamiliar-composition",row.getString("condition"))
        assertEquals("alcoves",row.getJSONObject("case").getString("brief"))
        assertEquals("atrium",row.getJSONObject("consumer").getString("brief"))
        assertFalse(row.getJSONObject("case").has("consumer"))
        assertTrue(runCatching{decode(fields-"study0")}.isFailure)
        assertTrue(runCatching{decode(fields-"consumerRequest")}.isFailure)
        assertTrue(runCatching{decode(fields+("after" to "east.png"))}.isFailure)
        assertTrue(runCatching{decode(fields+("height" to "128"))}.isFailure)
        assertTrue(runCatching{decode(fields+("consumerBrief" to "@scene"))}.isFailure)
        assertTrue(runCatching{form.encode("Knowledge facts",fields)}.isFailure)
    }
    @Test fun exactDownstreamPinsDoNotReplaceTheEmbeddedCreatorInterpreter(){
        val before=JSONObject().put("E07","creator-interpreter")
        val binding=JSONObject().put("consumer",JSONObject().put("sha256","consumer").put("resolver","consumer-interpreter"))
            .put("competing",JSONObject().put("sha256","fixed-competitor"))
        NexusCreatorReview.pins(before,binding)
        assertEquals("creator-interpreter",before.getString("E07"))
        assertEquals("consumer-interpreter",before.getString("consumer:E07"))
        assertEquals("consumer",before.getString("consumer:E01"))
        assertEquals("fixed-competitor",before.getString("competing:K03"))
        assertTrue(runCatching{NexusCreatorReview.pins(before,binding)}.isFailure)
    }
    @Test fun oneMeasuredIssuedOperationNeverActivatesGenericKnowledge(){
        val details=checkNotNull(NexusMeasuredProduction.domain("E09"))
        val scope=JSONObject().put("conditions",JSONArray(details.conditions)).put("metrics",JSONArray().put(details.metric))
            .put("exactChecks",JSONArray().put(details.check))
        val contract=JSONObject().put("activation","whole_revision").put("profile","E09")
            .put("capabilities",JSONObject().put(NexusCreatorReview.ROLE,scope))
        assertNotEquals(NexusJointActivation.operation("E09"),NexusCreatorReview.ROLE)
        assertTrue(NexusMeasuredProduction.restricted("E09",contract))
        scope.put("exactChecks",JSONArray(listOf(details.check,NexusCreatorReview.STRUCTURE)))
        assertTrue(NexusMeasuredProduction.restricted("E09",contract))
        scope.put("exactChecks",JSONArray(listOf(details.check,NexusVisualReview.CHECK)))
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E09",contract)}.isFailure)
        scope.put("exactChecks",JSONArray().put(details.check))
        scope.getJSONArray("metrics").put("extra")
        scope.getJSONArray("conditions").put("extra")
        scope.getJSONArray("exactChecks").put("extra")
        assertTrue(NexusMeasuredProduction.restricted("E09",contract))
        scope.put("conditions",JSONArray().put(NexusCreatorReview.novel))
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E09",contract)}.isFailure)
    }
}
