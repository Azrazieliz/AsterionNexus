package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE08RetainedProposalReuseTest{
    @Test fun exactSingletonAndEmptyResultReusedButNotMergedOrWrongSource(){
        val source="a".repeat(64)
        fun proposal(region:Int)=JSONObject().put("subject","member").put("region",region)
            .put("scope","subject").put("term","CH10").put("status","learned-positive-retrieval").put("calibrated",false)
        fun group(regions:List<Int>,sha:String=source,receipt:JSONArray=JSONArray().put(proposal(2)))=
            JSONObject().put("source",JSONObject().put("sha256",sha)).put("regions",JSONArray(regions))
                .put("members",JSONArray().put(JSONObject().put("identity","member").put("region",2)
                    .put("reviewedConceptProposals",receipt)))
        val rows=JSONArray().put(group(listOf(2))).put(group(listOf(2,3))).put(group(listOf(2),"b".repeat(64)))
            .put(group(listOf(2),receipt=JSONArray())).put(group(listOf(2),receipt=JSONArray().put(proposal(3))))
        val reuse=NexusE08RetainedProposalReuse.singletons(rows,source)
        assertEquals(setOf(0,3),reuse.keys)
        assertEquals(0,reuse.getValue(0).getJSONObject(0).getInt("subjectIndex"))
        assertEquals(0,reuse.getValue(3).length())
        assertFalse(rows.getJSONObject(0).getJSONArray("members").getJSONObject(0).getJSONArray("reviewedConceptProposals")
            .getJSONObject(0).has("subjectIndex"))
    }
}
