package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusInheritedStorageBudgetTest{
    @Test fun physicalFreeSpaceIsNotASecondCopyOfExactRetainedLogicalParent(){
        val g=1L shl 30;val p=NexusInheritedStorageBudget
        val maximum=p.maximum(5*g,30*g,Long.MAX_VALUE)
        assertEquals(35*g,maximum)
        assertEquals(30*g,p.shortfall(maximum,0,5*g))
        assertEquals(0L,p.shortfall(maximum,0,5*g,30*g))
        // After the same bytes are linked into the child they count as
        // occupied; an already adopted span must never be credited again.
        assertEquals(0L,p.shortfall(maximum,30*g,5*g))
        assertEquals(g,p.shortfall(maximum,30*g,4*g))
        assertEquals(0L,p.shortfall(maximum,10*g,5*g,20*g))
        assertEquals(32*g,p.maximum(5*g,30*g,32*g))
    }
}
