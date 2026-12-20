package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class SearchPageCoverageTest{
    private fun observed(id:String,vararg urls:String,paged:Boolean=true)=
        SearchRoutePage.observed(id,paged,urls.toList())

    @Test fun independentRoutesCanAdvancePastDuplicateAndFilteredResults(){
        val one="https://example.org/watch/1"
        val two="https://example.org/watch/2"
        val page0=listOf(observed("a",one),observed("b",one))
        val page1=listOf(observed("a",one),observed("b",two))
        val page2=listOf(observed("a",one),observed("b",two))
        assertTrue(SearchPageCoverage.hasMore(mapOf(0 to page0,1 to page1),1))
        assertFalse(SearchPageCoverage.hasMore(mapOf(0 to page0,1 to page1,2 to page2),2))
    }

    @Test fun staticPublisherRowsDoNotInventContinuation(){
        assertFalse(SearchPageCoverage.hasMore(mapOf(0 to listOf(
            observed("static","https://publisher.example/watch/1",paged=false))),0))
        assertFalse(SearchPageCoverage.hasMore(mapOf(0 to listOf(observed("empty"))),0))
    }

    @Test fun trackingAndResultReorderingDoNotCreateFakePages(){
        val first=observed("route","https://example.org/watch/1?utm_source=a",
            "https://example.org/watch/2")
        val repeated=observed("route","https://example.org/watch/2",
            "https://example.org/watch/1?utm_source=b")
        assertEquals(first.fingerprint,repeated.fingerprint)
        assertFalse(SearchPageCoverage.hasMore(mapOf(0 to listOf(first),1 to listOf(repeated)),1))
    }

    @Test fun onlyAnActualNextOrdinalCanAdvanceAnIndexedRoute(){
        val sample=observed("organic","https://publisher.example/watch/a")
        val first=sample.copy(index=SearchIndexStep(1L,11L))
        for(index in listOf(SearchIndexStep(11L,null), SearchIndexStep(11L,null,true))){
            val latest=sample.copy(index=index)
            assertFalse(SearchPageCoverage.hasMore(mapOf(0 to listOf(first),1 to listOf(latest)),1))
        }
        val empty=observed("organic").copy(index=SearchIndexStep(11L,21L))
        assertTrue(SearchPageCoverage.hasMore(mapOf(1 to listOf(empty)),1))
        assertFalse(SearchPageCoverage.hasMore(mapOf(1 to listOf(empty.copy(paged=false))),1))
    }

    @Test fun lateRetryOfOldPageDoesNotChangeLatestRouteTermination(){
        val old=observed("route","https://example.org/watch/1")
        val end=observed("route")
        assertFalse(SearchPageCoverage.hasMore(mapOf(0 to listOf(old),1 to listOf(end)),1))
    }
}
