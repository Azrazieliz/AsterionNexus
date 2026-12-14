package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test

class GalleryHistoryScopeTest {
    private val job=GalleryRequestLedger.Request(SyncMode.BACKFILL,"site:all","4khd.com",siteSource="4khd")

    @Test fun anInterruptedOrPartialNativeSliceNeverRetiresTheReceipt(){
        val slice=SyncEngine.Stats(entities=1,galleriesSeen=4,galleriesCompleted=4,
            nativeHistoryUsed=true,nativeContinuation=true)
        assertFalse(GalleryCompletionPolicy.completed(job,slice,false))
        assertFalse(GalleryCompletionPolicy.completed(job,slice.copy(nativeContinuation=false),false))
        val recovered=SyncEngine.Stats(entities=1,nativeHistoryUsed=true,nativeBackfillComplete=true)
        assertTrue(GalleryCompletionPolicy.completed(job,recovered,false))
        assertFalse(GalleryCompletionPolicy.completed(job,recovered.copy(interrupted=true),false))
        assertFalse(GalleryCompletionPolicy.completed(job,recovered.copy(incompleteGalleries=1),false))
        assertFalse(GalleryCompletionPolicy.completed(job.copy(albumUrl="https://example.org/selected"),
            recovered,false))
    }

    @Test fun oneMissingLiveBoundaryRequestsReconciliationExactlyOnce(){
        var failed=0
        val row=GalleryRef(SourceId.BUONDUA,"one","site:all","https://buondua.net/albums/one","One")
        assertThrows(AdapterException::class.java){
            GalleryRequestScope.checkedHead(sequenceOf(row),"old"){failed++}
        }
        assertEquals(1,failed)
        assertTrue(GalleryRequestScope.checkedHead(sequenceOf(row),"one"){failed++}.isEmpty())
        assertEquals(1,failed)
    }

    @Test fun tupleBoundariesBranchOrderAndCaseDistinguishWork(){
        val scope=listOf("4khd","site:all","catalog/Red","album","cosplay")
        assertEquals(GalleryHistory.identity(scope),GalleryHistory.identity(scope.toList()))
        assertNotEquals(GalleryHistory.identity(scope),GalleryHistory.identity(scope.map{it.lowercase()}))
        assertNotEquals(GalleryHistory.identity(scope),GalleryHistory.identity(scope.reversed()))
        assertNotEquals(GalleryHistory.identity(listOf("a","bc")),GalleryHistory.identity(listOf("ab","c")))
    }
}
