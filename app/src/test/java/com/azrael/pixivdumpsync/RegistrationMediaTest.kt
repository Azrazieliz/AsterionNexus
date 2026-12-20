package com.azrael.pixivdumpsync

import com.asterion.videoflow.Watch
import com.asterion.videoflow.videoWatchPage
import com.azrael.galleryflow.MediaKind
import org.junit.Assert.*
import org.junit.Test

/** Only installed registry metadata and neutral in-memory rows. No network,
 * media, authentication, downloader or background worker is involved. */
class RegistrationMediaTest {
    private val photos=listOf(
        AlohaSite("PornPics","https://www.pornpics.com/",AlohaArea.ARTWORK),
        AlohaSite("GirlsTop","https://en.girlstop.info/",AlohaArea.ARTWORK),
        AlohaSite("ErosBerry","https://erosberry.com/",AlohaArea.ARTWORK))

    @Test fun existingImageRegistrationsDoNotBecomeVideoDefaults(){
        assertEquals(41,AlohaSources.all.size)
        assertEquals(3,photos.size)
        assertTrue(AlohaSources.all.none{it.mediaKind==MediaKind.IMAGE})
        for(site in photos){
            assertEquals(AlohaArea.ARTWORK,site.area)
            assertFalse(AlohaSources.by(AlohaArea.ADULT,AlohaArea.VIDEOS,AlohaArea.HENTAI).contains(site))
            assertFalse(site.videoDefault)
            assertFalse(RegistrationMedia.videoWatchAddress(site.url))
            assertFalse(RegistrationMedia.videoWatchAddress(site.url.trimEnd('/')))
            assertFalse(RegistrationMedia.videoWatchAddress(site.url.uppercase()))
        }
        assertEquals(20,AlohaSources.by(AlohaArea.ADULT).count{it.videoDefault})
        assertEquals(5,AlohaSources.by(AlohaArea.HENTAI).count{it.videoDefault})
        assertEquals("Porn",AdaptiveProviderRouting.modules["ADULT"])
    }

    @Test fun placementAndTransferRecipeStayIndependent(){
        val saved=IndexedSource(photos.first().url,"Photos","ADULT",false,"page:6",280L,
            null,8,AdultGalleryActions.INDEX_ADAPTER,false,4L,"ARTWORK")
        assertEquals("Artwork · Image",AdaptiveProviderRouting.registrationLabel(saved))
        val legacy=saved.copy(moduleArea="ADULT")
        val normalized=legacy.copy(moduleArea=RegistrationMedia.module(legacy.url,legacy.area,legacy.adapter,legacy.moduleArea))
        assertEquals("Artwork · Image",AdaptiveProviderRouting.registrationLabel(normalized))
        assertEquals("Porn · Video",AdaptiveProviderRouting.registrationLabel(
            saved.copy(url="https://video.invalid/",adapter="native",moduleArea="ADULT")))
        assertFalse(saved.enabled)
        assertEquals("page:6",saved.cursor)
        assertEquals(4L,saved.historyEpoch)
    }

    @Test fun picturePlacementPreservesExactOriginalStateWithoutPromotingLegacyVideoLabels(){
        val wrong=IndexedSource("https://m.erosberry.com/photos?before=one","Photos","VIDEOS",false,
            "saved-cursor",555L,"Earlier check",100,AdultGalleryActions.INDEX_ADAPTER,false,3,"VIDEOS")
        fun project(site:IndexedSource)=site.copy(moduleArea=RegistrationMedia.module(
            site.url,site.area,site.adapter,site.moduleArea))
        val repaired=project(wrong)
        assertEquals(wrong.copy(moduleArea="ARTWORK"),repaired)
        assertFalse(RegistrationMedia.nativeArtworkWebsite(repaired))
        assertFalse(RegistrationMedia.mayPlace(repaired,"VIDEOS"))
        assertEquals("PORTRAITS",RegistrationMedia.module(wrong.url,wrong.area,wrong.adapter,"PORTRAITS"))

        val custom=wrong.copy(url="https://publisher.invalid/exact-gallery",adapter="adaptive",area="COSPLAY")
        assertEquals(custom.copy(moduleArea="COSPLAY"),project(custom))
        assertFalse(RegistrationMedia.videoPanel(project(custom)))
        val file=wrong.copy(url="https://publisher.invalid/cover%2EJPG",adapter="native")
        assertEquals("ARTWORK",project(file).moduleArea)
        assertEquals(setOf("ARTWORK","VIDEOS","ADULT","HENTAI"),RegistrationMedia.cataloguePlacements(setOf("ARTWORK")))
        assertEquals(setOf("VIDEOS"),RegistrationMedia.cataloguePlacements(setOf("VIDEOS")))

        val genuine=wrong.copy(url="https://publisher.invalid/videos",adapter="native")
        assertTrue(RegistrationMedia.videoRecipe(genuine))
        assertTrue(RegistrationMedia.videoPanel(project(genuine)))
        val moved=genuine.copy(moduleArea="ARTWORK")
        assertTrue(RegistrationMedia.videoRecipe(moved))
        assertFalse(RegistrationMedia.videoPanel(moved))
    }

