package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Private E07 Genesis only. The enrollment pins raw UTF-8 SHA-256 values;
 * the signed file pins type-separated chunk IDs. Neither is the other.
 * Verification reads no evaluation examples and grants no execution. */
internal object NexusGenesisWritingEvidence {
    private val p = NexusCorpusProtocol
    private val components = mapOf(
        "language" to "language-realization", "narrative" to "discourse-plan",
        "continuity" to "semantic-entailment", "revision" to "document-revision"
    )
    private fun JSONArray.texts() = (0 until length()).map { get(it) as String }
    private fun JSONArray.roots(): Set<String> = texts().toSet().also { require(it.size == length()) }
    private fun JSONObject.ids(type: String) = keys().asSequence().filter { getJSONObject(it).get("type") == type }.toSet()

    // Files neutral::Digest::chunk(ChunkKind::NATIVE, original), independently
    // calculated here from the retained text, not from its declared digest.
    private fun nativeChunk(raw: ByteArray): String {
        val domain = p.utf8("chunk/v1/\u0006\u0000")
        fun length(n: Int) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(n.toLong()).array()
        val h = MessageDigest.getInstance("SHA-256")
        h.update(p.utf8("ASTERION\u0000SHA256\u0000"))
        h.update(length(domain.size))
        h.update(domain)
        h.update(length(raw.size))
        return p.hex(h.digest(raw))
    }

    /** Called under the source lease after the independent native replay.
     * verifyPack additionally rehashes the actual ordered source stream. */
    fun check(plan: JSONObject, studies: JSONObject, enrolled: JSONArray, heldOut: JSONArray) {
        require(plan.get("profile") == "E07" && studies.keys().asSequence().toSet() == components.keys)
        val allowed = enrolled.roots()
        val excluded = heldOut.roots()
        require(allowed.size == components.size && allowed.none { it in excluded })
        val objects = plan.getJSONObject("records").getJSONObject("objects")
        val id = plan.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
        val profile = objects.getJSONObject(id).getJSONObject("payload")
        val content = profile.getJSONObject("content")
        val linked = content.getJSONArray("executable.mechanisms").roots()
        require(linked.size == allowed.size && linked == objects.ids("owned:mechanism-study"))
        val sourceIds = mutableSetOf<String>()
        val chunks = mutableMapOf<String, Pair<String, Long>>()
        for (studyId in linked) {
            val study = objects.getJSONObject(studyId).getJSONObject("payload")
            val role = study.getString("title")
            val component = requireNotNull(components[role])
            val text = studies.get(role) as String
            val raw = p.utf8(text)
            val sha = p.digest(text)
            val chunk = nativeChunk(raw)
            require(raw.size in 1..65536 && text == raw.toString(Charsets.UTF_8) &&
                sha in allowed && chunks.put(chunk, sha to raw.size.toLong()) == null)
            require(study.get("status") == "construction-evidence" &&
                study.getJSONArray("evidence").texts() == listOf(sha) &&
                study.getJSONArray("mechanism").texts().single() == profile.getJSONObject("operations").get("writing/$component"))
            val demos = study.getJSONArray("demonstrations")
            require(demos.length() == 1)
            val sourceId = demos.getJSONObject(0).getString("object")
            require(sourceIds.add(sourceId))
            val artifact = objects.getJSONObject(sourceId).getJSONObject("payload")
            val ref = artifact.getJSONObject("source")
            require(artifact.get("text") == text && artifact.get("component") == component && artifact.get("sha256") == sha &&
                artifact.get("bytes") == raw.size && ref.get("chunk") == chunk && ref.get("kind") == 6 && ref.get("bytes") == raw.size)
        }
        require(sourceIds == objects.ids("native:representation") && plan.getJSONArray("evidenceRoots").roots() == chunks.keys)
        val evolution = content.getJSONArray("executable.evolution").texts().single()
        require(objects.ids("owned:evolution-evidence") == setOf(evolution))
        val history = objects.getJSONObject(evolution).getJSONObject("payload")
        require(history.getJSONArray("evidence").roots() == allowed && history.get("independentAcceptance") == "pending")
        val rows = plan.getJSONArray("chunks")
        val owned = plan.getJSONArray("ownedRoots").roots()
        val actual = mutableSetOf<String>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val sha = row.getString("expectedSha256")
            val digest = row.getString("expectedDigest")
            require(sha !in excluded && digest !in excluded)
            actual.add(digest)
            val expected = chunks.remove(digest)
            if (expected != null) {
                require(row.get("kind") == 6 && sha == expected.first && NexusNativeTaskOptions.positiveInteger(row, "length") == expected.second)
            } else require(sha !in allowed)
        }
        require(chunks.isEmpty() && actual == owned)
    }

    /** Require the physical signed evidence closure again, including on
     * post-crash recovery. The caller first validates the complete reachable
     * bytes, signature, first revision and exact plan binding. */
    fun reopen(plan: JSONObject, revision: String, manifest: String, read: (String) -> String) {
        val namespace = plan.getString("namespace")
        val profile = plan.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
        fun query(op: String, id: String): JSONObject {
            val request = JSONObject().put("method", "nativeQuery").put("operation", op).put("kind", "objects")
                .put("id", id).put("namespace", namespace).put("revision", revision).put("limit", 1)
            if (op == "manifestMetadata") request.put("manifestChunk", manifest)
            return JSONObject(read(request.toString())).also {
                require(it.get("namespace") == namespace && it.get("revision") == revision && it.get("complete") == true)
            }
        }
        val meta = query("manifestMetadata", profile)
        require(plan.get("profile") == "E07" && meta.get("profile") == "E07" &&
            meta.get("schema") == "asterion.native-manifest-metadata/1" && meta.get("observation") == "actual-signed-manifest" &&
            meta.get("canonicalMutation") == false && meta.get("manifestChunk") == manifest &&
            meta.getJSONObject("exports").getJSONObject("asterion.profile").get("object") == profile &&
            meta.getJSONArray("validationReceipts").length() == 0 && meta.getJSONArray("dependencies").length() == 0)
        for (field in listOf("evidenceRoots", "ownedRoots"))
            require(meta.getJSONArray(field).roots() == plan.getJSONArray(field).roots()) { "Signed Writing roots differ." }
        val objects = plan.getJSONObject("records").getJSONObject("objects")
        val proofs = setOf(profile) + objects.ids("owned:mechanism-study") + objects.ids("native:representation") +
            objects.ids("owned:evolution-evidence")
        require(proofs.size == 2 + components.size * 2)
        for (id in proofs) {
            val records = query("get", id).getJSONArray("records")
            require(records.length() == 1 && records.getJSONObject(0).get("id") == id &&
                p.same(records.getJSONObject(0), objects.getJSONObject(id))) { "Signed Writing evidence differs." }
        }
    }
}
