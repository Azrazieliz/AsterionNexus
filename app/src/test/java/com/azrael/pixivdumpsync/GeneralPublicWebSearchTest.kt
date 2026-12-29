package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusPublicWebAction
import org.junit.Assert.*
import org.junit.Test

class GeneralPublicWebSearchTest {
    @Test fun publicWebProblemsDiscloseOnlyStableReasons() {
        val secret = "private query and signed URL"
        assertEquals(PublicWebProblem.DNS,PublicWebProblem.from(
            java.io.IOException(secret, java.net.UnknownHostException(secret))))
        assertEquals(PublicWebProblem.TIMEOUT,PublicWebProblem.from(
            java.net.SocketTimeoutException(secret)))
        assertEquals(PublicWebProblem.SECURE_CONNECTION,PublicWebProblem.from(
            javax.net.ssl.SSLException(secret)))
        assertEquals(PublicWebProblem.UNAVAILABLE,PublicWebProblem.from(IllegalStateException(secret)))
        assertTrue(PublicWebProblem.entries.none{it.explanation.contains(secret)})
    }

    @Test fun markupFailureKeepsTheExactStageAndDoesNotTriggerAnotherPage() {
        val challenge=assertThrows(PublicWebFailure::class.java){
            KeywordSources.readGeneralWeb("public astronomy",1L){_,rss->
                assertFalse(rss); "<form id='challenge-form'></form>"
            }
        }
        assertEquals(PublicWebProblem.ACCESS,challenge.problem)
        val later=assertThrows(PublicWebFailure::class.java){
            KeywordSources.readGeneralWeb("public astronomy",31L){_,rss->
                assertFalse(rss); "<p>Not a results page</p>"
            }
        }
        assertEquals(PublicWebProblem.UNREADABLE_NEXT,later.problem)
    }

    @Test fun incompletePublicWebPageReplaysItsOwnOrdinalAndKeepsEarlierLinks(){
        val query="open source"
        val earlier="https://publisher.example/earlier"
        val seen="https://publisher.example/seen"
        val recovered="https://publisher.example/recovered"
        fun hit(url:String)="<li class='b_algo'><h2><a href='$url'>Public article</a></h2></li>"
        fun next(first:Long)="<a class='sb_pagN' href='?q=open+source&amp;first=$first'>Next</a>"
        val start=NexusPublicWebAction(query,7)
        val firstPage=KeywordSources.publicWebPage(hit(earlier)+next(31L),query,start.first)
        val before=start.merge(emptyList(),firstPage)
        val second=checkNotNull(start.after(firstPage))
        assertEquals(31L,second.first)
        assertFalse(second.retry)

        val partial=KeywordSources.publicWebPage(hit(seen)+next(41L)+next(51L),query,second.first)
        assertTrue(partial.incomplete)
        assertNull(partial.nextFirst)
        val kept=second.merge(before,partial)
        val retry=checkNotNull(second.after(partial))
        assertTrue(retry.retry)
        assertEquals(31L,retry.first)
        assertTrue(retry.matches(query,8,7))
        assertFalse(retry.matches("changed query",8,7))
        assertFalse(retry.matches(query,0,7))
        assertFalse(retry.matches(query,8,8))
        assertEquals(retry,retry.after(partial))
        assertEquals(listOf(earlier,seen),kept.map{it.web})

        val corrected=KeywordSources.publicWebPage(hit(seen)+hit(recovered)+next(42L),query,retry.first)
        assertEquals(listOf(earlier,seen,recovered),retry.merge(kept,corrected).map{it.web})
        val more=checkNotNull(retry.after(corrected))
        assertEquals(42L,more.first)
        assertFalse(more.retry)
        assertNull(more.after(KeywordSources.publicWebPage(hit(earlier),query,more.first)))
    }

