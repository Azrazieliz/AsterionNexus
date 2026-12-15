package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCanvasCropTest {
    @Test fun reverseDragUsesStoredImageEdgesAndClipsLetterboxing(){
        val view=NexusCanvasCrop.Window(1600,900,10.0,70.0,0.5)
        assertEquals(NexusCanvasCrop(0,0,1600,900),view.drag(900.0,600.0,-10.0,0.0))
        assertEquals(NexusCanvasCrop(200,100,301,201),view.drag(160.25,170.25,110.0,120.0))
        assertNull(view.drag(10.0,10.0,800.0,70.0))
        assertNull(view.drag(10.0,105.0,10.0,150.0))
        assertNull(view.drag(Double.NaN,0.0,200.0,210.0))
    }
    @Test fun exactPixelFieldsRejectOverflowEmptyEdgesAndExtraCoordinates(){
        val area=NexusCanvasCrop(8191,8191,8192,8192)
        assertEquals(area,NexusCanvasCrop.parse(area.coordinates,8192,8192))
        assertEquals(1L,area.area)
        for(raw in listOf("1 1 1 4","1 1 4 1","0 0 0 0","-1 0 1 1","0 0 8193 10",
                "0 0 1 1 2","0 0 4000000000 1",""))
            assertNull(NexusCanvasCrop.parse(raw,8192,8192))
    }
    @Test fun largeSourcesUseTheVisibleNativeRegionAndReduceWhenTheLeaseIsSmall(){
        val zoom=NexusCanvasCrop.Window(16384,16384,-3000.0,-5000.0,1.0)
        val exact=checkNotNull(zoom.tile(1080,720,1000000))
        assertEquals(1,exact.step)
        assertEquals(NexusCanvasCrop(3000,5000,4080,5720),exact.raw)
        val reduced=checkNotNull(zoom.tile(1080,720,50000))
        assertEquals(4,reduced.step)
        assertEquals(exact.raw,reduced.raw)
        assertNull(zoom.tile(1080,720,0))
        val fit=checkNotNull(NexusCanvasCrop.Window(16384,16384,0.0,0.0,0.0625).tile(1024,1024,1100000))
        assertEquals(16,fit.step)
        assertEquals(268435456L,fit.raw.area)
    }
}
