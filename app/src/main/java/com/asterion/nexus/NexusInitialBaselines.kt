package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The historical portable Files initial_seed benchmark manifest is a pin
 * set, never a capability or an ordinary Executable setup requirement. */
internal object NexusInitialBaselines {
    private val P = NexusCorpusProtocol
    private val D = NexusBaselineDocuments
    private const val SCHEMA = "asterion.initial-owned-baselines/1"
    val profiles = linkedMapOf(
        "K01" to "Character", "K02" to "Methodology", "K03" to "Theme", "K04" to "Art Style",
        "K05" to "Artist", "K06" to "Motion", "K07" to "Identification Taxonomy",
        "E01" to "Anime Image Generation", "E02" to "Realistic Image Generation", "E03" to "3D Generation",
        "E04" to "Animation", "E05" to "Sound", "E06" to "Voice", "E07" to "Writing",
        "E08" to "Identification", "E09" to "File Creator"
    ).toMap()
    private val hashes = listOf("revision", "manifestChunk", "candidateSha256", "closureDigest")
    private val fields = (hashes + listOf("namespace", "profile")).toSet()

    fun rows(doc: JSONObject): List<JSONObject> {
        require(doc.keys().asSequence().toSet() == setOf("schema", "files") && doc.get("schema") == SCHEMA)
        val files = doc.getJSONArray("files")
        require(files.length() == profiles.size) { "The first-edition manifest needs all sixteen ordered receipt pins." }
        val owners = mutableSetOf<String>()
        val sources = mutableSetOf<String>()
        return profiles.keys.mapIndexed { index, profile ->
            val row = files.getJSONObject(index)
            require(row.keys().asSequence().toSet() == fields && row.get("profile") == profile &&
                P.uuid.matches(P.text(row, "namespace")) && owners.add(row.getString("namespace")) &&
                hashes.all { P.sha.matches(P.text(row, it)) } && sources.add(row.getString("candidateSha256"))) {
                "$profile must be in bootstrap order with its own owner and distinct exact file."
            }
            P.copy(row)
        }
    }
    fun manifest(rows: List<JSONObject>): JSONObject {
        val result = JSONObject().put("schema", SCHEMA).put("files", JSONArray().apply {
            for (row in rows) put(P.copy(row))
        })
        this.rows(result)
        return result
    }

    /** Ordered, compact, UTF-8 JSON shared with Files. All row fields are constrained
     * ASCII; the only possible escaped solidus is in the schema string on Android. */
    fun canonical(doc: JSONObject): String {
        rows(doc)
        return P.canonical(doc).replace("\\/", "/")
    }
    fun digest(manifest: JSONObject): String = P.digest(canonical(manifest))

    fun donor(entry: JSONObject): JSONObject {
        require(!entry.optBoolean("incomplete") && entry.get("published") == false &&
            entry.get("qualityAccepted") == false)
        val out = JSONObject()
        for (field in fields) out.put(field, P.text(entry, if (field == "candidateSha256") "sha256" else field))
        return out
    }

    /** Selecting an E09 fixes the exact fifteen predecessors, not merely sixteen
     * distinct owners. The signed discovery bindings are reopened below. */
    fun chain(sources: Map<String, List<JSONObject>>, creator: JSONObject): Map<String, JSONObject> {
        val selected = linkedMapOf<String, JSONObject>()
        var current = creator
        val roles = profiles.keys.toList()
        for (i in roles.indices.reversed()) {
            val role = roles[i]
            require(current.get("profile") == role)
            val row = donor(current)
            require(P.same(row, NexusFirstOrder.portable(current)))
            selected[role] = row
            val previous = current.getJSONObject("binding").get("previous")
            if (i == 0) require(previous == JSONObject.NULL) else {
                require(previous is JSONObject)
                current = requireNotNull(sources[roles[i - 1]].orEmpty().singleOrNull {
                    P.same(NexusFirstOrder.portable(it), previous)
                }) { "Missing or ambiguous predecessor of $role. Select a complete local chain." }
            }
        }
        val proof = NexusFirstOrder.reverify(creator)
        require(proof.get("creatorNamespace") == creator.get("namespace") &&
            P.same(proof.getJSONObject("seed"), selected.getValue("K06"))) {
            "The pre-Creator observation does not belong to this K06 and E09."
        }
        manifest(roles.map { selected.getValue(it) })
        return selected.toMap()
    }

    data class Plan(val manifest: String, val expected: String, val owner: NexusNativeTaskOptions.Admission,
                    val originals: List<Uri>, val producing: Boolean) {
        val ceiling get() = minOf(owner.maximumStoreBytes, owner.resources.getLong("read_bytes"))
    }
    data class Original(val pin: JSONObject, val file: File, val operations: Map<String, String>) {
        val profile get() = pin.getString("profile")
        val sha get() = pin.getString("candidateSha256")
    }
    data class Collection(val plan: Plan, val files: List<Original>)

    fun plan(doc: JSONObject, independentDigest: String?, grant: JSONObject, originals: List<Uri>): Plan {
        val canonical = canonical(doc)
        val expected = P.digest(canonical)
        if (independentDigest == null) require(originals.isEmpty()) { "Only locally authored files can originate a manifest." }
        else require(P.sha.matches(independentDigest) && P.equalSecret(independentDigest, expected)) {
            "The manifest does not match the independently supplied SHA-256."
        }
        require(originals.size <= profiles.size && originals.distinct().size == originals.size)
        require(grant.has("resources") && grant.has("maximumStoreBytes")) {
            "Choose a separate public trust grant with resource and storage limits."
        }
        val owner = NexusNativeTaskOptions.parse(grant.toString())
        val keys = owner.trust.getJSONObject("trustedKeys")
        for (row in rows(doc)) require(keys.has(row.getString("namespace"))) {
            "The selected authority does not cover " + row.getString("profile") + "."
        }
        return Plan(canonical, expected, owner, originals.toList(), independentDigest == null)
    }