    @Test fun typedPublicSearchPreservesDistinctPublisherDestinationsOnPageAndRetry(){
        val query="aurora field guides"
        val bare="https://publisher.example/guide"
        val www="https://www.publisher.example/guide"
        val slash="https://publisher.example/guide/"
        val ordered="$bare?language=en&view=atlas"
        val reordered="$bare?view=atlas&language=en"
        val notes="$bare#notes"
        val exact=listOf(bare,www,slash,ordered,reordered,notes)
        fun hit(url:String)="<li class='b_algo'><h2><a href='${url.replace("&","&amp;")}'>Aurora guide</a></h2></li>"
        fun next(first:Long)="<a class='sb_pagN' href='?q=aurora+field+guides&amp;first=$first'>Next</a>"
        fun fetch(action:NexusPublicWebAction,body:String)=KeywordSources.readGeneralWeb(action.query,action.first){address,rss->
            assertFalse(rss)
            assertEquals("https://www.bing.com/search?q=aurora+field+guides&adlt=strict&count=30&first=${action.first}",address)
            body
        }
        val start=NexusPublicWebAction(query,8)
        assertTrue(start.matches("  $query  ",8,8))
        val first=fetch(start,listOf(bare,www,slash,ordered,bare).joinToString("",transform=::hit)+next(11))
        val initial=start.merge(emptyList(),first)
        assertEquals(exact.take(4),initial.map{it.web})
        val more=checkNotNull(start.after(first))
        assertEquals(11L,more.first)
        val ambiguous=fetch(more,hit(reordered)+next(21)+next(23))
        val retry=checkNotNull(more.after(ambiguous))
        assertTrue(retry.retry)
        assertEquals(11L,retry.first)
        val updated=more.merge(initial,ambiguous)
        val corrected=retry.merge(updated,fetch(retry,hit(ordered)+hit(reordered)+hit(notes)))
        assertEquals(exact,corrected.map{it.web})
        assertTrue(corrected.all{it.kind=="public_web"&&KeywordSources.generalPublisherUrl(it.web.orEmpty())==it.web})
    }

    @Test fun firstPageFallbackIsRetryableButNeverInventsASecondPage(){
        val start=NexusPublicWebAction("open source",3)
        val rss=KeywordSources.GeneralWebPage(
            listOf(RankedHit("Example","https://publisher.example/","Public web index")),null,true)
        val retry=checkNotNull(start.after(rss))
        assertEquals(1L,retry.first)
        assertTrue(retry.retry)
        assertEquals(1,retry.merge(start.merge(emptyList(),rss),rss).size)
    }

    @Test fun videoCategoryCursorsFollowObservedPositionsNotRequestedPageSize(){
        fun page(link:String)=KeywordSources.videoIndexPage(
            "<a class='sb_pagN' href='$link'>Next</a>","small publisher",VideoSearchArea.GENERAL,1L)
        val short=page("?q=small+publisher+video&amp;first=11&amp;unused=opaque")
        val step=checkNotNull(short.step)
        assertEquals(SearchIndexStep(1L,11L),step)
        assertTrue(short.paged)
        val route=SearchRoutePage.observed("web",true,emptyList()).copy(index=step)
        assertTrue(SearchPageCoverage.hasMore(mapOf(0 to listOf(route)),0))
        val positions=SearchIndexCursor().after(listOf(route))
        val saved=SearchIndexCursor.decode(SearchIndexCursor.encode(positions))
        assertEquals(11L,SearchIndexCursor(saved).first("web",1))
        assertThrows(IllegalStateException::class.java){SearchIndexCursor(saved).first("other",1)}
        val received=mapOf("web" to SearchIndexStep(11L,21L))
        assertEquals(11L,SearchIndexCursor(saved,received).first("web",1))
        assertEquals(received,SearchIndexCursor(saved,received).after(emptyList()))
        assertThrows(IllegalStateException::class.java){
            SearchIndexCursor(mapOf("web" to SearchIndexStep(1L,31L)),received).first("web",1)
        }
        val end=SearchIndexCursor(mapOf("web" to SearchIndexStep(11L,null)))
        assertNull(end.first("web",2))
        assertNull(SearchIndexCursor(end.after(emptyList())).first("web",3))
        for(link in listOf("?q=small+publisher&first=11","?q=small+publisher+video&first=52",
            "https://other.invalid/search?q=small+publisher+video&first=11")){
            val blocked=checkNotNull(page(link).step)
            assertTrue(blocked.incomplete)
            assertThrows(IllegalStateException::class.java){SearchIndexCursor(mapOf("web" to blocked)).first("web",1)}
        }
    }

    @Test fun clippedOrPartialBodiesCannotBeSuccessfulSearchPages(){
        fun valid(status:Int=200,range:String?=null,length:String?=null,encoding:String?=null,bytes:Int=300)=
            DiscoveryPageBody.complete(status,range,length,encoding,bytes,300)
        assertTrue(valid())
        assertTrue(valid(length="300",encoding="identity"))
        assertTrue(valid(length="103",encoding="gzip"))
        assertFalse(valid(status=206))
        assertFalse(valid(range="bytes 0-299/600"))
        assertFalse(valid(length="600"))
        assertFalse(valid(length="300,600"))
        assertFalse(valid(bytes=0))
        assertFalse(valid(bytes=301,encoding="gzip"))
    }

