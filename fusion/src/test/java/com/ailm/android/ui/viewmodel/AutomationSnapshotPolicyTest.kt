package com.ailm.android.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

class AutomationSnapshotPolicyTest {
    @Test fun freshReadinessDropsStaleSetupFlagsButKeepsProgress() {
        val previous = mapOf<String,Any>("automation_generation" to 7L, "automation_processed" to 9,
            "automation_readiness_ready" to false, "automation_readiness_deferred_model_installation" to true)
        val incoming = mapOf<String,Any>("automation_generation" to 7L, "automation_readiness_ready" to true)
        val merged = AutomationSnapshotPolicy.merge(previous, incoming)
        assertEquals(null, merged["automation_readiness_deferred_model_installation"])
        assertEquals(true, merged["automation_readiness_ready"])
        assertEquals(9, merged["automation_processed"])
    }
    @Test fun delayedModelScanCannotUndoStopOrProcessedCounters() {
        val stopped = mapOf<String, Any>("automation_updated_at_ms" to 200L,
            "automation_status" to "stopped", "automation_processed" to 12)
        val delayed = mapOf<String, Any>("automation_updated_at_ms" to 100L,
            "automation_status" to "running", "automation_processed" to 3, "models" to 2)
        val merged = AutomationSnapshotPolicy.merge(stopped, delayed)
        assertEquals("stopped", merged["automation_status"])
        assertEquals(12, merged["automation_processed"])
        assertEquals(2, merged["models"])
    }

    @Test fun newerRunCanResetProgressWithoutRetainingOldCounters() {
        val old = mapOf<String, Any>("automation_updated_at_ms" to 100L,
            "automation_status" to "completed", "automation_processed" to 12)
        val restarted = mapOf<String, Any>("automation_updated_at_ms" to 200L,
            "automation_status" to "queued", "automation_processed" to 0)
        val merged = AutomationSnapshotPolicy.merge(old, restarted)
        assertEquals("queued", merged["automation_status"])
        assertEquals(0, merged["automation_processed"])
    }

    @Test fun newerGenerationWinsEvenWhenWallClockMovesBackwards() {
        val previous = mapOf<String, Any>("automation_generation" to 4L,
            "automation_updated_at_ms" to 200L, "automation_status" to "completed", "automation_processed" to 12)
        val newRun = mapOf<String, Any>("automation_generation" to 5L,
            "automation_updated_at_ms" to 100L, "automation_status" to "queued", "automation_processed" to 0)
        val merged = AutomationSnapshotPolicy.merge(previous, newRun)
        assertEquals("queued", merged["automation_status"])
        assertEquals(0, merged["automation_processed"])
        assertEquals(merged, AutomationSnapshotPolicy.merge(merged, previous))
        assertEquals(merged, AutomationSnapshotPolicy.merge(merged, previous - "automation_generation"))
    }

    @Test fun failedStatusReadDoesNotEraseLastObservedState() {
        val current = mapOf<String, Any>("automation_updated_at_ms" to 200L,
            "automation_status" to "running", "automation_processed" to 9)
        assertEquals(current, AutomationSnapshotPolicy.merge(current, emptyMap()))
    }
}
