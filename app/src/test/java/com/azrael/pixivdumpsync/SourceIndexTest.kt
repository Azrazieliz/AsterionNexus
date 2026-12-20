package com.azrael.pixivdumpsync

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class SourceIndexTest {
    @Test fun firstPartyHentaiCardRecoveryRejectsNavigationAndForeignLinks(){
        val base="https://hentaibros.net/"
        val page=Jsoup.parse("""<main>
          <a href="/muramata-san-no-aijou-episode-2/"><img
            src="/images/episode2.jpg" alt="Muramata Episode 2"/></a>
          <a href="/category/romance/"><img src="/images/cat.jpg" alt="Romance"/></a>
          <a href="https://foreign.example/video/fake"><img
            src="/images/ad.jpg" alt="Unrelated"/></a>
          </main>""",base)
        val cards=SourceIndexParser.authenticVideoPreviews(page,base,"HENTAI",100L)
        assertEquals(1,cards.size)
        assertEquals("https://hentaibros.net/muramata-san-no-aijou-episode-2/",cards[0].url)
        assertEquals("video",cards[0].kind)
        assertFalse(cards[0].queued)
    }

    @Test fun dsysavNextJsCatalogOnlyAdmitsSelectedFirstPartyWatchIds(){
        val root="https://dsysav.com/en"
        val html="""<main>
          <article><a href="/en/watch?v=MxWT7NmlUoT">
            <img src="/posters/actual.jpg" alt="Selected catalog entry"></a></article>
          <a href="https://dsysav.com.evil.example/en/watch?v=MXWT7NmlUoT">
            Fake publisher</a>
          <a href="/en/watch?v=bad">Invalid ID</a>
          <a href="/en/search?q=foo">Search</a>
          <a href="/en/watch?v=Another1234" title="Original video two">Video</a>
          <a href="/en/watch?v=Another1234" title="Duplicate">Same</a>
        </main>"""
        val doc=Jsoup.parse(html,root)
        val results=SourceIndexParser.entries(doc,root,"ADULT",100L)
        assertEquals(2,results.size)
        assertEquals(listOf("https://dsysav.com/en/watch?v=MxWT7NmlUoT",
            "https://dsysav.com/en/watch?v=Another1234"),results.map{it.url})
        assertTrue(results.all{it.kind=="video"})
        assertTrue(results.all{it.source==root})
        assertTrue(SourceIndexParser.entries(
            Jsoup.parse("<div id='__next'></div>",root),root,"ADULT",100L).isEmpty())
        assertNull(SourceIndexParser.dsysavEntries(doc,
            "https://example.org/", "ADULT",100L))
    }

    @Test fun approvedIndexDoesNotAcceptLocalOrForeignLinks(){
        assertFalse(SourceIndexParser.safe("http://127.0.0.1/internal"))
        assertFalse(SourceIndexParser.safe("https://localhost/account"))
        assertFalse(SourceIndexParser.safe("https://192.168.1.2/data"))
        assertTrue(SourceIndexParser.safe("https://example.org/gallery/post-5"))
        val doc=Jsoup.parse("""<html><main>
          <a href="/post/story-123"><img src="/thumb.jpg">Story 123</a>
          <a href="https://outside.org/post/evil">Outside</a>
          <a href="/login">Login</a>
          <a href="/novels/chapter-1.epub">Novel EPUB</a>
        </main></html>""","https://example.org/")
        val items=SourceIndexParser.entries(doc,"https://example.org/","BOOKS",100L)
        assertTrue(items.any{it.kind=="epub"})
        assertFalse(items.any{it.url.contains("outside.org")||it.url.endsWith("/login")})
    }
    @Test fun onlyEpubIsAcceptedAsBookOriginal(){
        assertEquals("epub",SourceIndexParser.kind("https://x.org/books/a.epub","BOOKS"))
        assertEquals("archive",SourceIndexParser.kind("https://x.org/books/a.zip","BOOKS"))
        assertEquals("torrent",SourceIndexParser.kind("https://x.org/files/a.torrent","GAMES"))
    }
    @Test fun enginePlanDistinguishesRealFormats(){
        assertEquals(GamePortPlanner.Engine.RENPY,
            GamePortPlanner.detect(listOf("Game/game/script.rpy","Game/game/data.rpa")))
        assertEquals(GamePortPlanner.Engine.RPG_MAKER,
            GamePortPlanner.detect(listOf("www/index.html","www/js/rmmz_core.js")))
        assertEquals(GamePortPlanner.Engine.THREE_DS,
            GamePortPlanner.detect(listOf("mygame.3ds")))
        assertEquals(GamePortPlanner.Engine.WINDOWS,
            GamePortPlanner.detect(listOf("Game.exe")))
        assertEquals(GamePortPlanner.Engine.UNITY_WINDOWS,
            GamePortPlanner.detect(listOf("Game.exe","UnityPlayer.dll",
                "Game_Data/globalgamemanagers")))
        assertEquals(GamePortPlanner.Engine.UNREAL_WINDOWS,
            GamePortPlanner.detect(listOf("Game.exe","Engine/Content/Paks/game.pak")))
        assertEquals(GamePortPlanner.Engine.RPG_MAKER_LEGACY,
            GamePortPlanner.detect(listOf("Game.exe","Game.rgss3a","Data/Map001.rvdata2")))
        assertEquals(GamePortPlanner.Engine.GODOT_EXPORT,
            GamePortPlanner.detect(listOf("game.pck","game.exe")))
        assertEquals(GamePortPlanner.Engine.HTML5,
            GamePortPlanner.detect(listOf("game/index.html")))
    }
    @Test fun numericGalleryPaginationSkipsPostNumbers(){
        val doc=Jsoup.parse("""<html><nav class="pagination">
            <a href="/post/2">2</a><a href="/gallery?page=2">2</a>
            <a href="https://outside.org/gallery?page=2">2</a>
        </nav></html>""","https://example.org/gallery")
        assertEquals("https://example.org/gallery?page=2",
            SourceIndexParser.next(doc,"https://example.org/gallery",
                "https://example.org/gallery"))
    }
    @Test fun numericPageCursorResumesSequentially(){
        val doc=Jsoup.parse("""<div class="pager">
            <a href="/gallery?page=2">2</a>
            <a href="/gallery?page=3">3</a>
            <a href="/gallery?page=7">7</a>
        </div>""","https://example.org/gallery?page=2")
        assertEquals("https://example.org/gallery?page=3",
            SourceIndexParser.next(doc,"https://example.org/gallery",
                "https://example.org/gallery?page=2"))
    }
    @Test fun pathPaginationIsSupportedAndUnrelatedLinksIgnored(){
        val doc=Jsoup.parse("""<nav class="pagination">
            <a href="/post/482">482</a>
            <a href="/gallery/page/4/">4</a>
        </nav>""","https://example.org/gallery/page/3/")
        assertEquals("https://example.org/gallery/page/4/",
            SourceIndexParser.next(doc,"https://example.org/gallery",
                "https://example.org/gallery/page/3/"))
        val empty=Jsoup.parse("<nav class='pagination'><a href='/post/4'>4</a></nav>",
            "https://example.org/gallery")
        assertNull(SourceIndexParser.next(empty,"https://example.org/gallery",
            "https://example.org/gallery"))
    }
    @Test fun explicitNextRemainsCompatible(){
        val doc=Jsoup.parse("""<link rel="next" href="/gallery?page=2">""",
            "https://example.org/gallery")
        assertEquals("https://example.org/gallery?page=2",
            SourceIndexParser.next(doc,"https://example.org/gallery",
                "https://example.org/gallery"))
    }

    @Test fun canonicalProviderHostsAllowSafeMobileLocaleAndWww(){
        assertTrue(SourceIndexParser.sameSite("https://fr.xvideos.com/",
            "https://www.xvideos.com/album?page=2"))
        assertTrue(SourceIndexParser.sameSite("https://www.example.org/",
            "https://m.example.org/post/8"))
        assertFalse(SourceIndexParser.sameSite("https://example.org",
            "https://example.org.attacker.invalid/post/8"))
        assertFalse(SourceIndexParser.sameSite("https://example.org",
            "https://evil.example.net/post/8"))
    }

    @Test fun responsivePreviewExtractedFromSrcset(){
        val page=Jsoup.parse("""<article>
          <a href="/post/342"><img srcset="/media/card-342.webp 2x, /media/card-low.jpg 1x">New creator post</a>
        </article>""","https://example.org/")
        val hits=SourceIndexParser.entries(page,"https://example.org/","COSPLAY",100L)
        assertEquals(1,hits.size)
        assertEquals("https://example.org/media/card-342.webp",hits[0].preview)
    }

    @Test fun originalVideoSourceCanBeDiscoveredWithoutAnchor(){
        val doc=Jsoup.parse("""<main><article><h2>Creator clip</h2>
          <video poster="/media/clip-cover.webp">
            <source src="https://cdn.example.org/video/clip.mp4" type="video/mp4">
          </video></article></main>""","https://example.org/")
        val hits=SourceIndexParser.entries(doc,"https://example.org/","VIDEOS",100L)
        assertEquals(1,hits.size)
        assertEquals("Creator clip",hits[0].title)
        assertEquals("video",hits[0].kind)
        assertEquals("https://cdn.example.org/video/clip.mp4",hits[0].url)
        assertEquals("https://example.org/media/clip-cover.webp",hits[0].preview)
        assertTrue(SourceIndexParser.entries(doc,"https://example.org/","BOOKS",100L).isEmpty())
    }

    @Test fun postDetailResolvesOnlyAccessibleOriginalFormats(){
        val doc=Jsoup.parse("""<html><main><article>
            <a href="https://cdn.example.org/files/story.epub">Download EPUB</a>
            <a href="/media/sample.mp4">Teaser</a>
            <a href="/files/chapter.zip">Chapter ZIP</a>
            <a href="/files/chapter.cbz">CBZ</a>
            <img src="/media/thumb.jpg">
        </article></main></html>""","https://example.org/post/100")
        fun source(area:String)=IndexedItem("https://example.org/post/100",
            "Series 100",null,"https://example.org/",area,area.lowercase(),10L,false)
        val book=SourceIndexParser.detailOriginals(doc,source("BOOKS"),100L)
        assertEquals(listOf("https://cdn.example.org/files/story.epub"),
            book.map{it.url})
        val comic=SourceIndexParser.detailOriginals(doc,source("COMICS"),100L)
        assertEquals(listOf("https://example.org/files/chapter.zip","https://example.org/files/chapter.cbz"),
            comic.map{it.url})
        val video=SourceIndexParser.detailOriginals(doc,source("VIDEOS"),100L)
        assertTrue(video.isEmpty())
    }

    @Test fun registeredBooksAndComicsExposeOnlyAnExactSelectablePdfConversionInput(){
        val base="https://publisher.example.org/"
        val page=base+"post/edition"
        val exact=base+"Volume%20One.PDF?edition=2&edition=1"
        val doc=Jsoup.parse("""<main><article>
            <a download href="/Volume%20One.PDF?edition=2&amp;edition=1">Full edition</a>
            <a download href="/edition-preview.pdf">Preview PDF</a>
            <a download href="/Volume%20One%20preview.PDF">Another preview</a>
            <a download href="/volume.pdf#page=5">Page excerpt</a>
            <a download href="/wiki/File:Volume.pdf">Description only</a>
            <a download href="https://different.example.net/volume.pdf">Foreign file</a>
            <a href="/conditions.pdf">No file control</a>
            <a download="Opaque.pdf" href="/api/file">Opaque file</a>
            <aside><a download href="/related.pdf">Other volume</a></aside>
        </article></main>""",page)
        for(area in listOf("BOOKS","COMICS")){
            val parent=IndexedItem(page,"Volume One",null,base,area,area.lowercase(),1L,false)
            val listing=SourceIndexParser.entries(doc,base,area,2L).single{it.kind=="pdf"}
            val detail=SourceIndexParser.detailOriginals(doc,parent,2L).single()
            assertEquals(exact,listing.url)
            assertEquals(exact,detail.url)
            assertEquals("pdf",detail.kind)
            assertEquals(area,detail.area)
            assertNull(detail.publisherBook)
            assertNotNull(SourceIndexParser.publicCard(detail))
            assertTrue(SourceIndexParser.selectablePublisherPdf(detail))
            assertFalse(SourceIndexParser.autoOriginal(detail))
            assertFalse(SourceIndexParser.autoOriginal(listing))
            assertEquals(com.asterion.nexus.NexusProviderDispatch.Route.PUBLIC_FILE,
                com.asterion.nexus.NexusProviderDispatch.route(detail.url,area,detail.kind,null,false))
            assertEquals(area,SelectedOriginalDestination.areaForUrl(detail.url,area))
            val folder=ModuleOriginalAgents.folder(area)
            assertTrue(NexusBookOutputPolicy.pdfInput(folder,"application/pdf"))
            assertThrows(IllegalArgumentException::class.java){
                NexusBookOutputPolicy.requireName(folder,"Volume One.PDF")
            }
        }
        assertTrue(SourceIndexParser.entries(doc,base,"VIDEOS",2L).none{it.kind=="pdf"})
    }

    @Test fun exactQueueFormatsAllowEpubAndIndividuallySelectedComicArchives(){
        fun eligible(area:String,kind:String,filename:String):Boolean =
            SourceIndexParser.autoOriginal(IndexedItem(
                "https://example.org/files/"+filename,"Test Original",null,
                "https://example.org",area,kind,1L,false))
        assertTrue(eligible("BOOKS","epub","volume.epub"))
        assertFalse(eligible("BOOKS","archive","volume.zip"))
        assertFalse(eligible("BOOKS","archive","volume.pdf"))
        assertTrue(eligible("COMICS","archive","chapter-10.zip"))
        assertTrue(eligible("COMICS","archive","chapter-10.cbz"))
        assertFalse(DownloadConsentPolicy.automaticAllowed("COMICS",true))
        assertFalse(eligible("COMICS","archive","chapter-10.rar"))
        assertTrue(eligible("ASSETS","archive","models.zip"))
        assertTrue(eligible("GAMES","apk","game.apk"))
        assertTrue(eligible("VIDEOS","video","full.mp4"))
        assertFalse(eligible("ARTWORK","image","preview.jpg"))
    }

    @Test fun creatorPostDownloadsExplicitAttachmentsNotPreviewImages(){
        val doc=Jsoup.parse("""<html><main><article>
            <a href="/images/thumb.jpg"><img src="/images/thumb-small.jpg">Preview</a>
            <a href="/images/sample.jpg">Sample portrait</a>
            <div class="attachments">
              <a href="/files/complete-artwork.png">Original illustration</a>
              <a href="/files/creator-pack.zip">Complete image pack</a>
            </div>
            <a download href="/files/character.glb">Character model</a>
        </article></main></html>""","https://example.org/post/124")
        val source=IndexedItem("https://example.org/post/124","Creator work",
            null,"https://example.org/","CREATORS","creators",10L,false)
        val originals=SourceIndexParser.detailOriginals(doc,source,100L)
        assertEquals(setOf("https://example.org/files/complete-artwork.png",
            "https://example.org/files/creator-pack.zip",
            "https://example.org/files/character.glb"),originals.map{it.url}.toSet())
        assertTrue(originals.all{it.kind=="original" &&
            SourceIndexParser.autoOriginal(it)})
        val listing=SourceIndexParser.entries(doc,"https://example.org/",
            "CREATORS",100L)
        assertTrue(listing.none{it.kind=="original"})
        assertTrue(listing.none{it.kind=="image" &&
            SourceIndexParser.autoOriginal(it)})
    }

    @Test fun creatorDownloadButtonsExposeOriginalsWithoutOrdinaryLinks(){
        val doc=Jsoup.parse("""<main><article>
            <button data-download-url="/files/illustrations.zip"
                data-filename="illustrations.zip">Download pack</button>
            <div data-file-url="/files/high-res.jpg"
                data-filename="high-res.jpg">Original image</div>
            <img src="/images/poster.jpg">
        </article></main>""","https://example.org/post/125")
        val source=IndexedItem("https://example.org/post/125","Creator work",
            null,"https://example.org/","CREATORS","creators",10L,false)
        val files=SourceIndexParser.detailOriginals(doc,source,100L)
        assertEquals(2,files.size)
        assertTrue(files.all{it.kind=="original"})
        assertFalse(files.any{it.url.endsWith("poster.jpg")})
    }

    @Test fun genericCosplayDetailResolvesExplicitFullSizeImagesOnly(){
        val doc=Jsoup.parse("""<main><article>
          <a href="/album/40"><img src="/images/preview.jpg">Cover</a>
          <div class="gallery">
            <img src="/images/thumb-a.jpg" data-original="/images/full-a.jpg">
            <img src="/images/thumb-b.jpg" data-full="/images/full-b.png">
            <a download href="/albums/complete.zip">Complete album</a>
          </div>
        </article></main>""","https://example.org/album/40")
        val src=IndexedItem("https://example.org/album/40","Album 40",null,
            "https://example.org/","COSPLAY","cosplay",10L,false)
        val files=SourceIndexParser.detailOriginals(doc,src,100L)
        assertEquals(setOf("https://example.org/images/full-a.jpg",
            "https://example.org/images/full-b.png",
            "https://example.org/albums/complete.zip"),files.map{it.url}.toSet())
        assertTrue(files.all{it.kind=="original" && SourceIndexParser.autoOriginal(it)})
        assertFalse(files.any{it.url.contains("thumb")||it.url.contains("preview")})
    }

    @Test fun genericGalleryListingImagesAreNotMistakenForOriginals(){
        val doc=Jsoup.parse("""<main><article>
          <a href="/albums/1"><img src="/images/thumb-1.jpg">Album One</a>
        </article></main>""","https://example.org/")
        val indexed=SourceIndexParser.entries(doc,"https://example.org/","COSPLAY",100L)
        assertEquals(1,indexed.size)
        assertFalse(indexed.any{SourceIndexParser.autoOriginal(it)})
        val detail=SourceIndexParser.detailOriginals(doc,IndexedItem(
            "https://example.org/albums/1","Album One",null,
            "https://example.org/","COSPLAY","cosplay",10L,false),100L)
        assertTrue(detail.isEmpty())
    }

    @Test fun signedCreatorAttachmentUsesExplicitFilenameForType(){
        val doc=Jsoup.parse("""<main><article>
            <a download="artwork-pack.zip" href="https://cdn.example.org/file/9271?token=a1">
                Download pack</a>
        </article></main>""","https://example.org/post/789")
        val src=IndexedItem("https://example.org/post/789","Creator release",null,
            "https://example.org/","CREATORS","creators",10L,false)
        val files=SourceIndexParser.detailOriginals(doc,src,100L)
        assertEquals(1,files.size)
        assertEquals("artwork-pack.zip",files[0].title)
        assertEquals("original",files[0].kind)
        assertTrue(SourceIndexParser.autoOriginal(files[0]))
    }
    @Test fun signedBookAndComicDownloadControlsRetainOutputFormats(){
        val html="""<main><article>
            <a download="book.epub" href="https://cdn.example.org/api/file/1">Book</a>
            <a download="chapter.zip" href="https://cdn.example.org/api/file/2">Chapter</a>
        </article></main>"""
        fun source(area:String)=IndexedItem("https://example.org/post/2","Work",
            null,"https://example.org/",area,area.lowercase(),10L,false)
        val books=SourceIndexParser.detailOriginals(
            Jsoup.parse(html,"https://example.org/post/2"),source("BOOKS"),100L)
        val comics=SourceIndexParser.detailOriginals(
            Jsoup.parse(html,"https://example.org/post/2"),source("COMICS"),100L)
        assertEquals(listOf("book.epub"),books.map{it.title})
        assertEquals(listOf("chapter.zip"),comics.map{it.title})
        assertEquals("book.epub",SourceIndexParser.publisherBookName(books.single()))
        assertEquals("chapter.zip",SourceIndexParser.publisherBookName(comics.single()))
        assertFalse(SourceIndexParser.autoOriginal(books.single()))
        assertFalse(SourceIndexParser.autoOriginal(comics.single()))
    }

    @Test fun namedOpaqueControlsStayOnTheExactPostAndDoNotPromoteAWatch(){
        val page="https://example.org/post/a%2Fb?index=2"
        val source=IndexedItem(page,"Volume",null,"https://example.org/series","COMICS","comics",1L,false)
        val html="""<main>
          <button data-filename="Chapter 12.zip" data-download-url="?files=3&amp;files=1">Read</button>
          <a download="wrong.zip" href="/books/wrong.rar">Wrong concrete type</a>
          <a download="different.zip" href="/api/a%2Fb?files=3">Different escaped path</a>
          <a download="session.zip" href="/api/b?token=temporary">Transient</a>
          <a download="fragment.zip" href="/api/b#choice">Fragment</a>
          <a download="../alias.zip" href="/api/c">Not a basename</a>
          <a download="blocked.zip" href="/api/d" disabled>Not available</a>
          <aside><a href="/api/e" download="related.zip">Other series</a></aside>
          <a href="/api/f">Title alone.zip</a>
        </main>"""
        val originals=SourceIndexParser.detailOriginals(Jsoup.parse(html,page),source,123L)
        assertEquals(2,originals.size)
        val sessionOnly=originals.single{it.url.endsWith("?token=temporary")}
        assertNull(SourceIndexParser.publisherBookName(sessionOnly))
        assertNull(SourceIndexParser.publicCard(sessionOnly))
        assertFalse(originals.any{it.url.contains("/api/a%2Fb")})
        val file=originals.mapNotNull(SourceIndexParser::publicCard).single()
        assertEquals("https://example.org/post/a%2Fb?files=3&files=1",file.url)
        assertEquals("Chapter 12.zip",file.filename)
        assertEquals("Chapter 12.zip",SourceIndexParser.publisherBookName(file))
        assertFalse(SourceIndexParser.autoOriginal(file))
        assertTrue(SourceIndexParser.detailOriginals(Jsoup.parse(html,"https://example.org/post/other"),source,123L).isEmpty())
        val conflict="""<main><a download="A.zip" href="/api/4"></a><a download="B.zip" href="/api/4"></a></main>"""
        assertThrows(IllegalArgumentException::class.java){
            SourceIndexParser.detailOriginals(Jsoup.parse(conflict,page),source,124L)
        }
    }

    @Test fun bookReferrerKeepsOnlyAnExactSameOriginPath(){
        val page="https://example.org/post/a%2Fb%3F%25?choices=3&choices=1#preview"
        assertEquals("https://example.org/post/a%2Fb%3F%25",
            ResourceDownloads.privacyReferer("https://example.org:443/api/8",page))
        assertEquals("https://example.org/",ResourceDownloads.privacyReferer("https://cdn.example.org/api/8",page))
        assertEquals("https://example.org/",ResourceDownloads.privacyReferer("https://example.org:8443/api/8",page))
        assertNull(ResourceDownloads.privacyReferer("http://example.org/api/8",page))
    }

    @Test fun registeredComicKeepsAnExactCbzForIndividualSelection(){
        val base="https://example.org/"
        val exact=base+"issue.CBZ?page=2"
        val listing=Jsoup.parse("""<main><a href="/issue.CBZ?page=2">Issue one</a></main>""",base)
        val card=SourceIndexParser.entries(listing,base,"COMICS",10L).single()
        assertEquals(exact,card.url)
        assertEquals("archive",card.kind)
        assertTrue(SourceIndexParser.autoOriginal(card))
        assertFalse(DownloadConsentPolicy.automaticAllowed("COMICS",true))
        assertEquals("issue.CBZ",SourceIndexParser.stagingFilename(card.copy(title="Stale title.zip")))
        assertNotEquals("archive",SourceIndexParser.kind(exact,"GAMES"))
        val post=base+"posts/issue-one"
        val detail=Jsoup.parse("""<main><article>
            <a href="/issue.CBZ?page=2">Full edition</a>
            <a href="/issue-sample.cbz" download>Sample archive</a>
            <a href="/foreign.rar" download="Misleading.cbz">Other format</a>
            <a href="/opaque/edition" download="Hidden.cbz">Unknown file</a>
            <a href="/different.cbz#page=1" download>Preview fragment</a>
        </article></main>""",post)
        val source=IndexedItem(post,"Issue one",null,base,"COMICS","comics",10L,false)
        val original=SourceIndexParser.detailOriginals(detail,source,11L).single()
        assertEquals(exact,original.url)
        assertEquals("archive",original.kind)
        assertNull(original.publisherBook)
        assertTrue(SourceIndexParser.autoOriginal(original))
    }

    @Test fun stagingKeepsTheDeclaredTypeWithinTheByteBudget(){
        fun original(path:String,title:String,kind:String)=SourceIndexParser.stagingFilename(IndexedItem(
            "https://example.org/files/"+path,title,null,"https://example.org/","STUDIO",kind,2L,false))
        assertEquals("actual.zip",original("actual.zip","wrong.rar","archive"))
        val long=original("a".repeat(160)+".motion3.json","Motion","creative")
        assertTrue(long.length<=100&&long.endsWith(".motion3.json"))
        val unicode=original("本".repeat(150)+".epub","Novel","epub")
        assertTrue(unicode.startsWith("本")&&unicode.endsWith(".epub")&&unicode.toByteArray().size<=180)
    }

    @Test fun privatePreviewsAndCaptionsDoNotTurnIntoCatalogueReceipts(){
        val selected=IndexedItem("https://example.org/post/7?choice=1&choice=2",
            "Caption https://example.org/media?id=3&access_token=temporary",
            "https://example.org/preview.jpg?X-Amz-Signature=temporary","https://example.org/series",
            "ARTWORK","artwork",77L,false)
        val saved=checkNotNull(SourceIndexParser.publicCard(selected))
        assertEquals(selected.url,saved.url)
        assertNull(saved.preview)
        assertFalse(saved.title.contains("temporary"))
        assertNull(SourceIndexParser.publicCard(selected.copy(url=selected.url+"&sig=temporary")))
        assertNull(SourceIndexParser.publicCard(selected.copy(url=selected.url+"&%2574oken=temporary")))
    }

    @Test fun galleriesWithHundredsOfOriginalsAreNotSilentlyTruncatedAt150(){
        val html=buildString{
            append("<main><article><div class='gallery'>")
            for(i in 1..275)
                append("<img src='/thumbs/p$i.jpg' data-original='/full/p$i.jpg'>")
            append("</div></article></main>")
        }
        val doc=Jsoup.parse(html,"https://example.org/gallery/275")
        val src=IndexedItem("https://example.org/gallery/275","Gallery 275",
            null,"https://example.org/","COSPLAY","cosplay",100L,false)
        val files=SourceIndexParser.detailOriginals(doc,src,100L)
        assertEquals(275,files.size)
        assertEquals(275,files.map{it.url}.toSet().size)
        assertTrue(files.all{it.kind=="original" &&
            SourceIndexParser.autoOriginal(it)})
    }

    @Test fun specialistTypesAreIndexableWithoutDownloadingThumbnails(){
        val checks=mapOf(
            "https://example.org/model.pmx" to "model",
            "https://example.org/motion.vmd" to "model",
            "https://example.org/character.model3.json" to "creative",
            "https://example.org/layers.psd" to "creative",
            "https://example.org/story.rpa" to "mod",
            "https://example.org/voice.flac" to "audio")
        for((url,kind) in checks)
            assertEquals(url,kind,SourceIndexParser.kind(url,"ASSETS"))
        val original=IndexedItem("https://example.org/voice.flac","Audio",null,
            "https://example.org/","VOICE","audio",100L,false)
        assertTrue(SourceIndexParser.autoOriginal(original))
        val thumbnail=IndexedItem("https://example.org/poster.jpg","Preview",
            null,"https://example.org/","STUDIO","image",100L,false)
        assertFalse(SourceIndexParser.autoOriginal(thumbnail))
    }


    @Test fun strictHistoryDoesNotTreatInvalidContinuationAsCompletion(){
        val base="https://example.org/catalog?page=2"
        val same=Jsoup.parse("""<a rel="next" href="?page=2">Next</a>""",base)
        assertThrows(IllegalStateException::class.java){SourceIndexParser.next(same,base,base,strict=true)}
        val skipped=Jsoup.parse("""<div class="pagination"><a href="?page=4">4</a></div>""",base)
        assertThrows(IllegalStateException::class.java){SourceIndexParser.next(skipped,base,base,strict=true)}
        val next=Jsoup.parse("""<a rel="next" href="?page=3">Next</a>""",base)
        assertEquals("https://example.org/catalog?page=3",SourceIndexParser.next(next,base,base,strict=true))
    }

    @Test fun genericCatalogueRetainsPublisherPathSelectionAndOpaqueContinuation(){
        val base="https://example.org/works?tag=a&tag=b"
        fun page(body:String)=SourceIndexParser.catalogueContinuation(Jsoup.parse(body,base),base,base)
        val next=page("""<a href="?tag=a&amp;tag=b&amp;after=A%2BB%3D"><span>Next page</span></a>""")
        assertEquals("$base&after=A%2BB%3D",next.address)
        assertFalse(next.blocked)
        assertTrue(page("""<a rel="next" href="?tag=b&amp;tag=a&amp;after=C">Next</a>""").blocked)
        assertTrue(page("""<a rel="next" href="/other?tag=a&amp;tag=b&amp;page=2">Next</a>""").blocked)
        assertTrue(page("""<button data-load-more>More</button>""").blocked)
        assertTrue(page("""<a class="next" href="?tag=a&amp;tag=b&amp;page=2">2</a>
            <link rel="next" href="?tag=a&amp;tag=b&amp;page=5">""").blocked)
        assertFalse(page("""<button data-load-more disabled>More</button>""").blocked)
        assertThrows(IllegalStateException::class.java){
            SourceIndexParser.catalogueContinuation(Jsoup.parse("<main/>","https://example.org/"),base,base)
        }
    }

    @Test fun genericOrdinalPagerDoesNotTreatAnUnrelatedPostNumberAsAnotherPage(){
        val base="https://example.org/catalog"
        val here="$base/paged/2/"
        val body="""<nav aria-label="Pagination">
            <a href="/post/482">482</a><a href="/catalog/paged/3/">3</a>
        </nav>"""
        val page=SourceIndexParser.catalogueContinuation(Jsoup.parse(body,here),base,here)
        assertEquals("$base/paged/3/",page.address)
        assertFalse(page.blocked)
    }

    @Test fun compactRenderedEvidenceDoesNotMergeSidebarOrDisabledControls(){
        val here="https://example.org/catalog"
        val view="""<aside><a class="next" href="?page=4">Next</a></aside>
            <nav class="pagination"><a href="?page=9" class="next" disabled>Next</a></nav>
            <main><button data-next-url="?after=a%2Bb">More</button></main>"""
        val page=SourceIndexParser.catalogueContinuation(Jsoup.parse(view,here),here,here)
        assertEquals("$here?after=a%2Bb",page.address)
        assertFalse(page.blocked)
        val marker=Jsoup.parse("""<span data-next-cursor="present"></span>""",here)
        assertTrue(SourceIndexParser.catalogueContinuation(marker,here,here).blocked)
    }

}
