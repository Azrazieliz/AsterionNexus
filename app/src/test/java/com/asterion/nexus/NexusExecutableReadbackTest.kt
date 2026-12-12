package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Query-shaped records exercise policy only. These are not signed packages,
 * owner grants, real fitted weights, an installation or a passed benchmark. */
class NexusExecutableReadbackTest {
    private val p = NexusCorpusProtocol
    private val profiles = NexusExecutableStream.roles
    private val pack = p.digest("pack")
    private val grant = p.digest("grant")
    private val manifest = p.digest("manifest")
    private fun pin(profile: String) = JSONObject().put("profile", profile)
        .put("namespace", "2e9ba8a4-cbf6-49ab-ab02-c22dad19c32" + profile.last())
        .put("revision", p.digest("revision/profile:" + profile)).put("closureDigest", p.digest("closure:" + profile))
        .put("manifestChunk", p.digest("manifest:" + profile)).put("candidateSha256", p.digest("file:" + profile))

    private fun inspect(pin: JSONObject, change: (JSONObject) -> Unit = {}): NexusInitialRoutes.Executable {
        val owner = pin.getString("namespace")
        val role = pin.getString("profile")
        val revision = pin.getString("revision")
        val model = p.digest("model:" + role)
        val root = "$owner:4f239f30-281f-4e8f-a262-55d09179b241"
        val mech = "$owner:4f239f30-281f-4e8f-a262-55d09179b242"
        val program = "$owner:4f239f30-281f-4e8f-a262-55d09179b243"
        val binding = JSONObject().put("profile", role).put("modelRevision", model)
            .put("qualityAccepted", false).put("selectorDigest", p.digest("selector:" + role))
            .put("primaryOperations", JSONArray().put("project"))
        val data = JSONObject().put("initialOwnedAcquisition", binding)
        val profile = JSONObject().put("data", data).put("operations", JSONObject().put("project", mech))
        fun chunk(name: String, n: Int) = JSONObject().put("kind", 6).put("bytes", n).put("chunk", p.digest(name))
        val tensor = JSONObject().put("owned_name", "matrix").put("bytes", 8).put("dtype", "<f4")
            .put("shape", JSONArray().put(2)).put("sha256", p.digest("matrix"))
            .put("chunks", JSONArray().put(chunk("span", 8)))
        val history = JSONObject().put("updates", 1).put("evidence", JSONArray().put(p.digest("input")))
            .put("objectives", JSONArray().put(p.digest("objective")))
        val body = JSONObject().put("entry", "run").put("abi", "asterion.native/1")
            .put("body", chunk("dispatch", 128)).put("bodySha256", p.digest("dispatch:body"))
            .put("contract", JSONObject().put("id", "asterion.project/1")).put("effects", JSONArray())
            .put("imports", JSONArray(listOf("length","read","allocate","write","request")))
            .put("origin", "asterion-developed").put("program", program).put("nativeModelRevision", model)
            .put("acquisition", JSONArray().put(JSONObject().put("step", 1))).put("acquisitionState", "trained_candidate")
            .put("evidence", JSONArray().put(p.digest("input"))).put("parameters", JSONObject().put("matrix", tensor))
            .put("parameterAcquisition", JSONObject().put("matrix", history))
        change(body)
        val graph = JSONObject().put("parameters", JSONObject().put("x", tensor))
        val rows = mapOf(root to ("asterion:profile" to profile), mech to ("owned:learned-closure" to body),
            program to ("owned:tensor-program" to graph))
        val live = NexusInitialRoutes.observe(pin) { raw ->
            val q = JSONObject(raw)
            require(q.get("method") == "nativeQuery" && q.get("namespace") == owner && q.get("revision") == revision)
            val reply = JSONObject().put("namespace", owner).put("revision", revision).put("complete", true)
            when (q.get("operation")) {
                "manifestMetadata" -> reply.put("schema","asterion.native-manifest-metadata/1")
                    .put("profile",role).put("manifestChunk", pin.get("manifestChunk"))
                    .put("exports", JSONObject().put("asterion.profile", JSONObject().put("object",root)))
                "get" -> {
                    val id = q.getString("id")
                    require(q.get("kind") == if (id == mech) "mechanisms" else "objects")
                    val (type, payload) = rows.getValue(id)
                    reply.put("records", JSONArray().put(JSONObject().put("id",id).put("type",type).put("payload",payload)))
                }
                else -> error("No invocation permitted")
            }
            reply.toString()
        }
        assertEquals(mapOf("project" to mech), live.operations)
        return checkNotNull(live.executable)
    }

    @Test fun exactOrderedPinsAndIndependentGrantAreNecessary() {
        val rows = profiles.map(::pin)
        val observations = rows.map { inspect(it) }
        fun digest(pins: List<JSONObject> = rows, results: List<NexusInitialRoutes.Executable> = observations,
                   authority: String = grant) = NexusExecutableReadback.digest(pack, manifest, authority, pins, results)
        val original = digest()
        assertTrue(p.sha.matches(original))
        assertEquals(original, digest(results = rows.map { inspect(it) }))
        assertNotEquals(original, digest(authority = p.digest("other")))
        assertNotEquals(original, digest(results = rows.map { inspect(it) { b -> b.put("bodySha256", p.digest("new")) } }))
        for (invalid in listOf(emptyList(), observations.dropLast(1), observations.reversed(),
            observations.dropLast(1) + observations.first()))
            assertTrue(runCatching { digest(results = invalid) }.isFailure)
        assertTrue(runCatching { digest(rows.reversed(), observations.reversed()) }.isFailure)
        assertTrue(runCatching { digest(listOf(pin("E01").put("revision", p.digest("late"))) + rows.drop(1)) }.isFailure)
    }

    @Test fun aComponentOrIncompleteDispatchCannotReplaceALearnedPackage() {
        val changes = listOf<(JSONObject) -> Unit>(
            { it.remove("body") }, { it.put("entry", "component") }, { it.put("abi", "asterion.initial-native/2") },
            { it.put("bodySha256","") }, { it.getJSONObject("body").put("kind",2) },
            { it.put("effects",JSONArray().put("write")) }, { it.put("imports",JSONArray()) },
            { it.put("acquisition",JSONArray()) }, { it.remove("contract") },
            { it.put("nativeModelRevision",p.digest("other-model")) },
            { it.getJSONObject("parameterAcquisition").getJSONObject("matrix").put("updates",0) },
            { it.getJSONObject("parameterAcquisition").getJSONObject("matrix").put("objectives",JSONArray()) },
            { it.put("parameters",JSONObject()) }, { it.put("parameterAcquisition",JSONObject()) }
        )
        for ((index, change) in changes.withIndex()) {
            assertTrue("Should reject case $index", runCatching { inspect(pin("E09"), change) }.isFailure)
        }
    }
}
