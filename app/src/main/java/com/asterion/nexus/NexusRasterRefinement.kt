package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/**
 * A visible native restoration, not a workflow reconstructed from project
 * history, file names or previews. The runtime is the sole authority for the
 * raw/candidate lineage, the signatures, the measurements and any ranking.
 */
@ConsistentCopyVisibility
internal data class NexusRasterRefinement private constructor(
    val profile: String,
    val namespace: String,
    val revision: String,
    val raw: Artifact,
    val alternatives: List<String>
) {
    data class Artifact(val id: String, val resource: String, val construction: String, val sha: String)

    companion object {
        private val p = NexusCorpusProtocol
        private val signature = Regex("[0-9a-f]{128}")
        private val binding = setOf("object", "namespace", "revision", "construction", "resource", "sha256")
        private val evidence = setOf("actualDecodedSamples", "independentlyFrozenEditableRegion",
            "exactProtectedAlphaAndColorPreservation", "strictReferenceImprovement")

        private fun signingKey(envelope: JSONObject): String {
            p.keys(envelope, setOf("proof", "body"))
            val proof = envelope.getJSONObject("proof")
            p.keys(proof, setOf("publicKey", "signature"))
            require(signature.matches(p.text(proof, "signature", 128)))
            return p.text(proof, "publicKey", 64).also { require(p.sha.matches(it)) }
        }

        private fun local(row: JSONObject, namespace: String, revision: String): String {
            require(row.get("namespace") == namespace && row.get("revision") == revision)
            for (field in listOf("hostView", "outputView")) require(!row.has(field) || row.get(field) == false)
            return p.text(row, "object")
        }

        private fun artifact(row: JSONObject, ns: String, rev: String, original: Boolean): Artifact {
            p.keys(row, if (original) binding + "replacement" else binding)
            val id = local(row, ns, rev)
            val sha = p.text(row, "sha256", 64)
            require(p.sha.matches(sha))
            if (original) require(row.get("replacement") == "not-authorized")
            return Artifact(id, p.text(row, "resource"), p.text(row, "construction"), sha)
        }

        fun visible(inspection: JSONObject, snapshot: String): NexusRasterRefinement {
            val profile = p.text(inspection, "profile")
            val ns = p.text(inspection, "namespace")
            val rev = p.text(inspection, "revision")
            require(profile in setOf("E01", "E02") && p.sha.matches(rev) && snapshot.length <= 98_304)
            val view = JSONObject(snapshot)
            val raw = artifact(view.getJSONObject("rawBaseline"), ns, rev, true)
            val rows = view.getJSONArray("candidates")
            require(rows.length() in 1..6)
            val alternatives = List(rows.length()) { local(rows.getJSONObject(it), ns, rev) }
            require(raw.id !in alternatives && alternatives.distinct().size == alternatives.size)
            return NexusRasterRefinement(profile, ns, rev, raw, alternatives)
        }

        private fun extent(pair: JSONObject, field: String = "extent"): List<Long> {
            val size = pair.getJSONArray(field)
            require(size.length() == 2)
            return List(2) { i ->
                val n = size.get(i)
                require(n is Int || n is Long)
                (n as Number).toLong().also { require(it in 1L..0xffff_ffffL) }
            }
        }

        private fun grid(pair: JSONObject) = if (pair.has("comparisonGrid"))
            p.canonical(pair.getJSONObject("comparisonGrid")) else null
    }

    /** This alias can only observe retained artifacts. It cannot invoke
     * production, alter the current selection or authorize an export. */
    fun inspect(check: () -> Unit, request: (String) -> String): Report {
        val pairs = JSONArray()
        var canvas: List<Long>? = null
        var commonGrid: String? = null
        val members = alternatives.map { id ->
            check()
            val wire = JSONObject().put("method", "nativeRefinementComparison")
                .put("operation", "prepareIndependentComparison")
                .put("namespace", namespace).put("revision", revision).put("expected", revision)
                .put("object", raw.id).put("candidateObject", id)
            val reply = request(wire.toString())
            check()
            require(reply.length <= 16_384)
            val pair = JSONObject(reply)
            // This complete pair is exported for the reviewer to bind. Reject
            // unrelated metadata rather than altering a signed digest input.
            p.keys(pair, setOf("schema", "profile", "extent", "rawBaseline", "candidate", "selected",
                "comparisonState", "requiredEvidence", "candidatePromoted", "canonicalPublication", "comparisonGrid"))
            val required = pair.getJSONObject("requiredEvidence")
            p.keys(required, evidence)
            require(evidence.all { required.get(it) == true })
            require(pair.get("schema") == "asterion.retained-raster-refinement-comparison/1" &&
                pair.get("profile") == profile && pair.get("candidatePromoted") == false &&
                pair.get("canonicalPublication") == false)
            require(artifact(pair.getJSONObject("rawBaseline"), namespace, revision, true) == raw)
            val selected = pair.getJSONObject("selected")
            p.keys(selected, setOf("object", "sha256"))
            require(selected.get("object") == raw.id && selected.get("sha256") == raw.sha)
            val member = artifact(pair.getJSONObject("candidate"), namespace, revision, false)
            require(member.id == id && member.resource != raw.resource && member.construction != raw.construction)
            require(pair.get("comparisonState") == if (member.sha == raw.sha)
                "exact-encoded-tie" else "requires-independent-measurement")
            val size = extent(pair)
            val grid = grid(pair)
            if (grid != null) {
                val g = pair.getJSONObject("comparisonGrid")
                p.keys(g, setOf("schema", "sourceExtent", "targetExtent", "rawProjection", "candidateProjection"))
                val from = extent(g, "sourceExtent")
                require(from[0] < size[0] && from[1] < size[1] &&
                    from[0].toULong() * size[1].toULong() == from[1].toULong() * size[0].toULong())
                require(g.get("rawProjection") == "source-centre-nearest" &&
                    g.get("candidateProjection") == "identity-oriented-rgba16")
                require(g.get("schema") == "asterion.retained-raster-evaluation-grid/1" &&
                    p.canonical(g.getJSONArray("targetExtent")) == p.canonical(pair.getJSONArray("extent")))
            }
            if (canvas != null) require(canvas == size && commonGrid == grid)
            canvas = size
            commonGrid = grid
            pairs.put(pair)
            member
        }
        check()
        val document = JSONObject().put("schema", "nexus.retained-raster-comparisons/1")
            .put("pairs", pairs).put("measurementIncluded", false).put("canonicalPublication", false)
        val report = document.toString()
        require(p.utf8(report).size <= 128 * 1024)
        return Report(this, members, checkNotNull(canvas), commonGrid, report)
    }

    class Report internal constructor(
        val view: NexusRasterRefinement, val members: List<Artifact>, val canvas: List<Long>,
        val comparisonGrid: String?, val document: String
    ) {
        val maximumBytes: Long get() = if (members.size == 1) 24_576L else 98_304L

        /** Only route signed envelopes for the entire exact visible set. This
         * structural check is NOT verification: the original PackageView will
         * reopen and verify every pair, owner policy and reviewer signature. */
        fun delivery(offered: JSONObject): String {
            val many = members.size > 1
            val operation = if (many) "selectIndependentRefinementSet" else "selectIndependentRefinement"
            val fields = setOf("method", "operation", "namespace", "revision", "object", "refinementPolicy") +
                if (many) setOf("refinementCandidates") else setOf("candidateObject", "refinementReview")
            p.keys(offered, fields)
            require(offered.get("method") == "nativeResultCorrection" && offered.get("operation") == operation &&
                local(offered, view.namespace, view.revision) == view.raw.id)
            val policy = offered.getJSONObject("refinementPolicy")
            val body = policy.getJSONObject("body")
            val ownerKey = signingKey(policy)
            val reviewer = p.text(body, "reviewerKey")
            require(body.get("schema") == "asterion.retained-raster-refinement-policy/1" &&
                body.get("profile") == view.profile && reviewer != ownerKey &&
                p.text(body, "reviewerNamespace") != view.namespace && extent(body) == canvas &&
                grid(body) == comparisonGrid &&
                artifact(body.getJSONObject("rawBaseline"), view.namespace, view.revision, true) == view.raw)
            val rows = if (many) offered.getJSONArray("refinementCandidates") else JSONArray().put(offered)
            require(rows.length() == members.size)
            val ids = mutableSetOf<String>()
            for (index in members.indices) {
                val row = rows.getJSONObject(index)
                if (many) p.keys(row, setOf("candidateObject", "refinementReview"))
                val id = p.text(row, "candidateObject")
                require(id in view.alternatives && ids.add(id))
                val envelope = row.getJSONObject("refinementReview")
                val review = envelope.getJSONObject("body")
                require(review.get("schema") == "asterion.retained-raster-refinement-review/1" &&
                    grid(review) == comparisonGrid && signingKey(envelope) == reviewer)
            }
            return offered.toString().also { require(p.utf8(it).size <= maximumBytes) }
        }
    }
}
