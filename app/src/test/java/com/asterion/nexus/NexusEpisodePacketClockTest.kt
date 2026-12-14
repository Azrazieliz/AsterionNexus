package com.asterion.nexus

import org.junit.Assert.assertTrue
import org.junit.Test

class NexusEpisodePacketClockTest {
    private fun reference() = NexusEpisodePacketClock().apply {
        for (index in 0L..5L) {
            val head=index%3L==0L
            observe(0,index,index*40000,head,head)
            observe(1,index,index*40000+2000,false,head)
            if (index%3L==2L)endSpan()
        }
    }

    private fun readback(shift:Long=0,skipSync:Boolean=false,until:Long=5) {
        val reopened=NexusEpisodePacketClock(reference())
        for(index in 0L..until) {
            reopened.observe(0,index,index*40000,index==0L||index==3L&&!skipSync,index==0L)
            reopened.observe(1,index,index*40000+2000+if(index==3L)shift else 0L,false,index==0L)
        }
        reopened.requireComplete()
    }

    @Test fun clocksAllowContainerRoundingButNotDroppedBoundaries() {
        readback(500)
        assertTrue(runCatching { readback(40000) }.isFailure)
        assertTrue(runCatching { readback(skipSync=true) }.isFailure)
        assertTrue(runCatching { readback(until=4) }.isFailure)
    }
}
