package com.ailm.android.runtime.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class FailedDispatchOutcomeTest {
    private val retry = AiRetryDecision(true, 700L, "retry_backoff")
    private val background = AiTaskRecord(
        taskId = "task", taskType = "ocr", modelId = "ocr", version = "1", runtimeHint = "onnx",
        priority = 0, status = "running", progress = 0.1, retryCount = 0, maxRetries = 1,
        cancellationRequested = false, pauseRequested = false, dependencyTaskIds = emptyList(),
        nextRunAtMs = 0L, timeoutMs = 1000L, payload = emptyMap(), result = emptyMap(),
        createdAtMs = 1L, updatedAtMs = 2L, startedAtMs = 3L, finishedAtMs = 0L, errorMessage = "",
        sessionId = "session", dispatchOwner = AiTaskDispatchOwner.BACKGROUND,
    )

    @Test fun ordinaryAttemptKeepsTheAdmittedBackoffAndFailureEvidence() {
        assertEquals(FailedDispatchOutcome("pending", "retry_scheduled", "runtime_failure", "busy", 700L),
            failedDispatchOutcome(background, "runtime_failure", "busy", retry))
    }

    @Test fun ownerControlsWinOverANewRetry() {
        fun state(task: AiTaskRecord) = failedDispatchOutcome(task, "runtime_failure", "busy", retry).taskStatus
        assertEquals("paused", state(background.copy(pauseRequested = true)))
        assertEquals("cancelled", state(background.copy(cancellationRequested = true, pauseRequested = true)))
    }

    @Test fun inlineUnknownAndExhaustedWorkNeverEntersTheOrdinaryQueue() {
        for (task in listOf(
            background.copy(dispatchOwner = AiTaskDispatchOwner.INLINE_ARTWORK),
            background.copy(dispatchOwner = AiTaskDispatchOwner.LEGACY,
                payload = mapOf("direct_automation_dispatch" to true)),
            background.copy(dispatchOwner = 99),
            background.copy(retryCount = 1),
        )) {
            assertEquals(FailedDispatchOutcome("failed", "failed", "runtime_failure", "busy"),
                failedDispatchOutcome(task, "runtime_failure", "busy", retry))
        }
        assertEquals(FailedDispatchOutcome("timeout", "timeout", "timeout", "budget"),
            failedDispatchOutcome(background, "timeout", "budget", retry.copy(shouldRetry = false)))
    }
}
