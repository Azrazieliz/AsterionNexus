package com.asterion.nexus

import com.asterion.nexus.NexusCreatorTask.Stage
import org.json.JSONObject
import org.json.JSONArray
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

    @Test fun directAuthoringRetainsArbitraryRosterAndRejectsInvalidOrRepeatedInputs() {
        rejects { request.copy(originals = emptyList()) }
        rejects { request.copy(originals = request.originals + request.originals) }
        rejects { request.copy(objective = "x") }
        assertEquals("x".repeat(20_001), roundTrip(request.copy(objective="x".repeat(20_001))).objective)
        rejects { request.originals[0].copy(uri = "https://example.invalid/signed") }
        rejects { request.originals[0].copy(uri = "file:///private") }
        val set = (0..16).map { request.originals.single().copy(uri = "content://device/$it") }
        assertEquals(set,roundTrip(request.copy(originals=set)).originals)
        rejects { request.copy(profile="E01",originals=set,acquire=true) } // explicit fixed experiment, not ordinary intake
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
        rejects { NexusCreatorTask.read(request.id, request.encode().put("version", 3)) }
        rejects { NexusCreatorTask.read(request.id, request.encode().put("stage", "COMPLETED")) }
    }

    @Test fun corruptOrMissingStudyDoesNotHideTheNextEligibleStudy() {
        val eligible = request.copy(profile = "E07", acquire = true, stage = Stage.PREPARED)
        val checked = mutableListOf<String>()
        val visible = NexusCreatorJobs.hasReadableStudy(listOf("damaged", "missing", "other", "match", "not read"), "E07") {
            checked.add(it)
            when (it) {
                "damaged" -> throw IllegalArgumentException("Invalid receipt")
                "missing" -> null
                "other" -> eligible.copy(profile = "E09")
                "match" -> eligible
                else -> throw AssertionError("Should stop at the first matching study")
            }
        }
        assertTrue(visible)
        assertEquals(listOf("damaged", "missing", "other", "match"), checked)
        assertFalse(NexusCreatorJobs.hasReadableStudy(listOf("damaged", "other"), "E07") {
            if (it == "damaged") throw IllegalArgumentException("Unreadable") else eligible.copy(profile = "E09")
        })
    }

    @Test fun onlyExplicitLocalExecutableConsentCanFitParameters() {
        val executable = request.copy(profile = "E01")
        val versionOne = executable.encode().put("version", 1).apply { remove("acquire") }
        assertFalse(NexusCreatorTask.read(executable.id, versionOne).acquire)
        rejects { NexusCreatorTask.read(executable.id, versionOne.put("acquire", true)) }
        rejects { NexusCreatorTask.read(executable.id, executable.encode().put("acquire", "true")) }
        rejects { request.copy(acquire = true) }
        val run = setup.copy(profile = "E08")
        rejects { request.copy(profile = run.profile, setup = run, objective = run.identity,
            originals = emptyList(), acquire = true) }
        val fit = executable.copy(acquire = true)
        assertTrue(roundTrip(fit).acquire)
        rejects { NexusCreatorTask.read(fit.id, fit.encode().put("objective", "retargeted")) }
        rejects { NexusCreatorTask.read(fit.id, executable.encode().put("acquire", true)) }
        rejects { fit.start()!!.resolve(complete()) }
        assertTrue(fit.start()!!.interrupted().resume().acquire)
        for (i in 1..9) assertTrue(NexusCreatorFit.needs("E0$i").isNotEmpty())
        rejects { NexusCreatorFit.needs("K06") }
    }

    @Test fun reviewedPublicationMustReopenSameRevisionAndByteIdentity() {
        val signed = request.copy(setup = setup, originals = emptyList(), profile = setup.profile, objective = setup.identity)
        val candidate = signed.start()!!.resolve(complete().put("state", "review"))
        val published = candidate.inspected(complete())
        assertEquals(candidate.sha256, published.sha256)
        assertEquals(Stage.COMPLETED, published.stage)
        rejects { candidate.inspected(complete().put("sha256", "9".repeat(64))) }
        rejects { candidate.inspected(complete().put("revision", "3".repeat(64))) }
        rejects { published.inspected(complete()) }
    }

    @Test fun privateCheckpointIsNotAFileAndCannotCrossObjectiveOrOriginalOrder() {
        val task = request.copy(profile = "E04", acquire = true,
            originals = request.originals + NexusCreatorTask.Original("content://device/two", "Second"))
        val row = JSONObject().put("profile", task.profile).put("approvalBinding", NexusCreatorFit.binding(task))
            .put("originalCount", 2).put("originalDigests", JSONArray(listOf("a".repeat(64), "b".repeat(64))))
            .put("step", NexusCreatorCurriculum.STEPS).put("steps", NexusCreatorCurriculum.STEPS).put("parameterCount", 12L).put("loss", 0.125).put("complete", true)
            .put("objective", "test loss").put("digest", "c".repeat(64))
        assertTrue(NexusCreatorFit.read(task, row).complete)
        assertNull(task.start()!!.resolve(outcome("prepared")).revision)
        rejects { NexusCreatorFit.read(task.copy(originals = task.originals.reversed()), row) }
        rejects { NexusCreatorFit.read(task.copy(objective = "Other"), row) }
        rejects { NexusCreatorFit.read(task.copy(profile = "E06"), row) }
        rejects { NexusCreatorFit.read(task.copy(acquire = false), row) }
        rejects { NexusCreatorFit.read(task, row.put("step", 3)) }
        rejects { NexusCreatorFit.read(task, row.put("complete", false)) }
        assertFalse(NexusCreatorFit.read(task, row.put("step", NexusCreatorCurriculum.CHECKPOINT)).complete)
        rejects { NexusCreatorFit.read(task, row.put("originalCount", 1)) }
    }
}
