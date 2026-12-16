package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class AlohaProviderSearchTest {
    @Test fun exactGetFormUsesTheRealInputAndRetainsSelectedCategory(){
        val base="https://publisher.example/list/a%2Fb?old=1"
        val fillers=(1..35).joinToString(""){"<input type='hidden' name='k$it' value='$it'>"}
        val page="""<form action="?category=one&amp;category=two&amp;%71=old">
            <input name="q" type="hidden" value="stale">$fillers
            <input name="q" type="search" value="old">
            <input name="email" type="text" value="unrelated">
            <input name="s" disabled>
            <input type="checkbox" name="unselected" value="yes">
            <select name="lang"><option>de</option><option selected value="en">English</option></select>
            </form>"""
        val result=checkNotNull(KeywordSources.searchFormUrl(page,base,"Moon Rise"))
        assertTrue(result.startsWith("https://publisher.example/list/a%2Fb?category=one&category=two&"))
        assertTrue(result.endsWith("k35=35&q=Moon+Rise&lang=en"))
        assertFalse("unrelated" in result||"stale" in result||"old" in result||"unselected" in result)
        assertNull(KeywordSources.searchFormUrl("<form><input name=q><input name=s></form>",base,"Search"))
        assertNull(KeywordSources.searchFormUrl("<form><input type=hidden name=q></form>",base,"Search"))
        assertNull(KeywordSources.searchFormUrl("<form><input type=password><input name=q></form>",base,"Search"))
    }

    @Test fun queryOnlyRedirectsKeepTheSelectedPathAndDoNotDiscloseSearchAcrossOrigins(){
        val base="https://publisher.example/list/A%2FB?x=3"
        assertEquals("https://publisher.example/list/A%2FB?id=1&id=2",
            KeywordSources.publisherRedirect(base,base,"?id=1&id=2"))
        for(action in listOf("https://other.invalid/search","https://publisher.example:8443/search",
            "https://different@publisher.example/search","/search#route","http://publisher.example/search")){
            assertNull(KeywordSources.publisherRedirect(base,base,action))
            assertNull(KeywordSources.searchFormUrl("<form action='$action'><input name=q></form>",base,"Test"))
        }
    }

    @Test fun independentWebSourcesRunBeforeSlowSiteSearchTasks(){
        val providers=listOf(
            "JAV Guru" to "slow", "Porneec" to "slow",
            "Bing Web" to "broad", "Pornhub" to "publisher")
        val scheduled=KeywordSources.prioritizedTasks(providers)
        assertEquals("Bing Web",scheduled.first().first)
        assertFalse(scheduled.any{it.first=="Yahoo Web"})
        assertEquals(providers.size,scheduled.size)
        assertEquals(providers.toSet(),scheduled.toSet())
        assertTrue(KeywordSources.SEARCH_SOURCE_TIMEOUT_MS<10_000)
    }
    @Test fun directSiteGetFormUsedWithoutCrossSiteQueryLeak(){
        val page="""<html><form action="/?sort=recent" method="GET">
          <input type="hidden" name="lang" value="en">
          <input type="search" name="s">
          </form></html>"""
        val url=KeywordSources.searchFormUrl(page,"https://example.org/","Hero One")
        assertNotNull(url)
        assertTrue(url!!.startsWith("https://example.org/?sort=recent&"))
        assertTrue(url.contains("s=Hero+One"))
        assertTrue(url.contains("lang=en"))
    }
    @Test fun unsafeSearchActionsAndPostFormsAreNotUsed(){
        assertNull(KeywordSources.searchFormUrl(
            """<form action="https://different.example/search">
            <input name="q"></form>""","https://example.org/","Hero"))
        assertNull(KeywordSources.searchFormUrl(
            """<form method="POST" action="/search">
            <input name="q"></form>""","https://example.org/","Hero"))
        assertNull(KeywordSources.searchFormUrl(
            """<form action="/search"><input name="email"></form>""",
            "https://example.org/","Hero"))
    }
}
