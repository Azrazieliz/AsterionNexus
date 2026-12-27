package com.asterion.nexus

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
class NexusK07IntakePlanTest {
    private fun ready(state:String,proof:String)=JSONObject().put("state",state).put("preview",proof)
    @Test fun exactSeriesCommitPrecedesFreshCharacterPreview(){
        val requests=mutableListOf<String>();var previews=0
        val result=NexusK07IntakePlan.complete(
            preview={requests.add("preview");if(previews++==0)ready("ready-series","series-proof") else ready("ready","character-proof")},
            commit={proof->requests.add(proof);if(proof=="series-proof")
                JSONObject().put("published",true).put("intakeStage","series-admitted") else JSONObject().put("published",true)})
        assertTrue(result.getBoolean("published"))
        assertEquals(listOf("preview","series-proof","preview","character-proof"),requests)
    }
    @Test fun newlyAdmittedTaxonomyTermReopensOnlyItsExactCharacterProjection(){
        val source=JSONObject("""{"namespace":"n","revision":"r","object":"o","manifestChunk":"m","localIdentity":"x"}""")
        val target=JSONObject(source.toString()).put("unresolvedTaxonomyIds",JSONArray(listOf("HC007","EY003")))
        val rows=JSONArray().put(JSONObject().put("associationStatus","associated").put("character",target))
        assertTrue(NexusK07IntakePlan.currentAssociation(source,rows){false})
        assertFalse(NexusK07IntakePlan.currentAssociation(source,rows){it=="EY003"})
        assertTrue(NexusK07IntakePlan.currentAssociation(source,rows){it=="UNRELATED"})
        assertFalse(NexusK07IntakePlan.currentAssociation(JSONObject(source.toString()).put("revision","new"),rows){false})
        assertFalse(NexusK07IntakePlan.currentAssociation(source,JSONArray().put(rows.getJSONObject(0)).put(rows.getJSONObject(0))){false})
    }
    @Test fun unresolvedSeriesDoesNotPublishAndPartialSeriesRemainsRetryable(){
        var commits=0
        val stopped=NexusK07IntakePlan.complete(preview={JSONObject().put("state","series-review-required")},
            commit={commits++;error("No publication authorized")})
        assertEquals("series-review-required",stopped.getString("state"));assertEquals(0,commits)
        val failure=runCatching{NexusK07IntakePlan.complete(ready("ready-series","s"),
            preview={error("interrupted after series")},
            commit={JSONObject().put("published",true).put("intakeStage","series-admitted")})}.exceptionOrNull()!!
        assertTrue(failure is NexusK07IntakePlan.SeriesCommitted)
        assertTrue(NexusK07IntakePlan.retryable(failure as Exception))
        assertFalse(NexusK07IntakePlan.retryable(IllegalStateException("E_IDENTITY: conflicting source")))
    }
}
