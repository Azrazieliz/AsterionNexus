package com.asterion.nexus

import com.asterion.nexus.NexusNavigationGesture.Action.EMPTY_TAP
import com.asterion.nexus.NexusNavigationGesture.Action.INWARD
import com.asterion.nexus.NexusNavigationGesture.Action.NONE
import org.junit.Assert.*
import org.junit.Test

class NexusTouchPolicyTest {
    private fun gesture(x:Float=90f,child:Boolean=true)=
        NexusNavigationGesture(x,1080f,3f,24f,500L,child)

    @Test fun smallJitterKeepsTheOriginalClickOwner(){
        val child=gesture()
        assertEquals(NONE,child.observe(9f,8f,22L,false,true,false,true))
        assertEquals(NONE,child.observe(9f,8f,90L,false,false,true,true))
        assertEquals(EMPTY_TAP,gesture(child=false).observe(9f,8f,90L,false,false,true,true))
        assertEquals(NONE,gesture(child=false).observe(0f,0f,90L,true,false,true,true))
        assertEquals(NONE,gesture(child=false).observe(0f,0f,500L,false,false,true,true))
        assertEquals(NONE,gesture(child=false).observe(0f,0f,90L,false,false,false,true))
    }

    @Test fun deliberateInwardSwipeWorksOnAFullGridButNeverStealsChildMotion(){
        val left=gesture()
        assertEquals(NONE,left.observe(138f,2f,80L,false,true,false,true))
        assertEquals(INWARD,left.observe(150f,2f,88L,false,true,false,true))
        assertEquals(NONE,left.observe(170f,2f,100L,false,true,false,true))
        assertEquals(INWARD,gesture(990f).observe(-155f,0f,75L,false,true,false,true))
        val paging=gesture()
        assertEquals(NONE,paging.observe(29f,0f,20L,true,true,false,true))
        assertEquals(NONE,paging.observe(180f,0f,80L,false,true,false,true))
        assertEquals(NONE,gesture(25f).observe(180f,0f,80L,false,true,false,true))
        assertEquals(NONE,gesture(530f).observe(180f,0f,80L,false,true,false,true))
        assertEquals(NONE,gesture().observe(180f,0f,80L,false,true,false,false))
    }

    @Test fun aCancelledOrReturningDragIsNotATap(){
        val cancelled=gesture(child=false)
        cancelled.cancel()
        assertEquals(NONE,cancelled.observe(3f,2f,120L,false,false,true,true))
        val vertical=gesture(child=false)
        assertEquals(NONE,vertical.observe(50f,110f,100L,false,true,false,true))
        assertEquals(NONE,vertical.observe(168f,5f,150L,false,true,false,true))
        assertEquals(NONE,vertical.observe(2f,2f,250L,false,false,true,true))
        val drift=gesture(child=false)
        assertEquals(NONE,drift.observe(5f,28f,50L,false,true,false,true))
        assertEquals(NONE,drift.observe(0f,0f,90L,false,false,true,true))
    }

    @Test fun zoomedTapsAreNotPansUntilActualTouchSlop(){
        val contact=NexusImageContact(18f)
        assertFalse(contact.ownsMotion(1,3f,3f,5f))
        assertFalse(contact.ownsMotion(1,3f,0f,18f))
        assertTrue(contact.ownsMotion(1,3f,16f,16f))
        assertTrue(contact.ownsMotion(1,3f,0f,0f))
        assertTrue(contact.ownsMotion(0,3f,0f,0f))
        assertFalse(NexusImageContact(18f).ownsMotion(1,1f,360f,0f))
    }

    @Test fun pinchOwnsItsTrailingFingerEvenAtOneToOne(){
        val contact=NexusImageContact(18f)
        assertTrue(contact.ownsMotion(2,1f,0f,0f))
        assertTrue(contact.ownsMotion(1,1f,3f,0f))
        assertTrue(contact.ownsMotion(0,1f,0f,0f))
        assertFalse(NexusImageContact(18f).ownsMotion(1,1f,3f,0f))
    }
}
