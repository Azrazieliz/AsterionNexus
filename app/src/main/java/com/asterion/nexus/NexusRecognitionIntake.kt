package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/** E08 consumes one exact photograph or drawing and a separate, explicit
 * observation sheet. Never infer class membership, identity or missing
 * coverage from a filename, an image, or an earlier recognition result. */
internal object NexusRecognitionIntake {
    const val ASSET = "asterion/recognition-graphs-v1.json"
    const val TEMPLATE = "fa93624061a58e29ed275ae53c6e625b30ebd54e3a12031348e92ca11caed3f6"
    const val TEMPLATE_SIZE = 225481
    const val IMAGE_LIMIT = 480 * 1024
    const val LABEL_LIMIT = 32 * 1024
    const val OBSERVED_2D = "observed-2d-regions/1"
    private val p = NexusCorpusProtocol
    private val roles = listOf("perception", "native-observation", "native-conditioning", "observation-correction")
    data class Pin(val job: String, val binding: String, val original: String, val labels: String, val codec: String,
                   val maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES,
                   val supervision: String? = null)
    private data class Study(val pin: Pin, val fields: List<JSONObject>, val observed2d: Boolean)

    private fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun plain(value: String, limit: Int): ByteArray = p.utf8(value).also {
        require(it.size in 1..limit && it.toString(Charsets.UTF_8) == value && value.isNotBlank() &&
            value.none { ch -> ch.isISOControl() || ch == '\ufeff' || ch in '\u202a'..'\u202e' || ch in '\u2066'..'\u2069' })
    }
    private fun codec(raw: ByteArray) = when {
        raw.size >= 33 && p.hex(raw.copyOfRange(0, 8)) == "89504e470d0a1a0a" -> "png"
        raw.size >= 4 && p.hex(raw.copyOfRange(0, 3)) == "ffd8ff" -> "jpeg"
        raw.size >= 16 && String(raw, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(raw, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
        else -> error("Choose a PNG, JPEG or WebP original.")
    }

    private fun JSONObject.exact(names: Set<String>) = apply { require(keys().asSequence().toSet() == names) }

    /** Reject duplicate keys and excessive nesting before the Android parser.
     * Hash the complete original, including whitespace, never the projection. */
    private fun document(raw: ByteArray): JSONObject {
        val text = raw.toString(Charsets.UTF_8)
        require(p.utf8(text).contentEquals(raw))
        var depth = 0
        var quoted = false
        var escaped = false
        val compact = buildString {
            for (c in text) {
                if (!quoted && c in " \r\n\t") continue
                append(c)
                when {
                    escaped -> escaped = false
                    quoted && c == '\\' -> escaped = true
                    c == '"' -> quoted = !quoted
                    quoted -> Unit
                    c == '{' || c == '[' -> require(++depth <= 5)
                    c == '}' || c == ']' -> require(--depth >= 0)
                }
            }
        }
        require(depth == 0 && !quoted && Json.parseToJsonElement(text).toString() == compact)
        return JSONObject(text)
    }

    private fun tensor(shape: List<Int>, values: List<Number>, index: Boolean = false): JSONObject {
        require(values.size == shape.fold(1, Int::times))
        return JSONObject().put("shape", JSONArray(shape)).put("dtype", if (index) "int32" else "f32le")
            .put("values", JSONArray(values))
    }

    private fun observation(sheet: JSONObject, field: String, vararg shape: Int): JSONObject {
        val raw = sheet.getJSONArray(field)
        require(raw.length() == shape.fold(1, Int::times))
        val values = (0 until raw.length()).map {
            val value = raw.get(it) as Number
            val v = value.toDouble()
            require(v.isFinite() && v.toFloat().isFinite())
            when {
                field == "classes" -> require((value is Int || value is Long) && (v == -100.0 || v in 0.0..3.0))
                field.endsWith("valid") -> require(v == 0.0 || v == 1.0)
                field in setOf("box_variance", "depth_variance", "inverse_depth") -> require(v >= 0.0)
                field != "fields" -> require(v in 0.0..1.0)
            }
            value
        }
        if (field.endsWith("valid")) require(values.any { it.toDouble() == 1.0 })
        if (field == "classes") require(values.any { it.toInt() != -100 })
        return tensor(listOf(1) + shape.toList(), values, field == "classes")
    }

    private fun encode(value: String, capacity: Int) = plain(value, capacity).map { (it.toInt() and 255) + 8 }
    private fun pad(bytes: List<Int>, capacity: Int, fill: Int = 0) = bytes + List(capacity - bytes.size) { fill }
    private fun tokens(text: String, extent: Int) =
        tensor(listOf(1, extent), pad(encode(text, extent), extent), true)

    private fun fields(sheet: JSONObject, observed2d: Boolean): List<JSONObject> {
        val measurements = sheet.getJSONObject(roles[0])
        val first = JSONObject().put("brief_tokens", tokens(measurements.get("brief") as String, 32))
        fun measured(vararg names: String, dims: IntArray) {
            for (name in names) first.put(name, observation(measurements, name, *dims))
        }
        measured("masks", "mask_valid", dims = intArrayOf(2, 8, 8))
        measured("knownness", "knownness_valid", "classes", dims = intArrayOf(2))
        measured("boxes", "boxes_valid", dims = intArrayOf(2, 4))
        if (!observed2d) measured("box_variance", dims = intArrayOf(2, 4))
        measured("positions", "positions_valid", dims = intArrayOf(2, 2, 2))
        measured("visibility", "visibility_valid", dims = intArrayOf(2, 2, 1))
        val unmeasured = mapOf("box_variance" to 8, "inverse_depth" to 64, "depth_valid" to 64, "depth_variance" to 64)
        if (observed2d) {
            // These are only reserved sheet placeholders. They are never
            // emitted as tensor targets, masks or learned output fields.
            for ((name, size) in unmeasured) {
                val values = measurements.getJSONArray(name)
                require(values.length() == size && (0 until size).all {
                    (values.get(it) as? Number)?.toDouble() == 0.0
                }) { "A 2D observation cannot supply unmeasured depth or uncertainty." }
            }
        } else measured("inverse_depth", "depth_valid", "depth_variance", dims = intArrayOf(1, 8, 8))
        measurements.exact(first.keys().asSequence().toSet() - "brief_tokens" + "brief" +
            if (observed2d) unmeasured.keys else emptySet())
        val construction = sheet.getJSONObject("construction").exact(setOf("labels", "fields", "valid", "adjacency"))
        val labels = construction.getJSONArray("labels")
        require(labels.length() == 2)
        val rows = tensor(listOf(1, 2, 16), (0..1).flatMap { pad(encode(labels.get(it) as String, 16), 16) }, true)
        val features = observation(construction, "fields", 2, 16)
        if (observed2d) {
            val values = features.getJSONArray("values")
            require((0..1).all { row -> (4..7).all { values.getDouble(row * 16 + it) == 0.0 } }) {
                "A 2D study must keep uncertainty feature coordinates unobserved."
            }
        }
        val adjacency = observation(construction, "adjacency", 2, 2)
        val valid = observation(construction, "valid", 2)
        return listOf(first) + roles.drop(1).mapIndexed { i, role ->
            val extra = listOf("", "condition", "prior")[i]
            val entry = sheet.getJSONObject(role).exact(setOf("brief", "response") + listOf(extra).filter { it.isNotEmpty() })
            val brief = entry.get("brief") as String
            val response = entry.get("response") as String
            require(response != brief && (extra.isEmpty() || response != entry.get(extra)))
            val output = encode(response, 31)
            JSONObject().put("labels", rows).put("fields", features).put("adjacency", adjacency).put("valid", valid)
                .put("brief_tokens", tokens(brief, if (extra.isEmpty()) 32 else 16))
                .put("tokens", tensor(listOf(1, 32), pad(listOf(1) + output, 32), true))
                .put("targets", tensor(listOf(1, 32), pad(output + 2, 32, -100), true))
                .apply { if (extra.isNotEmpty()) put(extra + "_tokens", tokens(entry.get(extra) as String, 16)) }
        }
    }

    private fun observed(image: String, raw: ByteArray): Pair<List<JSONObject>, Boolean> {
        require(raw.size in 1..LABEL_LIMIT && p.sha.matches(image))
        val sheet = document(raw)
        val observed2d = when (sheet.getString("schema")) {
            "nexus.initial-recognition-observations/1" -> false
            "nexus.initial-recognition-observations/2" -> {
                require(sheet.getString("supervision") == OBSERVED_2D)
                true
            }
            else -> error("Unsupported recognition observation sheet.")
        }
        sheet.exact(setOf("schema", "source", "construction") + roles +
            if (observed2d) setOf("supervision") else emptySet())
        require(sheet.get("source") == image)
        return fields(sheet, observed2d) to observed2d
    }

    internal fun observations(image: String, raw: ByteArray): List<JSONObject> = observed(image, raw).first

    private fun study(refs: List<String>, raw: List<ByteArray>, limits: String, maximum:Long): Study {
        NexusCreatorSpans.range(maximum)
        require(refs.size == 2 && refs.distinct().size == 2 && raw.size == 2)
        refs.forEach { plain(it, 8192) }
        plain(limits, 2048)
        require(limits.trim() == limits && raw[0].size in 1..IMAGE_LIMIT && raw[1].size in 1..LABEL_LIMIT)
        val codec = codec(raw[0])
        val image = hash(raw[0])
        val labels = hash(raw[1])
        val (observations, observed2d) = observed(image, raw[1])
        val statement = JSONObject().put("protocol", "nexus.recognition.local-evidence/1").put("profile", "E08")
            .put("source", image).put("annotation", labels).put("references", JSONArray(refs.map { p.digest(it) }))
            .put("template", TEMPLATE).put("boundaries", limits).put("steps", 16).put("checkpoint", 4)
            .put("maximumStorageBytes", maximum)
            .put("scope", "unsealed-private-construction-and-study-retention")
        if (observed2d) statement.put("supervision", OBSERVED_2D)
        val binding = p.digest(statement)
        val id = ByteArray(16) { i -> binding.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        id[6] = ((id[6].toInt() and 15) or 64).toByte()
        id[8] = ((id[8].toInt() and 63) or 128).toByte()
        return Study(Pin(ByteBuffer.wrap(id).run { UUID(long, long) }.toString(), binding, image, labels, codec,maximum,
            if (observed2d) OBSERVED_2D else null), observations, observed2d)
    }

    fun inspect(refs: List<String>, raw: List<ByteArray>, limits: String,
                maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES) = study(refs, raw, limits,maximumStorageBytes).pin

    fun request(asset: ByteArray, refs: List<String>, raw: List<ByteArray>, limits: String, approved: Pin): JSONObject {
        require(asset.size == TEMPLATE_SIZE && hash(asset) == TEMPLATE)
        val checked = study(refs, raw, limits,approved.maximumStorageBytes)
        require(checked.pin == approved)
        val template = JSONObject(asset.toString(Charsets.UTF_8))
        val architecture = template.getJSONObject("architecture")
        if (checked.observed2d) scoped2d(architecture, template.getJSONArray("stages"))
        val assets = JSONObject().put("tokenizer", JSONObject().put("merges", JSONArray()))
            .put("initialRecognition", JSONObject().put(approved.original, approved.codec))
        architecture.getJSONObject("source").put("approvalBinding", approved.binding).put("ownedAssets", assets)
        val plan = JSONObject().put("steps", 16).put("checkpoint_every", 4)
            .put("seed", approved.binding.take(12).toLong(16)).put("learning_rate", 0.001)
            .put("weight_decay", 0.01).put("gradient_clip", 1.0).put("maximum_sample_bytes", 1 shl 20)
            .put("device", "cpu").put("stages", template.getJSONArray("stages"))
        // E08's original catalog accepts only exact media. The independent
        // annotation is bound via approvalBinding and all four signed pages.
        val roots = JSONArray(listOf(approved.original))
        val authority = JSONObject().put("partition", "construction").put("learningAllowed", true)
            .put("sealedTruth", false).put("originals", roots).put("maximumStorageBytes",approved.maximumStorageBytes)
        val digits = "0123456789abcdef"
        val original = buildString(raw[0].size * 2) {
            for (v in raw[0]) { append(digits[(v.toInt() and 255) ushr 4]); append(digits[v.toInt() and 15]) }
        }
        val rows = JSONArray(checked.fields.mapIndexed { i, fields ->
            JSONObject().put("stage", "stage-$i").put("evidence", roots).put("recognition", original).put("fields", fields)
        })
        return JSONObject().put("schema", "asterion.initial-native-acquisition/1")
            .put("job", approved.job).put("profile", "E08").put("authority", authority)
            .put("proposal", JSONObject().put("architecture", architecture).put("acquisition", plan)).put("samples", rows)
    }

    /** Remove unsupported heads from the actual executable graph and owned
     * parameter catalog, not just its teaching loss. Re-index the remaining
     * DAG so native cut/lineage checks retain their canonical edge identities. */
    private fun scoped2d(architecture: JSONObject, stages: JSONArray) {
        val unavailable = setOf("variance", "relative_inverse_depth", "depth_variance")
        val graph = architecture.getJSONObject("programs").getJSONObject("perception")
        val outputs = graph.getJSONObject("outputs")
        require(unavailable.all { outputs.has(it) })
        unavailable.forEach { outputs.remove(it) }
        val needed = outputs.keys().asSequence().map { outputs.getString(it) }.toMutableSet()
        val old = graph.getJSONArray("nodes")
        val retained = ArrayList<JSONObject>()
        for (i in old.length() - 1 downTo 0) {
            val row = old.getJSONObject(i)
            if (row.getString("id") in needed) {
                retained.add(JSONObject(row.toString()))
                val inputs = row.getJSONArray("inputs")
                for (j in 0 until inputs.length()) needed.add(inputs.getString(j))
            }
        }
        retained.reverse()
        val aliases = retained.mapIndexed { i, row ->
            row.getString("id") to "value/" + i.toString().padStart(8, '0')
        }.toMap()
        for (row in retained) {
            row.put("id", aliases.getValue(row.getString("id")))
            val inputs = row.getJSONArray("inputs")
            for (i in 0 until inputs.length()) {
                val oldInput = inputs.getString(i)
                if (oldInput.startsWith("value/")) inputs.put(i, aliases.getValue(oldInput))
            }
        }
        graph.put("nodes", JSONArray(retained))
        outputs.keys().asSequence().toList().forEach { outputs.put(it, aliases.getValue(outputs.getString(it))) }
        val parameters = graph.getJSONObject("parameters")
        val removed = parameters.keys().asSequence().filter { it !in needed }.toList()
        require(removed.toSet() == setOf("parameter/variance.weight", "parameter/variance.bias",
            "parameter/depth.weight", "parameter/depth.bias"))
        val catalog = architecture.getJSONObject("parameters")
        val names = architecture.getJSONObject("source").getJSONObject("parameterNames")
        for (name in removed) { parameters.remove(name); catalog.remove(name); names.remove(name) }
        require((0 until stages.length()).count { stages.getJSONObject(it).getString("entry") == "perception" } == 1)
        for (i in 0 until stages.length()) {
            val stage = stages.getJSONObject(i)
            if (stage.getString("entry") == "perception") {
                val objectives = stage.getJSONArray("objectives")
                val selected = (0 until objectives.length()).map { objectives.getJSONObject(it) }
                    .filter { it.getString("output") !in unavailable }
                require(objectives.length() == 9 && selected.size == 6)
                stage.put("objectives", JSONArray(selected))
            }
        }
        architecture.getJSONObject("source").put("recognitionSupervision", OBSERVED_2D)
    }
}
