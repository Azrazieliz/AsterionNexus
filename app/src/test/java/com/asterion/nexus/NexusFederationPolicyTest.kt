package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusFederationPolicyTest {
    @Test fun selectedTreeCannotSilentlyExpandOrFollowAReplacementGrant(){
        val key=NexusFederationPolicy.folderKey("content://s/tree/a","epoch1")
        val choice=NexusFederationPolicy.Routes("Device folders",key)
        assertTrue(choice.permitsFolder("content://s/tree/a","epoch1"))
        assertFalse(choice.permitsFolder("content://s/tree/a","epoch2"))
        assertFalse(choice.permitsFolder("content://s/tree/b","epoch1"))
        assertFalse(choice.permits(key))
        assertFalse(NexusFederationPolicy.Routes("TeraBox",key).permitsFolder("content://s/tree/a","epoch1"))
    }
    @Test fun sourceFiltersRestrictActualQueriesRatherThanJustHidingTheirRows(){
        val cases=listOf(
            listOf(true,true,true),
            listOf(true,false,false),
            listOf(false,true,false),
            listOf(false,false,true),
        )
        NexusFederationPolicy.choices.forEachIndexed{index,label->
            val routes=NexusFederationPolicy.Routes(label,null)
            assertEquals(cases[index],listOf(routes.registered,routes.device,routes.permits("account")))
        }
        assertFalse("Book text" in NexusFederationPolicy.choices)
        val retired=NexusFederationPolicy.Routes("Book text",null)
        assertFalse(retired.registered||retired.device||retired.terabox)
        val selected=NexusFederationPolicy.Routes("TeraBox","one")
        assertTrue(selected.permits("one"))
        assertFalse(selected.permits("two"))
        assertFalse(NexusFederationPolicy.Routes("Device folders","one").permits("one"))
        assertFalse(NexusFederationPolicy.Routes("unknown",null).permits("one"))
        val stale=NexusFederationPolicy.Routes("All sources","retired-grant")
        assertFalse(stale.registered || stale.device || stale.terabox)
    }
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
        // A scratch catalogue can finish with the same generation number
        // but more rows before we ask for another page.
        assertFalse(NexusFederationPolicy.sameSnapshot(3,10,3,11,false,previousPartial=true))
        assertTrue(NexusFederationPolicy.sameSnapshot(3,10,3,10,false,previousPartial=true))
    }
}
