package com.azrael.pixivdumpsync

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusPublicSearchJournalTest {
    private fun response(query:String,items:List<JSONObject>,searched:Int,errors:List<String>,more:Boolean)=
        JSONObject().put("query",query).put("mode",0).put("page",0)
            .put("items",JSONArray(items)).put("searched",searched)
            .put("errors",JSONArray(errors)).put("has_more",more)
            .put("route_pages",JSONArray(listOf(JSONObject().put("id","test-route").put("page",0))))
    private fun item(url:String,source:String)=JSONObject().put("url",url)
        .put("sources",JSONArray(listOf(source)))
    @Test fun failedRetryPreservesCandidatesAndContinuationEvidence(){
        val previous=response("Example",listOf(item("https://example.org/a","first")),1,emptyList(),true)
        val failed=response("Example",emptyList(),0,listOf("Temporary unavailable"),false)
        val merged=NexusPublicSearchJournal.mergeResponse(previous,failed)
        assertEquals(1,merged.getJSONArray("items").length())
        assertEquals("https://example.org/a",merged.getJSONArray("items").getJSONObject(0).getString("url"))
        assertTrue(merged.getBoolean("has_more"))
        assertEquals("Temporary unavailable",merged.getJSONArray("errors").getString(0))
    }
    @Test fun retryMergesProvenanceWithoutDuplicatingCandidate(){
        val url="https://example.org/a"
        val previous=response("Example",listOf(item(url,"first")),1,emptyList(),true)
        val next=response("Example",listOf(item(url,"second")),1,emptyList(),false)
        val merged=NexusPublicSearchJournal.mergeResponse(previous,next)
        val items=merged.getJSONArray("items")
        assertEquals(1,items.length())
        assertEquals(2,items.getJSONObject(0).getJSONArray("sources").length())
        assertFalse(merged.getBoolean("has_more"))
        assertThrows(IllegalStateException::class.java){
            NexusPublicSearchJournal.mergeResponse(previous,response("Different",emptyList(),1,emptyList(),false))
        }
    }
}
