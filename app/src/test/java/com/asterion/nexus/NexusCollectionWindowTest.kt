package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCollectionWindowTest {
    private fun page(i:Int)=NexusCollectionWindow.Page(i,listOf(i*2,i*2+1),i+1)
    @Test fun rewindAndAdvanceDoNotRetainOrDropEarlierRows(){
        val window=NexusCollectionWindow<Int,Int>()
        window.replace(listOf(page(0)),false)
        for(i in 1..4000)window.append(page(i))
        assertEquals(3,window.depth)
        assertFalse(window.retains(0,false));assertFalse(window.retains(5,true))
        assertTrue(window.retains(2,false));assertTrue(window.retains(2,true))
        assertEquals(7996L,window.offset)
        assertEquals((7996..8001).toList(),window.rows)
        window.prepend(page(window.previous!!))
        assertEquals((7994..7999).toList(),window.rows)
        window.append(page(window.next!!))
        assertEquals((7996..8001).toList(),window.rows)
        while(window.previous!=null)window.prepend(page(window.previous!!))
        assertEquals((0..5).toList(),window.rows)
        assertEquals(0L,window.offset)
    }
    @Test fun deletionReloadsOnlyTheAffectedWindowAndRefusesAChangedPredecessor(){
        val window=NexusCollectionWindow<Int,Int>()
        window.replace(listOf(page(0),page(1),page(2)),false)
        window.append(page(3))
        window.replace(listOf(NexusCollectionWindow.Page(1,listOf(3,4),2)),true)
        assertEquals(2L,window.offset)
        assertTrue(runCatching{window.prepend(NexusCollectionWindow.Page(0,listOf(0,1),3))}.isFailure)
        window.prepend(page(0))
        assertEquals(listOf(0,1,3,4),window.rows)
    }
}
