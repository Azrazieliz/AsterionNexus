package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusQueueParcelTest {
    @Test public void fallbackRespectsBytesAndMaintainsTheSelectedPosition(){
        var middle=NexusQueueParcel.around(2000,1000,i->200);
        assertEquals(49,middle.size());assertEquals(24,1000-middle.first());
        var first=NexusQueueParcel.around(120,0,i->200);
        assertEquals(0,first.first());assertEquals(49,first.size());
        var large=NexusQueueParcel.around(2000,1000,i->8192);
        assertTrue(large.first()<=1000&&large.after()>1000);
        assertTrue(large.size()<6);
        var mixed=NexusQueueParcel.around(12,2,i->i==3?64000:100);
        assertEquals(0,mixed.first());assertEquals(3,mixed.after());
        assertTrue(NexusQueueParcel.around(7,1,i->50000).detached());
        assertFalse(NexusQueueParcel.around(7,1,i->27000).detached());
        assertEquals(0,NexusQueueParcel.around(7,1,i->27000).size());
    }
    @Test public void titleMimeLocationAndObservedIdentityRemainBound(){
        String digest=NexusQueueParcel.witness("tree/a","a","video/webm","observation");
        assertNotEquals(digest,NexusQueueParcel.witness("tree/","aa","video/webm","observation"));
        assertNotEquals(digest,NexusQueueParcel.witness("tree/a","a","video/webm","new observation"));
        assertNotEquals(digest,NexusQueueParcel.witness("tree/a","a","audio/webm","observation"));
    }
}
