package com.asterion.nexus

import com.asterion.nexus.NexusDownloadMeter.Bytes
import com.azrael.pixivdumpsync.UnifiedDownloadsUi.NexusQueueEntry
import com.azrael.pixivdumpsync.UnifiedDownloadsUi.NexusLedgerRead
import com.azrael.pixivdumpsync.UnifiedDownloadsUi.NexusQueueTotals
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadMeterTest {
    @Test fun homeLinksOnlyRetainedNonzeroDownloadStatesToExistingViews(){
        val history=NexusLedgerRead(mapOf(
            "Video" to NexusQueueTotals(1,1,7,5,4,3),
            "TeraBox" to NexusQueueTotals(1,8,2,9,2,1),
            "TeraBox downloads" to NexusQueueTotals(0,0,0,1,0,2)
        ),setOf("Unavailable"),123L,false)
        val statuses=homeDownloadStatuses(history)
        assertEquals(mapOf("Active" to 6L,"Queued" to 7L,"Needs action" to 9L,"Failed" to 1L),
            statuses.associate{it.view to it.count})
        for(status in statuses)assertEquals(status.view,NexusNavigationFrame.checkedFocus("Transfers",status.view))
        assertEquals(emptyList<HomeDownloadStatus>(),homeDownloadStatuses(history.copy(
            counts=mapOf("Video" to NexusQueueTotals(170,0,0,0,0)))))
    }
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

    @Test fun runningAloneOrAStoredOffsetNeverCountsAsReceiving(){
        val a=Bytes("a",500,1000,listOf("Provider","A"))
        val baseline=NexusDownloadMeter.observe(emptyMap(),listOf(a),0)
        assertFalse(baseline.getValue("a").moving(0))
        val moving=NexusDownloadMeter.observe(baseline,listOf(a.copy(received=600)),1000)
        assertTrue(moving.getValue("a").moving(1000))
        assertFalse(moving.getValue("a").moving(5001))
        assertFalse(NexusDownloadMeter.observe(moving,listOf(a.copy(received=1000)),2000).getValue("a").moving(2000))
        val other=a.copy(received=800,subject=listOf("Provider","B"))
        assertFalse(NexusDownloadMeter.observe(moving,listOf(other),2000).getValue("a").moving(2000))
    }

    @Test fun sourceTotalsAreNotTheClippedSampleAndNeverCountPublicationTwice(){
        val history=NexusLedgerRead(mapOf(
            "Video" to NexusQueueTotals(3100,77,204,6,10),
            "TeraBox" to NexusQueueTotals(3100,0,0,0,0),
            "TeraBox downloads" to NexusQueueTotals(55,3,20,0,1)
        ),setOf("Gallery"),1234L,false)
        assertEquals(3155L,history.downloaded)
        assertEquals(80L,history.failed)
        assertEquals(224L,history.queued)
        assertEquals(setOf("Gallery"),history.unavailable)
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
