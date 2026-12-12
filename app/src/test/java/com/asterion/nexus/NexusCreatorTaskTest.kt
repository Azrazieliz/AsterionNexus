package com.asterion.nexus

import com.asterion.nexus.NexusCreatorTask.Stage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorTaskTest {
    private val request = NexusCreatorTask("ccd67940-2199-4bf8-9d26-afedb74222f0", "K01", "Study A",
        listOf(NexusCreatorTask.Original("content://device/one", "My original")), null, 1700000000000L)
    private val setup = NexusCreatorTask.Setup("e".repeat(64), "a".repeat(64), "K03", "Exact run", "source", "1".repeat(64), "destination", "native-job")
    private fun outcome(state: String) = JSONObject().put("state", state).put("message", "Current signed boundary")
    private fun complete() = outcome("completed").put("revision", "1".repeat(64)).put("sha256", "2".repeat(64))
    private fun roundTrip(task: NexusCreatorTask) = NexusCreatorTask.read(task.id, JSONObject(task.encode().toString()))
    private fun rejects(block: () -> Any?) { assertTrue(runCatching { block() }.isFailure) }

    @Test fun allSupportedRolesRoundTripWithoutInventedRevisions() {
        val expected = (1..7).map { "K0$it" } + (1..9).map { "E0$it" }
        assertEquals(expected, NexusInitialBaselines.profiles.keys.toList())
        for (profile in expected) {
            val row = request.copy(profile = profile)
            assertEquals(row, roundTrip(row))
            val prepared = row.start()!!.resolve(outcome("prepared"))
            assertNull(prepared.revision)
            assertNull(prepared.sha256)
            assertNotEquals(Stage.COMPLETED, prepared.stage)
        }
        rejects { request.copy(profile = "E10") }
    }

    @Test fun retainedRunCannotUseRewrittenObjectiveRoleOrMixedEvidence() {
        val bound = request.copy(setup = setup, originals = emptyList(), profile = setup.profile, objective = setup.identity)
        assertEquals(bound, roundTrip(bound))
        rejects { bound.copy(profile = "E09") }
        rejects { bound.copy(objective = "Different run") }
        rejects { bound.copy(originals = request.originals) }
        rejects { bound.copy(setup = null) }
        rejects { setup.copy(targetNamespace = setup.namespace) }
        rejects { setup.copy(jobId = "bad-id") }
        rejects { setup.copy(revision = "not-a-revision") }
    }

    @Test fun directAuthoringRejectsInvalidRepeatedAndExcessiveInputs() {
        rejects { request.copy(originals = emptyList()) }
        rejects { request.copy(originals = request.originals + request.originals) }
        rejects { request.copy(objective = "x") }
        rejects { request.copy(objective = "x".repeat(2001)) }
        rejects { request.originals[0].copy(uri = "https://example.invalid/signed") }
        rejects { request.originals[0].copy(uri = "file:///private") }
        val set = (0..16).map { request.originals.single().copy(uri = "content://device/$it") }
        rejects { request.copy(originals = set) }
        assertEquals(16, request.copy(originals = set.take(16)).originals.size)
        rejects { request.copy(profile = "K06", originals = set.take(2)) }
    }

    @Test fun cancelledQueuedActivationCannotStartOrOverwriteLaterAttempt() {
        val stopped = roundTrip(request.cancel())
        assertEquals(Stage.CANCELLED, stopped.stage)
        assertNull(stopped.start())
        assertEquals(stopped, stopped.progress("stale"))
        val next = stopped.resume()
        assertTrue(next.attempt > stopped.attempt)
        assertNotEquals(stopped.workName, next.workName)
        assertEquals(request.originals, next.originals)
        assertEquals(request.id, next.id)
        assertEquals(request.objective, next.objective)
        assertEquals(Stage.RUNNING, next.start()!!.stage)
        rejects { next.resume() }
        rejects { stopped.resolve(complete()) }
    }

    @Test fun runningCancellationNeedsAcknowledgementAndCannotBuryNativeCommit() {
        val stopping = request.start()!!.progress("Fitting 2/10").cancel()
        assertEquals(Stage.STOPPING, stopping.stage)
        assertFalse(stopping.canResume)
        assertEquals(stopping, stopping.progress("late callback"))
        assertEquals(Stage.CANCELLED, stopping.interrupted().stage)
        assertEquals(Stage.CANCELLED, stopping.failed("stopped").stage)
        val actual = stopping.resolve(complete())
        assertEquals(Stage.COMPLETED, actual.stage)
        assertEquals(actual, roundTrip(actual))
        assertEquals(actual, actual.cancel())
        assertEquals(actual, actual.progress("late callback"))
        assertNull(actual.start())
        rejects { actual.resume() }
    }

    @Test fun incompleteOrInvalidReceiptsNeverCountAsFiles() {
        val running = request.start()!!
        rejects { running.resolve(outcome("completed")) }
        rejects { running.resolve(outcome("completed").put("revision", "1".repeat(64))) }
        rejects { running.resolve(complete().put("sha256", "unknown")) }
        rejects { running.resolve(complete().put("state", "blocked")) }
        rejects { running.resolve(outcome("unknown")) }
        val review = running.resolve(outcome("review"))
        assertFalse(review.canResume)
        assertEquals(Stage.REVIEW, review.stage)
    }

    @Test fun processDeathDoesNotAutoResumeAnIncompleteNativeStep() {
        val interrupted = roundTrip(request.start()!!.progress("Read 1 of 2")).interrupted()
        assertEquals(Stage.INTERRUPTED, interrupted.stage)
        assertNull(interrupted.start())
        assertTrue(interrupted.canResume)
        assertEquals(Stage.QUEUED, interrupted.resume().stage)
        for (status in listOf("prepared", "failed", "blocked")) {
            val row = request.start()!!.resolve(outcome(status))
            assertTrue(row.canResume)
            assertNull(roundTrip(row).start())
        }
    }

    @Test fun mismatchedRecordIdentityAndUnsafeAttemptsFailClosed() {
        rejects { NexusCreatorTask.read(request.id, request.encode().put("id", "../elsewhere")) }
        rejects { request.copy(id = "00000000-0000-0000-0000-00000000000/") }
        rejects { request.copy(attempt = 0) }
        rejects { NexusCreatorTask.read(request.id, request.encode().put("version", 2)) }
        rejects { NexusCreatorTask.read(request.id, request.encode().put("stage", "COMPLETED")) }
    }
}
