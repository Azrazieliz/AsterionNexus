package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

/** Regression for comparing a full provider URL against a bare host name. */
class SiteRunControlTest {
    private fun source(url:String,area:String="ADULT")=
        IndexedSource(url,url,area,true,null,0,null,0,"generic")

    @Test fun exactUrlWinsOverSiblingsOnSameProvider(){
        val sources=listOf(
            source("https://example.org/creator/first"),
            source("https://example.org/creator/second"))
        val actual=SiteRunControl.matchingSource(
            "https://example.org/creator/second/", "ADULT", sources)
        assertEquals("https://example.org/creator/second",actual?.url)
    }
    @Test fun hostAloneCannotSelectWrongCreator(){
        val sources=listOf(
            source("https://example.org/creator/first"),
            source("https://example.org/creator/second"))
        assertNull(SiteRunControl.matchingSource(
            "https://example.org/", "ADULT", sources))
    }
    @Test fun singleAliasMayMatchOneRegisteredSite(){
        val sources=listOf(source("https://www.example.org/"))
        assertEquals(sources[0],SiteRunControl.matchingSource(
            "https://example.org","ADULT",sources))
    }
    @Test fun areaMustMatch(){
        val sources=listOf(source("https://example.org/","HENTAI"))
        assertNull(SiteRunControl.matchingSource(
            "https://example.org/","ADULT",sources))
    }

    @Test fun creatorPathAndQueryAreNotLowercasedOrSubstituted(){
        val selected=source("https://example.org/Creator/AbC?token=X")
        val sibling=source("https://example.org/creator/abc?token=x")
        assertEquals(selected,SiteRunControl.matchingSource(selected.url,"ADULT",listOf(sibling,selected)))
        assertNull(SiteRunControl.matchingSource(selected.url,"ADULT",listOf(sibling)))
        assertNull(SiteRunControl.matchingSource("https://example.org/","ADULT",listOf(selected)))
    }
    @Test fun coexistingPathsWithAndWithoutTerminalSlashKeepIndependentReceipts(){
        val first=source("https://example.org/creator/A")
        val second=source(first.url+"/")
        assertNotEquals(SiteRunControl.key(first.url),SiteRunControl.key(second.url))
        assertEquals(second,SiteRunControl.matchingSource(second.url,"ADULT",listOf(first,second)))
        assertEquals(first,SiteRunControl.matchingSource(first.url,"ADULT",listOf(second,first)))
        assertEquals(SiteRunControl.key("https://example.org/"),SiteRunControl.key("https://example.org"))
    }
    @Test fun retryDelayIsBoundedAndIncreases(){
        assertEquals(60_000L,SiteRunControl.retryDelay(0))
        assertTrue(SiteRunControl.retryDelay(3)>SiteRunControl.retryDelay(2))
        assertTrue(SiteRunControl.retryDelay(Int.MAX_VALUE)<=6L*60*60_000)
    }

}