    @Test fun exclusivePhotoHostsStayOutOfEveryVideoModuleWithoutRewritingHistory(){
        val videoAreas=listOf("ADULT","VIDEOS","HENTAI")
        val urls=listOf("https://m.Fr.PornPics.Com./watch/post","https://nl.GirlsTop.info/video/example.mp4",
            "https://cdn.girlstop.top/photos/example.avif","https://cdn.EROSBERRY.com/videos/post")
        for(url in urls){
            assertTrue(url,RegistrationMedia.pictureOnlyPublisher(url))
            assertTrue(url,RegistrationMedia.pictureResult(url,"video"))
            assertTrue(url,RegistrationMedia.pictureResult("https://cdn.invalid/file.mp4","video",url))
            val saved=IndexedSource(url,"Saved pictures","ADULT",true,"same cursor",813L,null,17,"native",false,8L)
            for(module in videoAreas){
                assertEquals("ARTWORK",RegistrationMedia.module(url,saved.area,saved.adapter,module))
                assertFalse(RegistrationMedia.mayPlace(saved,module))
                assertFalse(RegistrationMedia.mayRegisterWebsite(url,module))
            }
            assertFalse(RegistrationMedia.mayPlace(saved,"ARTWORK"))
            assertFalse(RegistrationMedia.mayRegisterWebsite(url,"ARTWORK"))
            assertFalse(RegistrationMedia.videoRecipe(saved))
            assertFalse(RegistrationMedia.videoCatalogue(saved))
            assertFalse(RegistrationMedia.catalogueRecipe(saved))
            assertFalse(RegistrationMedia.catalogueRecipe(saved.copy(adapter=AdultGalleryActions.INDEX_ADAPTER)))
            assertEquals("same cursor",saved.cursor)
        }
        for(url in listOf("https://erosberry.com.other.invalid/watch/post","https://notpornpics.com/album",
            "https://else.invalid/watch/post?label=girlstop.info","https://girlstop.info@else.invalid/")){
            assertFalse(url,RegistrationMedia.pictureOnlyPublisher(url))
            assertEquals("ADULT",RegistrationMedia.module(url,"ADULT","native","ADULT"))
        }
        assertTrue(RegistrationMedia.mayRegisterWebsite("https://notfans.com/","ADULT"))
    }

    @Test fun currentRegistrationFiltersStaleWatchesBeforePaging(){
        val photo=Watch(1L,"https://custom.invalid/artwork","Custom",true,0L,null)
        val video=photo.copy(id=2L,address="https://custom.invalid/videos")
        val registered=IndexedSource(photo.address,"Art","ARTWORK",true,null,0L,null,1,"adaptive")
        val page=videoWatchPage(0,1,eligible={row->
            row.address!=photo.address||RegistrationMedia.videoPanel(registered)
        }){after,count->listOf(photo,video).filter{it.id>after}.take(count)}
        assertEquals(listOf(video),page)
    }

    @Test fun neverGuessFromANameOrAHostSubstring(){
        for(site in photos){
            val key=RegistrationMedia.key(site.url)
            assertFalse(RegistrationMedia.photoPublisher("https://$key.invalid/"))
            assertFalse(RegistrationMedia.photoPublisher("https://$key@news.invalid/"))
            assertFalse(RegistrationMedia.photoPublisher("https://news.invalid/?site=$key"))
            assertFalse(RegistrationMedia.videoWatchAddress(site.url+"chosen-channel"))
        }
        assertFalse(RegistrationMedia.videoWatchAddress("not a uri"))
        assertNull(RegistrationMedia.kind("https://neutral.invalid/","ARTWORK"))
    }

