package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test

class GalleryOriginalSetPolicyTest {
    @Test fun selectedArchivesKeepTheirOwnMembersAcrossRescans(){
        val source=SourceId.COSPLAYTELE
        val url="https://example.test/archive.zip"
        val archive=MediaRef(source,"archive","album",0,url,url,url,kind=MediaKind.ARCHIVE)
        fun row(id:String,owner:String,path:String)=MediaRecord(source,id,owner,"site",0,
            path,"content://media/1","photo.jpg",TransferState.COMPLETE,null,null,null)
        val own=row("own","album","archive:"+url+"#photo.jpg")
        val foreign=row("foreign","other","archive:"+url+"#photo.jpg")
        val stale=row("stale","album","https://example.test/related.jpg")
        assertEquals(setOf("archive","own"),
            GalleryOriginalSetPolicy.retainedIds(listOf(archive),listOf(own,foreign,stale)))
        val counted=archive.copy(expectedArchivePhotos=1)
        assertFalse(GalleryOriginalSetPolicy.archiveNeedsRecovery(
            counted,listOf(own),setOf("own")))
        assertTrue(GalleryOriginalSetPolicy.archiveNeedsRecovery(
            counted,listOf(own),emptySet()))
        assertTrue(GalleryOriginalSetPolicy.archiveNeedsRecovery(
            counted,listOf(foreign),setOf("foreign")))
        val held=own.copy(state=TransferState.CANCELLED)
        assertTrue(GalleryOriginalSetPolicy.archiveRecoveryHeld(counted,listOf(held)))
        assertFalse(GalleryOriginalSetPolicy.archiveNeedsRecovery(counted,listOf(held),emptySet()))
    }

    @Test fun unrelatedHistoricRetryRowsMustNotStarveCorrectSelectedOriginals(){
        val requested=setOf("selected-photo-01","selected-photo-02")
        val valid=setOf("selected-photo-01","selected-photo-02")
        assertTrue(GalleryOriginalSetPolicy.complete(requested,valid))
    }
    @Test fun missingOrZeroByteRequestedOriginalNeverPasses(){
        assertFalse(GalleryOriginalSetPolicy.complete(
            setOf("selected-photo-01","selected-photo-02"),
            setOf("selected-photo-01")))
        assertFalse(GalleryOriginalSetPolicy.complete(emptySet(),setOf("stale-photo")))
        assertFalse(GalleryOriginalSetPolicy.complete(
            setOf("selected-photo-02"),setOf("stale-photo")))
    }
    @Test fun independentlyVerifiedMemberCanCompleteAnOtherwiseEmptyManifest(){
        assertFalse(GalleryOriginalSetPolicy.complete(emptySet(),emptySet()))
        assertTrue(GalleryOriginalSetPolicy.complete(emptySet(),emptySet(),verifiedIndependentMember=true))
        assertFalse(GalleryOriginalSetPolicy.complete(setOf("required"),emptySet(),verifiedIndependentMember=true))
    }
    @Test fun missingVideoOnlyArchiveMembersRequireRecovery(){
        val url="https://example.test/album.zip"
        val archive=MediaRef(SourceId.COSPLAYTELE,"archive","album",0,url,url,url,kind=MediaKind.ARCHIVE,
            archiveVideosOnly=true)
        assertTrue(GalleryOriginalSetPolicy.archiveNeedsRecovery(archive,emptyList(),emptySet()))
        val member=MediaRecord(archive.source,"member","album","site",0,"archive:"+url+"#video.mp4",
            "content://media/1","video.mp4",TransferState.COMPLETE,null,null,null)
        assertTrue(GalleryOriginalSetPolicy.archiveNeedsRecovery(archive,listOf(member),emptySet()))
        assertFalse(GalleryOriginalSetPolicy.archiveNeedsRecovery(archive,listOf(member),setOf("member")))
    }
    @Test fun deduplicatedVerifiedFileCanStillCompleteItsOwnOriginal(){
        assertTrue(GalleryOriginalSetPolicy.complete(
            setOf("a","b"),setOf("a","b","historic-unrelated")))
    }
}
