package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDevicePagingTest{
    @Test fun noPendingOrMisalignedPageCanLookLikeAnEmptyFolder(){
        assertTrue(NexusDevicePaging.ready(0,1,100,true,false))
        assertTrue(NexusDevicePaging.ready(500,6,100,true,false))
        assertFalse(NexusDevicePaging.ready(500,6,100,false,false))
        assertFalse(NexusDevicePaging.ready(500,6,100,true,true))
        assertTrue(runCatching{NexusDevicePaging.ready(500,1,100,true,false)}.isFailure)
        assertTrue(runCatching{NexusDevicePaging.ready(500,6,96,true,false)}.isFailure)
        assertTrue(runCatching{NexusDevicePaging.ready(96,2,100,true,false)}.isFailure)
    }
}
