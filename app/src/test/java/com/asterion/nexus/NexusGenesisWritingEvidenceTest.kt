package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

/** Host admission and readback boundary, not a signature, learning or quality test.
 * The four typed digest vectors are calculated independently of the Kotlin checker. */
class NexusGenesisWritingEvidenceTest {
    private val p = NexusCorpusProtocol
    private val roles = listOf("language", "narrative", "continuity", "revision")
    private val components = listOf("language-realization", "discourse-plan", "semantic-entailment", "document-revision")
    private val texts = listOf("Brief\r\nIt rained.\r\n", "Road\nJourney\nThe left fork.",
        "La pluie.\nLe ciel gris.\nunknown", "its\nIt’s\nIt’s raining.")
    private val chunks = listOf(
        "384a7ceb6957d95bb7ef92329542a497f0dd63ec05f159b01989aebfecb452b1",
        "fe9729939ae5b69746d10a071d503a187268d943789b2c1fd68a15ac73831d40",
        "7f4d9d51196cc3b4dbc88392982136b36eef232209d7f7b4562245731ab8a203",
        "c9e88306ddcf318499de4b64613ad617d1712bd4205f5af6c64c844fd048e1f7"
    )
    private val namespace = "f9a44add-91ae-465f-8597-67738ecbd977"
    private val revision = p.digest("neutral revision")
    private val manifest = p.digest("neutral manifest")
    private val heldOut = p.digest("unseen evaluation prompt")
    private val sha = texts.map { p.digest(it) }
    private val selection = JSONObject().apply { roles.forEachIndexed { index, role -> put(role, texts[index]) } }
    private fun objects(plan: JSONObject) = plan.getJSONObject("records").getJSONObject("objects")
    private fun payload(plan: JSONObject, id: String) = objects(plan).getJSONObject(id).getJSONObject("payload")
    private fun plan(): JSONObject {
        val objects = JSONObject()
        fun add(id: String, type: String, data: JSONObject) {
            objects.put(id, JSONObject().put("id", id).put("type", type).put("payload", data))
        }
        val ops = JSONObject()
        val rows = JSONArray()
        for (i in roles.indices) {
            val n = p.utf8(texts[i]).size
            ops.put("writing/" + components[i], "op$i")
            rows.put(JSONObject().put("kind", 6).put("expectedSha256", sha[i]).put("expectedDigest", chunks[i]).put("length", n))
            val ref = JSONObject().put("chunk", chunks[i]).put("kind", 6).put("bytes", n)
            add("artifact$i", "native:representation", JSONObject().put("source", ref).put("text", texts[i])
                .put("component", components[i]).put("sha256", sha[i]).put("bytes", n))
            add("study$i", "owned:mechanism-study", JSONObject().put("title", roles[i]).put("status", "construction-evidence")
                .put("mechanism", JSONArray().put("op$i")).put("evidence", JSONArray().put(sha[i]))
                .put("demonstrations", JSONArray().put(JSONObject().put("object", "artifact$i"))))
        }
        add("history", "owned:evolution-evidence", JSONObject().put("independentAcceptance", "pending").put("evidence", JSONArray(sha)))
        val content = JSONObject().put("executable.mechanisms", JSONArray(roles.indices.map { "study$it" }))
            .put("executable.evolution", JSONArray().put("history"))
        add("profile", "asterion:profile", JSONObject().put("operations", ops).put("content", content))
        return JSONObject().put("profile", "E07").put("namespace", namespace).put("records", JSONObject().put("objects", objects))
            .put("exports", JSONObject().put("asterion.profile", JSONObject().put("object", "profile")))
            .put("chunks", rows).put("evidenceRoots", JSONArray(chunks)).put("ownedRoots", JSONArray(chunks))
    }

    private fun check(plan: JSONObject, excluded: String = heldOut) =
        NexusGenesisWritingEvidence.check(plan, selection, JSONArray(sha), JSONArray().put(excluded))

    @Test fun exactOriginalsIncludeNewlinesAndUtf8NotTypedChunkHashes() {
        check(plan())
        assertThrows(IllegalArgumentException::class.java) { check(plan(), sha[1]) }
        assertThrows(IllegalArgumentException::class.java) { check(plan(), chunks[3]) }
        val swapped = p.copy(selection).put("language", texts[1]).put("narrative", texts[0])
        assertThrows(IllegalArgumentException::class.java) {
            NexusGenesisWritingEvidence.check(plan(), swapped, JSONArray(sha), JSONArray())
        }
    }

