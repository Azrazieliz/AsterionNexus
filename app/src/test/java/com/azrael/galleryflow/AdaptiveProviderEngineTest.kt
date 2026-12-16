package com.azrael.galleryflow

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class AdaptiveProviderEngineTest {
    private val root = "https://gallery.example/"
    private val first = "${root}shoots/first"
    private val second = "${root}shoots/second"
    private val next = "${root}?page=2"
    private val evidence = Publisher()
    private val engine = AdaptiveProviderEngine(evidence) { AdaptiveProviderUrl.sameProvider(root, it) }

    @Test fun adaptiveRegistrationPreservesPublicQueryIdentityButNotTemporaryAccess(){
        val stable=first+"?asset=1&asset=2"
        val signed=second+"?X-Amz-Signature=private"
        val source=AdaptiveCatalog("Catalog",AdaptiveRecipe("main a","article img",MediaKind.IMAGE),
            listOf(AdaptiveCard(stable,"First",signed),AdaptiveCard(signed,"Second")),
            root+"?after=abc",2,verifiedRoutes=setOf(stable,signed))
        val kept=AdaptiveGalleryAdapter.retainedCatalog(source)
        assertEquals(listOf(AdaptiveCard(stable,"First")),kept.entries)
        assertEquals(setOf(stable),kept.verifiedRoutes)
        assertEquals(setOf(stable),kept.routes.keys)
        assertTrue(kept.continuationBlocked)
        assertNull(kept.next)
        assertThrows(AdapterException::class.java){
            AdaptiveGalleryAdapter.retainedCatalog(source.copy(verifiedRoutes=setOf(signed)))
        }
        val clean=source.copy(entries=source.entries.take(1),verifiedRoutes=setOf(stable))
        assertEquals(root+"?after=abc",AdaptiveGalleryAdapter.retainedCatalog(clean).next)
        assertNull(AdaptiveGalleryAdapter.retainedCatalog(clean.copy(next=root+"?%74oken=private")).next)
    }

    @Test fun indexingNeverProbesAFragmentDefaultOrATemporaryRoute(){
        evidence.layout("grid","shots","/originals")
        val listing=evidence.pages.getValue(root)
        val selected=first+"#panel"
        evidence.pages[root]=listing.replace(first,selected)
        val result=AdaptiveGalleryAdapter.retainedCatalog(engine.catalog(root,emptyList()))
        assertEquals(listOf(second),result.entries.map{it.url})
        assertTrue(result.continuationBlocked)
        assertNull(result.next)
        assertFalse(first in evidence.requests||selected in evidence.requests)
        evidence.requests.clear()
        evidence.pages[root]=listing.replace(first,selected).replace(second,second+"?%74oken=temporary")
        val error=assertThrows(AdapterException::class.java){engine.catalog(root,emptyList())}
        assertEquals(AdaptiveGalleryAdapter.PRIVATE_SELECTION,error.message)
        assertEquals(listOf(root),evidence.requests)
    }

    @Test fun aSelectedFeedIsNotAnotherPathSiblingHostOrReorderedRepeatedKey(){
        val feed="https://photos.owner.example/list?category=cat&category=dog"
        val other=feed.replace("category=cat&category=dog","category=dog&category=cat")
        assertTrue(AdaptiveProviderEngine.paginationSibling(feed,feed+"&after=next"))
        assertFalse(AdaptiveProviderEngine.paginationSibling(feed,other+"&after=next"))
        assertFalse(AdaptiveProviderEngine.paginationSibling(feed,feed.replace("photos.","books.")+"&after=next"))
        assertFalse(AdaptiveProviderEngine.sameCursor(feed,other))
        val moved=object:AdaptiveEvidence by evidence{
            override fun page(address:String)=Jsoup.parse("<main><img data-full='/other.jpg'></main>",other)
        }
        assertThrows(AdapterException::class.java){AdaptiveProviderEngine(moved){true}.catalog(feed,emptyList())}
        assertTrue(evidence.probed.isEmpty())
    }

    @Test fun onePublisherCannotSubstituteASiblingOrReorderSignedSelections(){
        val chosen=first+"?asset=1&asset=2"
        assertTrue(AdaptiveProviderUrl.sameSelection(first,first+"/"))
        assertTrue(AdaptiveProviderUrl.sameSelection(chosen,chosen))
        for(other in listOf(second,chosen+"#autoplay",first+"?asset=2&asset=1",first+"?asset=1",
            first.replace("https:","http:"),first.replace("gallery.","other.")))
            assertFalse(AdaptiveProviderUrl.sameSelection(chosen,other))
        val wrong=object:AdaptiveEvidence by evidence{
            override fun page(address:String)=Jsoup.parse("<main><img data-full='/not-selected.jpg'></main>",second)
        }
        assertThrows(AdapterException::class.java){
            AdaptiveProviderEngine(wrong){true}.album(root,chosen,emptyList())
        }
        assertTrue(evidence.probed.isEmpty())
        val changedDuringRender=object:AdaptiveEvidence by evidence{
            override fun page(address:String)=Jsoup.parse("<main></main>",address)
            override fun rendered(address:String)=wrong.page(address)
        }
        assertThrows(AdapterException::class.java){
            AdaptiveProviderEngine(changedDuringRender){true}.album(root,chosen,emptyList())
        }
        assertTrue(evidence.probed.isEmpty())
    }

    @Test fun learnsRepairsAndReusesPreviousVerifiedProcedure() {
        evidence.layout("grid", "shots", "/originals")
        val initial = engine.catalog(root, emptyList())
        assertEquals(listOf(first, second), initial.entries.map { it.url })
        assertEquals(next, initial.next)
        assertEquals(2, initial.samples)
        assertEquals("main#grid a[href]", initial.recipe.listingSelector)
        assertEquals("section#shots img", initial.recipe.originalSelector)
        assertEquals(listOf("${root}originals/first.jpg"),
            engine.album(root, first, listOf(initial.recipe)).originals.map { it.candidate.url })

        evidence.layout("tiles", "photos", "/published")
        val repaired = engine.catalog(root, listOf(initial.recipe))
        assertNotEquals(initial.recipe, repaired.recipe)
        assertEquals("main#tiles a[href]", repaired.recipe.listingSelector)
        assertEquals("section#photos img", repaired.recipe.originalSelector)
        assertEquals("${root}published/first.jpg",
            engine.album(root, first, listOf(repaired.recipe, initial.recipe)).originals.single().candidate.url)

        evidence.layout("grid", "shots", "/originals")
        val rolledBack = engine.catalog(root, listOf(repaired.recipe, initial.recipe))
        assertEquals(initial.recipe, rolledBack.recipe)
    }

    @Test fun mixedVerifiedDetailLayoutsRemainInOneSelectedModule(){
        evidence.layout("grid","shots","/originals")
        evidence.pages[second]="""<main><article id="new"><a rel="original" href="/published/second.jpg">Original</a></article></main>"""
        val scoped=AdaptiveProviderEngine(evidence,"ARTWORK"){AdaptiveProviderUrl.sameProvider(root,it)}
        val result=scoped.catalog(root,emptyList())
        assertEquals(listOf(first,second),result.entries.map{it.url})
        assertEquals(2,result.samples)
        assertNotEquals(result.routes.getValue(first).originalSelector,result.routes.getValue(second).originalSelector)
        for(card in result.entries){
            val resolved=scoped.album(root,card.url,result.routes.values.toList(),allowRepair=false)
            assertEquals(1,resolved.originals.size)
        }
    }

    @Test fun mixedLargeCatalogueRetainsUnknownRoutesAndResolvesExactSelectedFamily(){
        val urls=(0 until 12).map{"${root}records/$it"}
        evidence.pages[root]="<main><ul id=records>"+urls.mapIndexed{i,url->
            "<li><a href='$url'>Record $i</a></li>"
        }.joinToString("")+"</ul></main>"
        evidence.pages[urls[0]]="<main><img data-full='/original/0.jpg'></main>"
        evidence.pages[urls[6]]="<main><a download='edition.pdf' href='/file/6.pdf'>Original</a></main>"
        evidence.pages[urls[11]]="<main><img data-full='/original/11.jpg'></main>"
        evidence.pages[urls[4]]="<main><a download='edition.pdf' href='/file/4.pdf'>Original</a></main>"
        val scoped=AdaptiveProviderEngine(evidence,"COMICS"){AdaptiveProviderUrl.sameProvider(root,it)}
        val result=scoped.catalog(root,emptyList())
        assertEquals(urls,result.entries.map{it.url})
        assertEquals(setOf(urls[0],urls[6],urls[11]),result.verifiedRoutes)
        assertFalse(urls[4] in result.verifiedRoutes)
        val selection=scoped.album(root,urls[4],listOf(result.routes.getValue(urls[0])))
        assertEquals(MediaKind.FILE,selection.recipe.kind)
        assertEquals("COMICS",selection.recipe.fileArea)
        assertEquals("${root}file/4.pdf",selection.originals.single().candidate.url)
    }

    @Test fun queryOnlyContinuationKeepsSelectedPathAndOpaqueCursor(){
        evidence.layout("grid","shots","/originals")
        val feed="${root}feeds/one?category=15"
        evidence.pages[feed]=evidence.pages.getValue(root).replace(
            """rel="next" href="?page=2" """.trim(),"""rel="nofollow NEXT" href="?category=15&amp;after=A%2Fb%3D" """.trim())
        val result=engine.catalog(feed,emptyList())
        assertEquals("$feed&after=A%2Fb%3D",result.next)
        assertFalse(result.continuationBlocked)
        assertFalse(evidence.requests.any{it.contains("after=")})
    }

    @Test fun unsupportedContinuationDoesNotMeanExhaustion(){
        evidence.layout("grid","shots","/originals")
        val listing=evidence.pages.getValue(root)
        for(link in listOf("?opaque=abc","?after=abc&category=other","?after=","?page=2&page=4",
                "https://other.invalid/?after=abc","#/page2","javascript:nextPage()")){
            evidence.pages[root]=listing.replace("?page=2",link)
            val page=engine.catalog(root,emptyList())
            assertEquals(2,page.entries.size)
            assertTrue(page.continuationBlocked)
            assertNull(page.next)
        }
        evidence.pages[root]=listing.replace("""<a rel="next" href="?page=2">More</a>""","")
        val last=engine.catalog(root,emptyList())
        assertFalse(last.continuationBlocked)
        assertNull(last.next)
    }

    @Test fun numberedPagesRequireExactSuccessorAndDoNotSkipGaps(){
        evidence.layout("grid","shots","/originals")
        val listing=evidence.pages.getValue(root).replace("""<a rel="next" href="?page=2">More</a>""",
            """<nav class=pagination><a href="?page=2">2</a><a href="?page=3">3</a></nav>""")
        evidence.pages[root]=listing
        assertEquals(next,engine.catalog(root,emptyList()).next)
        evidence.pages[root]=listing.replace("""<a href="?page=2">2</a>""","")
        assertTrue(engine.catalog(root,emptyList()).continuationBlocked)
    }

    @Test fun nextPageControlsMustDescribeOneExactCursor(){
        fun parse(fragment:String)=AdaptiveProviderEngine.continuation(
            Jsoup.parse(fragment,root),true,{AdaptiveProviderUrl.sameProvider(root,it)})
        assertEquals(root+"?after=abc%2Fdef",
            parse("<button data-next-page='?after=abc%2Fdef'>More</button>").address)
        assertEquals(next,parse("<a href='#' data-next-url='?page=2' data-next-page='2'>Next</a>").address)
        assertTrue(parse("<button data-next-page='2'>More</button>").blocked)
        assertTrue(parse("<a href='?page=2' data-next-url='?page=3'>Next</a>").blocked)
        assertTrue(parse("<a href='?page=2' data-next-page='3'>Next</a>").blocked)
        assertTrue(parse("<button data-next-page='https://other.example/?page=2'>More</button>").blocked)
    }

    @Test fun iconPagersKeepTheExactSelectedFeedOrStayIncomplete(){
        val feed=root+"works?tag=a&tag=b"
        fun parse(fragment:String)=AdaptiveProviderEngine.continuation(
            Jsoup.parse(fragment,feed),true,{AdaptiveProviderUrl.sameProvider(feed,it)})
        val href="?tag=a&amp;tag=b&amp;after=NE%2FX"
        for(markup in listOf(
            "<ul class=pagination><li class=next><a href='$href'><i></i></a></li></ul>",
            "<a href='$href' title='Next page'>›</a>",
            "<div data-pagination><a href='$href' aria-label='다음 페이지'></a></div>",
            "<nav class=wp-block-query-pagination><a class=wp-block-query-pagination-next href='$href'>→</a></nav>",
            "<a href='$href'>下一頁 »</a>",
            "<a href='$href' title='次のページへ'><svg></svg></a>",
            "<nav class=pagination><div class=pagination-next><a href='$href'></a></div></nav>")){
            assertEquals(markup,feed+"&after=NE%2FX",parse(markup).address)
        }
        for(markup in listOf(
            "<nav class=pager><span role=button title='Next page'>›</span></nav>",
            "<nav class=pager><span role=button href='$href' aria-label='Next'>›</span></nav>",
            "<div data-pagination><button title='Suivant'>›</button></div>",
            "<div class=pagination><span class=next><a href='?tag=b&amp;tag=a&amp;page=2'>→</a></span></div>")){
            assertTrue(markup,parse(markup).blocked)
        }
        val ignored=parse("<div class=carousel><a href='$href' title='Next'>›</a></div>"+
            "<div class=next><a href='$href'>Other work</a></div>"+
            "<a href='/articles/next' title='Next'>Selected publication</a>")
        assertNull(ignored.address)
        assertFalse(ignored.blocked)
    }

    @Test fun aWordPressPagerStaysInItsQueryLoopAndCannotMixOrdinals(){
        fun parse(markup:String,here:String=root)=AdaptiveProviderEngine.continuation(
            Jsoup.parse(markup,here),true,{AdaptiveProviderUrl.sameProvider(here,it)})
        val here=root+"?query-19-page=2"
        val pager="<div class=wp-pagenavi><span class=current>2</span>"+
            "<a class=page href='?query-19-page=3'>3</a></div>"
        assertEquals(root+"?query-19-page=3",parse(pager,here).address)
        assertTrue(parse(pager.replace("query-19","query-33"),here).blocked)
        for(href in listOf("?page=2&amp;p=9","?query-19-page=2&amp;page=3","/page/2/?page=7",
                "?page=9223372036854775808")){
            assertTrue(href,parse("<a title='Next page' href='$href'>›</a>").blocked)
        }
    }

    @Test fun ordinaryNextLinksAndLoadMoreMarkersMustNotTruncateAnIndex(){
        evidence.layout("grid","shots","/originals")
        val listing=evidence.pages.getValue(root)
        fun page(html:String):AdaptiveCatalog{
            evidence.pages[root]=listing.replace("""<a rel="next" href="?page=2">More</a>""",html)
            return engine.catalog(root,emptyList())
        }
        assertEquals(next,page("<a href='?page=2'><span>Next</span></a>").next)
        assertEquals(root+"?after=x",page("<a href='?after=x'>Page suivante</a>").next)
        for(incomplete in listOf("<button>Load more</button>","<div data-has-more='true'></div>",
            "<button data-next-cursor='opaque'>More</button>","<div class='load-more-pages'></div>")){
            val result=page(incomplete)
            assertEquals(2,result.entries.size)
            assertTrue(result.continuationBlocked)
            assertNull(result.next)
        }
        assertEquals(next,page("<section data-has-more=1><a href='?page=2'>Next page</a></section>").next)
        val end=page("<div data-has-more=false></div><button disabled>Load more</button>"+
            "<li class=disabled><a href='#'>Next</a></li><aside><button>Next</button></aside>")
        assertFalse(end.continuationBlocked)
        assertNull(end.next)
    }

    @Test fun incompleteInteractiveAlbumCannotSaveTheVisiblePrefix(){
        evidence.layout("grid","shots","/originals")
        val recipe=engine.catalog(root,emptyList()).recipe
        evidence.pages[first]=evidence.pages.getValue(first)+"<button>Load more</button>"
        assertThrows(AdapterException::class.java){ engine.album(root,first,listOf(recipe)) }
    }

    @Test fun browserRecoveryCannotEraseACountOrReplaceThePublishersCursor(){
        val photo="<main><img data-full='/one.jpg'></main>"
        val nextLink="<a href='?page=2' rel=next>Next</a>"
        for(initial in listOf("<h1>First | 2 photos</h1>",
            "<meta name=description content='2 photos'>",
            "<span role=button>Load more</span>","<a>Page suivante</a>",
            "<div data-next='unresolved'></div>",nextLink)){
            evidence.pages[first]=initial
            evidence.renderedPages[first]=photo
            assertThrows(AdapterException::class.java){engine.album(first,first,emptyList())}
        }
        evidence.pages[first]=nextLink
        evidence.renderedPages[first]=photo+"<a href='?after=different' rel=next>Next</a>"
        evidence.pages["$first?after=different"]="<main><img data-full='/wrong.jpg'></main>"
        assertThrows(AdapterException::class.java){engine.album(first,first,emptyList())}
        assertFalse("$first?after=different" in evidence.requests)
        evidence.renderedPages[first]=photo+nextLink
        evidence.pages["$first?page=2"]="<main><img data-full='/two.jpg'></main>"
        assertEquals(listOf(root+"one.jpg",root+"two.jpg"),
            engine.album(first,first,emptyList()).originals.map{it.candidate.url})
    }

    @Test fun numberedSuccessorCannotContradictTheNextControl(){
        fun parse(fragment:String)=AdaptiveProviderEngine.continuation(
            Jsoup.parse("<a href='?page=2' rel=next>Next</a><nav class=pager>$fragment</nav>",root),
            true,{AdaptiveProviderUrl.sameProvider(root,it)})
        assertTrue(parse("<a href='?page=3'>2</a>").blocked)
        assertTrue(parse("<span class=current>1</span><span class=current>2</span>").blocked)
        assertEquals(next,parse("<a href='?page=2'>2</a><a href='?page=3'>3</a>").address)
    }

    @Test fun exactProbeReuseIsLimitedToOneSelectionAndRechecksStops(){
        var running=true
        val once=AdaptiveProbePass(evidence){running}
        val selection=AdaptiveCandidate(root+"original.png?sig=one",first,MediaKind.IMAGE)
        assertNotNull(once.verify(selection))
        assertNotNull(once.verify(selection))
        assertEquals(1,evidence.probed.size)
        assertNotNull(once.verify(selection.copy(page=second)))
        assertNotNull(once.verify(selection.copy(advertisedWidth=1900)))
        assertNotNull(once.verify(selection.copy(url=root+"original.png?sig=two")))
        assertEquals(4,evidence.probed.size)
        running=false
        assertThrows(SyncCancelledException::class.java){once.verify(selection)}
        evidence.invalid+=selection.url
        val fresh=AdaptiveProbePass(evidence){true}
        assertNull(fresh.verify(selection))
        evidence.invalid.clear()
        assertNotNull(fresh.verify(selection))
        assertEquals(6,evidence.probed.size)
    }

    @Test fun optionalBudgetCannotPromoteANewRecipeOrDiscardACompleteSelection(){
        evidence.layout("grid","shots","/originals")
        val learned=engine.catalog(root,emptyList())
        evidence.pages[second]="""<main><article id="new"><a rel="original" href="/published/second.jpg">Original</a></article></main>"""
        val limited=object:AdaptiveEvidence by evidence{
            override fun page(address:String)=if(address==root)throw AdaptiveInspectionLimit() else evidence.page(address)
        }
        val bounded=AdaptiveProviderEngine(limited){AdaptiveProviderUrl.sameProvider(root,it)}
        val selected=bounded.album(root,second,listOf(learned.recipe))
        assertEquals(root+"published/second.jpg",selected.originals.single().candidate.url)
        assertFalse(selected.promoteRecipe)
        assertThrows(AdaptiveInspectionLimit::class.java){bounded.catalog(root,emptyList())}
    }

    @Test fun unsupportedAlbumCursorCannotPublishPartialSelection(){
        evidence.layout("grid","shots","/originals")
        val recipe=engine.catalog(root,emptyList()).recipe
        evidence.pages[first]=evidence.pages.getValue(first)+"<a rel=next href='?unhandled=42'>More</a>"
        assertThrows(AdapterException::class.java){engine.album(root,first,listOf(recipe))}
    }

    @Test fun expensiveEightEntryCatalogueRetainsAllCardsWithoutCertifyingUnprobedAlbums(){
        val urls=(0 until 8).map{"${root}album/$it"}
        evidence.pages[root]="<main><ul id=records>"+urls.mapIndexed{i,url->
            "<li><a href='$url'>Record $i</a></li>"
        }.joinToString("")+"</ul></main>"
        for((i,url) in urls.withIndex()){
            evidence.pages[url]="<main><section id=shots>"+(1..30).joinToString(""){
                "<img data-full='/originals/$i/$it.jpg'>"
            }+"</section></main>"
        }
        val catalog=engine.catalog(root,emptyList())
        assertEquals(urls,catalog.entries.map{it.url})
        assertEquals(setOf(urls[0],urls[4],urls[7]),catalog.verifiedRoutes)
        assertTrue(evidence.probed.size+evidence.requests.size<=AdaptiveProviderTransport.MAX_REQUESTS)
        assertTrue(evidence.probed.contains("${root}originals/7/30.jpg"))
        assertEquals(30,engine.album(root,urls[3],listOf(catalog.recipe)).originals.size)
    }

    @Test fun competingContinuationCursorsCannotBeCommittedAsOne(){
        evidence.layout("grid","shots","/originals")
        evidence.pages[root]=evidence.pages.getValue(root).replace("</main>",
            "<a rel='next' href='?page=3'>Conflicting next</a></main>")
        assertThrows(AdapterException::class.java){engine.catalog(root,emptyList())}
    }

    @Test fun exactSelectedAlbumRepairDoesNotOverwriteUncorroboratedProviderProcedure(){
        evidence.layout("grid","shots","/originals")
        val initial=engine.catalog(root,emptyList())
        evidence.pages[second]="""<main><article id="new"><a rel="original" href="/published/second.jpg">Original</a></article></main>"""
        val selected=engine.album(root,second,listOf(initial.recipe))
        assertEquals("${root}published/second.jpg",selected.originals.single().candidate.url)
        assertFalse(selected.promoteRecipe)
        assertNotEquals(initial.recipe.originalSelector,selected.recipe.originalSelector)
        assertEquals("${root}originals/first.jpg",
            engine.album(root,first,listOf(initial.recipe),allowRepair=false).originals.single().candidate.url)
    }

    @Test fun selectedCompleteAlbumDoesNotDependOnUnrelatedUnavailableListing(){
        evidence.layout("grid","shots","/originals")
        val initial=engine.catalog(root,emptyList())
        evidence.pages[second]="""<main><article id="new"><a rel="original" href="/published/second.jpg">Original</a></article></main>"""
        evidence.errors[root]=403
        val selected=engine.album(root,second,listOf(initial.recipe))
        assertEquals("${root}published/second.jpg",selected.originals.single().candidate.url)
        assertFalse(selected.promoteRecipe)
        // Denial of the selected page itself must still propagate.
        evidence.errors[second]=403
        assertThrows(HttpStatusException::class.java){engine.album(root,second,listOf(initial.recipe))}
    }

    @Test fun cataloguePreservesRealPreviewWithoutPromotingItToOriginal() {
        evidence.layout("grid", "shots", "/originals")
        evidence.pages[root] = """
            <main id=grid>
            <a href="$first"><img data-src="/covers/first.jpg" src="data:image/gif;base64,AA">First</a>
            <a href="$second"><img src="http://127.0.0.1/preview.jpg">Second</a>
            </main>
        """
        val result=engine.catalog(root,emptyList())
        assertEquals("${root}covers/first.jpg",result.entries.single{it.url==first}.preview)
        assertNull(result.entries.single{it.url==second}.preview)
        assertFalse(evidence.probed.any{it.contains("/covers/")||it.contains("127.0.0.1")})
        assertEquals("${root}originals/first.jpg",
            engine.album(root,first,listOf(result.recipe)).originals.single().candidate.url)
    }

    @Test fun albumPaginationRetainsItsIdentityAndRequiresDeclaredCount() {
        evidence.layout("grid", "shots", "/originals")
        val recipe = engine.catalog(root, emptyList()).recipe
        evidence.pages[first] = """
            <main><h1>First | 2 photos</h1><section id=shots>
            <img data-full="/originals/first.jpg">
            </section><a rel=next href="?page=2">More photos</a></main>
        """
        evidence.pages["$first?page=2"] = """
            <main><section id=shots><img data-full="/originals/first-2.jpg"></section>
            <a rel=next href="/shoots/second?page=3">Other album</a></main>
        """
        val album = engine.album(root, first, listOf(recipe))
        assertEquals(listOf(first, "$first?page=2"), album.pages)
        assertEquals(2, album.originals.size)
        assertTrue(evidence.requests.none { it == "$second?page=3" })
        evidence.invalid += "${root}originals/first-2.jpg"
        assertThrows(AdapterException::class.java) { engine.album(root, first, listOf(recipe)) }
    }

    @Test fun rejectsNewProcedureWhenTailSampleContainsUnverifiedOriginal() {
        evidence.layout("grid", "shots", "/originals")
        evidence.pages[second] = """
            <main><h1>Second | 2 photos</h1><section id=shots>
            <img data-full="/originals/second.jpg">
            <img data-full="/originals/missing.jpg">
            </section></main>
        """
        evidence.invalid += "${root}originals/missing.jpg"
        assertThrows(AdapterException::class.java) { engine.catalog(root, emptyList()) }
        assertTrue(evidence.probed.contains("${root}originals/missing.jpg"))
        evidence.invalid.clear()
        val learned = engine.catalog(root, emptyList())
        assertEquals(2, learned.samples)
        assertEquals(2, engine.album(root, second, listOf(learned.recipe),
            allowRepair=false).originals.size)
    }

    @Test fun learnsCompleteRenderedContinuationInsteadOfUnrelatedStaticCover() {
        evidence.layout("grid", "shots", "/originals")
        evidence.pages[second] = """
            <main><h1>Second | 2 photos</h1><section id=shots>
            <img data-full="/originals/second.jpg"></section>
            <a rel=next href="?page=2">More</a></main>
        """
        val continuation = "$second?page=2"
        evidence.pages[continuation] = "<main><figure><img data-full='/other.jpg'></figure></main>"
        evidence.renderedPages[continuation] = """
            <main><section id=shots><img data-full="/originals/second-2.jpg"></section></main>
        """
        val learned = engine.catalog(root, emptyList())
        assertEquals("section#shots img", learned.recipe.originalSelector)
        val album = engine.album(root, second, listOf(learned.recipe), allowRepair=false)
        assertEquals(listOf(second, continuation), album.pages)
        assertEquals(listOf("${root}originals/second.jpg", "${root}originals/second-2.jpg"),
            album.originals.map { it.candidate.url })
        assertFalse(evidence.probed.contains("${root}other.jpg"))
    }

    @Test fun doesNotAcceptNavigationExternalCardsOrUnvalidatedFiles() {
        evidence.layout("grid", "shots", "/originals")
        evidence.invalid += "${root}originals/first.jpg"
        evidence.invalid += "${root}originals/second.jpg"
        assertThrows(AdapterException::class.java) { engine.catalog(root, emptyList()) }
        assertFalse(evidence.requests.any { it.contains("other.example") })
        assertFalse(evidence.probed.any { it.contains("thumbnail") || it.contains("advert") })
    }

    @Test fun choosesTheLargestAdvertisedImageAndRequiresThePublisherResponse() {
        evidence.pages[first] = """
            <main><figure><picture><source srcset="/media/600.jpg 600w, /media/1600.jpg 1600w">
            <img src="/thumbnail.jpg" srcset="/media/1200.jpg 1200w, /media/600.jpg 600w">
            </picture></figure></main>
        """
        val result = engine.catalog(first, emptyList())
        assertEquals(1, result.samples)
        assertEquals("${root}media/1600.jpg", evidence.probed.single())
        evidence.invalid += "${root}media/1600.jpg"
        assertThrows(AdapterException::class.java) { engine.catalog(first, listOf(result.recipe)) }
        assertFalse(evidence.probed.contains("${root}media/1200.jpg"))
    }

    @Test fun preservesOpaqueFileIdentityAndRejectsInternalNetworkDestinations() {
        assertNotEquals(AdaptiveProviderEngine.mediaIdentity("${root}media?id=1"),
            AdaptiveProviderEngine.mediaIdentity("${root}media?id=2"))
        assertNotEquals(AdaptiveProviderEngine.mediaIdentity("${root}media?token=1"),
            AdaptiveProviderEngine.mediaIdentity("${root}media?token=2"))
        for (literal in listOf("127.0.0.1", "10.1.2.3", "100.64.1.1", "169.254.169.254",
            "192.168.3.8", "::1", "fe80::1", "fd00::1", "::ffff:127.0.0.1")) {
            assertFalse(AdaptiveProviderUrl.isPublicAddress(InetAddress.getByName(literal)))
        }
        assertTrue(AdaptiveProviderUrl.isPublicAddress(InetAddress.getByName("1.1.1.1")))
        assertNull(AdaptiveProviderUrl.parse("https://127.0.0.1/"))
        assertNull(AdaptiveProviderUrl.parse("https://user:pass@gallery.example/"))
        assertNull(AdaptiveProviderUrl.resolve(root, "http://gallery.example/file"))
        assertFalse(AdaptiveProviderUrl.sameProvider(root, "https://gallery.example.other.example/"))
    }

    @Test fun aFileDescriptionIsDiscoveredButAnExactMediaLinkUsesTheExistingRoute() {
        val actions = com.azrael.pixivdumpsync.AdaptiveProviderActions
        assertTrue(actions.supports("https://commons.wikimedia.org/wiki/File:NASA-Apollo8-Dec24-Earthrise.jpg"))
        assertTrue(actions.supports("https://publisher.example/wiki/Image%3Apublic-photo.png"))
        assertFalse(actions.supports("https://publisher.example/original/public-photo.png"))
        for(ext in listOf("blend","fbx","obj","m4a","opus","psd","unitypackage")){
            assertFalse(actions.supports("https://publisher.example/original/selected.$ext?access_token=example"))
        }
    }

    @Test fun staleImageRecipeCannotAcquireASpecialistCover(){
        evidence.pages[first]="<main><img data-full='/cover.png'></main>"
        val saved=engine.catalog(first,emptyList()).recipe
        assertEquals(MediaKind.IMAGE,saved.kind)
        evidence.pages[first]="""<main><img data-full="/cover.png">
            <a download="edition.epub" href="/download?id=1">Book</a></main>"""
        evidence.probed.clear()
        assertThrows(AdapterException::class.java){engine.catalog(first,listOf(saved))}
        assertThrows(AdapterException::class.java){engine.album(root,first,listOf(saved))}
        assertFalse(evidence.probed.any{it.endsWith("cover.png")})
        assertEquals("BOOKS",engine.catalog(first,emptyList()).recipe.fileArea)
    }

    @Test fun conflictingSpecialistDeclarationsCannotFallBackToImages(){
        evidence.pages[first]="""<main><img data-full="/cover.png">
            <a download="edition.epub" type="application/pdf" href="/download?id=1">Book</a>
            </main>"""
        assertThrows(AdapterException::class.java){engine.catalog(first,emptyList())}
        assertFalse(evidence.probed.any{it.endsWith("cover.png")})
    }

    @Test fun selectedStructuredGalleryIgnoresUnrelatedImageObjectsAndThumbnails() {
        evidence.pages[first] = """
            <script type="application/ld+json">{"@graph":[
              {"@type":"ImageGallery","url":"$first","associatedMedia":[
                {"@type":"ImageObject","contentUrl":"/image?id=177","width":1600,"thumbnailUrl":"/preview.jpg"}]},
              {"@type":"ImageObject","url":"$second","contentUrl":"/unrelated.jpg"}
            ]}</script>
        """
        val result = engine.catalog(first, emptyList())
        val media = engine.album(first, first, listOf(result.recipe)).originals.single().candidate
        assertEquals("${root}image?id=177", media.url)
        assertEquals(setOf(media.url), evidence.probed.toSet())
    }

    @Test fun resolvesOnlyLocalPublishedMembersInDeclaredOrderAcrossScripts(){
        fun block(json:String)="<script type='application/ld+json'>$json</script>"
        val page=block("""{"@type":["WebPage","ItemPage"],"url":"$first","mainEntity":{"@id":"#set"}}""")
        val set=block("""{"@graph":[
            {"@type":"ImageGallery","@id":"$first#set","numberOfItems":"2",
                "associatedMedia":{"@list":[{"@id":"#two"},"#one"]},
                "image":{"@type":"ImageObject","contentUrl":"/cover.jpg"}},
            {"@type":["CreativeWork","ImageObject"],"@id":"#one","contentUrl":"/one.jpg"},
            {"@type":"ImageObject","@id":"#unused","contentUrl":"/other.jpg"}
        ]}""")
        val two=block("""{"@type":"https://schema.org/ImageObject","@id":"#two","contentUrl":"/two.jpg","width":1600}""")
        val noise=block("""{"@type":"Organization","url":"$second"}""").repeat(12)
        evidence.pages[first]="<main><img data-full='/cover.jpg'></main>"+page+set+noise+two
        val learned=engine.catalog(first,emptyList())
        val result=engine.album(first,first,listOf(learned.recipe),allowRepair=false)
        assertEquals(listOf("${root}two.jpg","${root}one.jpg"),result.originals.map{it.candidate.url})
        assertEquals(1600,result.originals.first().candidate.advertisedWidth)
        assertEquals(setOf(first),evidence.requests.toSet())
        assertEquals(setOf("${root}two.jpg","${root}one.jpg"),evidence.probed.toSet())
        evidence.probed.clear()
        for(tail in listOf("",two+two,two.replace("/two.jpg","/preview/image.jpg"),
            two.replace("#two","$second#two"),two.replace("1600}","1600}{}"))){
            evidence.pages[first]=page+set+tail+"<main><img data-full='/cover.jpg'></main>"
            assertThrows(AdapterException::class.java){engine.album(first,first,listOf(learned.recipe))}
        }
        assertTrue(evidence.probed.isEmpty())
    }

    @Test fun renderedCoverCannotReplaceAnUnavailableDeclaredAlbumMember(){
        evidence.pages[first]="""<script type="application/ld+json">{
            "@type":"ImageGallery","url":"$first","associatedMedia":[
                {"@type":"ImageObject","contentUrl":"/one.jpg"},
                {"@type":"ImageObject","contentUrl":"/two.jpg"}]}</script>"""
        evidence.invalid+="${root}two.jpg"
        evidence.renderedPages[first]="<main><img data-full='/one.jpg'></main>"
        assertThrows(AdapterException::class.java){engine.album(first,first,emptyList())}
        assertEquals(listOf(first),evidence.renderRequests)
    }

    @Test fun orderedMainEntitiesRequireUniqueCompleteImageClaims(){
        val one="""{"@type":"ImageObject","@id":"#one","contentUrl":"/one.jpg"}"""
        val two="""{"@type":"ImageObject","@id":"#two","contentUrl":"/two.jpg"}"""
        fun page(selected:String,count:Int=2)="""<script type="application/ld+json">
            {"@type":"WebPage","url":"$first","numberOfItems":$count,"mainEntity":$selected}
            </script><main><img data-full="/cover.jpg"></main>"""
        for(invalid in listOf(
            page("[$one,$two]",3),page("""{"@list":$one}"""),
            page("""{"@list":[$one,$two],"@id":"#unrelated"}"""),
            page("""[$one,{"@type":"Thing","name":"unknown"}]"""),
            page("[$one,$two]".replace("#two","#one")),
            page("[$one,$two]".replace("#two","$second#two")),
            page("[$one,$two]".replace("\"ImageObject\"","""["ImageObject","VideoObject"]""")),
            page("[$one,$two]".replace("\"/two.jpg\"","\"/two.jpg\",\"content\\u0055rl\":\"/third.jpg\"")),
            page("""{"@type":"ImageGallery","url":"$second","associatedMedia":[$one,$two]}""")
        )){
            evidence.pages[first]=invalid
            assertThrows(AdapterException::class.java){engine.album(first,first,emptyList())}
        }
        assertTrue(evidence.probed.isEmpty())
        evidence.pages[first]=page("""{"@list":[$two,$one]}""")
        assertEquals(listOf(root+"two.jpg",root+"one.jpg"),
            engine.album(first,first,emptyList()).originals.map{it.candidate.url})
        assertEquals(setOf(first),evidence.requests.toSet())
    }

    @Test fun videoClaimsBeyondTheOldSampleCannotCreateFalseSingleSelection(){
        fun video(id:String)="""<script type="application/ld+json">{"@type":"VideoObject","@id":"#$id",
            "contentUrl":"/$id.mp4","mainEntityOfPage":{"@id":"#page"}}</script>"""
        val page="""<script type="application/ld+json">{"@type":"WebPage","@id":"#page","url":"$first",
            "mainEntity":{"@id":"#one"}}</script>"""
        val scoped=AdaptiveProviderEngine(evidence,"VIDEOS"){AdaptiveProviderUrl.sameProvider(root,it)}
        evidence.pages[first]=page+video("one")+"<main><img data-full='/cover.jpg'></main>"
        assertEquals(MediaKind.VIDEO,engine.catalog(first,emptyList()).recipe.kind)
        assertFalse(evidence.probed.any{it.endsWith("/cover.jpg")})
        val recipe=scoped.catalog(first,emptyList()).recipe
        assertEquals("${root}one.mp4",scoped.album(first,first,listOf(recipe)).originals.single().candidate.url)
        evidence.probed.clear()
        val filler="<script type='application/ld+json'>{}</script>".repeat(12)
        evidence.pages[first]=page+video("one")+filler+video("two")
        assertThrows(AdapterException::class.java){scoped.album(first,first,listOf(recipe))}
        assertTrue(evidence.probed.isEmpty())
    }

    @Test fun learnsSelectedDirectVideoFromStructuredPublisherMetadata(){
        evidence.pages[first]="""<script type="application/ld+json">{"@graph":[
            {"@type":"WebPage","url":"$first","mainEntity":{"@type":"VideoObject",
              "contentUrl":"/published?id=11","embedUrl":"https://other.example/embed",
              "thumbnailUrl":"/thumbnail.jpg"}},
            {"@type":"VideoObject","url":"$second","contentUrl":"/unrelated.mp4"}
            ]}</script>"""
        val scoped=AdaptiveProviderEngine(evidence,"VIDEOS"){AdaptiveProviderUrl.sameProvider(root,it)}
        val result=scoped.catalog(first,emptyList())
        assertEquals(MediaKind.VIDEO,result.recipe.kind)
        val selected=scoped.album(first,first,listOf(result.recipe),allowRepair=false)
        assertEquals("${root}published?id=11",selected.originals.single().candidate.url)
        assertEquals(setOf("${root}published?id=11"),evidence.probed.toSet())
        evidence.pages[first]="""<script type="application/ld+json">
            {"@type":"VideoObject","url":"$first","embedUrl":"/player",
            "thumbnailUrl":"/thumbnail.jpg"}</script>"""
        assertThrows(AdapterException::class.java){scoped.catalog(first,emptyList())}
    }

    @Test fun strictPreflightRejectsIncompleteLearnedRouteRatherThanQuietlyRelearning(){
        evidence.layout("grid","shots","/originals")
        val initial=engine.catalog(root,emptyList()).recipe
        evidence.layout("grid","revised","/published")
        assertThrows(AdapterException::class.java){
            engine.album(root,first,listOf(initial),allowRepair=false)
        }
        assertEquals("${root}published/first.jpg",
            engine.album(root,first,listOf(initial)).originals.single().candidate.url)
    }

    @Test fun verifiesRenderedDetailsWhenStaticCandidatesFailOrOmitOriginals() {
        evidence.layout("grid", "shots", "/expired")
        evidence.invalid += setOf("${root}expired/first.jpg", "${root}expired/second.jpg")
        evidence.renderedPages[first] = """
            <main><h1>First | 2 photos</h1><section id=shots><img data-full="/original/first.jpg">
            <img data-full="/original/first-2.jpg"></section></main>
        """
        evidence.renderedPages[second] = """
            <main><section id=shots><img data-full="/original/second.jpg"></section></main>
        """
        val recipe = engine.catalog(root, emptyList()).recipe
        assertEquals("section#shots img", recipe.originalSelector)
        assertEquals(listOf(first, second), evidence.renderRequests)

        evidence.pages[first] = """
            <main><h1>First | 2 photos</h1><section id=shots><img data-full="/original/first.jpg"></section></main>
        """
        val album = engine.album(root, first, listOf(recipe))
        assertEquals(listOf("${root}original/first.jpg", "${root}original/first-2.jpg"),
            album.originals.map { it.candidate.url })
    }

    @Test fun freshCursorWithAnOldPayloadIsNotTheEndOfAnAlbum(){
        evidence.layout("grid","shots","/originals")
        val recipe=engine.catalog(root,emptyList()).recipe
        val continuation="$first?page=2"
        fun section(vararg names:String)="<main><section id='shots'>"+
            names.joinToString(""){"<img data-full='/originals/$it.jpg'>"}+"</section></main>"
        evidence.pages[first]=section("one","two")+"<a rel='next' href='?page=2'>Next</a>"
        evidence.pages[continuation]=section("two","one")
        assertThrows(AdapterException::class.java){engine.album(root,first,listOf(recipe),allowRepair=false)}
        evidence.renderedPages[continuation]=section("two","three")
        val complete=engine.album(root,first,listOf(recipe),allowRepair=false)
        assertEquals(listOf("one.jpg","two.jpg","three.jpg"),
            complete.originals.map{it.candidate.url.substringAfterLast('/')})
        evidence.renderedPages.clear()
        evidence.pages[continuation]=section("one","two")+"<nav class='pagination'><button disabled>Next</button></nav>"
        assertEquals(2,engine.album(root,first,listOf(recipe),allowRepair=false).originals.size)
    }

    @Test fun exactPageMembershipIgnoresOnlyOrderingAndRepeatedCards(){
        val left="$first?part=a&part=b"
        val right="$first?part=b&part=a"
        val seen=GalleryListing.membership(sequenceOf(left,second))
        assertEquals(seen,GalleryListing.membership(sequenceOf(second,left,second)))
        assertNotEquals(seen,GalleryListing.membership(sequenceOf(second,right)))
        assertNotEquals(seen,GalleryListing.membership(sequenceOf(second,left,first)))
        fun end(html:String)=AdaptiveProviderEngine.continuation(
            Jsoup.parse(html,root),true,{true}).explicitEnd
        assertTrue(end("<div class='pager' data-has-more='false'></div>"))
        assertFalse(end("<aside><button disabled rel='next'>Next</button></aside>"))
        assertFalse(end("<a rel='next' href='?page=2'>Next</a><button disabled rel='next'>Next</button>"))
    }

    @Test fun onlyAnOrderedBoundaryOverlapCanContinueAnAlbum(){
        fun photos(vararg ids:String)="<main>"+ids.joinToString(""){"<img data-full='/original/$it.jpg'>"}+"</main>"
        evidence.pages[first]=photos("one","two")+"<a rel=next href='?page=2'>More</a>"
        for(malformed in listOf(photos("two","one","three"),photos("three","two"),
            photos("one","two").replace(".jpg'",".jpg?X-Amz-Signature=new'"))){
            evidence.pages["$first?page=2"]=malformed
            assertThrows(AdapterException::class.java){engine.album(first,first,emptyList())}
        }
        evidence.pages["$first?page=2"]=photos("two","three")
        val complete=engine.album(first,first,emptyList())
        assertEquals(listOf("one.jpg","two.jpg","three.jpg"),
            complete.originals.map{it.candidate.url.substringAfterLast('/')})
    }

    @Test fun renderedContinuationReplacesStaleStaticOriginalWithoutPartialCommit(){
        evidence.layout("grid","shots","/originals")
        val recipe=engine.catalog(root,emptyList()).recipe
        val secondPage="$first?page=2"
        evidence.pages[first]="""<main><h1>Album | 3 photos</h1>
            <section id="shots"><img data-full="/originals/first.jpg"></section>
            <a rel="next" href="$secondPage">Next</a></main>"""
        evidence.pages[secondPage]="""<main><section id="shots">
            <img data-full="/stale/partial.jpg"><img data-full="/stale/expired.jpg">
            </section></main>"""
        evidence.invalid += "${root}stale/expired.jpg"
        evidence.renderedPages[secondPage]="""<main><section id="shots">
            <img data-full="/originals/second.jpg"><img data-full="/originals/third.jpg">
            </section></main>"""
        val album=engine.album(root,first,listOf(recipe),allowRepair=false)
        assertEquals(listOf("${root}originals/first.jpg","${root}originals/second.jpg","${root}originals/third.jpg"),
            album.originals.map{it.candidate.url})
    }

    @Test fun textCatalogueRetainsEveryEntryAndVerifiesTail() {
        val count = 320
        val urls = (0 until count).map { "${root}records/$it" }
        evidence.pages[root] = "<main><ul id=records>" +
            urls.mapIndexed { i, url -> "<li><a href='$url'>Record $i</a></li>" }.joinToString("") +
            "</ul></main>"
        for (i in listOf(0, count / 2, count - 1)) {
            evidence.pages[urls[i]] = "<main><a rel=original href='/files/$i.png'>Original</a></main>"
        }
        val catalog = engine.catalog(root, emptyList())
        assertEquals(urls, catalog.entries.map { it.url })
        assertEquals(3, catalog.samples)
        assertTrue(evidence.probed.contains("${root}files/319.png"))
        assertEquals("${root}files/319.png",
            engine.album(root, urls.last(), listOf(catalog.recipe)).originals.single().candidate.url)
    }

    @Test fun aSurvivingSectionCannotTruncateANewlySplitAlbum(){
        val cached=AdaptiveRecipe(null,"section#shots img",MediaKind.IMAGE)
        evidence.pages[first]="""
            <main><article><section id=shots><img data-full="/one.jpg"></section>
            <figure><img src="/thumb.jpg" srcset="/small.jpg 600w, /two.jpg 1800w"></figure>
            <section id=more><img src="/preview.jpg" data-highres="/three.jpg"></section>
            <aside><img data-full="/unrelated.jpg"></aside></article></main>"""
        assertThrows(AdapterException::class.java){engine.album(first,first,listOf(cached),allowRepair=false)}
        assertTrue(evidence.probed.isEmpty())
        val repaired=engine.album(first,first,listOf(cached))
        val expected=listOf(root+"one.jpg",root+"two.jpg",root+"three.jpg")
        assertEquals(expected,repaired.originals.map{it.candidate.url})
        assertEquals(expected,evidence.probed)
        assertEquals(expected,engine.album(first,first,listOf(repaired.recipe),allowRepair=false)
            .originals.map{it.candidate.url})
    }

    @Test fun aReducedOrReorderedBrowserFallbackCannotHideAMissingPublishedPhoto(){
        fun section(vararg photos:String)="<main><article>"+
            photos.joinToString(""){"<img data-full='/$it.jpg'>"}+"</article></main>"
        evidence.pages[first]=section("one","two","three")
        evidence.invalid+=root+"three.jpg"
        for(reduced in listOf(section("one","two"),section("two","one","new"),section("one","two","new"))){
            evidence.renderedPages[first]=reduced
            assertThrows(AdapterException::class.java){engine.album(first,first,emptyList())}
        }
        evidence.renderedPages.clear()
        evidence.invalid.clear()
        evidence.pages[first]="<main><article><img data-full='/one.jpg'><img data-full='data:,'></article></main>"
        assertThrows(AdapterException::class.java){engine.album(first,first,emptyList())}
    }

    @Test fun pureExplicitLinksKeepAllSectionsButDoNotMergeAdjacentPosts(){
        val cached=AdaptiveRecipe(null,"section#shots a[download]",MediaKind.IMAGE)
        val a="<section id=shots><a download href='/one.jpg'>First</a></section>"
        val b="<section><a download href='/two.jpg'>Last</a></section>"
        evidence.pages[first]="<main><article>$a$b</article></main>"
        assertThrows(AdapterException::class.java){engine.album(first,first,listOf(cached),allowRepair=false)}
        assertEquals(listOf(root+"one.jpg",root+"two.jpg"),
            engine.album(first,first,listOf(cached)).originals.map{it.candidate.url})
        evidence.pages[first]="<main><article>$a</article><article>$b</article></main>"
        assertThrows(AdapterException::class.java){engine.album(first,first,listOf(cached))}
    }

    @Test fun mixedMarkedPicturesRequireCompletePublicationOrderEvenWithACachedRecipe(){
        val old=AdaptiveRecipe(null,"section#shots img",MediaKind.IMAGE)
        evidence.pages[first]="""
            <main><article><section id=shots>
            <img src="/cover.jpg"><img data-full="/one.jpg">
            <a download="original.jpg" href="/asset?id=2">Download photo</a>
            <a href="/three.jpg" rel="original"><img data-full="/three.jpg"></a>
            </section><aside><a download href="/ad.jpg">Ad</a></aside></article></main>"""
        assertThrows(AdapterException::class.java){engine.album(first,first,listOf(old),allowRepair=false)}
        assertTrue(evidence.probed.isEmpty())
        val expected=listOf(root+"one.jpg",root+"asset?id=2",root+"three.jpg")
        val repaired=engine.album(first,first,listOf(old))
        assertEquals(expected,repaired.originals.map{it.candidate.url})
        assertEquals(expected,evidence.probed)
        assertEquals(expected,engine.album(first,first,listOf(repaired.recipe),allowRepair=false)
            .originals.map{it.candidate.url})
    }

    @Test fun brokenConflictingAndAdjacentClaimsCannotBecomePartialSelections(){
        val artwork=AdaptiveProviderEngine(evidence,"ARTWORK"){AdaptiveProviderUrl.sameProvider(root,it)}
        val claims=listOf(
            "<a download='two.jpg' href='#'>Photo</a>",
            "<a rel='original' href='/two.jpg'><img data-full='/other.jpg'></a>",
            "<a href='/two.jpg' type='video/mp4' download>Photo</a>",
            "</article><article><a download href='/adjacent.jpg'>Another post</a>",
            "<img data-full='data:,'><a download href='/two.jpg'>Photo</a>"
        )
        for(claim in claims){
            evidence.pages[first]="<main><article><img data-full='/one.jpg'>"+claim+"</article></main>"
            assertThrows(AdapterException::class.java){artwork.album(first,first,emptyList())}
        }
        assertTrue(evidence.probed.none{it.endsWith(".jpg")})
    }

    @Test fun repeatedAndConflictingOriginalSlotsAreNotDeduplicationHints(){
        val artwork=AdaptiveProviderEngine(evidence,"ARTWORK"){AdaptiveProviderUrl.sameProvider(root,it)}
        val photo="<img data-full='/one.jpg'>"
        val pair="<a rel='original' href='/one.jpg'>$photo</a>"
        val second="<img data-highres='/two.jpg'>"
        for(claims in listOf(photo+second+photo,pair+second+pair,
            "<a rel='original' href='/one.jpg'>$photo$photo</a>"+second,
            photo+"<img data-full='' src='/two.jpg'>",
            photo+"<img data-full='/two.jpg' data-highres='/different.jpg'>",
            photo+"<img data-full='/two.jpg#partial'>")){
            evidence.pages[first]="<main>$claims</main>"
            evidence.renderedPages[first]="<main>$photo$second</main>"
            assertThrows(AdapterException::class.java){artwork.album(first,first,emptyList())}
        }
        assertTrue(evidence.probed.isEmpty())
        evidence.pages[first]="<main>$pair$second"+
            "<div hidden>$photo</div><div class=recommended>$photo</div></main>"
        evidence.renderedPages.clear()
        assertEquals(listOf(root+"one.jpg",root+"two.jpg"),
            artwork.album(first,first,emptyList()).originals.map{it.candidate.url})
    }

    @Test fun explicitMetadataCannotReorderAnotherCompletePublisherDeclaration(){
        val gallery="""<script type='application/ld+json'>{"@type":"ImageGallery","url":"$first",
            "associatedMedia":[{"@type":"ImageObject","contentUrl":"/two.jpg"},
            {"@type":"ImageObject","contentUrl":"/one.jpg"}]}</script>"""
        evidence.pages[first]=gallery+"<main><img data-full='/one.jpg'><img data-full='/two.jpg'></main>"
        evidence.renderedPages[first]=gallery
        assertThrows(AdapterException::class.java){engine.album(first,first,emptyList())}
        assertTrue(evidence.probed.isEmpty())
    }

    @Test fun orderedBrowserProjectionCannotRescueASubsetOrReorderMixedMembers(){
        evidence.pages[first]="<main><img data-full='/one.jpg'><a download href='/two.jpg'>Two</a></main>"
        evidence.invalid+=root+"two.jpg"
        evidence.renderedPages[first]="<main><img data-full='/one.jpg'></main>"
        assertThrows(AdapterException::class.java){engine.album(first,first,emptyList())}
        evidence.invalid.clear()
        evidence.pages[first]="<main>Waiting for the publisher</main>"
        val ordered="<article><img data-full='/one.jpg'><a download href='/two.jpg'>Two</a></article>"
        val split="<main><a download href='/two.jpg'>Two</a></main><main><img data-full='/one.jpg'></main>"
        val marker=org.jsoup.nodes.Element("nexus-picture-order").attr("data-members",ordered).outerHtml()
        evidence.renderedPages[first]=split+marker
        assertEquals(listOf(root+"one.jpg",root+"two.jpg"),
            engine.album(first,first,emptyList()).originals.map{it.candidate.url})
        evidence.pages[first]=split+marker
        evidence.renderedPages.clear()
        assertThrows(AdapterException::class.java){engine.album(first,first,emptyList())}
    }

    @Test fun explicitlyLinkedImageDoesNotRequireAnImgElement() {
        evidence.pages[first] = """
            <main><h1>Selected image</h1>
            <a rel="original" type="image/png" href="/file?id=700">Original</a>
            <aside><a download href="/advert.png">Ad</a></aside></main>
        """
        val result = engine.catalog(first, emptyList())
        assertEquals(MediaKind.IMAGE, result.recipe.kind)
        val album = engine.album(first, first, listOf(result.recipe))
        assertEquals("${root}file?id=700", album.originals.single().candidate.url)
        assertTrue(evidence.probed.none { it.contains("advert") })
    }

    @Test fun specialistFilesUseVerifiedModuleRatherThanCoverOrGenericArchive(){
        evidence.pages[first]="""<main><h1>Digital edition</h1>
            <img data-full="/cover.png">
            <a download="edition.epub" href="/download?id=1">EPUB</a>
            <a rel="original" type="application/pdf" href="/download?id=2">PDF</a>
            <aside><a download="advert.apk" href="/advert.apk">Ad</a></aside></main>"""
        val result=engine.catalog(first,emptyList())
        assertEquals(MediaKind.FILE,result.recipe.kind)
        assertEquals("BOOKS",result.recipe.fileArea)
        val album=engine.album(first,first,listOf(result.recipe))
        assertEquals(setOf(AdaptiveFileFormat.EPUB,AdaptiveFileFormat.PDF),
            album.originals.map{it.candidate.fileFormat}.toSet())
        assertFalse(evidence.probed.any{it.contains("advert")||it.contains("cover")})
        assertEquals("books",com.azrael.pixivdumpsync.AdaptiveProviderRouting.publicationCategory(MediaKind.FILE,"application/epub+zip"))
        assertEquals("assets",com.azrael.pixivdumpsync.AdaptiveProviderRouting.publicationCategory(MediaKind.FILE,"model/gltf-binary"))
        assertEquals("audio",com.azrael.pixivdumpsync.AdaptiveProviderRouting.publicationCategory(MediaKind.FILE,"audio/flac"))
    }

    @Test fun typedSpecialistEvidenceRejectsConflictingAndAmbiguousContainers(){
        val zip=byteArrayOf(0x50,0x4b,3,4,0,0,0,0)
        assertNull(AdaptiveFileFormat.evidenceFormat(null,"application/zip","original",zip))
        assertNull(AdaptiveFileFormat.evidenceFormat(AdaptiveFileFormat.EPUB,"application/vnd.android.package-archive","book.epub",zip))
        assertEquals(AdaptiveFileFormat.EPUB,AdaptiveFileFormat.evidenceFormat(
            AdaptiveFileFormat.EPUB,"application/octet-stream","original",zip))
        assertNull(AdaptiveFileFormat.evidenceFormat(AdaptiveFileFormat.PDF,"application/pdf","book.pdf","<html>bad</html>".toByteArray()))
    }

    @Test fun selectedModuleConstrainsOriginalResolution(){
        evidence.pages[first]="<main><img data-full='/cover.png'><a download href='/download?file=video'>Original</a></main>"
        val scoped=AdaptiveProviderEngine(evidence,"VIDEOS"){AdaptiveProviderUrl.sameProvider(root,it)}
        assertTrue(com.azrael.pixivdumpsync.AdaptiveProviderRouting.accepts("VIDEOS",MediaKind.VIDEO,null))
        assertFalse(com.azrael.pixivdumpsync.AdaptiveProviderRouting.accepts("VIDEOS",MediaKind.IMAGE,null))
        assertThrows(AdapterException::class.java){
            AdaptiveProviderEngine(evidence,"BOOKS"){AdaptiveProviderUrl.sameProvider(root,it)}
                .catalog(first,emptyList())
        }
    }

    @Test fun specialistModelEvidenceDoesNotTreatArbitraryTextOrIsoMediaAsModels(){
        val obj="# original\nv 1 2 3\nv 2 3 4\nv 0 0 0\nf 1 2 3\n".toByteArray()
        assertEquals(AdaptiveFileFormat.OBJ,AdaptiveFileFormat.evidenceFormat(
            AdaptiveFileFormat.OBJ,"text/plain","selected.obj",obj))
        assertNull(AdaptiveFileFormat.evidenceFormat(null,"text/plain","original",obj))
        assertNull(AdaptiveFileFormat.evidenceFormat(AdaptiveFileFormat.OBJ,"text/html","selected.obj",obj))
        assertNull(AdaptiveFileFormat.evidenceFormat(AdaptiveFileFormat.GLTF,"application/json",
            "selected.gltf","<html>not an asset</html>".toByteArray()))
        val audio=byteArrayOf(0,0,0,24,102,116,121,112,77,52,65,32)
        assertEquals(AdaptiveFileFormat.M4A,AdaptiveFileFormat.evidenceFormat(
            AdaptiveFileFormat.M4A,"audio/mp4","selected.m4a",audio))
        assertNull(AdaptiveFileFormat.evidenceFormat(null,"application/octet-stream","original",audio))
    }

    @Test fun stagedModelRequiresActualStructure(){
        val file=java.io.File.createTempFile("adaptive-obj-fixture-",".obj")
        try{
            file.writeText("# selected original\nv 1 2 3\nv 2 3 4\nv 0 0 0\nf 1 2 3\n")
            AdaptiveFileFormat.OBJ.verifyFile(file)
            file.writeText("# corrupt geometry\nv 1 2 3\nv 2 3 4\nv 0 0 0\nf 1 2 4\n")
            assertThrows(IllegalStateException::class.java){AdaptiveFileFormat.OBJ.verifyFile(file)}
            file.writeText("""{"asset":{"version":"2.0"},"meshes":[{}],"buffers":[{"uri":"external.bin","byteLength":12}]}""")
            assertThrows(IllegalStateException::class.java){AdaptiveFileFormat.GLTF.verifyFile(file)}
        }finally{file.delete()}
    }

    private inner class Publisher : AdaptiveEvidence {
        val pages = mutableMapOf<String, String>()
        val errors = mutableMapOf<String, Int>()
        val invalid = mutableSetOf<String>()
        val requests = mutableListOf<String>()
        val probed = mutableListOf<String>()
        val renderedPages = mutableMapOf<String, String>()
        val renderRequests = mutableListOf<String>()

        fun layout(grid: String, images: String, media: String) {
            pages[root] = """
                <main id="$grid"><h1>Publisher catalogue</h1>
                <a href="$first"><img src="/thumbnail-a.jpg" alt="First"></a>
                <a href="$second"><img src="/thumbnail-b.jpg" alt="Second"></a>
                <a rel="next" href="?page=2">More</a>
                <aside><a href="https://other.example/"><img src="/advert.jpg" alt="Ad"></a></aside>
                </main>
            """
            pages[first] = gallery("first", images, media)
            pages[second] = gallery("second", images, media)
        }

        private fun gallery(name: String, images: String, media: String) = """
            <main><h1>$name</h1><section id="$images">
            <img src="/thumbnail.jpg" data-full="$media/$name.jpg">
            <aside><img data-full="/advert.jpg"></aside>
            </section></main>
        """

        override fun page(address: String):org.jsoup.nodes.Document{
            errors[address]?.let{throw HttpStatusException(it,"Publisher fixture unavailable")}
            return Jsoup.parse(
                pages[address]?.also { requests += address } ?: throw HttpStatusException(404, "Missing sample"),
                address
            )
        }

        override fun rendered(address: String) = renderedPages[address]?.let {
            renderRequests += address
            Jsoup.parse(it, address)
        }

        override fun verify(candidate: AdaptiveCandidate): AdaptiveOriginal? {
            probed += candidate.url
            if (candidate.url in invalid) return null
            if(candidate.kind==MediaKind.FILE){
                val format=candidate.fileFormat?:return null
                return AdaptiveOriginal(candidate,format.mime,expectedBytes=10_000)
            }
            return if(candidate.kind==MediaKind.VIDEO)
                AdaptiveOriginal(candidate,"video/mp4",expectedBytes=10_000)
            else AdaptiveOriginal(candidate, "image/jpeg", 1600, 1000, 10_000)
        }
    }
}
