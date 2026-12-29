package com.asterion.nexus

import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11AdaptiveBookTest {
    private val title="https://publisher.example/fiction/twelve"
    @Test fun unfamiliarPublisherExactRosterDoesNotImportAdjacentWorks(){
        val doc=Jsoup.parse("""
            <section class="novel-chapters" data-total-chapters="3">
              <a href="/leaf/101">Chapter 1: Arrival</a>
              <a href="/leaf/108" data-revision="v2">Chapter 2: Return</a>
              <aside class="related"><a href="/other/1">Chapter 1</a></aside>
              <div class="pagination"><a href="?page=2" rel="next">Next</a></div>
            </section>
        """.trimIndent(),title)
        val window=NexusDownloadV11AdaptiveBook.window(doc,title,emptyList())
        assertEquals("written",NexusDownloadV11AdaptiveBook.format(doc,emptyList()))
        assertEquals(3L,window.expected)
        assertEquals(listOf(1.0,2.0),window.chapters.map{it.number})
        assertEquals("v2",window.chapters.last().revision)
        assertFalse(window.declaredFull)
    }
    @Test fun typedOpaqueChapterLinksUseExactPublisherPosition(){
        val doc=Jsoup.parse("<main/>",title)
        val row=JSONObject("""{"@type":"Book","numberOfChapters":2,"hasPart":[
            {"@type":"Chapter","url":"/reader?id=z9","name":"Departure","position":1},
            {"@type":"Chapter","url":"/reader?id=c4","name":"Home","position":2}
        ]}""")
        val result=NexusDownloadV11AdaptiveBook.window(doc,title,listOf(row))
        assertEquals(listOf(1.0,2.0),result.chapters.map{it.number})
        assertEquals("https://publisher.example/reader?id=z9",result.chapters.first().url)
        assertEquals(2L,result.expected)
    }
    @Test fun comicTypingDoesNotBecomeWritten(){
        val doc=Jsoup.parse("<div class='novel-chapters'><a href='/leaf/1'>Chapter 1</a></div>",title)
        assertEquals("illustrated",NexusDownloadV11AdaptiveBook.format(doc,listOf(JSONObject("""{"@type":"ComicStory"}"""))))
    }
    @Test fun onlyReciprocalExactEnglishTranslationOfTheSameEditionQualifies(){
        val origin=JSONObject().put("workUrl",title).put("bookKind","web novel").put("bookEdition","original-1")
        val variant="https://mirror.example/qualified-english-title"
        val relation=JSONObject().put("relation","workTranslation").put("sourceWorkUrl",title)
            .put("url",variant).put("language","en")
        val actual=JSONObject().put("workUrl",variant).put("bookKind","WN").put("bookEdition","original-1").put("language","en-US")
            .put("related",org.json.JSONArray().put(JSONObject().put("relation","translationOfWork")
                .put("sourceWorkUrl",variant).put("url",title)))
        assertTrue(NexusDownloadV11Specialist.matchingEnglishVariant(origin,relation,actual))
        assertFalse(NexusDownloadV11Specialist.matchingEnglishVariant(origin,relation,
            JSONObject(actual.toString()).put("bookKind","LN")))
        assertFalse(NexusDownloadV11Specialist.matchingEnglishVariant(origin,relation,
            JSONObject(actual.toString()).put("related",org.json.JSONArray())))
    }
}
