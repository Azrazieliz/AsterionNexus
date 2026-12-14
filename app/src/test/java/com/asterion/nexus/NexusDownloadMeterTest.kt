package com.asterion.nexus

import com.asterion.nexus.NexusDownloadMeter.Bytes
import com.azrael.pixivdumpsync.UnifiedDownloadsUi.NexusQueueEntry
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadMeterTest {
    @Test fun liveByteRateNeverCrossesAJobRevisionOrAPause() {
        val first=NexusDownloadMeter.observe(emptyMap(),listOf(Bytes("a",0,4096)),100L)
        val next=NexusDownloadMeter.observe(first,listOf(Bytes("a",1024,4096),Bytes("b",400,500)),1100L)
        assertEquals(1024L,next.getValue("a").speed)
        assertEquals(3L,next.getValue("a").eta)
        assertNull(next.getValue("b").speed)
        assertTrue(NexusDownloadMeter.describe(1024,4096,next["a"])!!.contains("~3s left"))
        val changed=NexusDownloadMeter.observe(next,listOf(Bytes("a",2048,8192)),2100L)
        assertNull(changed.getValue("a").speed)
        assertFalse(changed.containsKey("b"))
        assertTrue(NexusDownloadMeter.observe(changed,emptyList(),3100L).isEmpty())
    }

    @Test fun unknownAndInconsistentExtentsDoNotCreateAnEstimate() {
        val first=NexusDownloadMeter.observe(emptyMap(),listOf(Bytes("a",0,-1)),0L)
        val next=NexusDownloadMeter.observe(first,listOf(Bytes("a",100,-1),Bytes("b",6,4)),1000L)
        assertNull(next.getValue("a").eta)
        assertNull(next["b"])
        assertNull(NexusDownloadMeter.describe(-1,-1,null))
        assertEquals("100 B received  ·  100 B/s",NexusDownloadMeter.describe(100,-1,next["a"]))
        assertNull(NexusDownloadMeter.observe(next,listOf(Bytes("a",1,-1)),2000L).getValue("a").speed)
    }

    @Test fun staleActionCannotCrossPublicationTargetOrSavedOriginal() {
        val row=NexusQueueEntry("job","Source","Original","Done","DONE",100,8,8,
            null,null,null,"content://one","image/png",destination="Folder")
        assertTrue(row.sameSubject(row.copy(progress=null)))
        assertFalse(row.sameSubject(row.copy(destination="Other")))
        assertFalse(row.sameSubject(row.copy(savedUri="content://two")))
        assertFalse(row.sameSubject(row.copy(state="HELD")))
        assertFalse(row.sameSubject(row.copy(actionLabel="Retry")))
    }
}
