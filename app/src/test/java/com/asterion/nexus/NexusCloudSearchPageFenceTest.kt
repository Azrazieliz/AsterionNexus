package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCloudSearchPageFenceTest {
    private val current=NexusCloudSearchPageFence.Snapshot(7,21)

    @Test fun delayedWrongScopeOffsetAndDuplicateCallbacksCannotClaimTheCurrentPage(){
        val fence=NexusCloudSearchPageFence("account-a")
        fence.begin(1,0,current)
        val next=fence.begin(2,192,current)
        assertNull(fence.receive("account-a",1,0))
        assertNull(fence.receive("account-b",2,192))
        assertNull(fence.receive("account-a",2,0))
        assertNull(fence.receive("account-a",2,-1))
        assertSame(next,fence.receive("account-a",2,192))
        assertNull(fence.receive("account-a",2,192))
        assertTrue(next.acceptsSnapshot(current))
    }

    @Test fun laterPageFailureRetriesThatPageOnlyOnItsOriginalCatalogue(){
        val fence=NexusCloudSearchPageFence("account-a")
        val page=fence.begin(2,192,current)
        fence.fail(checkNotNull(fence.receive("account-a",2,192)))
        assertEquals(192,fence.retryOffset(current))
        for(changed in listOf(current.copy(generation=8),current.copy(revision=22),current.copy(revision=-1))){
            assertFalse(page.acceptsSnapshot(changed))
            assertNull(fence.retryOffset(changed))
        }
        val retry=fence.begin(3,checkNotNull(fence.retryOffset(current)),current)
        assertNull(fence.receive("account-a",2,192))
        fence.fail(page) // A callback that lost ownership cannot rearm its old offset.
        assertNull(fence.retryOffset(current))
        assertSame(retry,fence.receive("account-a",3,192))
        assertNull(fence.retryOffset(current))
    }

    @Test fun theFirstContinuationPinsCoverageBeforeAnyRowsReturn(){
        val fence=NexusCloudSearchPageFence("account-a")
        fence.begin(1,0,current)
        assertFalse(fence.hasContinuation)
        // The size of an index page is private to the index. Any nonzero
        // offset pins once issued, even if its first response is a failure.
        fence.begin(2,1,current)
        assertTrue(fence.hasContinuation)
        fence.fail(checkNotNull(fence.receive("account-a",2,1)))
        assertTrue(fence.hasContinuation)
        assertEquals(1,fence.retryOffset(current))
        fence.clear()
        assertFalse(fence.hasContinuation)
        assertNull(fence.receive("account-a",2,1))
        assertNull(fence.retryOffset(current))
    }

    @Test fun aNewQueryOrRevocationRemovesTheOldContinuation(){
        val fence=NexusCloudSearchPageFence("account-a")
        fence.begin(2,96,current)
        fence.clear()
        assertNull(fence.receive("account-a",2,96))
        val unissued=NexusCloudSearchPageFence.Snapshot(0,-1)
        val first=fence.begin(3,0,unissued)
        assertFalse(first.acceptsSnapshot(unissued))
        assertTrue(first.acceptsSnapshot(current))
        fence.fail(checkNotNull(fence.receive("account-a",3,0)))
        assertEquals(0,fence.retryOffset(unissued))
        fence.clear()
        assertNull(fence.retryOffset(current))
    }
}
