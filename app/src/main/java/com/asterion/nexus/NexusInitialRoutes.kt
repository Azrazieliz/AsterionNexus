package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Read signed tables, not the Creator's journal, a file name, or features declared in a case.
 * This is Android admission for benchmarking, not an independent acceptance report. */
internal object NexusInitialRoutes {
    private val P = NexusCorpusProtocol
    private val domains = mapOf(
        "K01" to "character.correspondence", "K02" to "methodology.produce", "K03" to "theme.construct",
        "K04" to "style.apply", "K05" to "artist.develop", "K06" to "motion.evaluate", "K07" to "taxonomy.traverse"
    )

    private fun JSONObject.keyNames() = keys().asSequence().toSet()
    private fun JSONObject.text(key: String) = P.text(this, key, 4096)
    private fun JSONObject.hash(key: String) = text(key).also { require(P.sha.matches(it)) }
    private fun positive(o: JSONObject, key: String): Long {
        val n = o.get(key)
        require(n is Int || n is Long)
        return o.getLong(key).also { require(it > 0) }
    }
    private fun chunk(o: JSONObject): Long {
        require(o.keyNames() == setOf("chunk", "kind", "bytes") && positive(o, "kind") == 6L)
        o.hash("chunk")
        return positive(o, "bytes")
    }

    internal fun parameter(program: JSONObject, owned: JSONObject) {
        val bytes = positive(program, "bytes")
        require(bytes == positive(owned, "bytes") && program.hash("sha256") == owned.hash("sha256") &&
            program.text("dtype") == "<f4" && owned.text("dtype") == "<f4")
        val shape = program.getJSONArray("shape")
        val other = owned.getJSONArray("shape")
        require(shape.length() == other.length())
        var extent = 4L
        for (index in 0 until shape.length()) {
            val axis = shape.get(index)
            val expected = other.get(index)
            require((axis is Long || axis is Int) && (expected is Long || expected is Int))
            val n = shape.getLong(index)
            require(n == other.getLong(index) && n > 0 && extent <= bytes / n)
            extent *= n
        }
        require(extent == bytes)
        val spans = program.getJSONArray("chunks")
        val original = owned.getJSONArray("chunks")
        require(spans.length() > 0 && spans.length() == original.length())
        var remaining = bytes
        for (index in 0 until spans.length()) {
            val span = spans.getJSONObject(index)
            val n = chunk(span)
            val recorded = original.getJSONObject(index)
            require(n <= remaining && n == chunk(recorded) && P.same(span, recorded))
            remaining -= n
        }
        require(remaining == 0L) { "Incomplete parameter bytes." }
    }

    internal fun learned(body: JSONObject, revision: String, program: JSONObject,
                         inventory:NexusExecutableParameterInventory?=null): Boolean {
        require(body.hash("nativeModelRevision") == revision &&
            body.text("acquisitionState") in setOf("trained_candidate", "accepted") &&
            body.text("origin") == "asterion-developed" && body.getJSONArray("evidence").length() > 0)
        val owned = body.getJSONObject("parameters")
        val acquired = body.getJSONObject("parameterAcquisition")
        val actual = mutableSetOf<String>()
        for (name in acquired.keyNames()) {
            val evidence = acquired.getJSONObject(name)
            require(owned.has(name) && positive(evidence, "updates") > 0 &&
                evidence.getJSONArray("evidence").length() > 0 && evidence.getJSONArray("objectives").length() > 0)
        }
        val parts = listOf(program) + listOf("forward", "encoder", "field")
            .filter { program.has(it) }.map { program.getJSONObject(it) }
        for (part in parts) {
            if (!part.has("parameters")) continue
            val table = part.getJSONObject("parameters")
            for (entry in table.keyNames()) {
                val row = table.getJSONObject(entry)
                val name = row.text("owned_name")
                parameter(row, owned.getJSONObject(name))
                inventory?.add(revision,name,row.getString("sha256"),row.getLong("bytes"))
                actual.add(name)
            }
        }
        require(actual == acquired.keyNames()) { "Acquisition evidence does not match the actual program." }
        return actual.isNotEmpty()
    }

    /** Derived only while querying an already authorized, physically pinned
     * session. Never reconstruct this observation from the saved pack index. */
    internal class Observation(val operations: Map<String, String>, val executable: Executable?)
    internal class Executable(val pin: String, val model: String, val selector: String,
                              val dispatch: String, val primary: Int, val weighted: Int)

    /** Match the actual owned package writer. A descriptor, a tensor fit or
     * a Java bridge cannot substitute for the dispatch and its signed lineage.
     * verifyClosure has already followed the kind-6 reference; do not confuse
     * its domain-separated chunk id with the dispatch's ordinary SHA-256. */
    internal fun dispatch(body: JSONObject) {
        require(body.text("abi") == "asterion.native/1" && body.text("entry") == "run" &&
            body.getJSONArray("effects").length() == 0)
        val imports = body.getJSONArray("imports")
        require((0 until imports.length()).map { imports.get(it) } ==
            listOf("length", "read", "allocate", "write", "request"))
        body.getJSONObject("contract").text("id")
        body.hash("bodySha256")
        chunk(body.getJSONObject("body"))
        val lineage = body.get("acquisition")
        require((lineage is JSONArray && lineage.length() > 0) || (lineage is JSONObject && lineage.length() > 0))
    }

