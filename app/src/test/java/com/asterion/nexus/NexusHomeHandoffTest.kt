package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusHomeHandoffTest {
    @Test fun delayedQueueCannotReopenAfterLeavingAndReturningToHome(){
        val guard=NexusHomeHandoff()
        val tap=guard.begin()
        assertTrue(guard.accepts(tap))
        guard.cancel()
        assertFalse(guard.accepts(tap))
        val returned=guard.begin()
        assertFalse(guard.accepts(tap))
        assertTrue(guard.accepts(returned))
    }

    @Test fun laterSelectionSupersedesAnEarlierQueueWrite(){
        val guard=NexusHomeHandoff()
        val firstVideo=guard.begin()
        val book=guard.begin()
        assertFalse(guard.accepts(firstVideo))
        assertTrue(guard.accepts(book))
    }
}
