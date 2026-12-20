package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusProviderDispatchTest {
    @Test fun exactMagnetAndDescriptorUseNativeTorrentSelection(){
        assertEquals(NexusProviderDispatch.Route.TORRENT,NexusProviderDispatch.route("magnet:?xt=urn:btih:0123456789012345678901234567890123456789","GAMES","",null,false))
        assertEquals(NexusProviderDispatch.Route.TORRENT,NexusProviderDispatch.route("https://example.org/archive.torrent","GAMES","",null,false))
    }
    @Test fun existingQueueIsNotResubmitted(){
        assertEquals(NexusProviderDispatch.Route.ALREADY_TRACKED,NexusProviderDispatch.route("https://example.org/book.epub","BOOKS","",null,true))
    }
    @Test fun galleryDoesNotBecomeIsolatedImage(){
        assertEquals(NexusProviderDispatch.Route.GALLERY,NexusProviderDispatch.route("https://example.org/gallery/1","COSPLAY","image",null,false))
    }
    @Test fun wikisourceExportUsesVerifiedDirectStaging(){
        val url="https://ws-export.wmcloud.org/?lang=en&format=epub&page=Example"
        assertEquals(NexusProviderDispatch.Route.PUBLIC_FILE,
            NexusProviderDispatch.route(url,"BOOKS","epub","Example.epub",false))
        assertEquals(NexusProviderDispatch.Route.AUTHORIZED_ITEM,
            NexusProviderDispatch.route(url+"&token=secret","BOOKS","epub","Example.epub",false))
    }
    @Test fun selectedFileUsesContentDestinationRatherThanCurrentScreen(){
        val routing=com.azrael.pixivdumpsync.SelectedOriginalDestination
        val book="https://example.org/book.epub?access_token=example"
        assertEquals("BOOKS",routing.areaForUrl(book,"VIDEOS"))
        assertEquals(NexusProviderDispatch.Route.PUBLIC_FILE,
            NexusProviderDispatch.route(book,"VIDEOS","video",null,false))
        assertEquals("AUDIO",routing.areaForUrl("https://example.org/song.flac","ARTWORK"))
        assertEquals("ASSETS",routing.areaForUrl("https://example.org/model.blend","BOOKS"))
        assertNull(routing.areaForUrl("https://example.org/unknown.zip",""))
        // The owner removed the separate Creators acquisition module.
        // An ambiguous archive needs an actual supported destination.
        assertNull(routing.areaForUrl("https://example.org/unknown.zip","CREATORS"))
        assertEquals("ASSETS",routing.areaForUrl("https://example.org/unknown.zip","ASSETS"))
        assertEquals("COMICS",routing.areaForUrl("https://example.org/unknown.zip","COMICS"))
        assertEquals("MMD",routing.areaForUrl("https://example.org/motion.vmd",""))
    }
    @Test fun nestedNativeFolderLabelsRetainTheirConfiguredPublicationCategory(){
        val routing=com.azrael.pixivdumpsync.CloudOriginalRouting
        for(area in listOf("MMD","LIVE2D","STUDIO","ANIMATION")){
            assertEquals("assets",routing.category(com.azrael.pixivdumpsync.ModuleOriginalAgents.folder(area)))
        }
        assertEquals("audio",routing.category(com.azrael.pixivdumpsync.ModuleOriginalAgents.folder("VOICE")))
        assertEquals("games",routing.category(com.azrael.pixivdumpsync.ModuleOriginalAgents.folder("MODS")))
        assertEquals("koikatsu",routing.category(com.azrael.pixivdumpsync.ModuleOriginalAgents.folder("KOIKATSU")))
    }
    @Test fun removedGalleryCannotStartNewTransferThroughANeutralCdn(){
        val file="https://cdn.example.org/file.webp"
        for(publisher in listOf("https://m.fr.pornpics.com/", "https://pic.pirnpics.com/",
            "https://en.girlstop.info/", "https://cdn.girlstop.top/", "https://content9.erosberry.com/")){
            assertEquals(com.azrael.pixivdumpsync.RegistrationMedia.GALLERY_SOURCE_REMOVED,
                assertThrows(IllegalArgumentException::class.java){
                    NexusProviderDispatch.route(file,"ARTWORK","original",null,false,indexedPublisher=publisher)
                }.message)
            assertEquals(NexusProviderDispatch.Route.ALREADY_TRACKED,
                NexusProviderDispatch.route(file,"ARTWORK","original",null,true,indexedPublisher=publisher))
        }
        assertEquals(NexusProviderDispatch.Route.PUBLIC_FILE,
            NexusProviderDispatch.route(file,"ARTWORK","original",null,false,indexedPublisher="https://www.pixiv.net/"))
    }

    @Test fun nonHttpsIsRejected(){
        assertThrows(IllegalArgumentException::class.java){NexusProviderDispatch.route("http://example.org/file.zip","ASSETS","",null,false)}
    }

    @Test fun exactVideoWithQueryRetainsVideoFlowButFragmentIsNotQueued() {
        val original="https://media.example.org/Box%20Set/exact.mp4?token=redacted%2Btest"
        assertEquals(NexusProviderDispatch.Route.WEB_VIDEO,
            NexusProviderDispatch.route(original,"VIDEOS","video",null,false))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java){
            NexusProviderDispatch.route(original+"#t=45","VIDEOS","video",null,false)
        }
    }

    private fun assertExactWatch(whole:String,route:NexusProviderDispatch.Route){
        assertEquals(route,NexusProviderDispatch.route(whole,"VIDEOS","video",null,false))
        for(anchor in listOf("#details","#note=highlight%26t=45"))
            assertEquals(route,NexusProviderDispatch.route(whole+anchor,"VIDEOS","video",null,false))
        for(fragment in listOf("#t=45,52","#xywh=0,0,9,9&%74=npt:45")){
            val refused=assertThrows(IllegalArgumentException::class.java){
                NexusProviderDispatch.route(whole+fragment,"VIDEOS","video",null,false)
            }
            assertEquals("Choose the complete video file, not a fragment.",refused.message)
        }
    }

    @Test fun exactExtensionlessWebWatchCannotExpandATimedExcerpt(){
        val generic="https://video.example.org/watch/example?edition=2&sig=redacted%2Bfixture"
        assertExactWatch(generic,NexusProviderDispatch.Route.WEB_VIDEO)
        assertEquals(NexusProviderDispatch.Route.WEB_VIDEO,
            NexusProviderDispatch.route(generic+"&t=30","VIDEOS","video",null,false))
    }

    @Test fun exactNativeWatchCannotExpandATimedExcerpt(){
        assertExactWatch("https://www.eporner.com/video-example/Exact-title/",NexusProviderDispatch.Route.NATIVE_VIDEO)
    }

    @Test fun neutralCdnCannotMoveAPicturePublishersCardIntoVideoFlow(){
        val origin="https://www.pixiv.net/artworks/42"
        val file="https://cdn.example.org/item/exact.mp4?edition=2"
        val extensionless="https://cdn.example.org/item/43?id=1"
        for((url,area) in listOf(file to "VIDEOS",extensionless to "HENTAI",extensionless to "ARTWORK")){
            val blocked=assertThrows(IllegalArgumentException::class.java){
                NexusProviderDispatch.route(url,area,"video",null,false,recordedOrigin=origin)
            }
            assertEquals(com.azrael.pixivdumpsync.RegistrationMedia.PICTURE_WEBSITE,blocked.message)
        }
        assertEquals(NexusProviderDispatch.Route.WEB_VIDEO,
            NexusProviderDispatch.route(file,"VIDEOS","video",null,false,
                recordedOrigin="https://notfans.com/posts/example"))
        assertEquals(NexusProviderDispatch.Route.WEB_VIDEO,
            NexusProviderDispatch.route(file,"VIDEOS","video",null,false,
                recordedOrigin="https://pixiv.net.publisher.example.org/story"))
        assertEquals(NexusProviderDispatch.Route.PUBLIC_FILE,
            NexusProviderDispatch.route("https://cdn.example.org/item/exact.webp","ARTWORK","original",null,false,
                recordedOrigin=origin))
        assertEquals(NexusProviderDispatch.Route.GALLERY,
            NexusProviderDispatch.route("https://example.org/gallery/example","COSPLAY","gallery",null,false,
                recordedOrigin="https://example.org/"))
    }

    @Test fun photoPublisherStillBlocksVideoWithANeutralExactReferrer(){
        val url="https://cdn.example/selected/exact.mp4?edition=2"
        val referrer="https://cdn.example/selected?view=full"
        assertThrows(IllegalArgumentException::class.java){
            NexusProviderDispatch.route(url,"VIDEOS","video",null,false,
                recordedOrigin=referrer,indexedPublisher="https://www.pixiv.net/artworks/42")
        }
        assertEquals(NexusProviderDispatch.Route.WEB_VIDEO,
            NexusProviderDispatch.route(url,"VIDEOS","video",null,false,
                recordedOrigin=referrer,indexedPublisher="https://notfans.com/posts/example"))
    }

    @Test fun staleCatalogueFilenameCannotTurnAnImageIntoAVideoDownload(){
        val routing=com.azrael.pixivdumpsync.SelectedOriginalDestination
        val url="https://media.example.org/Art/original%20page.webp?token=redacted"
        val stale="Stale title.mp4"
        assertEquals(NexusProviderDispatch.Route.PUBLIC_FILE,
            NexusProviderDispatch.route(url,"VIDEOS","video",stale,false))
        assertEquals(NexusProviderDispatch.Route.PUBLIC_FILE,
            NexusProviderDispatch.route(url,"VIDEOS","torrent","Stale title.torrent",false))
        val filename=routing.filenameForSelection(url,stale,"Fallback")
        assertEquals("original page.webp",filename)
        assertEquals("ARTWORK",routing.areaForName(filename,"VIDEOS"))
        assertEquals("Curated title.WEBP",routing.filenameForSelection(url,"Curated title.WEBP","Fallback"))
        assertEquals("download.epub",routing.filenameForSelection(
            "https://example.org/download.epub","Page.jpg","Fallback"))
        assertEquals("Collected edition.epub",routing.filenameForSelection(
            "https://ws-export.wmcloud.org/?lang=en&format=epub&page=Example","Collected edition.epub","Fallback"))
    }
}
