package com.asterion.nexus

import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Test

class NexusDownloadV11WorkScrollTest{
    @Test fun countEvidenceIsExactSelectedScopeNotUnrelatedMediaCardCounts(){
        val doc=Jsoup.parse("""
            <main data-nexus-member-scroll-root="document" data-number-of-items="30">
                <div class="media-card" data-photo-count="1"></div>
                <div data-infinite-scroll="true" data-video-count="4"></div>
            </main><aside data-number-of-items="999"></aside>
        """.trimIndent(),"https://publisher.example/work")
        val counts=NexusDownloadV11WorkScroll.declaredCounts(doc,listOf(JSONObject().put("numberOfItems",30)))
        assertEquals(setOf(30L),counts["numberOfItems"])
        assertEquals(setOf(4L),counts["videoCount"])
        assertEquals(emptySet<Long>(),counts["photoCount"])
    }
    @Test fun contradictoryPublisherTotalsAreNotSilentlyFirstWins(){
        val doc=Jsoup.parse("<main data-nexus-member-scroll-root='document' data-number-of-items='30'/>","https://publisher.example/work")
        val counts=NexusDownloadV11WorkScroll.declaredCounts(doc,listOf(JSONObject().put("numberOfItems",31)))
        assertEquals(setOf(30L,31L),counts["numberOfItems"])
    }
}