    internal fun <T> opening(c: Context, plan: Plan, file: File, row: JSONObject, compute: Boolean,
                            signal: CancellationSignal, capturePolicy: ((String) -> Unit)? = null,
                            action: (NativePackage) -> T): T {
        signal.throwIfCanceled()
        val options = P.copy(plan.owner.trust).put("revision", row.getString("revision"))
            .put("preservedBaselineSha256", row.getString("candidateSha256")).put("compute", compute)
            .put("edit", false)
        if (compute) {
            NexusNativeHost.configureTrustedCompute(c, options, plan.owner)
            capturePolicy?.invoke(NexusBenchmarkReadback.openingPolicy(options, plan.owner))
        } else NexusNativeTaskOptions.applyOpeningGrant(options, plan.owner)
        return NativePackage(file, options.toString()).use { runtime ->
            signal.setOnCancelListener { runtime.cancel() }
            try {
                signal.throwIfCanceled()
                action(runtime).also { signal.throwIfCanceled() }
            } finally { signal.setOnCancelListener(null) }
        }
    }

    fun verify(c: Context, plan: Plan, signal: CancellationSignal, progress: (String) -> Unit): Collection {
        NexusNativeHost.initialize(c)
        val source = JSONObject(plan.manifest)
        require(P.equalSecret(digest(source), plan.expected))
        val roster = rows(source)
        val local = if (plan.producing) {
            val grouped = NexusFirstFiles.entries(c).filter { !it.optBoolean("incomplete") }.groupBy { it.getString("profile") }
            val creator = grouped["E09"].orEmpty().single { P.same(donor(it), roster.last()) }
            val chain = chain(grouped, creator)
            roster.associate { row ->
                val profile = row.getString("profile")
                require(P.same(chain.getValue(profile), row)) { "The local first-edition chain has changed." }
                profile to grouped.getValue(profile).single { P.same(donor(it), row) }
            }
        } else emptyMap()
        val directory = File(c.noBackupFilesDir, "nexus-initial-baselines/" + plan.expected)
        require((directory.mkdirs() || directory.isDirectory) && directory.canonicalFile == directory)
        fun target(sha: String) = File(directory, "$sha.asterion")
        fun inspect(file: File, row: JSONObject): Original {
            val name = row.getString("profile")
            return try {
                opening(c, plan, file, row, false, signal) { runtime ->
                    val observed = NexusFirstRevision.verify(file, runtime, name, row.getString("namespace"),
                        row.getString("revision"), row.getString("candidateSha256"), plan.ceiling)
                    require(P.same(row, observed)) { "Signed receipt differs from the handoff." }
                    local[name]?.let { entry ->
                        val reopened = JSONObject(runtime.request(JSONObject().put("method", "inspect")
                            .put("namespace", row.getString("namespace")).put("revision", row.getString("revision")).toString()))
                        require(P.same(reopened.getJSONObject("discovery").getJSONObject("nexusFirstFile"),
                            entry.getJSONObject("binding"))) { "Local chain receipt differs from signed discovery." }
                        if (name == "E09") {
                            val proof = NexusFirstOrder.reverify(entry)
                            require(proof.get("creatorNamespace") == observed.getString("namespace") &&
                                P.same(proof.getJSONObject("seed"), roster.single { it.get("profile") == "K06" }))
                        }
                    }
                    val operations = NexusInitialRoutes.read(observed) { request ->
                        signal.throwIfCanceled()
                        runtime.request(request)
                    }
                    Original(observed, file, operations)
                }
            } catch (e: Exception) {
                signal.throwIfCanceled()
                throw IllegalStateException(name + " · " + (e.message ?: "Cannot reopen this file. Check its owner and limits."), e)
            }
        }
        val inputs = mutableSetOf<String>()
        var available = plan.owner.maximumStoreBytes
        for ((index, uri) in plan.originals.withIndex()) {
            signal.throwIfCanceled()
            progress("Checking selected file " + (index + 1) + " of " + plan.originals.size)
            D.stage(c, uri, directory, minOf(plan.ceiling, available), signal) { incoming, sha, size ->
                require(inputs.add(sha)) { "Two selections point to the same original." }
                val row = requireNotNull(roster.singleOrNull { it.getString("candidateSha256") == sha }) {
                    "A selected file is not in this handoff. Names are not used to match the files."
                }
                available -= size
                val destination = target(sha)
                if (!destination.exists()) inspect(incoming, row)
                destination
            }
        }
        val paths = mutableSetOf<File>()
        var remaining = plan.owner.maximumStoreBytes
        val files = roster.mapIndexed { index, row ->
            signal.throwIfCanceled()
            val name = row.getString("profile")
            val sha = row.getString("candidateSha256")
            progress(name + " · Reopening " + (index + 1) + " of " + roster.size)
            val file = NexusFirstFiles.baseline(c, name, row.getString("namespace"), row.getString("revision"), sha,
                minOf(plan.ceiling, remaining)) ?: target(sha).takeIf { !plan.producing && it.exists() }
                ?: if (!plan.producing) NexusExecutablePack.baseline(c, plan.expected, row) else null
            requireNotNull(file) { "Choose the exact $name original. Earlier verified copies are kept." }
            require(file.isFile && file.canonicalFile == file && paths.add(file) &&
                file.length() in 200L..minOf(plan.ceiling, remaining)) { "$name is aliased, incomplete or over budget." }
            remaining -= file.length()
            inspect(file, row)
        }
        signal.throwIfCanceled()
        return Collection(plan, files)
    }
}
