package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test

class NexusDecodeBudgetTest{
    @Test fun boundedWhenHeapAlreadyOccupied(){
        val heap=256L*1024*1024
        assertTrue(NexusDecodeBudget.pixelsFor(heap,240L*1024*1024,true,false)<=65536)
        assertTrue(NexusDecodeBudget.pixelsFor(heap,0,true,false)<NexusDecodeBudget.pixelsFor(heap,0,false,false))
        assertTrue(NexusDecodeBudget.pixelsFor(heap,220L*1024*1024,false,true)<NexusDecodeBudget.pixelsFor(heap,0,false,true))
        assertTrue(NexusDecodeBudget.pixelsFor(Long.MAX_VALUE,0,false,false)<=6000000)
    }
}