    @Test fun denyExtraAliasedOrMisattributedEvidenceAndNoSelfAcceptance() {
        for (alter in listOf<(JSONObject) -> Unit>(
            { it.getJSONArray("evidenceRoots").put(heldOut) },
            { it.put("evidenceRoots", JSONArray(sha)) },
            { it.getJSONArray("ownedRoots").put(p.digest("unselected")) },
            { it.getJSONArray("chunks").put(JSONObject().put("expectedSha256", heldOut).put("expectedDigest", p.digest("extra"))) },
            { it.getJSONArray("chunks").getJSONObject(0).put("expectedSha256", sha[1]) },
            { it.getJSONArray("chunks").put(it.getJSONArray("chunks").getJSONObject(2)) },
            { payload(it, "study1").getJSONArray("demonstrations").getJSONObject(0).put("object", "artifact3") },
            { payload(it, "study0").put("mechanism", JSONArray().put("op1")) },
            { payload(it, "artifact0").put("text", texts[0].replace("\r\n", "\n")) },
            { payload(it, "artifact2").getJSONObject("source").put("chunk", chunks[3]) },
            { objects(it).put("unlinked", p.copy(objects(it).getJSONObject("artifact2"))) },
            { payload(it, "history").put("independentAcceptance", "passed") }
        )) assertThrows(IllegalArgumentException::class.java) { check(plan().apply(alter)) }
    }

    private fun reopen(mutate: (String, JSONObject) -> Unit) {
        val plan = plan()
        val seen = linkedSetOf<String>()
        NexusGenesisWritingEvidence.reopen(plan, revision, manifest) { wire ->
            val request = JSONObject(wire)
            assertEquals("nativeQuery", request.get("method"))
            assertEquals(namespace, request.get("namespace"))
            assertEquals(revision, request.get("revision"))
            assertFalse(wire.contains(heldOut))
            val response = JSONObject().put("namespace", namespace).put("revision", revision).put("complete", true)
            val key = if (request.get("operation") == "manifestMetadata") {
                assertEquals(manifest, request.get("manifestChunk"))
                response.put("schema", "asterion.native-manifest-metadata/1").put("manifestChunk", manifest)
                    .put("observation", "actual-signed-manifest").put("profile", "E07").put("canonicalMutation", false)
                    .put("exports", plan.getJSONObject("exports")).put("validationReceipts", JSONArray()).put("dependencies", JSONArray())
                    .put("ownedRoots", JSONArray(chunks)).put("evidenceRoots", JSONArray(chunks.reversed()))
                "manifest"
            } else {
                assertEquals("get", request.get("operation"))
                assertEquals(1, request.get("limit"))
                val id = request.getString("id")
                response.put("records", JSONArray().put(p.copy(objects(plan).getJSONObject(id))))
                id
            }
            assertTrue(seen.add(key))
            mutate(key, response)
            response.toString()
        }
        assertEquals(11, seen.size)
    }

    @Test fun everyReopenMustReadTheExactSignedManifestAndTenEvidenceObjects() {
        reopen { _, _ -> }
        for (alter in listOf<(String, JSONObject) -> Unit>(
            { key, row -> if (key == "manifest") row.put("manifestChunk", p.digest("another manifest")) },
            { key, row -> if (key == "manifest") row.getJSONArray("evidenceRoots").put(heldOut) },
            { key, row -> if (key == "manifest") row.getJSONArray("ownedRoots").put(chunks.first()) },
            { key, row -> if (key == "manifest") row.getJSONArray("validationReceipts").put("approval") },
            { key, row -> if (key == "history") row.put("revision", p.digest("later")) },
            { key, row -> if (key == "study1") row.put("complete", false) },
            { key, row -> if (key == "artifact2") row.getJSONArray("records").getJSONObject(0)
                .getJSONObject("payload").put("text", "replacement") }
        )) assertThrows(IllegalArgumentException::class.java) { reopen(alter) }
        assertThrows(CancellationException::class.java) {
            reopen { key, _ -> if (key == "study1") throw CancellationException() }
        }
    }
}
