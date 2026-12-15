package com.asterion.nexus

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import org.junit.Assert.*
import org.junit.Test

class NexusCollectionReadTest {
    @Test fun exactCountsRetainTheirWidthAndUnknownTailsStayExplicit(){
        assertEquals("4294967298 items",collectionCount(4294967298L,false))
        assertEquals("8+ items",collectionCount(8,true))
        assertEquals("1 item",collectionCount(1L,false))
    }
    private class Locked : Exception()
    private val isLock: (Exception) -> Boolean = { it is Locked }

    @Test fun overlappingPreviewReadsQueueAndReleaseOnCancellation() = runBlocking {
        val gate = CollectionReadGate()
        val wait = CompletableDeferred<Unit>()
        val holder = async(start = CoroutineStart.UNDISPATCHED) { gate.query { wait.await() } }
        val queued = async(start = CoroutineStart.UNDISPATCHED) { gate.query { "cancelled" } }
        assertFalse(queued.isCompleted)
        queued.cancelAndJoin()
        val next = async(start = CoroutineStart.UNDISPATCHED) { gate.query { "complete" } }
        assertFalse(next.isCompleted)
        holder.cancelAndJoin()
        assertEquals("complete", next.await())
    }

    @Test fun summaryDoesNotInventATotalOrCallAnIncompletePageEmpty() {
        assertEquals("No items", collectionCount(0, false))
        assertEquals("1 item", collectionCount(1, false))
        assertEquals("5 items", collectionCount(5, false))
        assertEquals("8+ items", collectionCount(8, true))
        assertEquals("More items available", collectionCount(0, true))
    }

    @Test fun transientLockReissuesReadAndReturnsOnlyCompleteRows() = runBlocking {
        var calls = 0
        val waits = mutableListOf<Long>()
        val rows = retryCollectionRead(isLock, { waits.add(it) }) {
            if (++calls < 3) throw Locked()
            listOf("saved")
        }
        assertEquals(listOf("saved"), rows)
        assertEquals(listOf(60L, 180L), waits)
        assertEquals(3, calls)
    }

    @Test fun permanentLockSurfacesAfterThreeAttempts() = runBlocking {
        var calls = 0
        val locked = Locked()
        try {
            retryCollectionRead<Unit>(isLock, {}) { calls++; throw locked }
            fail("A busy database must not be reported as an empty collection")
        } catch (failure: Locked) { assertSame(locked, failure) }
        assertEquals(3, calls)
    }

    @Test fun changedSnapshotAndCancellationNeverRetry() = runBlocking {
        for (error in listOf(IllegalStateException("Changed"), CancellationException("Left screen"))) {
            var calls = 0
            try {
                retryCollectionRead<Unit>({ it is CancellationException }, { fail("Unexpected delay") }) {
                    calls++
                    throw error
                }
                fail("Read failed")
            } catch (failure: Exception) { assertSame(error, failure) }
            assertEquals(1, calls)
        }
    }

    @Test fun cancellationDuringBackoffDoesNotResubmit() = runBlocking {
        var calls = 0
        val cancel = CancellationException("Closed")
        try {
            retryCollectionRead<Unit>(isLock, { throw cancel }) { calls++; throw Locked() }
            fail("Retry must stop on cancellation")
        } catch (failure: CancellationException) { assertSame(cancel, failure) }
        assertEquals(1, calls)
    }
}
