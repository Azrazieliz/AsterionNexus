package com.asterion.nexus

import com.asterion.nexus.NexusGifAdmission.Candidate
import org.junit.Assert.*
import org.junit.Test

class NexusGifAdmissionTest {
    @Test fun adjacentGifsAreOfferedOneTurnEachStartingAtCentre(){
        val visible=NexusGifAdmission.visible(0,600,listOf(
            Candidate("top",10,150),Candidate("a",205,200),Candidate("b",205,200),
            Candidate("c",205,200),Candidate("tail",520,180)))
        assertEquals(listOf("a","b","c","top"),visible)
        val admission=NexusGifAdmission()
        var turn=admission.update(visible)!!
        for(key in visible){
            assertEquals(key,turn.key)
            turn=admission.finish(turn)!!
        }
        // Never restart the same originals in a loop over an idle viewport.
        assertEquals("top",turn.key)
        assertSame(turn,admission.update(visible))
        assertSame(turn,admission.finish(turn))
    }

    @Test fun failedFirstOriginalDoesNotBlockOthersOrStartOverOnRemeasure(){
        val admission=NexusGifAdmission()
        val first=admission.update(listOf("unreadable","second"))!!
        assertSame(first,admission.update(listOf("second","unreadable")))
        val next=admission.finish(first)!!
        assertEquals("second",next.key)
        assertSame(next,admission.update(listOf("unreadable","third","second")))
        val third=admission.finish(next)!!
        assertEquals("third",third.key)
        assertSame(third,admission.finish(first))
        assertSame(third,admission.finish(third))
    }

    @Test fun revisionChangeNeverInheritsOldTurnOrCompletion(){
        val admission=NexusGifAdmission()
        val old=admission.update(listOf("account:object:v1"))!!
        assertSame(old,admission.finish(old))
        val fresh=admission.update(listOf("account:object:v2","peer"))!!
        assertEquals("account:object:v2",fresh.key)
        assertSame(fresh,admission.finish(old))
        assertEquals("peer",admission.finish(fresh)?.key)
    }

    @Test fun scrollingReleasesImmediatelyAndStaleCallbackIsIgnoredOnReturn(){
        val admission=NexusGifAdmission()
        val visible=listOf("one","two")
        val first=admission.update(visible)!!
        assertNull(admission.update(emptyList()))
        assertNull(admission.finish(first))
        val again=admission.update(visible)!!
        assertNotSame(first,again)
        assertEquals(first.key,again.key)
        assertSame(again,admission.finish(first))
        assertEquals("two",admission.finish(again)?.key)
    }

    @Test fun viewportCoverageHandlesTallRowsPaddingAndDuplicateKeys(){
        val items=listOf(Candidate("tall",-150,500),Candidate("below",-56,100),
            Candidate("boundary",35,100),Candidate("invalid",10,0),
            Candidate("tall",-150,500),Candidate("outside",Int.MAX_VALUE,100))
        assertEquals(listOf("boundary","tall"),NexusGifAdmission.visible(-10,90,items))
        assertTrue(NexusGifAdmission.visible(90,90,items).isEmpty())
    }

    @Test fun appendedPageDoesNotInterruptOrReplayExistingOriginals(){
        val admission=NexusGifAdmission()
        val first=admission.update(listOf("first"))!!
        assertSame(first,admission.finish(first))
        val second=admission.update(listOf("first","other-account:first"))!!
        assertEquals("other-account:first",second.key)
        assertSame(second,admission.finish(second))
        assertNull(admission.update(listOf("first")))
        assertEquals("fresh",admission.update(listOf("first","fresh"))?.key)
    }

    @Test fun exactDeviceListingRejectsReplacementAndLostRevision(){
        val observed=NexusObservedDeviceImage(35,100)
        assertTrue(observed.matches(35,100))
        assertFalse(observed.matches(40,100))
        assertFalse(observed.matches(35,101))
        assertFalse(observed.matches(null,null))
    }

    @Test fun weakDeviceListingRemainsDisplayOnlyAndChecksAvailableFacts(){
        val unknownTime=NexusObservedDeviceImage(35,0)
        assertTrue(unknownTime.matches(null,null))
        assertTrue(unknownTime.matches(35,101))
        assertFalse(unknownTime.matches(36,101))
        val unknownSize=NexusObservedDeviceImage(-1,103)
        assertTrue(unknownSize.matches(36,103))
        assertFalse(unknownSize.matches(36,100))
    }

    @Test fun oneMissingFieldNeverMasksAnotherContradiction(){
        val observed=NexusObservedDeviceImage(35,0)
        assertFalse(observed.matches(36,null))
        assertFalse(observed.matches(0,null))
        assertTrue(observed.matches(35,null))
        assertFalse(NexusObservedDeviceImage(-1,103).matches(null,104))
        assertFalse(NexusObservedDeviceImage(35,103).matches(35,null))
        assertFalse(NexusObservedDeviceImage(35,103).matches(null,103))
    }

    @Test fun displayLeaseRetainsIndependentFactsWithoutInferringAStrongRevision(){
        val pin=NexusDeviceDisplayPin()
        assertTrue(pin.admit(35,null))
        assertTrue(pin.admit(null,103))
        assertTrue(pin.admit(null,null))
        assertFalse(pin.admit(null,104))
        assertFalse(pin.admit(36,null))
        assertTrue(pin.admit(35,103))
        assertFalse(pin.admit(null,103))
        assertFalse(pin.admit(35,null))
    }
}
