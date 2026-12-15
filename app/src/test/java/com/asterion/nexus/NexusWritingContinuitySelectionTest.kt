package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class NexusWritingContinuitySelectionTest{
    @Test fun previousOrdinalCannotMasqueradeAsEarlierContext(){
        val hit=JSONObject().put("section",2).put("bytes",3).put("sourceSha256","a".repeat(64))
            .put("excerptSha256","b".repeat(64))
        val row=JSONObject().put("earlierContinuity",JSONArray().put(hit))
        assertEquals(listOf(NexusWritingEditorial.Earlier(2,"a".repeat(64),3L)),NexusWritingEditorial.earlier(row,3))
        check(runCatching{NexusWritingEditorial.earlier(row,2)}.isFailure)
        check(NexusWritingEditorial.earlier(JSONObject(),3).isEmpty())
    }

    @Test fun onlyDistinctEarlierMiddlePassagesEnterTheSavedPlan(){
        val plan=NexusWritingSequence.Plan("Opening",listOf("Two","Three","Four","Five"),null,"",earlier=listOf(2,3))
        assertEquals("[2,3]",plan.body().getJSONArray("earlierContinuity").toString())
        check(!plan.copy(earlier=emptyList()).body().has("earlierContinuity"))
        check(runCatching{plan.copy(earlier=listOf(2,4)).body()}.isFailure)
        check(runCatching{plan.copy(earlier=listOf(2,2)).body()}.isFailure)
    }
}
