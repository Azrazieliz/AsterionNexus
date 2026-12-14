package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusMotionCapacityTest {
    @Test fun actualGrantsLimitTheWholeTimelineNotTheFirstSixteenFrames(){
        val large=1L shl 30
        fun granted(heap:Long=large,ram:Long=large,work:Long=large,reads:Long=large,
                    output:Long=large,space:Long=large)=
            NexusMotionCapacity.capacity(heap,ram,work,reads,output,space)
        assertTrue(granted()>60)
        assertEquals(0L,granted(heap=0))
        assertEquals(0L,granted(ram=12L shl 20))
        assertTrue(granted(work=1)<4)
        assertEquals(0L,granted(reads=0))
        assertEquals(0L,granted(output=0))
        assertEquals(0L,granted(space=-1))
        assertTrue(granted(ram=64L shl 20)<granted())
    }
}
