package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCutLayoutTest {
    private fun segment(start:Long?,end:Long?,duration:Long=10000)=
        NexusCutLayout.Span(start,end,duration)

    @Test fun selectedRangesDetermineOffsetsAndFrameSampling(){
        val spans=listOf(segment(500,1800),segment(2500,2501),segment(500,1800))
        val cuts=NexusCutLayout.place(spans)
        assertEquals(listOf(0L,1300L,1301L),cuts.map{it.offset})
        assertEquals(listOf(1300L,1301L,2601L),cuts.map{it.until})
        cuts.zip(spans).forEach{(cut,span)->
            assertTrue(requireNotNull(cut.sampleUs)/1000 in requireNotNull(span.start) until requireNotNull(span.end))
        }
        assertEquals("0:02.601",NexusCutLayout.clock(cuts.last().until))
    }

    @Test fun invalidMarksCannotInventSubsequentOutputTimes(){
        for(bad in listOf(segment(null,1),segment(1,null),segment(3,3),segment(4,2),
                segment(-2,5),segment(3,10001))){
            val cuts=NexusCutLayout.place(listOf(segment(0,20),bad,segment(3,5)))
            assertNull(NexusCutLayout.preview(bad))
            assertNull(cuts[1].sampleUs)
            assertNull(cuts[1].fraction)
            assertNull(cuts[2].offset)
            assertNull(cuts[2].until)
            assertNotNull(cuts[2].sampleUs)
        }
    }

    @Test fun markPreviewPreservesMillisecondsAndRefusesClockOverflow(){
        val ceiling=Int.MAX_VALUE.toLong()
        assertEquals(NexusCutLayout.Marks(5401,5402),NexusCutLayout.preview(segment(5401,5402)))
        assertEquals(Int.MAX_VALUE,NexusCutLayout.preview(segment(0,ceiling,ceiling))?.end)
        assertNull(NexusCutLayout.preview(segment(0,ceiling,ceiling+1)))
    }

    @Test fun focusTracksMoveDuplicateDeleteAndDraftRestore(){
        assertEquals(2,NexusCutLayout.focus(1,1,3))
        assertEquals(0,NexusCutLayout.focus(1,-1,3))
        assertEquals(1,NexusCutLayout.focus(2,0,2))
        assertEquals(0,NexusCutLayout.focus(-5,0,2))
        assertEquals(299,NexusCutLayout.focus(500,0,300))
    }
}
