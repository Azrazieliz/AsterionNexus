package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import com.azrael.pixivdumpsync.PerformerQueueGrant.Lane

class PerformerQueueGrantTest {
    @Test fun queueFieldRoundTripsOnlyExactNonRecycledOwnerAndLane(){
        for(id in listOf(1L,36L,Long.MAX_VALUE)){
            val values=Lane.values().map{lane->
                val origin=PerformerQueueGrant.origin(id,lane)
                assertTrue(origin.length<=24)
                assertEquals(PerformerQueueGrant.Owner(id,lane),PerformerQueueGrant.owner(origin))
                origin
            }
            assertEquals(3,values.distinct().size)
        }
        for(origin in listOf("performer","performer:l0","performer:h01","performer:x7","performer:l+7")){
            assertTrue(PerformerQueueGrant.bound(origin))
            assertNull(PerformerQueueGrant.owner(origin))
        }
        assertFalse(PerformerQueueGrant.bound("user"))
    }

    @Test fun aProfileGrantIsNotAnotherSpellingAnotherModeOrAnUnverifiedName(){
        val row=NameWatch(7L,"Jane Example","https://www.pornhub.com/model/jane-example",
            enabled=true,lastCheck=0,lastError=null,live=true)
        fun permits(candidate:NameWatch,lane:Lane=Lane.LIVE)=PerformerQueueGrant.allows(
            candidate,PerformerQueueGrant.Owner(7L,lane))
        assertTrue(permits(row))
        assertFalse(permits(row.copy(enabled=false)))
        assertFalse(permits(row.copy(id=8L)))
        assertFalse(permits(row.copy(source="")))
        assertFalse(permits(row,Lane.HISTORY))
        assertTrue(permits(row.copy(live=false,history=true),Lane.HISTORY))
        assertFalse(permits(row.copy(live=false,history=true)))
    }
}
