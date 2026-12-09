package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusFederationPolicyTest {
    @Test fun eachSourceAdvancesOnlyItsActualPageExtent(){
        assertEquals(96,NexusFederationPolicy.nextOffset(64,32,true))
        assertEquals(null,NexusFederationPolicy.nextOffset(96,0,false))
        assertEquals(null,NexusFederationPolicy.nextOffset(0,64,false))
        try{NexusFederationPolicy.nextOffset(32,0,true);fail("Nonadvancing page accepted")}catch(_:IllegalArgumentException){}
    }
    @Test fun partialIndexCannotMixChangingSnapshots(){
        assertTrue(NexusFederationPolicy.sameSnapshot(3,10,3,10,true))
        assertFalse(NexusFederationPolicy.sameSnapshot(3,10,3,11,true))
        assertFalse(NexusFederationPolicy.sameSnapshot(3,10,4,10,false))
        assertTrue(NexusFederationPolicy.sameSnapshot(3,10,3,11,false))
    }
}
