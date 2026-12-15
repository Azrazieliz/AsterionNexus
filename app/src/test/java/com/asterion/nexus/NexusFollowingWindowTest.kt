package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusFollowingWindowTest {
    private fun read(after:NexusFollowingWindow.Key?=null,previous:Boolean=false)=
        NexusFollowingWindow<String>("",after,previous,3).also{all->
            listOf(listOf("8","1","7","6"),listOf("5","3","2","4")).forEach{batch->
                val group=NexusFollowingWindow<String>("",after,previous,3)
                batch.forEach{id->group.offer("Same",id){id}}
                all.merge(group)
            }
        }.page()

    @Test fun keysSurviveEqualTitlesAndProviderOrder(){
        val first=read()
        assertEquals(listOf("1","2","3"),first.rows)
        assertEquals(8L,first.total)
        assertFalse(first.previous)
        val second=read(NexusFollowingWindow.Key.of("SAME","3"))
        assertEquals(listOf("4","5","6"),second.rows)
        assertEquals(3L,second.preceding)
        assertTrue(second.previous&&second.next)
        assertEquals(first,read(NexusFollowingWindow.Key.of("Same","4"),true))
        val last=read(NexusFollowingWindow.Key.of("same","6"))
        assertEquals(listOf("7","8"),last.rows)
        assertFalse(last.next)
        assertEquals(second,read(NexusFollowingWindow.Key.of("Same","7"),true))
    }

    @Test fun matchBeyondPriorDisplayCapsWithoutConstructingEveryRow(){
        val search=NexusFollowingWindow<Int>("ÉTOILE")
        var hydrated=0
        repeat(25000){n->search.offer(if(n==23001)"Étoile" else "Artist","p:"+n){hydrated++;n}}
        assertEquals(1,hydrated)
        assertEquals(listOf(23001),search.page().rows)
        val byId=NexusFollowingWindow<Int>("987654")
        byId.offer("Creator","x:profile","987654"){1}
        assertEquals(listOf(1),byId.page().rows)
    }
}
