package com.azrael.pixivdumpsync

import org.junit.Test
import org.junit.Assert.*

class NexusPdfEditionPolicyTest {
    @Test fun pdfInputIsNotACompletedBookOutput(){
        NexusBookOutputPolicy.requireInputName("BOOKS","source.pdf")
        NexusBookOutputPolicy.requireInputName("COMICS","source.pdf")
        assertTrue(NexusBookOutputPolicy.pdfInput("COMICS","application/pdf"))
        assertTrue(runCatching{NexusBookOutputPolicy.requireName("BOOKS","source.pdf")}.isFailure)
        assertEquals("COMICS",SelectedOriginalDestination.areaForName("volume.pdf","COMICS"))
    }
    @Test fun nativeRasterPreservesRatioAndBoundsWorkingMemory(){
        val (w,h)=NexusPdfBookConversion.rasterSize(612,792)
        assertTrue(w>1440&&h>2000)
        assertTrue(kotlin.math.abs(w.toDouble()/h-612.0/792)<.002)
        val huge=NexusPdfBookConversion.rasterSize(20000,10000)
        assertTrue(huge.first.toLong()*huge.second<=12_000_000L)
    }
}
