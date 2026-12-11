package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusFederationPolicyTest {
    @Test fun partialSourceDoesNotBecomeAnEmptyResult(){
        assertEquals("No matches",NexusFederationPolicy.emptyMessage(true,false,false,false))
        assertNotEquals("No matches",NexusFederationPolicy.emptyMessage(true,true,false,false))
        assertNotEquals("No matches",NexusFederationPolicy.emptyMessage(true,false,true,false))
        assertNotEquals("No matches",NexusFederationPolicy.emptyMessage(true,false,false,true))
        assertNotEquals("No matches",NexusFederationPolicy.emptyMessage(false,false,false,false))
    }
    @Test fun contentGroupsUseMediaNotProvider(){
        assertEquals("Folder",NexusFederationPolicy.contentKind(true,"video/mp4",false))
        assertEquals("Video",NexusFederationPolicy.contentKind(false,"video/mp4",false))
        assertEquals("Book",NexusFederationPolicy.contentKind(false,"application/pdf",true))
    }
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
