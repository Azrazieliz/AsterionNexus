package com.asterion.nexus

import com.azrael.pixivdumpsync.SyncControl
import com.azrael.pixivdumpsync.SyncMode
import org.junit.Assert.*
import org.junit.Test

class NexusNoticeSourceTest {
    @Test fun routeIdentityIsDistinctAndNeverParsedAsAnOperation(){
        val sources=NexusNoticeSource.entries
        assertEquals(sources.size,sources.map{it.address}.distinct().size)
        for(source in sources){
            assertEquals(source,NexusNoticeSource.forAddress(source.address))
            assertEquals(source,NexusNoticeSource.forFilter(source.filter))
            source.ledger?.let{assertEquals(source,NexusNoticeSource.forLedger(it))}
        }
        assertNull(NexusNoticeSource.forAddress("nexus-download:history"))
        assertNull(NexusNoticeSource.forAddress("nexus-download:source:VIDEO:restart"))
        assertNull(NexusNoticeSource.forAddress("nexus-download:source:PIXIV?owner=1"))
    }
    @Test fun pixivNoticeViewShowsOnlyTheSignedInOwnersActualRunBeforeAnySavedPage(){
        val owner="notice-fixture-owner"
        assertNull(SyncControl.downloadNotice(owner))
        val lease=checkNotNull(SyncControl.tryStartLease(SyncMode.BACKFILL,false,owner))
        try{
            val target=NexusNavigationFrame.downloadTarget(null,false,NexusNoticeSource.PIXIV)
            assertEquals("source:PIXIV",NexusNavigationFrame.checkedFocus("Transfers",target))
            assertTrue(NexusNoticeSource.forFilter(target)!!.matches("Pixiv",false))
            assertNull(SyncControl.downloadNotice("other-owner"))
            assertNull(SyncControl.downloadNotice(null))
            assertEquals("ACTIVE",SyncControl.downloadNotice(owner)?.state)
            SyncControl.pause()
            assertEquals("PAUSED",SyncControl.downloadNotice(owner)?.state)
            SyncControl.stop()
            assertEquals("HELD",SyncControl.downloadNotice(owner)?.state)
        }finally{SyncControl.finishLease(lease,"test done")}
        assertNull(SyncControl.downloadNotice(owner))
        val saving=checkNotNull(SyncControl.tryStartLease(SyncMode.CLOUD,false,owner))
        try{assertNull(SyncControl.downloadNotice(owner))}
        finally{SyncControl.finishLease(saving,"test done")}
    }

    @Test fun projectionsDoNotAttributePublicationToAcquisition(){
        assertTrue(NexusNoticeSource.COMICS.matches("Comic ZIP",false))
        assertTrue(NexusNoticeSource.VIDEO.matches("Video engine",false))
        assertFalse(NexusNoticeSource.X.matches("Pixiv",false))
        assertFalse(NexusNoticeSource.CLOUD.matches("TeraBox downloads",true))
        assertTrue(NexusNoticeSource.UPLOADS.matches("TeraBox · Library",true))
        assertFalse(NexusNoticeSource.UPLOADS.matches("TeraBox downloads",false))
    }
}
