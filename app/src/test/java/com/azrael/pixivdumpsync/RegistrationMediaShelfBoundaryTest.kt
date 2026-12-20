package com.azrael.pixivdumpsync

import com.azrael.galleryflow.MediaKind
import org.junit.Assert.*
import org.junit.Test

class RegistrationMediaShelfBoundaryTest {
    private val video=listOf("VIDEOS","ADULT","HENTAI")
    private val gallery="https://gallery.cosplaytele.com/albums/example"
    private val cover="https://publisher.invalid/cover%2EJPG?edition=2"
    private val mixed="https://pimpbunny.com/videos/chosen"
    private val movie="https://cdn.cosplaytele.com/selected/full.mp4?edition=2"

    @Test fun everyVideoShelfRejectsPictureRegistrationsAndProjectsOldOnesIntoTheirPictureShelf(){
        for(area in video){
            assertFalse(RegistrationMedia.mayRegisterWebsite(gallery,area))
            assertFalse(RegistrationMedia.mayRegisterWebsite(cover,area))
            assertEquals("COSPLAY",RegistrationMedia.module(gallery,area,"native",area))
            assertEquals("ARTWORK",RegistrationMedia.module(cover,area,"native",area))
            assertEquals(MediaKind.IMAGE,RegistrationMedia.kind(gallery,area))
            assertEquals("COSPLAY",RegistrationMedia.module("https://exact.invalid/custom", "COSPLAY", "adaptive", area))
            assertEquals(area,RegistrationMedia.module(mixed,area,"native",area))
            assertTrue(RegistrationMedia.mayRegisterWebsite(mixed,area))
        }
        assertTrue(RegistrationMedia.mayRegisterWebsite(gallery,"COSPLAY"))
        assertEquals("PORTRAITS",RegistrationMedia.module(gallery,"HENTAI","native","PORTRAITS"))
        assertEquals(setOf("COSPLAY","VIDEOS","ADULT","HENTAI"),RegistrationMedia.cataloguePlacements(setOf("COSPLAY")))
        assertEquals(setOf("HENTAI"),RegistrationMedia.cataloguePlacements(setOf("HENTAI")))
    }

    @Test fun theExactGalleryOriginCannotBecomeAVideoThroughANeutralHost(){
        val page="https://neutral.invalid/watch/example"
        assertTrue(RegistrationMedia.pictureResult(page,"provider_video",gallery))
        for(area in video){
            assertFalse(RegistrationMedia.catalogueResult(mixed,area,page,"provider_video",gallery,false))
            assertFalse(RegistrationMedia.catalogueResult(mixed,area,cover,"video",mixed,false))
            assertTrue(RegistrationMedia.catalogueResult(mixed,area,page,"video",mixed,false))
        }
        assertTrue(RegistrationMedia.catalogueResult(gallery,"COSPLAY",page,"provider_album",gallery,false))
        assertFalse(RegistrationMedia.catalogueResult(gallery,null,page,"provider_video",gallery,true))
    }

    @Test fun classificationDoesNotDisallowAnExplicitMovieAttachmentFromAMixedGallery(){
        assertFalse(RegistrationMedia.pictureResult(movie,"video",gallery))
        assertTrue(RegistrationMedia.mayUseModule(movie,"VIDEOS"))
        assertTrue(RegistrationMedia.catalogueResult(mixed,"VIDEOS",movie,"video",gallery,false))
        assertTrue(RegistrationMedia.pictureResult(movie,"video","https://pornpics.com/photos/exact"))
        assertFalse(RegistrationMedia.pictureResult("https://notcosplaytele.com/post/movie","video"))
    }
}
