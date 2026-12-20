package com.ailm.android.runtime.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiTaskSettlementTest {
    @Test fun onlyARecordedTimeoutHasSettled() {
        assertTrue(isAiTaskSettled("timeout", 95L))
        assertFalse(isAiTaskSettled("timeout", 0L))
        assertFalse(isAiTaskSettled("timeout", -1L))
    }

    @Test fun retryAndUnknownStatesStayUnsettledEvenWithAStaleClock() {
        for (status in listOf("pending", "running", "pausing", "unknown", "")) {
            assertFalse(isAiTaskSettled(status, 95L))
        }
    }

    @Test fun existingQueueAndOwnerOutcomesRemainVisible() {
        for (status in listOf("succeeded", "failed", "cancelled", "paused", "invalid",
            "unsupported", "resource_exhaustion")) {
            assertTrue(isAiTaskSettled(status, 0L))
        }
    }
}
