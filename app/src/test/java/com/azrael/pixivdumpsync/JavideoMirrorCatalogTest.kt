package com.azrael.pixivdumpsync

import com.asterion.videoflow.VideoSiteProfiles
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class JavideoMirrorCatalogTest {
    @Test fun exactFirstPartyMirrorWatchIsNotDiscardedFromOriginalSource(){
        val source="https://javideo.net/en/"
        val mirror="https://javideo.si/en/fc2ppv-5010565"
        val doc=Jsoup.parse("""
          <main><article><a href="/en/fc2ppv-5010565"
            title="FC2PPV-5010565">FC2PPV-5010565</a></article></main>
        """.trimIndent(),"https://javideo.si/en/")
        assertTrue(SourceIndexParser.sameSite(source,mirror))
        assertTrue(VideoSiteProfiles.isVideoPage(mirror))
        val results=SourceIndexParser.entries(doc,source,"ADULT",321L)
        assertEquals(1,results.size)
        assertEquals(mirror,results.single().url)
    }

    @Test fun approvedAliasesAreExactAndImpersonatorsRemainExcluded(){
        assertTrue(SourceIndexParser.sameSite(
            "https://dsysav.com/en","https://dsav.app/en"))
        assertTrue(SourceIndexParser.sameSite(
            "https://javideo.net/en","https://javideo.si/en"))
        assertTrue(SourceIndexParser.sameSite(
            "https://www.buondua.com/","https://www.buondua.net/"))
        assertFalse(SourceIndexParser.sameSite(
            "https://javideo.net/en","https://javideo.si.evil.example/en"))
        assertFalse(SourceIndexParser.sameSite(
            "https://dsysav.com/en","https://dsav.app.evil.example/en"))
        assertFalse(SourceIndexParser.sameSite(
            "https://javideo.net/en","https://unrelated.example/en"))
    }
}
