package com.azrael.pixivdumpsync

import com.azrael.galleryflow.EntityRecord
import com.azrael.galleryflow.GalleryRequestScope
import com.azrael.galleryflow.KyoraSelectedGalleryIdentity
import com.azrael.galleryflow.SourceId
import com.azrael.galleryflow.GalleryRequestLedger
import com.azrael.galleryflow.SyncMode
import org.junit.Assert.*
import org.junit.Test

class RemovedGallerySourcePolicyTest {
    @Test fun exactAliasesAreNotNewModuleCandidatesAndOtherPublishersAreUnaffected(){
        val file="https://files.example.org/fixture.webp"
        val aliases=listOf("https://m.Fr.PornPics.Com./", "https://pic.pirnpics.com/",
            "https://en.girlstop.info/", "https://cdn.girlstop.top/", "https://content9.erosberry.com/")
        for(address in aliases){
            val site=IndexedSource(address,"Previously registered","ARTWORK",true,"saved-page",12L,null,1,
                AdultGalleryActions.INDEX_ADAPTER)
            assertTrue(address,RegistrationMedia.removedGallerySource(address))
            assertFalse(RegistrationMedia.mayRegisterWebsite(address,"ARTWORK"))
            assertFalse(RegistrationMedia.mayPlace(site,"ARTWORK"))
            assertFalse(RegistrationMedia.catalogueRecipe(site))
            assertFalse(RegistrationMedia.catalogueResult(address,null,file,"original",null,false))
            assertFalse(RegistrationMedia.catalogueResult("https://other.example.org/","ARTWORK",file,"original",address,false))
            assertFalse(AdultGalleryActions.automaticCatalogAllowed(address))
            assertEquals("saved-page",site.cursor)
        }
        for(address in listOf("https://pornpics.com.example.org/","https://notpornpics.com/",
            "https://example.org/?near=girlstop.info","https://pixiv.net/","https://everia.club/cosplay-gallery/")){
            assertFalse(address,RegistrationMedia.removedGallerySource(address))
            assertTrue(RegistrationMedia.mayRegisterWebsite(address,"ARTWORK"))
            assertTrue(RegistrationMedia.catalogueResult(address,"ARTWORK",file,"original",null,false))
            assertTrue(AdultGalleryActions.automaticCatalogAllowed(address))
        }
    }

    @Test fun oldSelectedAlbumReceiptsKeepTheirExactProviderAndIdentity(){
        val legacyRoot="https://www.pornpics.com/"
        val album="https://www.pornpics.com/galleries/fixture-123/"
        val oldListing=GalleryRequestLedger.Request(SyncMode.BACKFILL,"saved-id","pornpics.com",siteSource="generic")
        val savedAlbum=oldListing.copy(albumUrl=album,albumTitle="Saved exact title")
        assertTrue(oldListing.suppressedListing)
        assertFalse(savedAlbum.suppressedListing)
        assertFalse(savedAlbum.retired)
        assertTrue(AdultGalleryActions.isAlbum(legacyRoot,album))
        assertTrue(SiteControls.sameRegistration(legacyRoot,"https://pornpics.com"))
        assertFalse(SiteControls.sameRegistration(legacyRoot,album))
        assertEquals(album,savedAlbum.albumUrl)
        assertEquals("generic",savedAlbum.siteSource)
        assertEquals("saved-id",savedAlbum.entityId)
        assertFalse(oldListing.copy(siteHost="everia.club").suppressedListing)
        val retained=EntityRecord(SourceId.GENERIC,"saved-id","Saved site",legacyRoot,"site",
            true,true,"original-boundary",22L,null)
        val unrelated=retained.copy(entityId="another-id",canonicalUrl="https://everia.club/cosplay-gallery/")
        assertEquals(listOf(unrelated),GalleryRequestScope.select(listOf(retained,unrelated),null,null,null){true})
        assertThrows(IllegalArgumentException::class.java){
            GalleryRequestScope.select(listOf(retained),"saved-id","pornpics.com","generic"){true}
        }
        assertEquals(retained,KyoraSelectedGalleryIdentity.parent(listOf(unrelated,retained),"saved-id",album,
            "pornpics.com","generic"))
    }
}
