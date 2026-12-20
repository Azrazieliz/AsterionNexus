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
    @Test fun retryCannotReplaceReorderedSelectionsOrClaimTheirRouteRepeated(){
        val first="https://example.org/show?piece=A&piece=B"
        val second="https://example.org/show?piece=B&piece=A"
        val previous=response("Sequence",listOf(item(first,"first")),1,emptyList(),true)
        val next=response("Sequence",listOf(item(second,"second")),1,emptyList(),true)
        val items=NexusPublicSearchJournal.mergeResponse(previous,next).getJSONArray("items")
        assertEquals(2,items.length())
        assertEquals(first,items.getJSONObject(0).getString("url"))
        assertEquals(second,items.getJSONObject(1).getString("url"))
        val p0=SearchRoutePage.observed("show",true,listOf(first))
        val p1=SearchRoutePage.observed("show",true,listOf(second))
        assertTrue(SearchPageCoverage.hasMore(mapOf(0 to listOf(p0),1 to listOf(p1)),1))
    }
    @Test fun retryCannotGraftASignedReferrerAndFilenameFromADisplayAlias(){
        val url="https://publisher.example/download?edition=2&signature=fixture"
        val alias=url+"&utm_source=second"
        assertEquals(SearchRanking.discoveryKey(url),SearchRanking.discoveryKey(alias))
        val selected=item(url,"first").put("kind","model")
        val unrelated=item(alias,"second").put("kind","model")
            .put("referer","https://publisher.example/edition/3?sig=example")
            .put("filename","Different edition.zip")
        val previous=response("Selected edition",listOf(selected),1,emptyList(),true)
        val next=response("Selected edition",listOf(unrelated),1,listOf("One route unavailable"),false)
        val replay=NexusPublicSearchJournal.mergeResponse(previous,next)
        val results=replay.getJSONArray("items")
        val retained=results.getJSONObject(0)
        assertEquals(1,results.length())
        assertEquals(url,retained.getString("url"))
        assertEquals("model",retained.getString("kind"))
        assertFalse(retained.has("referer"))
        assertFalse(retained.has("filename"))
        assertEquals(2,retained.getJSONArray("sources").length())
        assertEquals("One route unavailable",replay.getJSONArray("errors").getString(0))
        assertFalse(replay.getBoolean("has_more"))
        assertFalse(previous.getJSONArray("items").getJSONObject(0).has("referer"))
    }

    @Test fun resolverFilenameOnlyFillsFromTheSameRawUrlReferrerAndType(){
        val url="https://publisher.example/download?signature=fixture"
        val referrer="https://publisher.example/edition?version=1&sig=fixture"
        val previous=response("Exact edition",listOf(item(url,"first").put("kind","model")
            .put("referer",referrer)),1,emptyList(),true)
        fun merge(address:String,sourcePage:String,kind:String):JSONObject {
            val item=item(address,"retry").put("kind",kind).put("referer",sourcePage)
                .put("filename","Original.glb").put("thumbnail","https://publisher.example/thumb.png")
            return NexusPublicSearchJournal.mergeResponse(previous,
                response("Exact edition",listOf(item),1,emptyList(),false)).getJSONArray("items").getJSONObject(0)
        }
        for(changed in listOf(merge(url,referrer.replace("version=1","version=2"),"model"),
            merge(url+"&utm_source=second",referrer,"model"),merge(url,referrer,"archive"))){
            assertEquals(url,changed.getString("url"))
            assertEquals(referrer,changed.getString("referer"))
            assertEquals("model",changed.getString("kind"))
            assertFalse(changed.has("filename"))
        }
        val exact=merge(url,referrer,"model")
        assertEquals("Original.glb",exact.getString("filename"))
        assertEquals(referrer,exact.getString("referer"))
        assertEquals("https://publisher.example/thumb.png",exact.getString("thumbnail"))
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
