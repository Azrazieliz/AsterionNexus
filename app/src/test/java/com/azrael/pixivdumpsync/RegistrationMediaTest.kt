package com.azrael.pixivdumpsync

import com.asterion.videoflow.Watch
import com.asterion.videoflow.videoWatchPage
import com.azrael.galleryflow.MediaKind
import org.junit.Assert.*
import org.junit.Test

/** Only installed registry metadata and neutral in-memory rows. No network,
 * media, authentication, downloader or background worker is involved. */
class RegistrationMediaTest {
    private val photos=AlohaSources.all.filter{it.name in setOf("ErosBerry","GirlsTop","PornPics")}

    @Test fun existingImageRegistrationsDoNotBecomeVideoDefaults(){
        assertEquals(44,AlohaSources.all.size)
        assertEquals(3,photos.size)
        assertEquals(photos,AlohaSources.all.filter{it.mediaKind==MediaKind.IMAGE})
        for(site in photos){
            assertEquals(AlohaArea.ADULT,site.area)
            assertFalse(site.videoDefault)
            assertTrue(RegistrationMedia.legacyPhotoWatch(site.url))
            assertTrue(RegistrationMedia.legacyPhotoWatch(site.url.trimEnd('/')))
            assertTrue(RegistrationMedia.legacyPhotoWatch(site.url.uppercase()))
        }
        assertEquals(20,AlohaSources.by(AlohaArea.ADULT).count{it.videoDefault})
        assertEquals(5,AlohaSources.by(AlohaArea.HENTAI).count{it.videoDefault})
        assertEquals("Porn",AdaptiveProviderRouting.modules["ADULT"])
    }

    @Test fun placementAndTransferRecipeStayIndependent(){
        val saved=IndexedSource(photos.first().url,"Photos","ADULT",false,"page:6",280L,
            null,8,AdultGalleryActions.INDEX_ADAPTER,false,4L,"ARTWORK")
        assertEquals("Artwork · Image",AdaptiveProviderRouting.registrationLabel(saved))
        assertEquals("Porn · Image",AdaptiveProviderRouting.registrationLabel(saved.copy(moduleArea="ADULT")))
        assertEquals("Porn · Video",AdaptiveProviderRouting.registrationLabel(
            saved.copy(url="https://video.invalid/",adapter="native",moduleArea="ADULT")))
        assertFalse(saved.enabled)
        assertEquals("page:6",saved.cursor)
        assertEquals(4L,saved.historyEpoch)
    }

    @Test fun neverGuessFromANameOrAHostSubstring(){
        for(site in photos){
            val key=RegistrationMedia.key(site.url)
            assertFalse(RegistrationMedia.photoPublisher("https://$key.invalid/"))
            assertFalse(RegistrationMedia.photoPublisher("https://$key@news.invalid/"))
            assertFalse(RegistrationMedia.photoPublisher("https://news.invalid/?site=$key"))
            assertFalse(RegistrationMedia.legacyPhotoWatch(site.url+"chosen-channel"))
        }
        assertFalse(RegistrationMedia.legacyPhotoWatch("not a uri"))
        assertNull(RegistrationMedia.kind("https://neutral.invalid/","ARTWORK"))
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