    @Test fun publicRestartRowsKeepResolverInputsButNotTemporarySelectionOrPosterSecrets(){
        val selected="https://public.example/item?id=9&id=3"
        val page="https://public.example/books/"
        val temporary="https://public.example/image?s%69g=temporary"
        val row=AsterionSearchHub.Found("Sample",selected,"Books",temporary,"selected.epub",
            "poster "+temporary,"epub",page,sources=listOf("Books",temporary))
        val saved=checkNotNull(AsterionSearchHub.retainedResult(row,4))
        assertEquals(selected,saved.url)
        assertEquals(page,saved.referer)
        assertEquals(row.filename,saved.filename)
        assertEquals("",saved.thumbnail)
        assertEquals("",saved.detail)
        assertEquals(listOf("Books"),saved.sources)
        assertNull(AsterionSearchHub.retainedResult(row.copy(url=temporary),4))
        assertNull(AsterionSearchHub.retainedResult(row.copy(referer=temporary),4))
        assertNull(AsterionSearchHub.retainedResult(row.copy(url=page+"?continue=%253Ftoken%253Dtemp"),4))
        assertNull(AsterionSearchHub.retainedResult(row.copy(url=page+"#selected"),4))
    }

    @Test fun onlyReusableExactMagnetRoutesCanBecomePublicWatchItems(){
        val magnet="magnet:?xt=urn:btih:"+"a".repeat(40)+"&dn=Example&tr=udp%3A%2F%2Ftracker.example%3A80%2Fannounce"
        val row=AsterionSearchHub.Found("Sample",magnet,"Games",kind="torrent")
        assertEquals(magnet,AsterionSearchHub.retainedResult(row,3)?.url)
        assertNull(AsterionSearchHub.retainedResult(row,0))
        for(extra in listOf("&token=private","&tr=https%3A%2F%2Fx.example%2Fpass%2Fannounce",
            "&tr=udp%3A%2F%2Fx.example%2Fannounce%3Fsig%3Dprivate","&xt=urn:btih:"+"b".repeat(40))){
            assertNull(AsterionSearchHub.retainedResult(row.copy(url=magnet+extra),3))
        }
    }

    @Test fun captionsAndEscapedPrivateLocatorsAreNotPublicSearchesOrSavedDrafts(){
        for(query in listOf("Read https://example.com/a","Read https%3a%2f%2fexample.com",
            "caption magnet:?xt=urn:btih:example","example.org/file?x-goog-signature=private",
            "from share ?access_token%3Dprivate","link %253Fsig%253Dprivate","name session_id=private",
            "link %25253Fsig%25253Dprivate","link %2525253Fsig%2525253Dprivate","line %25250aend")){
            assertFalse(AsterionSearchHub.publicDraft(query))
            assertFalse(AsterionSearchHub.watchable(query))
            assertThrows(IllegalArgumentException::class.java){KeywordSources.generalWebIndexUrl(query,0)}
        }
        assertTrue(AsterionSearchHub.watchable("site:example.org astronomy 100%"))
        assertTrue(AsterionSearchHub.watchable("雨 100% %E9%9B%A8"))
        assertTrue(AsterionSearchHub.watchable("雨 %252525 %25E9%259B%25A8"))
        assertTrue(AsterionSearchHub.publicDraft("雨"))
    }

    @Test fun followsTheActualOrganicOrdinalWithoutReplayingOpaqueParameters(){
        val query="open source"
        fun page(link:String)=KeywordSources.publicWebPage(
            "<a class='sb_pagN' href='$link'>Next</a>",query,1L)
        assertEquals(11L,page("?q=open+source&amp;first=11&amp;other=opaque").nextFirst)
        for(link in listOf("?q=open+source&first=1","?q=other&first=11","?q=open+source&first=11&first=31",
            "https://other.invalid/search?q=open+source&first=11","/other?q=open+source&first=11")){
            val result=page(link)
            assertNull(result.nextFirst)
            assertTrue(result.incomplete)
        }
        val gap=KeywordSources.publicWebPage(
            "<div class='b_pag'><a href='?q=open+source&first=21'>3</a></div>",query,1L)
        assertTrue(gap.incomplete)
        assertNull(gap.nextFirst)
        assertTrue(KeywordSources.generalWebIndexUrl(query,100).endsWith("first=3001"))
    }

