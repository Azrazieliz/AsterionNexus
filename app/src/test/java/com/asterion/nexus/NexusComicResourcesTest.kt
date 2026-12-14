package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusComicResourcesTest {
    private val mib=1024L*1024L
    @Test fun largePagesAreAdmittedByWorkingEvidenceNotPixelThreshold(){
        val need=NexusComicResources.estimate(4096,4096)
        val room=NexusComicResources.available(512*mib,64*mib,2048*mib,256*mib)
        val busy=NexusComicResources.available(512*mib,344*mib,2048*mib,256*mib)
        assertTrue(need>128*mib)
        assertTrue(need<=room)
        assertTrue(need>busy)
        assertEquals(0L,NexusComicResources.available(512*mib,64*mib,110*mib,120*mib))
    }
    @Test fun nativeExtentCannotWrap(){
        assertTrue(runCatching{NexusComicResources.estimate(Int.MAX_VALUE,Int.MAX_VALUE)}.isFailure)
        assertTrue(runCatching{NexusComicResources.estimate(0,100)}.isFailure)
    }
}
