package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusInitialRoutesTest {
    private val revision = "a".repeat(64)
    private fun tensor() = JSONObject().put("owned_name", "weights").put("dtype", "<f4").put("bytes", 8)
        .put("shape", JSONArray().put(2)).put("sha256", revision)
        .put("chunks", JSONArray().put(JSONObject().put("kind", 6).put("bytes", 8).put("chunk", revision)))
    private fun body() = JSONObject().put("nativeModelRevision", revision).put("acquisitionState", "trained_candidate")
        .put("origin", "asterion-developed").put("evidence", JSONArray().put("owned"))
        .put("parameters", JSONObject().put("weights", tensor()))
        .put("parameterAcquisition", JSONObject().put("weights", JSONObject().put("updates", 1)
            .put("evidence", JSONArray().put("source")).put("objectives", JSONArray().put("fit"))))
    private fun program(t: JSONObject = tensor()) = JSONObject().put("encoder",
        JSONObject().put("parameters", JSONObject().put("layer", t)))
    @Test fun signedEvidenceMustReachTheExactAcquiredProgram() {
        assertTrue(NexusInitialRoutes.learned(body(), revision, program()))
        val swapped = tensor()
        swapped.getJSONArray("chunks").getJSONObject(0).put("chunk", "b".repeat(64))
        for (bad in listOf(swapped, tensor().put("shape", JSONArray().put(Long.MAX_VALUE)),
            tensor().put("bytes", 8.25), tensor().put("owned_name", "replacement"))) {
            assertTrue(runCatching { NexusInitialRoutes.learned(body(), revision, program(bad)) }.isFailure)
        }
        assertTrue(runCatching { NexusInitialRoutes.learned(body(), revision, JSONObject()) }.isFailure)
        assertTrue(runCatching { NexusInitialRoutes.learned(body().put("evidence", JSONArray()), revision, program()) }.isFailure)
    }
}
