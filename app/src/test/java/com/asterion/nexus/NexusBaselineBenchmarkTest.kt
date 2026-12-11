package com.asterion.nexus

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusBaselineBenchmarkTest {
    @Test fun caseIsDataNotAnOpeningOrTaskGrant() {
        val B = NexusInitialBaselines
        val rows = B.profiles.keys.mapIndexed { i, p ->
            val hash = (i + 1).toString(16).padStart(64, '0')
            JSONObject().put("profile", p).put("namespace", "00000000-0000-0000-0000-" + i.toString().padStart(12, '0'))
                .put("revision", hash).put("candidateSha256", hash).put("manifestChunk", hash).put("closureDigest", hash)
        }
        val doc = B.manifest(rows)
        val owner = NexusNativeTaskOptions.Admission(JSONObject(), JSONObject(), 1L)
        val cohort = NexusInitialBaselines.Collection(
            NexusInitialBaselines.Plan(B.canonical(doc), B.digest(doc), owner, emptyList(), false),
            rows.map { NexusInitialBaselines.Original(it, File("not-opened"), mapOf("measure" to "exact-mechanism")) })
        val trial = NexusBaselineBenchmark
        val original = cohort.files.first()
        val frozen = trial.template(cohort, original, "measure")
        val admission = trial.select(cohort, JSONObject(frozen))
        assertEquals("exact-mechanism", admission.mechanism)
        assertNotEquals(admission.caseHash, trial.select(cohort, JSONObject(frozen).put("inputs", 42)).caseHash)
        for (key in listOf("method", "acquisition", "taskRuntime", "compute", "edit", "path", "budget", "evaluator")) {
            assertTrue(runCatching { trial.select(cohort, JSONObject(frozen).put(key, true)) }.isFailure)
        }
        val stale = JSONObject(frozen)
        stale.getJSONObject("source").put("revision", "a".repeat(64))
        assertTrue(runCatching { trial.select(cohort, stale) }.isFailure)
        assertTrue(runCatching { trial.select(cohort, JSONObject(frozen).put("operation", "replace")) }.isFailure)
        assertTrue(runCatching { trial.select(cohort, JSONObject(frozen).put("seed", "1234")) }.isFailure)
    }
}