    @Test fun organicCardsDoNotMergeDifferentOrderedSelections(){
        val first="https://publisher.example/show?id=a&id=b"
        val second="https://publisher.example/show?id=b&id=a"
        val page=KeywordSources.publicWebPage(listOf(first,second,first).joinToString(""){
            "<li class=b_algo><h2><a href='$it'>Alphabet</a></h2></li>"
        },"Alphabet",1L)
        assertEquals(listOf(first,second),page.hits.map{it.url})
    }

    @Test fun explicitPublicWebFindsAOneCharacterJapaneseTitleWithoutEnrollingAWatch(){
        val query="猫"
        val first="https://publisher.example/journal/cats"
        val second="https://publisher.example/journal/catalogue"
        val requested=mutableListOf<String>()
        fun page(ordinal:Long,publisher:String,next:Boolean)=
            KeywordSources.readGeneralWeb(query,ordinal){url,rss->
                assertFalse(rss)
                requested+=url
                "<li class=b_algo><h2><a href='$publisher'>猫</a></h2></li>"+
                    if(next) "<a class=sb_pagN href='?q=%E7%8C%AB&amp;first=11'>Next</a>" else ""
            }
        val start=NexusPublicWebAction(query,1)
        val initial=page(start.first,first,true)
        val more=checkNotNull(start.after(initial))
        val final=page(more.first,second,false)
        assertEquals(listOf(1L,11L).map{
            "https://www.bing.com/search?q=%E7%8C%AB&adlt=strict&count=30&first=$it"
        },requested)
        assertEquals(listOf(first,second),more.merge(start.merge(emptyList(),initial),final).map{it.web})
        assertNull(more.after(final))
        assertFalse(AsterionSearchHub.watchable(query))
        for(invalid in listOf(" ","?","猫 https://example.com/private","猫 %253Fsig%253Dx")){
            assertThrows(IllegalArgumentException::class.java){
                KeywordSources.generalWebIndexUrl(invalid,0)
            }
        }
    }

