package com.ailm.android.runtime

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class ReadinessSnapshotCacheTest {
    @Test fun concurrentHeartbeatAndWorkerShareOneObservation() {
        val cache = ReadinessSnapshotCache<Int>(5_000) { 100L }
        val reads = AtomicInteger()
        val pool = Executors.newFixedThreadPool(8)
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        try {
            val futures = (1..8).map {
                pool.submit<Int> {
                    ready.countDown()
                    assertTrue(start.await(3, TimeUnit.SECONDS))
                    cache.get { reads.incrementAndGet() }
                }
            }
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            start.countDown()
            futures.forEach { assertEquals(1, it.get(3, TimeUnit.SECONDS).toInt()) }
            assertEquals(1, reads.get())
        } finally { pool.shutdownNow() }
    }

    @Test fun expirationAndExplicitRefreshObserveChangedModelAvailability() {
        var now = 0L
        val cache = ReadinessSnapshotCache<Boolean>(5_000) { now }
        assertFalse(cache.get { false })
        now = 4_999
        assertFalse(cache.get { true })
        now = 5_000
        assertTrue(cache.get { true })
        cache.invalidate()
        assertFalse(cache.get { false })
    }

    @Test fun failedExpiredReadCannotRenewAnOldReadyState() {
        var now = 0L
        val cache = ReadinessSnapshotCache<Boolean>(5_000) { now }
        assertTrue(cache.get { true })
        now = 5_000
        try { cache.get { error("unavailable") }; fail("Failure must remain visible") }
        catch (_: IllegalStateException) { }
        assertFalse(cache.get { false })
    }
}
