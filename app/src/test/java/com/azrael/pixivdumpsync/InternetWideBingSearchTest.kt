package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class InternetWideBingSearchTest {
    @Test fun bingOrganicRedirectRecoversOriginalPublisher() {
        val expected="https://independent.example/episodes/rare-title-2026"
        val b64=java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(expected.toByteArray(Charsets.UTF_8))
        val result="<li class='b_algo'><h2><a href='"+
            "https://www.bing.com/ck/a?u=a1"+b64+
            "'>Rare Title 2026 original</a></h2></li>"
        val hits=KeywordSources.parseWebIndex(result,
            "https://www.bing.com/search?q=rare+title","Bing Web")
        assertEquals(listOf(expected),hits.map{it.url})
        assertEquals("Bing Web",hits.single().source)
    }

    @Test fun actualPublisherPagesDoNotNeedPreconfiguredProviders() {
        val html="<li class='b_algo'><h2><a href='"+
            "https://independent.example/episodes/rare-title-2026"+
            "'>Rare Title 2026 original</a></h2></li>"+
            "<li class='b_ad'><h2><a href='https://ads.example.org/buy'>"+
            "Rare Title 2026 sponsored card</a></h2></li>"
        val hits=KeywordSources.parseWebIndex(html,
            "https://www.bing.com/search?q=rare+title","Bing Web")
        assertEquals(1,hits.size)
        assertEquals("https://independent.example/episodes/rare-title-2026",
            hits.single().url)
    }

    @Test fun measurementAndUnsafeLinksAreNotOriginalPublishers(){
        val bad=listOf(
            "https://www.bing.com/ck/a?u=a1abc",
            "https://www.bing.com/ck/a?u=a1aHR0cDovL2Fkcy5leGFtcGxlL2J1eQ",
            "https://www.bing.com/ck/a?u=a1aHR0cHM6Ly93d3cuYmluZy5jb20vc2VhcmNoP3E9YWQ",
            "https://www.bing.com/redirect?u=a1aHR0cHM6Ly9hLmV4YW1wbGUvdmlkZW8"
        )
        for(link in bad)
            assertNull(KeywordSources.organicPublisherDestination(link,"Bing Web"))
    }

    @Test fun firstPartyBingRssRecoversOrganicPublishersNotTracking(){
        val xml="""<?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"><channel><title>Bing Results</title>
              <item>
                <title>Rare lecture 2026 source</title>
                <link>https://independent.example/episodes/rare-lecture-2026</link>
                <description>Actual publisher content</description>
              </item>
              <item><title>Bing search navigation</title>
                <link>https://www.bing.com/search?q=ads</link>
              </item>
              <item><title>Insecure redirect</title>
                <link>http://insecure.example/watch</link>
              </item>
            </channel></rss>"""
        val hits=KeywordSources.parseBingRss(xml)
        assertEquals(1,hits.size)
        assertEquals("https://independent.example/episodes/rare-lecture-2026",
            hits.single().url)
        assertEquals("Bing Web",hits.single().source)
    }
    @Test fun rssParserRejectsSearchEngineHtmlShellAndInvalidFeed(){
        assertTrue(KeywordSources.parseBingRss(
            "<html><head><title>Bing Web</title></head>"+
                "<body>JavaScript results coming soon</body></html>").isEmpty())
        assertTrue(KeywordSources.parseBingRss("<rss></rss>").isEmpty())
    }

    @Test fun bingSearchUsesActualSecondResultPage(){
        val pageOne=KeywordSources.webIndexUrl(
            "rare title",VideoSearchArea.GENERAL,0)
        val pageTwo=KeywordSources.webIndexUrl(
            "rare title",VideoSearchArea.GENERAL,1)
        assertTrue(pageOne.contains("&first=1"))
        assertTrue(pageTwo.contains("&first=51"))
    }

    @Test fun bingIsPrioritizedBeforeSupplementaryPublishers(){
        val tasks=KeywordSources.prioritizedTasks(
            listOf("Provider A" to 1,"Bing Web" to 2,
                "Provider B" to 3))
        assertEquals("Bing Web",tasks.first().first)
    }

    @Test fun firstVideoMayUseAWrappedHeadingButGenericDurationIsNotVideoEvidence(){
        val first="https://independent.example/story/chosen?episode=1&episode=2"
        val audio="https://audio.example/story/review"
        val ambiguous="https://ambiguous.example/story/"
        val nested="https://other.example/story/nested"
        val html="""<main id="b_results">
            <article class="b_algo"><a href="${first.replace("&","&amp;")}"><span>Publisher</span><h2>Rare title</h2></a>
              <div itemtype="https://schema.org/VideoObject"><meta itemprop="thumbnailUrl" content="https://cdn.example/poster.jpg"></div>
            </article>
            <li class="b_algo"><h2><a href="$audio">Rare title discussion</a></h2>
              <div itemtype="https://schema.org/AudioObject"><meta itemprop="duration" content="PT1H"></div>
              <aside class="b_sponsored"><video src="https://advertiser.example/movie.mp4"></video></aside>
            </li>
            <li class="b_algo"><h2><a href="$nested">Another publisher</a></h2>
              <div itemtype="https://custom.example/VideoObject"><meta itemprop="duration" content="PT1H"></div>
            </li>
            <li class="b_algo"><a href="${ambiguous}a"><h2>Possible result</h2></a>
              <h2><a href="${ambiguous}b">Another option</a></h2></li>
            </main>""".trimIndent()
        val page=KeywordSources.videoIndexPage(html,"rare title",VideoSearchArea.GENERAL,1L)
        assertEquals(listOf(first,audio,nested),page.hits.map{it.url})
        assertEquals(listOf(true,false,false),page.hits.map{it.videoEvidence})
        assertEquals("Rare title",page.hits.first().title)
        assertEquals("https://cdn.example/poster.jpg",page.hits.first().thumbnail)
        assertTrue(SearchRanking.videoDiscoveryCandidate(page.hits.first()))
        assertFalse(SearchRanking.videoDiscoveryCandidate(page.hits[1]))
    }

    @Test fun shortExactFilmTitlesReachVisibleDiscoveryWithTheirOwnEvidence(){
        val watch="https://movie.example/watch/first-love"
        val exact="https://publisher.example/edition/1990"
        val picture="https://cdn.pximg.net/archive/sample.mp4"
        val generic="https://other.example/edition/other"
        val ad="https://other.example/watch/advert"
        fun card(title:String,url:String,metadata:String="")=
            "<li class=b_algo><h2><a href='$url'>$title</a></h2>$metadata</li>"
        val video="<div itemtype='https://schema.org/VideoObject'></div>"
        val html=card("初恋",watch)+card("It",exact,video)+card("It",generic)+
            card("Ad",ad,video)+card("初恋",picture,video)+
            "<aside class=b_sponsored>"+card("It","https://sponsor.example/watch/ad",video)+"</aside>"
        val page=KeywordSources.videoIndexPage(html,"初恋",VideoSearchArea.GENERAL,1L)
        assertEquals(listOf(watch,exact),page.hits.map{it.url})
        assertEquals(listOf("初恋","It"),page.hits.map{it.title})
        assertEquals(listOf(watch),SearchRanking.deduplicateDiscovery("初恋",page.hits).map{it.url})
        assertEquals(listOf(exact),SearchRanking.deduplicateDiscovery("It",page.hits).map{it.url})
        assertTrue(page.hits.all{SearchRanking.videoDiscoveryCandidate(it)&&
            IndexedMediaQuality.visibleVideoTitle(it.title,it.url,it.videoEvidence)})
        assertTrue(IndexedMediaQuality.navigationTitle("It")) // unchanged generic admission
        assertFalse(IndexedMediaQuality.visibleVideoTitle("It",generic,false))
        assertFalse(IndexedMediaQuality.visibleVideoTitle("Home",watch,true))
    }

    @Test fun shortRssTitleStillNeedsAnExactVideoRoute(){
        val watch="https://movie.example/episodes/first-love"
        val opaque="https://movie.example/catalogue/other"
        val rss="""<rss version="2.0"><channel><title>Results</title>
            <item><title>初恋</title><link>$watch</link></item>
            <item><title>初恋</title><link>$opaque</link><description>Watch the full movie</description></item>
            </channel></rss>"""
        assertEquals(listOf(watch),KeywordSources.parseBingRss(rss).map{it.url})
    }

    @Test fun duplicateOrganicCardsCanStillLeadToAnExactNewPage(){
        val query="rare film"
        val shared="https://movie.example/watch/first"
        val later="https://movie.example/watch/later"
        fun parsed(cursor:SearchIndexCursor,page:Int,url:String,next:Long?):KeywordSources.WebIndexPage{
            val first=checkNotNull(cursor.first("organic",page))
            assertEquals(1L + page*10L,first)
            val html="<li class=b_algo><h2><a href='$url'>Rare film</a></h2></li>"+
                (next?.let{"<a class=sb_pagN href='?q=rare+film+video&amp;first=$it'>Next</a>"}?:"")
            return KeywordSources.videoIndexPage(html,query,VideoSearchArea.GENERAL,first)
        }
        fun route(page:KeywordSources.WebIndexPage)=SearchRoutePage.observed(
            "organic",page.paged,page.hits.map{it.url}).copy(index=page.step)
        fun advance(cursor:SearchIndexCursor,route:SearchRoutePage)=SearchIndexCursor(
            SearchIndexCursor.decode(SearchIndexCursor.encode(cursor.after(listOf(route)))))
        val start=SearchIndexCursor()
        val first=parsed(start,0,shared,11L)
        val secondCursor=advance(start,route(first))
        val repeated=parsed(secondCursor,1,shared,21L)
        val history=mapOf(0 to listOf(route(first)),1 to listOf(route(repeated)))
        assertEquals(route(first).fingerprint,route(repeated).fingerprint)
        assertTrue(SearchPageCoverage.hasMore(history,1))
        val last=parsed(advance(secondCursor,route(repeated)),2,later,null)
        assertEquals(listOf(shared,later),
            SearchRanking.deduplicateDiscovery(query,first.hits+repeated.hits+last.hits).map{it.url})
        assertFalse(SearchPageCoverage.hasMore(history+(2 to listOf(route(last))),2))
    }

    @Test fun providerConfirmedEmptyVideoResultsAreTerminalWithoutRssReplay(){
        val query="impossible film"
        for(first in listOf(1L,11L)){
            val trace=mutableListOf<Pair<String,Boolean>>()
            val page=KeywordSources.readVideoWeb(query,VideoSearchArea.GENERAL,first){url,rss->
                trace+=url to rss
                """<main id="b_results"><p class="b_no">No results found</p></main>"""
            }
            assertEquals(listOf(
                ("https://www.bing.com/search?q=impossible+film+video&adlt=off&count=50&first="+first) to false),trace)
            assertTrue(page.noMatch)
            assertTrue(page.hits.isEmpty())
            assertFalse(page.paged)
            val terminal=checkNotNull(page.step)
            assertEquals(SearchIndexStep(first,null),terminal)
            val route=SearchRoutePage.observed("organic",page.paged,emptyList()).copy(index=terminal)
            assertFalse(SearchPageCoverage.hasMore(mapOf(0 to listOf(route)),0))
        }
    }

    @Test fun ambiguousEmptyVideoMarkupCanOnlyUseTheSameFirstPageIndex(){
        val query="old film"
        val visible="https://movie.example/watch/first"
        val rss="""<rss version="2.0"><channel><title>Results</title>
            <item><title>Old film</title><link>$visible</link></item></channel></rss>"""
        for(html in listOf("""<main id="b_results"></main>""",
            """<main id="b_results"><p class="b_no" hidden>No results</p></main>""",
            """<main id="b_results"><p class="b_no">No results</p>
                <article class="b_algo"><h2>Unresolved organic card</h2></article></main>""")){
            val trace=mutableListOf<String>()
            val page=KeywordSources.readVideoWeb(query,VideoSearchArea.GENERAL,1L){url,alternate->
                trace+=url
                if(alternate)rss else html
            }
            val exact=KeywordSources.webIndexUrl(query,VideoSearchArea.GENERAL,0)
            assertEquals(listOf(exact,exact+"&format=rss"),trace)
            assertFalse(page.noMatch)
            assertEquals(listOf(visible),page.hits.map{it.url})
            assertEquals(SearchIndexStep(1L,null,true),page.step)
        }
    }

    @Test fun failedOrUnknownLaterVideoPageNeverReplaysTheFirstPage(){
        val query="old film"
        for((body,problem) in listOf(
            """<main id="b_results"></main>""" to PublicWebProblem.UNREADABLE_NEXT,
            """<main id="b_results"><p class="b_no">No results</p></main><form id="b_captcha"></form>""" to PublicWebProblem.ACCESS,
            """<main id="b_results"><p class="b_no">No results</p></main><form><input type="password"></form>""" to PublicWebProblem.SIGN_IN)){
            val trace=mutableListOf<String>()
            val failed=assertThrows(PublicWebFailure::class.java){
                KeywordSources.readVideoWeb(query,VideoSearchArea.GENERAL,31L){url,_->
                    trace+=url
                    body
                }
            }
            assertEquals(problem,failed.problem)
            assertTrue(trace.single().endsWith("first=31"))
        }
        val only=mutableListOf<String>()
        assertThrows(java.io.IOException::class.java){
            KeywordSources.readVideoWeb(query,VideoSearchArea.GENERAL,1L){url,_->
                only+=url
                throw java.io.IOException("No provider response")
            }
        }
        assertTrue(only.single().endsWith("first=1"))
    }

    @Test fun videoResultsKeepOpaqueWrapperReplaysAndAccessWallsOutOfDiscovery(){
        val target="https://independent.example/story/rare-title"
        val token=java.util.Base64.getUrlEncoder().encodeToString(target.toByteArray()).replace("=","%3D")
        val wrapper="https://www.bing.com/ck/a?u=a1$token"
        assertEquals(target,KeywordSources.organicPublisherDestination(wrapper,"Bing Web"))
        assertNull(KeywordSources.organicPublisherDestination(wrapper+"&%75=a1"+token,"Bing Web"))
        assertNull(KeywordSources.organicPublisherDestination(wrapper.replace("https://","https://user@"),"Bing Web"))
        assertNull(KeywordSources.organicPublisherDestination("$target#t=18","Bing Web"))
        val challenge=assertThrows(PublicWebFailure::class.java){
            KeywordSources.videoIndexPage("<form id='challenge-form'></form>","rare title",VideoSearchArea.GENERAL,1L)
        }
        assertEquals(PublicWebProblem.ACCESS,challenge.problem)
        val signIn=assertThrows(PublicWebFailure::class.java){
            KeywordSources.videoIndexPage("<form><input type='password'></form>","rare title",VideoSearchArea.GENERAL,1L)
        }
        assertEquals(PublicWebProblem.SIGN_IN,signIn.problem)
    }
}