    @Test fun noVideoOrRegisteredProviderFilter(){
        val url=KeywordSources.generalWebIndexUrl("open source astronomy",2)
        assertTrue(url.contains("q=open+source+astronomy&"))
        assertTrue(url.contains("first=61"))
        assertFalse(url.contains("video"))
        assertFalse(url.contains("site%3A"))
    }
    @Test fun literalUntrustedLinksAreRejectedBeforeNormalization(){
        for(url in listOf("https://secret@example.com/","https://127.0.0.1/private",
            "https://[::1]/private","https://www.localhost./","https://host.local./",
            "https://host.internal/","https://device.home.arpa/","http://example.com/")){
            assertNull(url,KeywordSources.generalPublisherUrl(url))
        }
        assertEquals("https://www.nasa.gov/",KeywordSources.generalPublisherUrl("https://www.nasa.gov/"))
        // A retired dedicated publisher entry is not a public-index URL
        // prohibition. Generic results alone do not enable its old worker.
        val retired="https://spankbang.com/abc/video/example"
        assertFalse(KeywordSources.eligibleDiscoveryUrl(retired))
        assertEquals(retired,KeywordSources.generalPublisherUrl(retired))
    }
    @Test fun firstOrganicResultMayHaveThePublisherLinkWrappingItsHeading(){
        val selected="https://www.publisher.example/guide/?edition=1&edition=2#observations"
        val second="https://publisher.example/second"
        var calls=0
        val result=KeywordSources.readGeneralWeb("public astronomy",1L){_,rss->
            calls++
            assertFalse(rss)
            """<main id="b_results">
              <article class="b_algo">
                <a href="https://actions.example/feedback">Feedback</a>
                <a href="${selected.replace("&","&amp;")}"><span>Publisher</span><h2>Astronomy atlas</h2></a>
                <a href="https://actions.example/help">Help</a>
              </article>
              <article class="b_algo"><h2><a href="$second">Second result</a></h2></article>
              <aside class="b_sponsored"><article class="b_algo">
                <a href="https://sponsor.example/offer"><h2>Sponsored</h2></a>
              </article></aside>
              <article class="b_algo">
                <a href="https://ambiguous.example/first"><h2>First option</h2></a>
                <h2><a href="https://ambiguous.example/second">Other option</a></h2>
              </article>
              <article class="b_algo"><h2>Unlinked heading</h2>
                <a href="https://actions.example/navigation">Navigation</a>
              </article>
              <article class="b_algo">
                <a href="https://owner@publisher.example/private"><h2>Credential address</h2></a>
              </article>
            </main>""".trimIndent()
        }
        assertEquals(1,calls)
        assertEquals(listOf(selected,second),result.hits.map{it.url})
        assertEquals(listOf("Astronomy atlas","Second result"),result.hits.map{it.title})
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

    @Test fun percentEscapedCanonicalLinksAndOtherOrganicCardsRemainSearchable(){
        val ordinary="https://publisher.example/journals"
        val token=java.util.Base64.getUrlEncoder().encodeToString(ordinary.toByteArray(Charsets.UTF_8))
            .replace("=","%3D")
        assertTrue(token.contains("%3D"))
        val href="https://www.bing.com/ck/a?u=a1"+token
        val html="""
            <main id="b_results">
              <article class="b_algo"><h2><a href="$href">AI</a></h2></article>
              <article class="b_algo b_ad"><h2><a href="https://ad.example/">Sponsored</a></h2></article>
              <article class="generic"><h2><a href="https://footer.example/">Unrelated</a></h2></article>
            </main>
            <form hidden><input type="password"></form>
        """.trimIndent()
        val result=KeywordSources.readGeneralWeb("AI",1L){address,rss->
            assertFalse(rss)
            assertEquals(KeywordSources.generalWebIndexUrl("AI",0),address)
            html
        }
        assertEquals(listOf(ordinary),result.hits.map{it.url})
        assertEquals("AI",result.hits.single().title)
        assertFalse(result.noMatch)
        assertNull(KeywordSources.generalPublisherUrl(href+"&%75=a1"+token))
        assertNull(KeywordSources.generalPublisherUrl(href.replace("%3D","%253D")))
        assertNull(KeywordSources.generalPublisherUrl(href+"#wrapper"))
    }

    @Test fun explicitNoMatchesDoesNotRetryButUnknownFirstPageCanUseSameIndexRss(){
        var calls=0
        val absent=KeywordSources.readGeneralWeb("unmatched neutral query",1L){_,rss->
            calls++
            assertFalse(rss)
            """<ol id="b_results"><li class="b_no">No results found</li></ol>"""
        }
        assertEquals(1,calls)
        assertTrue(absent.noMatch)
        assertTrue(absent.hits.isEmpty())
        assertFalse(absent.incomplete)

        val requested=mutableListOf<Pair<String,Boolean>>()
        val query="public astronomy"
        val recovered=KeywordSources.readGeneralWeb(query,1L){url,rss->
            requested+=url to rss
            if(!rss) "<html><body><main id='b_results'></main></body></html>"
            else """
              <rss version="2.0"><channel><title>Results</title>
               <item><title>Astronomy paper</title><link>https://publisher.example/article</link></item>
              </channel></rss>
            """.trimIndent()
        }
        val html=KeywordSources.generalWebIndexUrl(query,0)
        assertEquals(listOf(html to false,(html+"&format=rss") to true),requested)
        assertEquals(listOf("https://publisher.example/article"),recovered.hits.map{it.url})
        assertFalse(recovered.noMatch)
        assertTrue(recovered.incomplete)
        assertNull(recovered.nextFirst)
    }

    @Test fun accessChecksTransportFailuresAndUnknownLaterPagesNeverFallBack(){
        for(blocked in listOf(
            """<ol id="b_results"><li class="b_no">No results</li></ol><form id="b_captcha"></form>""",
            """<form action="/account/signin"><input type="password"></form>"""
        )){
            var calls=0
            assertThrows(IllegalStateException::class.java){
                KeywordSources.readGeneralWeb("public astronomy",1L){_,rss->
                    calls++
                    assertFalse(rss)
                    blocked
                }
            }
            assertEquals(1,calls)
        }
        var failed=0
        assertThrows(java.io.IOException::class.java){
            KeywordSources.readGeneralWeb("public astronomy",1L){_,rss->
                failed++
                assertFalse(rss)
                throw java.io.IOException("HTTP 403")
            }
        }
        assertEquals(1,failed)
        val requests=mutableListOf<String>()
        assertThrows(IllegalStateException::class.java){
            KeywordSources.readGeneralWeb("public astronomy",41L){url,rss->
                assertFalse(rss)
                requests+=url
                "<main id='b_results'></main>"
            }
        }
        assertEquals(1,requests.size)
        assertTrue(requests.single().endsWith("first=41"))
    }
}
