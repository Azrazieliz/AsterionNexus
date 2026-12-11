package com.asterion.nexus

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NexusCollectionReadTest {
    private class Locked : Exception()
    private val isLock: (Exception) -> Boolean = { it is Locked }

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
