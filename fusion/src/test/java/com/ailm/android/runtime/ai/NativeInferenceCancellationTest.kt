package com.ailm.android.runtime.ai

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class NativeInferenceCancellationTest {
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
