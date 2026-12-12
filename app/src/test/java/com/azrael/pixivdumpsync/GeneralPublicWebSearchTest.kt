package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class GeneralPublicWebSearchTest {
    @Test fun noVideoOrRegisteredProviderFilter(){
        val url=KeywordSources.generalWebIndexUrl("open source astronomy",2)
        assertTrue(url.contains("q=open+source+astronomy&"))
        assertTrue(url.contains("first=61"))
        assertFalse(url.contains("video"))
        assertFalse(url.contains("site%3A"))
    }
    @Test fun ordinaryPublisherHomepageAndArticleAreAdmitted(){
        val hits=KeywordSources.parseGeneralWeb("""
            <li class="b_algo"><h2><a href="https://www.nasa.gov/">NASA</a></h2></li>
            <li class="b_algo"><h2><a href="https://www.gnu.org/philosophy/">GNU philosophy</a></h2></li>
            <li class="b_algo"><h2><a href="https://127.0.0.1/private">Private host</a></h2></li>
            <li class="b_algo"><h2><a href="https://secret@example.com/">Credentials</a></h2></li>
        """.trimIndent(),"https://www.bing.com/search")
        assertEquals(2,hits.size)
        assertEquals("https://www.nasa.gov/",hits.first().url)
    }
}
