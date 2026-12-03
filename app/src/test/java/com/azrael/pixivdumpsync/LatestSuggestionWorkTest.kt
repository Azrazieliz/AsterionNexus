package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class LatestSuggestionWorkTest {
    @Test fun rapidReplacementKeepsOnlyLatestResultWhenProviderIgnoresCancellation() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val secondRan = AtomicBoolean(false)
        val results = CopyOnWriteArrayList<String>()
        LatestSuggestionWork().use { work ->
            work.submit({
                entered.countDown()
                while (true) {
                    try { release.await(); break } catch (_: InterruptedException) { }
                }
                "stale"
            }) { _, result -> results.add(result.getOrThrow()) }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            work.submit({ secondRan.set(true); "superseded" }) { _, result -> results.add(result.getOrThrow()) }
            work.submit({ "latest" }) { _, result ->
                results.add(result.getOrThrow()); delivered.countDown()
            }
            release.countDown()
            assertTrue(delivered.await(2, TimeUnit.SECONDS))
            assertFalse(secondRan.get())
            assertEquals(listOf("latest"), results.toList())
        }
    }

    @Test fun closingInvalidatesAnAlreadyPostedUiDelivery() {
        val ready = CountDownLatch(1)
        var deliveredToken = -1L
        val work = LatestSuggestionWork()
        work.submit({ "result" }) { token, _ -> deliveredToken = token; ready.countDown() }
        assertTrue(ready.await(2, TimeUnit.SECONDS))
        assertTrue(work.isCurrent(deliveredToken))
        work.close()
        assertFalse(work.isCurrent(deliveredToken))
        assertFalse(work.submit({ "closed" }) { _, _ -> fail("Closed screen received work") })
    }

    @Test fun queryFailureIsDeliveredWithoutAnUncaughtWorkerException() {
        val ready = CountDownLatch(1)
        var failed: Throwable? = null
        LatestSuggestionWork().use { work ->
            work.submit<String>({ throw IllegalStateException("Unavailable source database") }) { _, result ->
                failed = result.exceptionOrNull(); ready.countDown()
            }
            assertTrue(ready.await(2, TimeUnit.SECONDS))
            assertTrue(failed is IllegalStateException)
        }
    }
}
