package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class BootRestoreDeliveryFenceTest {
    @Test fun replacementCannotRearmOrFinishTheStoppedDelivery() {
        val fence = BootRestoreDeliveryFence()
        val first = fence.begin()
        var watchdogs = 0
        var discoveries = 0
        val reports = mutableListOf<String>()
        assertEquals(1, fence.submit(first) { ++watchdogs })
        // Old watchdog receipt is still pending when Android starts B.
        fence.stop()
        val replacement = fence.begin()
        assertFalse(fence.isCurrent(first))
        assertTrue(fence.isCurrent(replacement))
        assertNull(fence.submit(first) { ++discoveries })
        fence.finish(first) { reports += "stale finish" }
        assertEquals(1, fence.submit(replacement) { ++discoveries })
        fence.finish(replacement) { reports += "current finish" }
        fence.finish(replacement) { reports += "duplicate finish" }
        assertEquals(listOf("current finish"), reports)
        assertEquals(1, watchdogs)
        assertEquals(1, discoveries)
    }

    @Test fun stoppedDeliveryCannotSubmitOrReportEvenWithoutAReplacement() {
        val fence = BootRestoreDeliveryFence()
        val first = fence.begin()
        fence.stop()
        assertNull(fence.submit(first) { fail("Stop must not dispatch another exact wake") })
        fence.finish(first) { fail("JobScheduler already stopped this delivery") }
    }
}
