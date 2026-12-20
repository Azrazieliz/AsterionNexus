package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Binding between a separately approved receiver grant and one pure export
 * in an owner-signed .asterion, not an Executable or a classifier type alias. */
internal object NexusCoreAnalysisContract {
    const val ROLE = "core.artwork.analysis"
    const val GRANT = "nexus.core-artwork-analysis-grant/1"
    const val RESULT = "nexus.core-artwork-analysis-result/1"
    private const val INPUT_PURPOSE = "Core owner-approved original analysis"
    private val knownImageMime = setOf("image/png", "image/jpeg", "image/webp")
    private val v4 = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    private fun semanticId(ns: String, id: String): Boolean =
        v4.matches(ns) && id.startsWith(ns + ":") && v4.matches(id.substringAfter(':'))
    private val canonicalTag = Regex("[A-Za-z][A-Za-z0-9._:-]{0,63}")
    private val p = NexusCorpusProtocol

    /** Must be supplied by an independently approved host decision. It
     * is never populated by the package, its URI/name or a claimed grant. */
    data class Approval(val grantSha: String, val reviewerSpkiSha: String, val receiver: String) {
        init { require(p.sha.matches(grantSha) && p.sha.matches(reviewerSpkiSha) && receiver.isNotBlank()) }
    }

    data class Pin(
        val namespace: String, val revision: String, val manifest: String,
        val packageSha: String, val packageBytes: Long, val exportObject: String,
        val contract: String, val closure: String, val grantSha: String,
    ) {
        // This is a digest of a locally reverified selection, not authority
        // to open bytes. Core's durable pass may not inherit a sibling pin.
        val identity: String get() = p.digest(listOf(ROLE, namespace, revision, manifest,
            packageSha, packageBytes.toString(), exportObject, contract, closure, grantSha).joinToString("\u0000"))
    }

    class Grant private constructor(
        val pin: Pin, val maximumOriginalBytes: Long, val opening: NexusNativeTaskOptions.Admission,
    ) {
        companion object {
            fun reopen(raw: String, approval: Approval, parse: (String) -> JSONObject = NexusBaselineDocuments::parse): Grant {
                require(p.equalSecret(p.digest(raw), approval.grantSha)) { "Core Analysis grant changed." }
                val record = parse(raw)
                require(fields(record) == setOf("body", "reviewerSpkiHex", "signatureDerHex"))
                val body = record.getJSONObject("body")
                require(fields(body) == setOf("schema", "role", "receiver", "namespace", "revision",
                    "manifestChunk", "sha256", "bytes", "object", "contractHash", "closureHash",
                    "maximumOriginalBytes", "opening"))
                require(body.get("schema") == GRANT && body.get("role") == ROLE && body.get("receiver") == approval.receiver)
                val signer = NexusFirstPlan.verify(record.getString("reviewerSpkiHex"), record.getString("signatureDerHex"),
                    GRANT + "\n" + p.canonical(body))
                require(p.equalSecret(signer, approval.reviewerSpkiSha)) { "Core Analysis grant signer is not the selected reviewer." }
                val namespace = body.getString("namespace").also { require(v4.matches(it)) }
                val id = body.getString("object").also { require(semanticId(namespace, it)) }
                val packageBytes = NexusNativeTaskOptions.positiveInteger(body, "bytes")
                val maximumOriginal = NexusNativeTaskOptions.positiveInteger(body, "maximumOriginalBytes")
                val config = body.getJSONObject("opening")
                require(fields(config).filterNot { it == "revokedKeys" }.toSet() ==
                    setOf("trustedKeys", "minimumEpochs", "resources", "maximumStoreBytes"))
                val opening = NexusNativeTaskOptions.parse(config.toString())
                val roots = opening.trust.getJSONObject("trustedKeys")
                require(fields(roots) == setOf(namespace) && roots.getJSONArray(namespace).length() == 1)
                require(fields(opening.trust.getJSONObject("minimumEpochs")) == setOf(namespace))
                require(packageBytes in 200L..opening.maximumStoreBytes &&
                    packageBytes <= opening.resources.getLong("read_bytes") &&
                    maximumOriginal <= opening.resources.getLong("read_bytes"))
                return Grant(Pin(namespace, sha(body, "revision"), sha(body, "manifestChunk"), sha(body, "sha256"),
                    packageBytes, id, sha(body, "contractHash"), sha(body, "closureHash"), approval.grantSha),
                    maximumOriginal, opening)
            }
        }
    }

    data class Original(val sha: String, val bytes: Long, val mime: String) {
        init { require(p.sha.matches(sha) && bytes > 0L && mime in knownImageMime) }
    }
    data class Tag(val id: String, val confidence: Double)
    data class Result(
        val tags: List<Tag>, val aesthetic: Double?, val abstained: Boolean,
        val editionIdentity: String, val sourceSha: String, val receiptSha: String,
    )

    private fun fields(value: JSONObject) = value.keys().asSequence().toSet()
    private fun sha(value: JSONObject, field:String) = value.getString(field).also { require(p.sha.matches(it)) }
    private fun number(value: JSONObject, field: String, bounds: ClosedFloatingPointRange<Double>): Double {
        val n = value.get(field)
        require(n is Number && n.toDouble().isFinite() && n.toDouble() in bounds)
        return n.toDouble()
    }
    private fun long(value: JSONObject, field: String): Long = when (val n = value.get(field)) {
        is Int -> n.toLong()
        is Long -> n
        else -> throw IllegalArgumentException("Invalid Core native receipt integer: " + field)
    }

    fun manifestRequest(pin: Pin) = JSONObject().put("method", "nativeQuery").put("operation", "manifestMetadata")
        .put("namespace", pin.namespace).put("revision", pin.revision).put("manifestChunk", pin.manifest)

