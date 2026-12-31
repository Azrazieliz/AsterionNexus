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

    @Test fun completedShortReverseRevealsButLongReturningOrFlungMotionDoesNot(){
        val contact=NexusChromeScrollContact(2f)
        contact.begin()
        contact.motion(0f,20f)
        assertFalse(contact.release())
        contact.motion(0f,24f)
        assertTrue(contact.release())
        assertFalse(contact.hide())
        contact.fling()
        assertFalse(contact.release())
        contact.begin()
        contact.motion(0f,200f)
        contact.motion(0f,-156f)
        assertTrue(contact.hide())
        assertFalse(contact.release())
        contact.begin()
        contact.motion(34f,50f)
        assertFalse(contact.release())
        contact.begin()
        contact.motion(0f,50f)
        contact.cancel()
        assertFalse(contact.release())
        contact.begin()
        contact.motion(0f,-22f)
        assertTrue(contact.hide())
        assertFalse(contact.release())
    }

    @Test fun galleryMetadataDoesNotStealAClaimedOrMultipointerDrag(){
        val stopped=NexusMetadataContact.Action.STOP
        val waiting=NexusMetadataContact.Action.WAIT
        val reveal=NexusMetadataContact.Action.REVEAL
        val child=NexusMetadataContact(true,24f,64f)
        assertEquals(stopped,child.observe(12f,7f,1,true,true))
        assertEquals(stopped,child.observe(12f,90f,1,true,false))
        val pinch=NexusMetadataContact(true,24f,64f)
        assertEquals(stopped,pinch.observe(0f,5f,2,true,false))
        assertEquals(stopped,pinch.observe(0f,90f,1,true,false))
        assertEquals(stopped,NexusMetadataContact(true,24f,64f).observe(0f,90f,1,false,false))

        val cross=NexusMetadataContact(true,24f,64f)
        assertEquals(waiting,cross.observe(6f,19f,1,true,false))
        assertEquals(reveal,cross.observe(8f,78f,1,true,false))
        assertEquals(stopped,cross.observe(8f,89f,1,true,false))
        assertEquals(reveal,NexusMetadataContact(false,24f,64f).observe(78f,8f,1,true,false))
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
