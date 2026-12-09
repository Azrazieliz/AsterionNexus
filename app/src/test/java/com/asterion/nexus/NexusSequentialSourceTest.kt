package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSequentialSourceTest {
    @Test fun unknownExtentIsNotTreatedAsZero(){
        val progress=NexusSequentialSource.Extent(-1)
        progress.add(10);progress.add(15);progress.complete()
        assertEquals(25L,progress.count)
    }
    @Test fun zeroByteOriginalCanEndCleanly(){NexusSequentialSource.Extent(0).complete()}
    @Test(expected=NexusCorpusProtocol.Denied::class) fun overrunFails(){
        NexusSequentialSource.Extent(10).add(11)
    }
    @Test(expected=NexusCorpusProtocol.Denied::class) fun truncationFails(){
        NexusSequentialSource.Extent(10).apply{add(9);complete()}
    }
    @Test fun exactStreamCompletes(){
        NexusSequentialSource.Extent(11).apply{add(5);add(6);complete()}
    }
}