    fun verifyManifest(grant: Grant, cap: JSONObject, manifest: JSONObject) {
        val pin = grant.pin
        require(cap.get("protocol") == "asterion.native/1" && cap.get("authority") == "Authorized" &&
            cap.get("compute") == true && cap.get("edit") == false && cap.get("tasks") == false &&
            cap.get("preservedBaselineSha256") == pin.packageSha)
        require(manifest.get("schema") == "asterion.native-manifest-metadata/1" &&
            manifest.get("namespace") == pin.namespace && manifest.get("revision") == pin.revision &&
            manifest.get("manifestChunk") == pin.manifest && manifest.get("profile") == JSONObject.NULL &&
            manifest.get("complete") == true && manifest.get("canonicalMutation") == false &&
            manifest.get("observation") == "actual-signed-manifest" && manifest.getJSONArray("dependencies").length() == 0)
        val export = manifest.getJSONObject("exports").getJSONObject(ROLE)
        require(export.get("object") == pin.exportObject && export.get("contractHash") == pin.contract &&
            export.get("closureHash") == pin.closure)
    }

    fun requestImport(original: Original, file: String, grant: Grant): JSONObject {
        require(original.bytes <= grant.maximumOriginalBytes)
        return JSONObject().put("method", "nativeImport").put("path", file)
            .put("mime", original.mime).put("filename", "original").put("purpose", INPUT_PURPOSE)
            .put("expectedSha256", original.sha).put("expectedBytes", original.bytes)
            .put("maximumBytes", grant.maximumOriginalBytes)
    }

    fun invoke(pin: Pin, original: Original, imported: JSONObject): JSONObject {
        val source = verifyImport(original, imported)
        return JSONObject().put("method", "nativeInvoke").put("operation", ROLE)
            .put("namespace", pin.namespace).put("revision", pin.revision)
            .put("inputs", JSONObject().put("original", source).put("sourceSha256", original.sha)
                .put("bytes", original.bytes).put("mime", original.mime))
    }

    private fun verifyImport(original: Original, imported: JSONObject): JSONObject {
        val ns = imported.getString("namespace")
        val item = imported.getString("object")
        val lease = imported.getString("lease")
        val epoch = long(imported, "lease_epoch")
        val generation = long(imported, "generation")
        require(imported.get("state") == "observed_input" && imported.get("receiverUnchanged") == true &&
            imported.get("native_type") == "native:resource" && imported.get("nativeInputPackageBuilt") == true &&
            imported.get("sha256") == original.sha && imported.get("mime") == original.mime &&
            long(imported, "size") == original.bytes && long(imported, "originalPayloadBytesRead") == original.bytes &&
            semanticId(ns, item) && imported.get("resource") == item &&
            lease.startsWith("input:") && epoch == 0L && generation >= 0L)
        return JSONObject().put("namespace", ns).put("revision", sha(imported, "revision"))
            .put("id", item).put("lease", lease).put("lease_epoch", epoch).put("generation", generation)
    }

    fun validated(pin: Pin, original: Original, imported: JSONObject, response: JSONObject): Result {
        val source = verifyImport(original, imported)
        require(response.get("namespace") == pin.namespace && response.get("revision") == pin.revision &&
            response.get("mechanism") == pin.exportObject && response.get("validatedPure") == true &&
            response.get("acquisitionGranted") == false && response.getJSONArray("productions").length() == 0)
        val deps = response.getJSONArray("dependencies")
        require(deps.length() == 1)
        val dependency = deps.getJSONObject(0)
        // The native runtime, not the package result, observed a real
        // image decode via this exact selected input lease. Merely returning
        // an echoed SHA, metadata read or another file is not evidence.
        require(dependency.get("operation") == "conditionImage" && dependency.get("leaseOperation") == "query" &&
            dependency.get("namespace") == source.get("namespace") && dependency.get("revision") == source.get("revision") &&
            dependency.get("lease") == source.get("lease") && long(dependency, "lease_epoch") == long(source, "lease_epoch") &&
            long(dependency, "generation") == long(source, "generation") && dependency.get("object") == source.get("id") &&
            dependency.get("caller") == pin.namespace && dependency.get("consumerRevision") == pin.revision &&
            dependency.get("consistency") == "historically_verified")
        val receipt = response.getJSONObject("receipt")
        require(long(receipt, "fuel") > 0L && long(receipt, "readBytes") > 0L)
        val body = response.getJSONObject("result")
        require(fields(body) == setOf("schema", "sourceSha256", "bytes", "status", "tags", "aesthetic") &&
            body.get("schema") == RESULT && body.get("sourceSha256") == original.sha && long(body, "bytes") == original.bytes)
        val verdict = body.get("status")
        require(verdict == "observed" || verdict == "abstained")
        val rows: JSONArray = body.getJSONArray("tags")
        require(rows.length() <= 256)
        val seen = hashSetOf<String>()
        val tags = (0 until rows.length()).map { i ->
            val t = rows.getJSONObject(i)
            val id = t.getString("id")
            require(fields(t) == setOf("id", "confidence") && canonicalTag.matches(id) &&
                !id.startsWith("RT", ignoreCase = true) && seen.add(id))
            Tag(id, number(t, "confidence", 0.0..1.0))
        }
        val aesthetic = if (body.get("aesthetic") == JSONObject.NULL) null else number(body, "aesthetic", 0.0..100.0)
        require(if (verdict == "abstained") tags.isEmpty() && aesthetic == null else tags.isNotEmpty() || aesthetic != null)
        val proof = JSONObject().put("edition", pin.identity).put("original", original.sha)
            .put("bytes",original.bytes).put("result", body).put("execution", receipt)
        return Result(tags, aesthetic, verdict == "abstained", pin.identity, original.sha, p.digest(proof))
    }
}
