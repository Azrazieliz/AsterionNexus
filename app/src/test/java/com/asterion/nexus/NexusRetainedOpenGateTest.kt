package com.asterion.nexus

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class NexusRetainedOpenGateTest {
    private data class Pin(val digest: String)
    private data class Row(val account: String, val inventory: String, val objectId: Long, val revision: String)

    private class View {
        val first = Row("mine", "inventory", 9007199254740993L, "rev-1")
        val other = Row("other", "inventory-2", first.objectId, first.revision)
        var pin = Pin("same-search-digest")
        var rows = listOf(first)
        var ready = true
        val gate = NexusRetainedOpenGate({ pin }, { rows }, { ready })
    }

    @Test fun currentForegroundSelectionDeliversOnlyItsResolvedOriginal() = runBlocking {
        val view = View()
        val picked = checkNotNull(view.gate.select(view.first))
        val shown = mutableListOf<String>()
        view.gate.open(picked, { pin, row ->
            assertSame(picked.pin, pin)
            assertSame(view.first, row)
            "exact selected descriptor"
        }, { shown.add(it) })
        assertEquals(listOf("exact selected descriptor"), shown)
    }

    @Test fun consentReviewAndUndisplayedAccountsCannotStartARead() = runBlocking {
        val view = View()
        assertNull(view.gate.select(view.other))
        val picked = checkNotNull(view.gate.select(view.first))
        view.ready = false
        assertNull(view.gate.select(view.first))
        view.gate.open(picked, { _, _ -> error("must not request provider") }, { fail("must not open") })
    }

    @Test fun lateReadIsRetiredAcrossPauseEvenAfterTheSameViewResumes() = runBlocking {
        val view = View()
        val picked = checkNotNull(view.gate.select(view.first))
        val remote = CompletableDeferred<String>()
        val shown = mutableListOf<String>()
        val read = launch(start = CoroutineStart.UNDISPATCHED) {
            view.gate.open(picked, { _, _ -> remote.await() }, { shown.add(it) })
        }
        view.ready = false // ON_PAUSE
        view.gate.revoke()
        assertNull(view.gate.select(view.first))
        view.ready = true // same pin/rows after consent revalidation
        remote.complete("old viewer launch")
        read.join()
        assertTrue(shown.isEmpty())
    }

    @Test fun noPublishWhileTheConsentRereadIsStillPending() = runBlocking {
        val view = View()
        val picked = checkNotNull(view.gate.select(view.first))
        val remote = CompletableDeferred<String>()
        val read = launch(start = CoroutineStart.UNDISPATCHED) {
            view.gate.open(picked, { _, _ -> remote.await() }, { fail("consent not rechecked") })
        }
        view.ready = false
        remote.complete("would open while rechecking consent")
        read.join()
    }

    @Test fun equalDigestIsNotTheSamePinAndDifferentEvidenceCannotReplaceTheSelectedRow() = runBlocking {
        for (replacement in listOf<(View)->Unit>(
            { it.pin = it.pin.copy() },
            { it.rows = listOf(it.other) },
            { it.rows = listOf(it.first.copy(revision = "rev-2")) },
            { it.rows = listOf(it.first.copy(objectId = it.first.objectId - 1)) }
        )) {
            val view = View()
            val picked = checkNotNull(view.gate.select(view.first))
            val remote = CompletableDeferred<String>()
            val read = launch(start = CoroutineStart.UNDISPATCHED) {
                view.gate.open(picked, { _, _ -> remote.await() }, { fail("selected revision was replaced") })
            }
            replacement(view)
            remote.complete("stale descriptor")
            read.join()
        }
    }

    @Test fun replacementOpenWinsWithEitherResponseOrder() = runBlocking {
        for (olderRepliesFirst in listOf(true, false)) {
            val view = View()
            val shown = mutableListOf<String>()
            val old = checkNotNull(view.gate.select(view.first))
            val oldResponse = CompletableDeferred<String>()
            val newerResponse = CompletableDeferred<String>()
            val oldRead = launch(start = CoroutineStart.UNDISPATCHED) {
                view.gate.open(old, { _, _ -> oldResponse.await() }, { shown.add(it) })
            }
            view.gate.revoke()
            view.rows = listOf(view.first, view.other)
            val newer = checkNotNull(view.gate.select(view.other))
            val newerRead = launch(start = CoroutineStart.UNDISPATCHED) {
                view.gate.open(newer, { _, row ->
                    assertSame(view.other, row)
                    newerResponse.await()
                }, { shown.add(it) })
            }
            if (olderRepliesFirst) {
                oldResponse.complete("earlier selection"); oldRead.join()
                assertTrue(shown.isEmpty())
                newerResponse.complete("new exact selection"); newerRead.join()
            } else {
                newerResponse.complete("new exact selection"); newerRead.join()
                oldResponse.complete("earlier selection"); oldRead.join()
            }
            assertEquals(listOf("new exact selection"), shown)
        }
    }

    @Test fun cancelledReadCannotPublishEvenIfResolverReturns() = runBlocking {
        val view = View()
        val picked = checkNotNull(view.gate.select(view.first))
        val remote = CompletableDeferred<String>()
        val read = launch(start = CoroutineStart.UNDISPATCHED) {
            view.gate.open(picked, { _, _ -> withContext(NonCancellable) { remote.await() } }, { fail("cancelled") })
        }
        read.cancel()
        remote.complete("late successful read")
        read.join()
        assertTrue(read.isCancelled)
    }
}
