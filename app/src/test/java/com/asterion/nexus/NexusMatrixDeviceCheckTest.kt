package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMatrixDeviceCheckTest {
    private val checks = NexusMatrixDeviceCheck
    private val settings = NexusLearningExperiment

    private fun draft() = JSONObject().put("schema","asterion.initial-native-acquisition/1").put("profile","E05").put("authority",JSONObject())
        .put("proposal",JSONObject().put("acquisition",JSONObject().put("device","cpu"))
            .put("architecture",JSONObject().put("source",JSONObject())))

    private fun native() = draft().also { request ->
        request.getJSONObject("authority").put(checks.FIELD,checks.GPU)
        checks.bindPlan(request,null)
    }

    @Test fun ordinaryHeterogeneousTrainingAndExperimentChoiceCannotLeakOrRebindOnResume() {
        settings.matrix("E05",checks.GPU)
        try {
            val frozen = settings.campaignSettings("E05")
            assertEquals(checks.GPU, frozen.get(checks.FIELD))
            assertFalse(settings.settings("E05").has(checks.FIELD))
            val first = draft()
            settings.bind(first,null,frozen)
            assertEquals("native", first.getJSONObject("proposal").getJSONObject("acquisition").get("device"))
            settings.matrix("E05",checks.BOTH)
            val resumed = draft()
            settings.bind(resumed,first)
            assertTrue(NexusCorpusProtocol.same(first,resumed))
            assertFalse(resumed.getJSONObject("authority").has("maximumSliceWork"))
            val second = draft()
            settings.bind(second,null)
            assertEquals(checks.BOTH,second.getJSONObject("authority").get(checks.FIELD))
            val resourceAllowance = 16_000_000_000L + 64L * NexusCreatorSpans.LEGACY_BYTES
            assertEquals(resourceAllowance,second.getJSONObject("authority").getLong("maximumSliceWork"))
            val ordinary = draft()
            settings.bind(ordinary,null)
            assertFalse(ordinary.getJSONObject("authority").has(checks.FIELD))
            assertEquals(resourceAllowance,ordinary.getJSONObject("authority").getLong("maximumSliceWork"))
            assertEquals(NexusTrainingAcceleration.MODE,ordinary.getJSONObject("authority").get(NexusTrainingAcceleration.FIELD))
            assertEquals("native",ordinary.getJSONObject("proposal").getJSONObject("acquisition").getString("device"))
            // A historical signed CPU run remains frozen, not silently
            // migrated into the fresh default policy.
            val old=draft()
            val oldResumed=draft()
            settings.bind(oldResumed,old)
            assertTrue(NexusCorpusProtocol.same(old,oldResumed))
        } finally {
            settings.matrix("E05",null)
        }
    }

    private fun receipt(): JSONObject {
        val rule = JSONObject("""{"routes":[{"backend":"vulkan","precision":"float32"}],
           "required":false,"verification":"all-output-elements","absoluteTolerance":0,
           "relativeTolerance":0,"maximumDispatchNanoseconds":2000000000}""")
        val stages = JSONObject().put("forward",rule)
        val activation = JSONObject().put("schema","asterion.acceleration-policy/1")
            .put("operations",JSONObject().put("linear",stages).put("batch_matmul",stages))
        val numerical = JSONObject().put("reference","native-f32-edges-f64-adjoints-adamw-v1")
            .put("acceleration",activation)
        val path = JSONObject().put("path","linear/forward/vulkan/float32/0")
            .put("qualifiedCallsWithoutRepeatedOracle",0).put("rejectedComparisons",0)
            .put("calls",1).put("submittedWork",1024).put("maximumAbsoluteError",0)
            .put("maximumRelativeError",0).put("actualDevice",JSONObject().put("backend","vulkan")
                .put("precision","float32").put("codeDigest","b".repeat(64)).put("backendBuild","fixture")
                .put("runtimeAbi",1).put("hardwareIdentity","test-only"))
        val dispatch = JSONObject().put("schema","asterion.actual-dispatch-receipt/1")
            .put("qnnOptimizer",false).put("qnnParameterAcquisition",false)
            .put("productionCompetenceEstablished",false).put("paths",JSONArray().put(path))
        return JSONObject().put(checks.FIELD,checks.GPU).put("dispatch",dispatch)
            .put("checkpoint",JSONObject().put("numericalPolicy",numerical))
    }

    private fun paths(row: JSONObject) = row.getJSONObject("dispatch").getJSONArray("paths")

    @Test fun interruptedWalkCountsExactRejectedUnavailableAndSkippedSeparately() {
        val job = native()
        val ledger = NexusMatrixDeviceCheck.Ledger()
        ledger.observe(job,receipt())
        ledger.observe(job,receipt().also { paths(it).getJSONObject(0).put("rejectedComparisons",1) })
        ledger.observe(job,receipt().also { paths(it).getJSONObject(0).put("path","linear/forward/vulkan/float32/1") })
        ledger.observe(job,receipt().also { it.getJSONObject("dispatch").put("paths",JSONArray()) })
        val summary = checkNotNull(ledger.summary())
        assertEquals(4,summary.getInt("slices"))
        for (key in listOf("verifiedGpu","unavailable","rejected","withoutDispatch"))
            assertEquals(1,summary.getInt(key))
        assertEquals(0,summary.getInt("verifiedHtp"))
        assertFalse(summary.getBoolean("qualification"))
    }

    @Test fun alteredPolicyUnavailableDeviceAndSecondAttemptCannotMasqueradeAsSuccess() {
        val job = native()
        val changes = listOf<(JSONObject)->Unit>(
            { it.put(checks.FIELD,checks.BOTH) },
            { it.getJSONObject("checkpoint").getJSONObject("numericalPolicy").getJSONObject("acceleration")
                .getJSONObject("operations").getJSONObject("linear").getJSONObject("forward").put("absoluteTolerance",1) },
            { paths(it).getJSONObject(0).put("qualifiedCallsWithoutRepeatedOracle",1) },
            { paths(it).getJSONObject(0).put("submittedWork",0) },
            { paths(it).getJSONObject(0).getJSONObject("actualDevice").put("codeDigest","") },
            { paths(it).getJSONObject(0).put("path","linear/backward/vulkan/float32/0") },
            { paths(it).put(paths(it).getJSONObject(0)) }
        )
        val ledger = NexusMatrixDeviceCheck.Ledger()
        for (change in changes) assertTrue(runCatching { ledger.observe(job,receipt().also(change)) }.isFailure)
        assertNull(ledger.summary())
        assertTrue(runCatching { ledger.observe(draft(),receipt()) }.isFailure)
    }
}
