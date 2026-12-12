package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorContinuationTest {
    private val request = NexusCreatorTask("ccd67940-2199-4bf8-9d26-afedb74222f0", "E07", "Study A",
        listOf(NexusCreatorTask.Original("content://device/one", "My original")), null,
        1700000000000L, stage = NexusCreatorTask.Stage.PREPARED, acquire = true)
    private fun summary(task: NexusCreatorTask = request) = JSONObject()
        .put("profile", task.profile).put("approvalBinding", NexusCreatorFit.binding(task))
        .put("originalCount", 1).put("originalDigests", JSONArray(listOf("a".repeat(64))))
        .put("step", 16).put("steps", 16).put("parameterCount", 1024L).put("loss", 0.3)
        .put("complete", true).put("objective", "cross_entropy").put("digest", "c".repeat(64))
        .put("requestSha256", "d".repeat(64)).put("continuationSupported", true).put("historical", false).put("staged", false)
    private val fit = NexusCreatorFit.read(request, summary())
    private val prompt = "Late at"
    private fun receipt() = JSONObject().put("generated", "夜").put("byteCount", 3)
        .put("job", request.id).put("step", fit.step).put("approvalBinding", fit.approvalBinding)
        .put("promptSha256", NexusCorpusProtocol.digest(prompt)).put("requestSha256", fit.continuationRequest)
        .put("profile", request.profile).put("digest", fit.digest).put("topProbability", 0.08)
        .put("schema","asterion.initial-native-continuation/1").put("qualityVerified",false)
        .put("accepted",false).put("canonicalWrite",false).put("packageCreated",false)
        .put("acquisitionPerformed",false)
    private fun rejects(block: () -> Any?) { assertTrue(runCatching { block() }.isFailure) }

    @Test fun onlyPreparedCompletedE07AndE09PrivateStudiesAreEligible() {
        for (profile in NexusExecutableStream.roles) {
            val task = request.copy(profile = profile)
            assertEquals(profile == "E07" || profile == "E09",
                NexusCreatorContinuation.eligible(task, NexusCreatorFit.read(task, summary(task))))
        }
        assertFalse(NexusCreatorContinuation.study(request, "E09"))
        assertFalse(NexusCreatorContinuation.eligible(request.copy(acquire = false), fit))
        assertFalse(NexusCreatorContinuation.eligible(request.copy(objective = "Different"), fit))
        assertFalse(NexusCreatorContinuation.eligible(request.copy(stage = NexusCreatorTask.Stage.CANCELLED), fit))
        assertFalse(NexusCreatorContinuation.eligible(request, fit.copy(step = 4, complete = false)))
        assertFalse(NexusCreatorContinuation.eligible(request, fit.copy(step = 4)))
    }
    @Test fun absentOrMalformedCapabilitiesNeverEnableAnAction() {
        for (cap in listOf(false, "true", 1, null)) {
            val result = NexusCreatorFit.read(request, summary().put("continuationSupported", cap))
            assertFalse(NexusCreatorContinuation.eligible(request, result))
        }
        for (missing in listOf("requestSha256", "historical", "staged")) {
            val result = NexusCreatorFit.read(request, summary().apply { remove(missing) })
            assertFalse(NexusCreatorContinuation.eligible(request, result))
        }
    }
    @Test fun historicalReceiptsNeverOfferResumeOrInferenceEvenIfCapabilityIsSet() {
        val old = NexusCreatorFit.read(request, summary().put("historical", true))
        assertTrue(old.historical)
        assertFalse(old.resumable)
        assertFalse(NexusCreatorContinuation.eligible(request, old))
        val partial = summary().put("step", 4).put("complete", false)
        assertTrue(NexusCreatorFit.read(request, partial).resumable)
        assertFalse(NexusCreatorFit.read(request, partial.put("historical", true)).resumable)
        rejects { NexusCreatorFit.read(request, partial.put("historical", "false")) }
    }
    @Test fun pendingLastStepRequiresEnrollmentAndCanNeverSupplyAContinuation() {
        val pending = summary().put("staged", true)
        val staged = NexusCreatorFit.read(request, pending)
        assertTrue(staged.complete && staged.resumable)
        assertFalse(NexusCreatorContinuation.eligible(request, staged))
        assertFalse(NexusCreatorFit.read(request, pending.put("historical", true)).resumable)
        rejects { NexusCreatorFit.read(request, pending.put("staged", "true")) }
    }
    @Test fun noCrossRoleOrDigestReadbackAndNoOversizedResponses() {
        val accepted = NexusCreatorContinuation.read(request, fit, prompt, receipt())
        assertEquals("夜", accepted.generated)
        assertEquals(3, accepted.bytes)
        assertEquals(0.08, accepted.probability, 1e-10)
        for (key in listOf("job", "profile", "digest", "requestSha256", "approvalBinding", "promptSha256"))
            rejects { NexusCreatorContinuation.read(request, fit, prompt, receipt().put(key, "1".repeat(64))) }
        rejects { NexusCreatorContinuation.read(request, fit, "Another prompt", receipt()) }
        rejects { NexusCreatorContinuation.read(request, fit, prompt, receipt().put("byteCount", 1)) }
        rejects { NexusCreatorContinuation.read(request, fit, prompt, receipt().put("step", 12)) }
        rejects { NexusCreatorContinuation.read(request, fit, prompt, receipt().put("topProbability", 1.1)) }
        rejects { NexusCreatorContinuation.read(request, fit, prompt, receipt().put("generated", "x".repeat(65)).put("byteCount", 65)) }
    }
    @Test fun whitespaceFromNativeCheckerRemainsLiteralInsteadOfInventingOutput() {
        val text = " \t\n"
        val bytes = NexusCorpusProtocol.utf8(receipt().put("generated", text).toString())
        val result = NexusCreatorSequence.check(bytes, request.id, request.profile, fit.approvalBinding,
            fit.digest, checkNotNull(fit.continuationRequest), prompt)
        val accepted = NexusCreatorContinuation.read(request, fit, prompt, result)
        assertEquals(text, accepted.generated)
        assertEquals(3, accepted.bytes)
    }
}