    fun read(pin: JSONObject, request: (String) -> String): Map<String, String> = observe(pin, request).operations

    internal fun observe(pin:JSONObject,request:(String)->String):Observation=observe(pin,null,request)

    internal fun observe(pin: JSONObject, inventory:NexusExecutableParameterInventory?,request: (String) -> String): Observation {
        val profile = pin.text("profile")
        val owner = pin.text("namespace")
        val revision = pin.hash("revision")
        fun query(operation: String, configure: (JSONObject) -> Unit): JSONObject {
            val q = JSONObject().put("method", "nativeQuery").put("operation", operation)
                .put("namespace", owner).put("revision", revision)
            configure(q)
            val result = JSONObject(request(q.toString()))
            require(result.get("complete") == true && result.text("namespace") == owner && result.hash("revision") == revision)
            return result
        }
        val metadata = query("manifestMetadata") { it.put("manifestChunk", pin.hash("manifestChunk")) }
        require(metadata.text("schema") == "asterion.native-manifest-metadata/1" && metadata.text("profile") == profile &&
            metadata.hash("manifestChunk") == pin.hash("manifestChunk"))
        val exports = metadata.getJSONObject("exports")
        fun record(kind: String, id: String, vararg types: String): JSONObject {
            require(id.startsWith(owner + ":") && P.uuid.matches(id.substringAfter(':')))
            val rows = query("get") { it.put("kind", kind).put("id", id).put("limit", 1) }.getJSONArray("records")
            require(rows.length() == 1)
            val row = rows.getJSONObject(0)
            require(row.text("id") == id && row.text("type") in types) { "Missing owned $kind record." }
            return row.getJSONObject("payload")
        }
        val root = record("objects", exports.getJSONObject("asterion.profile").text("object"), "asterion:profile")
        val data = root.getJSONObject("data")
        val operations = root.getJSONObject("operations")
        val admitted = linkedMapOf<String, String>()
        val seen = mutableSetOf<String>()
        fun bind(name: String): String {
            val id = operations.text(name)
            require(name.isNotBlank() && name.length <= 4096 && seen.add(id) && admitted.put(name, id) == null)
            if (exports.has(name)) require(exports.getJSONObject(name).text("object") == id)
            return id
        }
        val required = mutableMapOf<String, String>()
        if (profile in domains) {
            val name = domains.getValue(profile)
            require(data.getJSONObject(name.substringBefore('.')).length() > 0 && exports.has(name))
            val body = record("mechanisms", bind(name), "owned:knowledge-closure")
            require(body.getJSONObject("contract").text("id") == "asterion.$name/1" &&
                body.text("origin") == "asterion-developed" && body.text("abi") == "asterion.native/1")
            body.hash("bodySha256")
            chunk(body.getJSONObject("body"))
            val program = record("objects", body.text("program"), "owned:native-program")
            require(program.text("schema") == "asterion.program/1" && program.getJSONObject("body").length() > 0)
            if (data.has("initialOwnedSpecialists")) {
                val specialists = data.getJSONObject("initialOwnedSpecialists")
                for (operation in specialists.keyNames()) required[operation] = specialists.hash(operation)
            }
        } else {
            val acquisition = data.getJSONObject("initialOwnedAcquisition")
            val model = acquisition.hash("modelRevision")
            acquisition.hash("selectorDigest")
            require(acquisition.text("profile") == profile && acquisition.get("qualityAccepted") == false)
            val primary = acquisition.getJSONArray("primaryOperations")
            require(primary.length() > 0)
            for (i in 0 until primary.length()) {
                val name = primary.get(i) as String
                require(i == 0 || name > primary.getString(i - 1))
                required[name] = model
            }
        }
        val weighted = mutableSetOf<String>()
        val dispatchHash = MessageDigest.getInstance("SHA-256")
        var count = 0
        for ((name, model) in required) {
            val mechanism = bind(name)
            val body = record("mechanisms", mechanism, "owned:learned-closure")
            val program = record("objects", body.text("program"), "owned:sequence-program", "owned:tensor-program")
            val usesParameters = learned(body, model, program,inventory)
            if (usesParameters) { weighted.add(model); count++ }
            if (profile !in domains) {
                dispatch(body)
                // Frame each operation with a fixed-width hash. The file,
                // closure and physical manifest pins bind the actual tables.
                val row = JSONObject().put("operation", name).put("mechanism", mechanism)
                    .put("program", body.text("program")).put("body", body.hash("bodySha256"))
                    .put("weighted", usesParameters)
                dispatchHash.update(P.utf8(P.digest(row)))
            }
        }
        require(weighted == required.values.toSet()) { "Missing acquired inference parameters for $profile." }
        val executable = if (profile in domains) null else {
            val acquired = data.getJSONObject("initialOwnedAcquisition")
            Executable(P.digest(pin), acquired.hash("modelRevision"), acquired.hash("selectorDigest"),
                P.hex(dispatchHash.digest()), required.size, count)
        }
        return Observation(admitted.toMap(), executable)
    }
}
