package com.ailm.android.runtime.ai

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BundledModelInstallGateTest {
    @Test fun concurrentReadinessChecksStartOnlyOneInstallation() {
        val gate = BundledModelInstallGate()
        val pool = Executors.newFixedThreadPool(12)
        val start = CountDownLatch(1)
        try {
            val attempts = (1..12).map { pool.submit<Boolean> { start.await(); gate.begin(100) } }
            start.countDown()
            assertEquals(1, attempts.count { it.get(3, TimeUnit.SECONDS) })
            assertEquals("installing", gate.state)
        } finally { pool.shutdownNow() }
    }

    @Test fun failedExtractionCanRecoverWithBoundedRetryInSameProcess() {
        val gate = BundledModelInstallGate(100)
        assertTrue(gate.begin(1))
        gate.finish("failed", 10)
        assertFalse(gate.begin(109))
        assertTrue(gate.begin(110))
        gate.finish("ready", 120)
        assertFalse(gate.begin(1_000))
        assertEquals("ready", gate.state)
    }

    @Test fun missingReleaseAssetIsNotContinuouslyUnpacked() {
        val gate = BundledModelInstallGate(100)
        assertTrue(gate.begin(0))
        gate.finish("unavailable", 1)
        assertFalse(gate.begin(100_000))
    }
}
