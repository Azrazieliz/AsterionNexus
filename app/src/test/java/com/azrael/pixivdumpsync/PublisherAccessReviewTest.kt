package com.azrael.pixivdumpsync

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PublisherAccessReviewTest {
    private val item=IndexedItem("https://publisher.example/works/731?version=1","Item title",
        "https://publisher.example/thumb/731","https://publisher.example/library","ARTWORK","image",10L,false)

    @Test fun exactOriginalAndScopeSurviveWithoutRetainingThePoster(){
        val first=PublisherAccessReview.Request(item,"one",true)
        val restored=PublisherAccessReview.Request.decode(first.encode())
        assertEquals(first.key,restored.key)
        assertEquals(item.url,restored.item.url)
        assertEquals(item.source,restored.item.source)
        assertEquals("one",restored.scope)
        assertTrue(restored.restricted)
        assertNull(restored.item.preview)
        assertFalse(first.key.contains("publisher"))
        assertEquals(first.key,PublisherAccessReview.Request.keyFor(item.copy(title="Retitled",preview=null),"one"))
        assertNotEquals(first.key,PublisherAccessReview.Request.keyFor(item,"two"))
        assertNotEquals(first.key,PublisherAccessReview.Request.keyFor(item.copy(area="AUDIO"),"one"))
        assertNotEquals(first.key,PublisherAccessReview.Request.keyFor(item.copy(source=item.source+"/other"),"one"))
        assertNotEquals(first.key,PublisherAccessReview.Request.keyFor(item.copy(url=item.url+"2"),"one"))
        assertNotEquals(PublisherAccessReview.Ticket(first.key,"first").tag,
            PublisherAccessReview.Ticket(first.key,"replacement").tag)
    }

    @Test fun legacyReviewRequiresMigrationAndDoesNotInventAnAccount(){
        val raw=JSONObject().put("url",item.url).put("title",item.title).put("area",item.area)
            .put("source",item.source).put("kind",item.kind).put("preview",item.preview)
        assertTrue(runCatching{PublisherAccessReview.Request.decode(raw.toString())}.isFailure)
        val legacy=PublisherAccessReview.Request.decode(raw.toString(),legacy=true)
        assertNull(legacy.scope)
        assertFalse(legacy.restricted)
        assertNull(PublisherAccessReview.Request.decode(legacy.encode()).scope)
        raw.put("source","http://publisher.example/library")
        assertTrue(runCatching{PublisherAccessReview.Request.decode(raw.toString(),legacy=true)}.isFailure)
    }
}
