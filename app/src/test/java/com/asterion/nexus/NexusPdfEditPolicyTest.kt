package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPdfEditPolicyTest{
    @Test fun reorderRetainsOriginalPageIdentityAndExclusion(){
        val pages=listOf(NexusPdfEditPolicy.Page(0,0,true),NexusPdfEditPolicy.Page(1,90,false),NexusPdfEditPolicy.Page(2,180,true))
        val moved=NexusPdfEditPolicy.reorder(pages,2,0)
        assertEquals(listOf(2,0,1),moved.map{it.source})
        assertTrue(NexusPdfEditPolicy.valid(moved,3))
        assertFalse(NexusPdfEditPolicy.valid(moved.map{it.copy(included=false)},3))
        assertFalse(NexusPdfEditPolicy.valid(listOf(pages[0],pages[0],pages[2]),3))
        assertEquals(0,NexusPdfEditPolicy.rotate(270,90))
    }
}
