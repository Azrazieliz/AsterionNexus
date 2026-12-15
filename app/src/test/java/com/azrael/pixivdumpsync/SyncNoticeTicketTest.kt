package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import com.azrael.galleryflow.SyncControl as Gallery
import com.azrael.galleryflow.SyncMode as GalleryMode

class SyncNoticeTicketTest {
    @Test fun onlyTheDisplayedPixivTransitionCanBeApplied(){
        SyncControl.forceFinish()
        try{
            assertNull(SyncControl.notice().second)
            assertTrue(SyncControl.tryStart(SyncMode.LIVE,false,"123"))
            val first=checkNotNull(SyncControl.notice().second)
            assertFalse(SyncControl.applyNotice(first,true,"456"))
            assertFalse(SyncControl.applyNotice(first,true,null))
            assertFalse(SyncControl.applyNotice(first,false,"123"))
            assertTrue(SyncControl.applyNotice(first,true,"123"))
            assertFalse(SyncControl.applyNotice(first,false,"123"))
            val resume=checkNotNull(SyncControl.notice().second)
            assertTrue(SyncControl.applyNotice(resume,false,"123"))
            assertFalse(SyncControl.applyNotice(first,true,"123"))
            val beforeMode=checkNotNull(SyncControl.notice().second)
            SyncControl.setMode(SyncMode.BACKFILL)
            assertFalse(SyncControl.applyNotice(beforeMode,true,"123"))
            val prior=checkNotNull(SyncControl.notice().second)
            SyncControl.forceFinish()
            assertTrue(SyncControl.tryStart(SyncMode.BACKFILL,false,"123"))
            assertFalse(SyncControl.applyNotice(prior,true,"123"))
            assertFalse(SyncControl.snapshot().paused)
        }finally{SyncControl.forceFinish()}
    }

    @Test fun statusDoesNotRevealOrStopAnotherAccountsWorkOrAnUpload(){
        SyncControl.forceFinish()
        try{
            assertTrue(SyncControl.tryStart(SyncMode.DIRECT,false,"123"))
            SyncControl.updateMessage("Working on a private artist")
            val (redacted,foreign)=SyncControl.noticeFor("456")
            assertTrue(redacted.running)
            assertFalse(redacted.message.contains("artist"))
            assertNull(foreign)
            val first=checkNotNull(SyncControl.noticeFor("123").second)
            assertNull(SyncControl.stopVisible(first,"456"))
            SyncControl.forceFinish()
            assertTrue(SyncControl.tryStart(SyncMode.CLOUD,false,""))
            assertNull(SyncControl.noticeFor("123").second)
            assertNotNull(SyncControl.noticeFor(null,true).second)
            assertNull(SyncControl.stopVisible(first,"123"))
            assertFalse(SyncControl.isStopping())
        }finally{SyncControl.forceFinish()}
    }

    @Test fun aGalleryTransitionCannotTargetTheNextAlbumOrCloudWorker(){
        Gallery.finish()
        SyncControl.forceFinish()
        try{
            assertTrue(Gallery.tryStart(GalleryMode.BACKFILL))
            val first=checkNotNull(Gallery.notice().second)
            assertTrue(Gallery.applyNotice(first,true))
            val resume=checkNotNull(Gallery.notice().second)
            assertTrue(Gallery.applyNotice(resume,false))
            assertFalse(Gallery.applyNotice(first,true))
            val previous=checkNotNull(Gallery.notice().second)
            Gallery.finish()
            assertNull(Gallery.notice().second)
            assertTrue(Gallery.tryStart(GalleryMode.BACKFILL))
            assertFalse(Gallery.applyNotice(previous,true))
            assertFalse(Gallery.stopVisible(previous))
            assertFalse(Gallery.isStopping())
            assertTrue(SyncControl.tryStart(SyncMode.CLOUD,false,""))
            assertFalse(SyncControl.applyNotice(previous,true,null))
            assertTrue(SyncControl.applyNotice(checkNotNull(SyncControl.notice().second),true,null))
            assertFalse(Gallery.snapshot().paused)
        }finally{Gallery.finish();SyncControl.forceFinish()}
    }
}
