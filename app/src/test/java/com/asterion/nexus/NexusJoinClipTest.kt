package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusJoinClipTest {
    private fun item(id:Long)=NexusRegistry.Item(id,id.toString().repeat(64),"Episode $id.mp4",
        "video/mp4","device-episode","device",1000L)
    private val first=item(1)
    private val second=item(2)
    private val left=NexusEpisodeJoinReview.Interval(first.sha256,3_000_000L,18_000_000L,0L,15_000_000L,3,null,null)
    private val right=NexusEpisodeJoinReview.Interval(second.sha256,2_000_000L,4_500_000L,15_000_000L,17_500_000L,-1,null,null)
    private val a=NexusVideoExport.AudioTrack(3,"jpn","audio/mp4a-latm")
    private val b=NexusVideoExport.AudioTrack(7,"eng","audio/mp4a-latm")

    @Test fun playBothOriginalBoundariesAndOnlySurroundingRenderedClips(){
        val review=NexusEpisodeJoinReview.Review(item(3),listOf(left,right),
            mapOf(first.sha256 to first,second.sha256 to second),true)
        val outgoing=NexusJoinClip.outgoing(first,left)
        assertEquals(NexusCutLayout.Marks(14000,22000),outgoing.window(37000L).marks)
        val incoming=NexusJoinClip.incoming(second,right)
        assertEquals(NexusCutLayout.Marks(0,4500),incoming.window(37000L).marks)
        val result=NexusJoinClip.output(review,left,right)
        assertEquals(NexusCutLayout.Marks(11000,17500),result.window(17500L).marks)
        assertEquals(3,outgoing.selectedAudio(listOf(b,a)))
        assertEquals(-1,incoming.selectedAudio(listOf(a,b)))
        assertTrue(runCatching{outgoing.selectedAudio(listOf(b))}.isFailure)
        assertEquals(7,result.selectedAudio(listOf(b)))
        assertTrue(runCatching{result.selectedAudio(listOf(a,b))}.isFailure)
    }

    @Test fun singleClipComparesSourceTrimWithFullReopenedOutputWithoutAJoin(){
        val review=NexusEpisodeJoinReview.Review(item(3),listOf(left),mapOf(first.sha256 to first),true)
        val source=NexusJoinClip.single(review,rendered=false)
        val result=NexusJoinClip.single(review,rendered=true)
        assertNull(source.window(37000L).cue)
        assertEquals(NexusCutLayout.Marks(3000,18000),source.window(37000L).marks)
        assertEquals(NexusCutLayout.Marks(0,15013),result.window(15013L).marks)
        assertEquals(3,source.selectedAudio(listOf(a,b)))
        assertEquals(7,result.selectedAudio(listOf(b)))
        assertTrue(runCatching{source.window(17999L)}.isFailure)
        val unavailable=review.copy(originals=mapOf(first.sha256 to null))
        assertTrue(runCatching{NexusJoinClip.single(unavailable,false)}.isFailure)
        assertEquals(result,NexusJoinClip.single(unavailable,true))
    }

    @Test fun openTailEndsAtActualDurationNoInventedCuesOrWraparound(){
        val last=NexusJoinClip.outgoing(first,left.copy(until=null))
        assertEquals(NexusCutLayout.Marks(16200,20200),last.window(20200).marks)
        val end=Int.MAX_VALUE
        assertEquals(NexusCutLayout.Marks(end-4000,end),last.window(end.toLong()).marks)
        assertTrue(runCatching{last.window(end+1L)}.isFailure)
        assertTrue(runCatching{NexusJoinClip.outgoing(first,left).window(12000L)}.isFailure)
        assertTrue(runCatching{NexusJoinClip.outgoing(second,left)}.isFailure)
        assertEquals(NexusCutLayout.Marks(0,3200),NexusCutLayout.around(0,3200))
    }
}