    @Test fun legacyPhotoPathsAndPictureBookmarksDoNotBecomeVideoWatches(){
        val urls=photos.map{it.url+"gallery/page?start=20"}+listOf(
            "https://m.fr.pornpics.com/tags/favorites/",
            "https://buondua.net/albums/35",
            "https://www.cosplaytele.com/category/gallery/",
            "https://www.pixiv.net/artworks/1000",
            "https://publisher.invalid/watch/album%2ewebp")
        for(url in urls){
            assertFalse(url,RegistrationMedia.videoWatchAddress(url))
            assertFalse(url,com.asterion.videoflow.VideoWatchCommands.listing(url))
        }
        // Keep real mixed publishers, known aliases, and deliberate native
        // video listings. Do not infer the category from the host's words.
        for(url in listOf("https://notfans.com/","https://pimpbunny.com/",
            "https://en.xchina.co/","https://dsav.app/en","https://watchporn.to/models/chosen/",
            "https://photos-in-motion.invalid/feed")){
            assertTrue(url,com.asterion.videoflow.VideoWatchCommands.listing(url))
        }
        val thumbnails=urls.mapIndexed{i,url->Watch(i+1L,url,"Pictures",true,0L,null)}
        val video=Watch(thumbnails.size+1L,"https://notfans.com/","Video",true,0L,null)
        assertEquals(listOf(video),videoWatchPage(0,1){after,count->
            (thumbnails+video).filter{it.id>after}.take(count)
        })
    }

    @Test fun pictureLinksDoNotBecomeVideoHitsButMovieAttachmentsSurvive(){
        val photo="https://pornpics.com/watch/selected"
        val image="https://video.invalid/watch/photo.jpg"
        val attachment="https://cdn.cosplaytele.com/selected/full.mp4?edition=2"
        val actualVideo="https://notfans.com/watch/scene"
        for(url in listOf(photo,image,"https://buondua.net/post/55")){
            assertFalse(SearchRanking.isVideoUrl(url))
            assertFalse(com.asterion.videoflow.WebDiscovery.isVideoPage(url))
            assertFalse(SearchRanking.videoDiscoveryCandidate(
                RankedHit("Watch the full video",url,"Index",videoEvidence=true)))
        }
        assertFalse(RegistrationMedia.pictureResult(attachment,"video"))
        assertTrue(SearchRanking.isVideoUrl(attachment))
        assertTrue(SearchRanking.isVideoUrl(actualVideo))
        assertTrue(com.asterion.videoflow.VideoSiteProfiles.isVideoPage(
            "https://cosplaytele.com/selected-article/")) // explicit album add-on stays available
    }

    @Test fun legacyRowsCannotCrowdOutTheFirstVideoOrCorruptContinuation(){
        fun row(i:Int,url:String)=Watch(i.toLong(),url,"Neutral $i",i%2==0,i.toLong(),null,"cursor-$i")
        val rows=photos.mapIndexed{i,s->row(i+1,s.url)}+
            listOf(row(4,"https://listing.invalid/a"),row(5,"https://listing.invalid/b"))
        val reads=mutableListOf<Pair<Long,Int>>()
        fun page(after:Long,limit:Int)=videoWatchPage(after,limit){cursor,count->
            reads+=cursor to count
            rows.filter{it.id>cursor}.take(count)
        }
        assertEquals(listOf(rows[3]),page(0,1))
        assertEquals(listOf(0L to 1,1L to 1,2L to 1,3L to 1),reads)
        assertEquals(rows.takeLast(2),page(0,2))
        assertEquals(rows.takeLast(1),page(4,25))
        assertTrue(page(5,1).isEmpty())
        assertEquals("cursor-1",rows.first().cursor)
        assertFalse(rows.last().enabled)
    }

    @Test fun photoOnlyWatchesDoNotExposeVideoPanelAndBadKeysFailClosed(){
        val rows=photos.mapIndexed{i,s->Watch(i+1L,s.url,"Neutral",false,0L,null)}
        assertTrue(videoWatchPage(0,1){after,count->rows.filter{it.id>after}.take(count)}.isEmpty())
        assertTrue(runCatching{videoWatchPage(1,1){_,_->rows.take(1)}}.isFailure)
        assertTrue(runCatching{videoWatchPage(0,102){_,_->emptyList()}}.isFailure)
    }
}
