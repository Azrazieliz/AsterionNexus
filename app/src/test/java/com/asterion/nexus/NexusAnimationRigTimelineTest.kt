package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAnimationRigTimelineTest {
    @Test fun oneFrameCutKeepsOnlyActualBoundarySamples(){
        val first=NexusAnimationRigTimeline.tail(null,byteArrayOf(1,2),2)
        assertArrayEquals(byteArrayOf(1,2),first)
        val second=NexusAnimationRigTimeline.tail(first,byteArrayOf(3,4),2)
        assertArrayEquals(byteArrayOf(1,2,3,4),second)
        val third=NexusAnimationRigTimeline.tail(second,byteArrayOf(5,6),2)
        assertArrayEquals(byteArrayOf(3,4,5,6),third)
        assertArrayEquals(byteArrayOf(9,10,11,12),NexusAnimationRigTimeline.tail(third,byteArrayOf(7,8,9,10,11,12),2))
    }
}
