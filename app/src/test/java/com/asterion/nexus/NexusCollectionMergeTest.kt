package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusCollectionMergeTest {
    @Test fun pageBoundaryCannotLeakTheOtherTail(){
        val first=NexusCollectionMerge.prefix(listOf(2,3),listOf(8,9),true,false,10,Int::compareTo)
        assertEquals(listOf(2,3),first.rows)
        assertEquals(2,first.core);assertEquals(0,first.local)
        assertEquals(listOf(4,8,9),NexusCollectionMerge.prefix(listOf(4),listOf(8,9),false,false,10,Int::compareTo).rows)
    }
    @Test fun tiesAndBackwardClockDoNotReorderOwnerOrdinals(){
        val core=listOf("4a","1b","7c");val local=listOf("4d","6e")
        val page=NexusCollectionMerge.prefix(core,local,false,false,3){a,b->a.first().compareTo(b.first())}
        assertEquals(listOf("4a","1b","4d"),page.rows)
        val tail=NexusCollectionMerge.prefix(core.drop(page.core),local.drop(page.local),false,false,3){a,b->a.first().compareTo(b.first())}
        assertEquals(listOf("6e","7c"),tail.rows)
    }
}
