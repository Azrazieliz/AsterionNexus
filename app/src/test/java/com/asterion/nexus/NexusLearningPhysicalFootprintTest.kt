package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusLearningPhysicalFootprintTest {
    @Test fun sharedSparsePagesAndIndependentChangedPageAreCountedPhysicallyOnce(){
        val meter=NexusLearningPhysicalFootprint.Accumulator()
        fun entry(dev:Long,ino:Long,links:Long,logical:Long,blocks:Long)=NexusLearningPhysicalFootprint.Entry(NexusLearningPhysicalFootprint.Inode(dev,ino),links,logical,blocks)
        meter.add(entry(1,4,3,1048576,16));meter.add(entry(1,4,3,1048576,16));meter.add(entry(1,4,3,1048576,16))
        meter.add(entry(1,5,1,1048576,2048));meter.add(entry(2,4,1,1048576,2048))
        val total=meter.result();assertEquals(5L,total.names);assertEquals(3L,total.distinctFiles)
        assertEquals(5L*1048576,total.logical);assertEquals(3L*1048576,total.distinctLogical)
        assertEquals(512L*(16+2048+2048),total.allocated)
    }
}
