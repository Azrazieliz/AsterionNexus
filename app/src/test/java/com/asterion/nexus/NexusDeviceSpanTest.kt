package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDeviceSpanTest {
    @Test fun tallFolderStaysBoundedAndCanReverseWithoutGaps(){
        val total=100_003
        var page=NexusDeviceSpan.cover(96,total,true)
        var through=0
        while(true){
            assertTrue(page.before<=through)
            assertTrue(page.through>through)
            assertTrue(page.through-page.before<=NexusDeviceSpan.RESIDENT)
            through=page.through
            if(!page.hasMore)break
            page=NexusDeviceSpan.cover(page.later,total,true)
        }
        assertEquals(total,through)
        while(page.before>0){
            val previous=NexusDeviceSpan.cover(page.earlier,total,true)
            assertTrue(previous.before<page.before)
            assertTrue(previous.through>page.before)
            assertEquals(page,NexusDeviceSpan.cover(previous.later,total,true))
            page=previous
        }
    }

    @Test fun searchAndPhysicalEndAreDifferentFacts(){
        assertTrue(NexusDeviceSpan.cover(96,96,false).hasMore)
        assertTrue(NexusDeviceSpan.cover(96,97,true).hasMore)
        assertFalse(NexusDeviceSpan.cover(96,96,true).hasMore)
        assertFalse(NexusDeviceSpan.cover(96,0,true).hasMore)
        assertEquals(0,NexusDeviceSpan.cover(9_600,16,true).before)
        assertEquals(96,NexusDeviceSpan.cover(384,289,true).before)
        val last=NexusDeviceSpan.cover(Int.MAX_VALUE,Int.MAX_VALUE,true)
        assertFalse(last.hasMore)
        assertTrue(last.earlier in 1 until last.through)
    }

    @Test fun literalMetadataSearchDoesNotBecomeALikePattern(){
        assertEquals("a_%",NexusDeviceSpan.fold("A_%"))
        assertEquals(NexusDeviceSpan.fold("ÅΣς"),NexusDeviceSpan.fold("åσσ"))
        assertEquals("作品_日本",NexusDeviceSpan.fold("作品_日本"))
    }
}
