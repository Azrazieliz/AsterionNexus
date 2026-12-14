package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test

class VideoHistoryTest {
    private val row=Video(4L,"https://example.org/4","item","running",13,null,null,11L,29L,3L)

    @Test fun aReceiptIdAloneNeverRebindsAnAction(){
        assertTrue(VideoHistory.same(row,row.copy(progress=27,updated=100)))
        assertFalse(VideoHistory.same(row,row.copy(url="https://example.org/5")))
        assertFalse(VideoHistory.same(row,row.copy(lease=4)))
        assertFalse(VideoHistory.same(row,row.copy(status="paused")))
        assertFalse(VideoHistory.same(row,row.copy(watchId=5L)))
        assertFalse(VideoHistory.same(row,row.copy(savedUri="content://media/other")))
    }

    @Test fun historyBoundariesAreOnlyRestoredUnderTheSameFilter(){
        val active=VideoHistory.Group.WORKER
        val anchor=VideoHistory.Anchor(9881L,811L,true)
        assertEquals(anchor,VideoHistory.Anchor.decode(active,anchor.encode(active)))
        assertNull(VideoHistory.Anchor.decode(VideoHistory.Group.HELD,anchor.encode(active)))
        assertNull(VideoHistory.Anchor.decode(active,"WORKER:8:10:1"))
        assertNull(VideoHistory.Anchor.decode(active,"WORKER:8:7:None"))
    }
}
