package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusArtworkPackedGridTest {
    @Test fun oddFullResolutionRastersUseOneGlobalPackingPhaseWithoutExtraWindows(){
        val phase=NexusArtworkPackedGrid.phase(listOf(4,2,16),512)
        assertEquals(16,phase)
        for(extent in listOf(513,1025,1081,1921,4097,16387)){
            val grid=NexusArtworkPackedGrid.origins(extent,512,phase)
            assertTrue(grid.aligned)
            assertEquals(NexusFrameExtent.intervals(extent,512)+1,grid.starts.size)
            assertTrue(grid.starts.all{it%phase==0})
            assertTrue(grid.starts.last()+512>=extent)
            // Every visible original pixel is covered, no holes or added tiles.
            for(i in 0 until grid.starts.lastIndex)assertTrue(grid.starts[i+1]-grid.starts[i] in 1..512)
        }
        assertEquals(1,NexusArtworkPackedGrid.phase(listOf(63,64),512))
        assertEquals(1,NexusArtworkPackedGrid.phase(listOf(2048,4),512))
    }
    @Test fun actualUnalignableDimensionsRetainExactOriginalCoverage(){
        for(tile in listOf(8,15,32,63,512))for(phase in listOf(1,2,3,tile).distinct().filter{it<=tile})for(extent in 1..1500 step 7){
            val grid=NexusArtworkPackedGrid.origins(extent,tile,phase)
            assertEquals(NexusFrameExtent.intervals(extent,tile)+1,grid.starts.size)
            assertEquals(0,grid.starts.first())
            assertTrue(grid.starts.last()<extent&&grid.starts.last()+tile>=extent)
            assertTrue(grid.starts.zipWithNext().all{(a,b)->b-a in 1..tile})
            if(grid.aligned)assertTrue(grid.starts.all{it%phase==0})
        }
    }
}
