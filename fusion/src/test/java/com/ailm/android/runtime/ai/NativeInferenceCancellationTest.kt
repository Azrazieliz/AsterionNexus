package com.ailm.android.runtime.ai

import com.ailm.android.runtime.CoreArtworkFallbackPolicy
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class NativeInferenceCancellationTest {
    private val policy = CoreArtworkFallbackPolicy
    private val pin = policy.decode("a".repeat(64) + ":" + "b".repeat(64))!!

    private fun request(ticket: CoreArtworkFallbackPolicy.Ticket?): AiExecutionRequest {
        val id = UUID.randomUUID().toString()
        return AiExecutionRequest(id, id, "tag_prediction", policy.MODEL_ID, policy.VERSION, "onnx",
            attempt = 0, deadlineAtMs = 0,
            payload = ticket?.let { mapOf(policy.TASK_AUTHORITY to it.encode()) }.orEmpty())
    }

    @Test fun queuedCoreRequestCannotStartAfterWithdrawalOrOwnerStop() = runBlocking {
        var started = 0
        val batch = CoreArtworkFallbackPolicy.Ticket(pin, 7L, 3L)
        val selected = batch.copy(generation = null)
        for (ticket in listOf(batch, selected)) {
            val result = runCatching {
                NativeInferenceCancellation.withRequest(request(ticket), { true }, {
                    policy.permits(it, 8L, pin.encode(), pin.encode())
                }) { ++started }
            }
            assertTrue(result.exceptionOrNull() is NativeInferenceCancelledException)
        }
        val stopped = runCatching {
            NativeInferenceCancellation.withRequest(request(batch), { false }, {
                policy.permits(it, 7L, pin.encode(), pin.encode())
            }) { ++started }
        }
        assertTrue(stopped.exceptionOrNull() is NativeInferenceCancelledException)
        assertEquals(0, started)
        assertEquals(1, NativeInferenceCancellation.withRequest(request(batch), { true }, {
            policy.permits(it, 7L, pin.encode(), pin.encode())
        }) { ++started })
    }

    @Test fun withdrawalDropsInflightResultButDelayedCallbackSparesReapprovalAndOrdinaryNativeWork() = runBlocking {
        withTimeout(3_000) {
            var revision = 9L
            val oldEntered = CompletableDeferred<Unit>()
            val newEntered = CompletableDeferred<Unit>()
            val ordinaryEntered = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            var disposed = 0
            val old = async {
                runCatching {
                    NativeInferenceCancellation.withRequest(
                        request(CoreArtworkFallbackPolicy.Ticket(pin, 9L, null)), { true },
                        { policy.permits(it, revision, pin.encode(), null) },
                    ) { oldEntered.complete(Unit); finish.await(); AutoCloseable { disposed++ } }
                }
            }
            oldEntered.await()
            revision = 11L  // Withdraw at 10, explicitly authorize the same edition again at 11.
            val next = async {
                NativeInferenceCancellation.withRequest(
                    request(CoreArtworkFallbackPolicy.Ticket(pin, 11L, null)), { true },
                    { policy.permits(it, revision, pin.encode(), null) },
                ) { newEntered.complete(Unit); finish.await(); "new" }
            }
            val generic = async {
                NativeInferenceCancellation.withRequest(request(null), { false }, { false }) {
                    ordinaryEntered.complete(Unit); finish.await(); "ordinary"
                }
            }
            newEntered.await()
            ordinaryEntered.await()
            NativeInferenceCancellation.cancelWithdrawnCoreArtwork(10L)
            finish.complete(Unit)
            assertTrue(old.await().exceptionOrNull() is NativeInferenceCancelledException)
            assertEquals(1, disposed)
            assertEquals("new", next.await())
            assertEquals("ordinary", generic.await())
        }
    }

    @Test fun delayedStopCannotTerminateNewResumeOrIndependentAnalysis() {
        assertTrue(NativeInferenceScope(true, 10).supersededBy(11))
        assertFalse(NativeInferenceScope(true, 12).supersededBy(11))
        assertFalse(NativeInferenceScope(true, 11).supersededBy(11))
        assertFalse(NativeInferenceScope(false, 10).supersededBy(11))
    }

    @Test fun cancelIsIdempotentAndDoesNotTouchClosedNativeHandles() {
        val scope = NativeInferenceScope(automation = true)
        val terminations = AtomicInteger()
        val registration = scope.attach { terminations.incrementAndGet() }
        assertTrue(scope.cancel())
        assertFalse(scope.cancel(deadline = true))
        assertEquals(1, terminations.get())
        registration.close()
        scope.close()
        assertFalse(scope.cancel())
        assertEquals(1, terminations.get())
    }

    @Test fun completedRunCannotCancelTheNextRun() {
        val old = NativeInferenceScope(automation = true)
        old.close()
        val next = NativeInferenceScope(automation = false)
        val calls = AtomicInteger()
        next.attach { calls.incrementAndGet() }.use {
            assertFalse(old.cancel())
            next.checkActive()
            assertEquals(0, calls.get())
        }
        next.close()
    }

    @Test fun closingHandleWaitsForConcurrentTermination() {
        val scope = NativeInferenceScope(automation = true)
        val terminating = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val registration = scope.attach {
                terminating.countDown()
                check(release.await(3, TimeUnit.SECONDS))
            }
            val cancellation = pool.submit<Boolean> { scope.cancel() }
            assertTrue(terminating.await(3, TimeUnit.SECONDS))
            val closing = pool.submit { registration.close() }
            try { closing.get(100, TimeUnit.MILLISECONDS); fail("Options handle closed during native termination") }
            catch (_: java.util.concurrent.TimeoutException) { }
            release.countDown()
            assertTrue(cancellation.get(3, TimeUnit.SECONDS))
            closing.get(3, TimeUnit.SECONDS)
            scope.close()
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun expiredScopeRejectsNewNativeWork() {
        val scope = NativeInferenceScope(automation = true)
        scope.cancel(deadline = true)
        try { scope.attach { fail("Must not register work after deadline") }; fail("Expected cancellation") }
        catch (cancelled: NativeInferenceCancelledException) { assertTrue(cancelled.deadline) }
    }
}
