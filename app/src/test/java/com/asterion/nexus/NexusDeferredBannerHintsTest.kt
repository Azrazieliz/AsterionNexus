package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDeferredBannerHintsTest {
    @Test fun anIndependentDrainCoalescesHintsAndRearmsAfterEmpty(){
        val queue=NexusDeferredBannerHints(4,2)
        val a=NexusDeferredBannerHints.Hint("one","/Art/a")
        val b=NexusDeferredBannerHints.Hint("one","/Art/b")
        val c=NexusDeferredBannerHints.Hint("two","/Art/a")
        assertTrue(queue.offer(a))
        assertFalse(queue.offer(a))
        assertFalse(queue.offer(b))
        assertFalse(queue.offer(c))
        assertEquals(listOf(a,b),queue.take())
        assertEquals(listOf(c),queue.take())
        assertTrue(queue.take().isEmpty())
        assertTrue(queue.offer(a))
        assertEquals(listOf(a),queue.take())
    }
    @Test fun overflowIsOnlyAnOpportunisticHintAndNeverReservesADrain(){
        val queue=NexusDeferredBannerHints(1,1)
        val a=NexusDeferredBannerHints.Hint("one","/A")
        val b=NexusDeferredBannerHints.Hint("one","/B")
        assertTrue(queue.offer(a))
        assertFalse(queue.offer(b))
        assertEquals(listOf(a),queue.take())
        assertTrue(queue.take().isEmpty())
        assertTrue(queue.offer(b))
        assertEquals(listOf(b),queue.take())
    }
}
