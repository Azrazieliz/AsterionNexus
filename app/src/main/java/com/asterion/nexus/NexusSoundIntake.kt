package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

/**
 * Author one bounded private Sound bank from reviewed stereo WAVE sources
 * and typed observations. No selector, graph, tensors, paths or model may
 * come from an annotation. This is not a signer or an authorization issuer.
 * The enrollment host must recheck the complete selection and live rights.
 */
internal object NexusSoundIntake {
    private val p = NexusCorpusProtocol
    const val ASSET = "asterion/sound-graphs-v1.json"
    const val TEMPLATE = "ca21b783a8073d94d17256f3f1a7a7eea6720eb0cb02a6003391a6251df1f46c"
    // Shared by projection and the exact native initializer, independent
    // of labels, private identities, permissions and evaluation material.
    private val seed = TEMPLATE.take(12).toLong(16)
    const val FRAMES = 2048
    const val RATE = 16000
    const val GRAPH_BYTES = 255278
    const val WAVE_BYTES = 44 + FRAMES * 4
    private const val PREFIX = 512
    const val STEPS = 16
    const val SLICE = 4
    private const val BRIEF = 96
    private const val SCORE = 128
    private const val FORM = 96
    private const val LABEL = 160

    enum class Role(val title: String, val component: String) {
        STRUCTURE("musical-structure", "sound-structure"),
        FORMATION("arrangement", "long-form-sound"),
        TIMBRE("timbre", "audio-codec"),
        ACOUSTICS("acoustics", "audio-flow"),
        PRODUCTION("production", "audio-continuation"),
        NON_MUSICAL("non-musical-sound", "native-conditioning")
    }

    /** Source SHA and annotation SHA association must come from the same
     * reviewed study. The label is observed score/form, not a guessed tag. */
    data class Guide(val waveSha256: String, val brief: String, val scoreOrForm: String)
    data class Event(val name: String, val onsetFrame: Int, val endFrameExclusive: Int)
    data class Study(val role: Role, val reference: String, val wave: ByteArray,
        val waveSha256: String, val rightsReceiptSha256: String, val guide: Guide? = null, val event: Event? = null)
    data class Pin(val job: String, val binding: String, val hashes: List<String>, val rightsReceipts: List<String>,
                   val maximumStorageBytes: Long = NexusCreatorSpans.LEGACY_BYTES)

    private fun text(value: String, limit: Int): ByteArray {
        require(value.isNotBlank() && value.length <= limit && value.trim() == value && value.none {
            it.isISOControl() || it == '\uFEFF' || Character.getType(it) == Character.FORMAT.toInt() ||
                it == '\u2028' || it == '\u2029'
        }) { "Provide a bounded, single line without controls." }
        return p.utf8(value).also {
            require(it.size <= limit && it.toString(Charsets.UTF_8) == value) { "Use exact UTF-8 within this profile." }
        }
    }

    private fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hex(bytes: ByteArray) = buildString(bytes.size * 2) {
        val digits = "0123456789abcdef"
        for (byte in bytes) {
            append(digits[(byte.toInt() ushr 4) and 15])
            append(digits[byte.toInt() and 15])
        }
    }

    /** Exact canonical RIFF header. No extra data, conversion, resampling,
     * channel synthesis, padding or taking a prefix of a larger recording. */
    private fun pcm(raw: ByteArray): FloatArray {
        require(raw.size == WAVE_BYTES)
        val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(s: String) = s.all { b.get().toInt() == it.code }
        require(tag("RIFF") && b.int == WAVE_BYTES - 8 && tag("WAVEfmt ") && b.int == 16 &&
            b.short.toInt() == 1 && b.short.toInt() == 2 && b.int == RATE && b.int == 4 * RATE &&
            b.short.toInt() == 4 && b.short.toInt() == 16 && tag("data") && b.int == WAVE_BYTES - 44) {
            "Use complete stereo PCM16 WAVE at the exact study clock."
        }
        return FloatArray(2 * FRAMES) { i -> b.getShort(44 + 4 * (i % FRAMES) + 2 * (i / FRAMES)) / 32768f }
    }

    private fun field(shape: List<Int>, values: List<Number>, tokens: Boolean = false): JSONObject {
        require(values.size == shape.fold(1, Int::times) && values.all { it.toFloat().isFinite() })
        return JSONObject().put("shape", JSONArray(shape)).put("dtype", if (tokens) "int32" else "f32le")
            .put("values", JSONArray(values))
    }

    private fun pad(tokens: List<Int>, capacity: Int, fill: Int = 0): List<Int> {
        require(tokens.size <= capacity)
        return tokens + List(capacity - tokens.size) { fill }
    }
    private fun bytes(value: String, limit: Int) = text(value, limit).map { (it.toInt() and 255) + 8 }
    private fun literal(value: String, capacity: Int) = pad(listOf(1) + bytes(value, capacity - 2) + 2, capacity)

    /** Exact 4-node subset of owned.construction.conditioning_tensors.
     * User supplies a reviewed event and its two sample-clock endpoints;
     * no invented edges, numeric feature vectors or generated descriptions. */
    private fun eventFields(fields: JSONObject, event: Event): JSONObject {
        require(event.onsetFrame in 0 until event.endFrameExclusive && event.endFrameExclusive <= FRAMES)
        text(event.name, 72)
        val record = JSONObject().put("endFrameExclusive", event.endFrameExclusive)
            .put("name", event.name).put("onsetFrame", event.onsetFrame)
        val keys = listOf("", "endFrameExclusive", "name", "onsetFrame")
        val labels = mutableListOf<Int>()
        val numeric = mutableListOf<Double>()
        val edges = mutableListOf<Float>()
        for ((i, key) in keys.withIndex()) {
            val kind = when (i) { 0 -> "object"; 2 -> "string"; else -> "integer" }
            val path = if (i == 0) "[]" else "[\"$key\"]"
            // Canonical owned labels are lexical bytes, independent of
            // Android's optional slash and Unicode JSON escape choices.
            val value = if (i == 2) "\"" + event.name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" else "null"
            val label = """{"frame":null,"kind":"$kind","path":$path,"text":$value,"unit":null}"""
            labels.addAll(literal(label, LABEL))
            val n = if (kind == "integer") record.getInt(key) else 0
            val row = DoubleArray(16)
            row[when (i) { 0 -> 0; 2 -> 6; else -> 4 }] = 1.0
            if (n > 0) {
                row[8] = 1.0
                row[9] = StrictMath.log(n.toDouble()) / 745
                row[10] = n / 65535.0
            }
            if (i > 0) {
                row[14] = StrictMath.log1p((i - 1).toDouble()) / 64
                row[15] = StrictMath.log1p(1.0) / 64
            }
            numeric.addAll(row.map { it.toFloat().toDouble() })
            for (j in keys.indices) edges.add(if (i == 0) 0.25f else if (j == 0 || j == i) 0.5f else 0f)
        }
        fields.put("labels", field(listOf(1, 4, LABEL), labels, true))
            .put("fields", field(listOf(1, 4, 16), numeric))
            .put("adjacency", field(listOf(1, 4, 4), edges))
            .put("valid", field(listOf(1, 4), List(4) { 1 }))
        return record
    }

    private fun observe(study: Study, wave: FloatArray, row: JSONObject, encoder: NexusSoundEncoder): JSONObject {
        val role = study.role
        val fields = JSONObject()
        require((role == Role.NON_MUSICAL) == (study.event != null))
        if (role == Role.TIMBRE || role == Role.PRODUCTION) {
            // Serialize exact dyadic PCM as doubles, not shortest f32 decimals.
            fields.put("media", field(listOf(1, 2, FRAMES), wave.map(Float::toDouble)))
            if (role == Role.PRODUCTION) {
                fields.put("prefix", field(listOf(1, 2, PREFIX), List(PREFIX * 2) {
                    wave[it / PREFIX * FRAMES + it % PREFIX].toDouble()
                }))
                fields.put("boundary_delta", field(listOf(1, 2, 3), List(6) {
                    val index = it / 3 * FRAMES + PREFIX - 2 + it % 3
                    wave[index + 1].toDouble() - wave[index]
                }))
            }
        }
        if (role == Role.TIMBRE) {
            require(study.guide == null)
            return fields
        }
        val guide = requireNotNull(study.guide)
        require(guide.waveSha256 == study.waveSha256 && guide.brief != guide.scoreOrForm)
        row.put("brief", guide.brief).put("scoreOrForm", guide.scoreOrForm)
        fields.put("brief_tokens", field(listOf(1, BRIEF), literal(guide.brief, BRIEF), true))
        if (role == Role.STRUCTURE || role == Role.FORMATION) {
            val size = if (role == Role.STRUCTURE) SCORE else FORM
            val output = bytes(guide.scoreOrForm, size - 1)
            fields.put(if (role == Role.STRUCTURE) "tokens" else "form",
                field(listOf(1, size), pad(listOf(1) + output, size), true))
            fields.put("targets", field(listOf(1, size), pad(output + 2, size, -100)))
        } else {
            fields.put("score_tokens", field(listOf(1, SCORE), literal(guide.scoreOrForm, SCORE), true))
            study.event?.let { row.put("nativeConstruction", eventFields(fields, it)) }
            val flow = encoder.project(wave, study.waveSha256)
            val shape = listOf(1, 2, FRAMES / 8)
            fields.put("time", field(listOf(1), listOf(flow.time.toDouble())))
                .put("state", field(shape, flow.state.map(Float::toDouble)))
                .put("target_velocity", field(shape, flow.velocity.map(Float::toDouble)))
        }
        return fields
    }

    private data class Bank(val pin: Pin, val sources: JSONObject, val provenance: JSONObject, val pages: JSONArray)

    private fun open(inputs: List<Study>, boundaries: String, heldOut: Set<String>, approvalScopeSha256: String?,
                     maximumStorageBytes: Long): Bank {
        NexusCreatorSpans.range(maximumStorageBytes)
        text(boundaries, 2048)
        require(inputs.size == Role.entries.size && inputs.map { it.role } == Role.entries)
        require(inputs.map { it.reference }.distinct().size == inputs.size &&
            inputs.map { it.waveSha256 }.distinct().size == inputs.size)
        require(heldOut.size <= 4096 && heldOut.all(p.sha::matches))
        val sources = JSONObject()
        val selection = JSONArray()
        val pages = JSONArray()
        val encoder = NexusSoundEncoder(seed)
        for ((i, study) in inputs.withIndex()) {
            text(study.reference, 4096)
            require(study.wave.size == WAVE_BYTES && study.waveSha256 !in heldOut)
            val raw = study.wave.copyOf()
            require(hash(raw) == study.waveSha256 && p.sha.matches(study.rightsReceiptSha256) &&
                study.rightsReceiptSha256.any { it != '0' }) { "Missing receipt or different source bytes." }
            val row = JSONObject().put("role", study.role.title).put("reference", p.digest(study.reference))
                .put("sha256", study.waveSha256).put("rightsReceiptSha256", study.rightsReceiptSha256)
            val fields = observe(study, pcm(raw), row, encoder)
            val page = JSONObject().put("stage", "stage-$i").put("evidence", JSONArray(listOf(study.waveSha256)))
                .put("fields", fields)
            pages.put(page)
            row.put("sampleSha256", p.digest(page))
            selection.put(row)
            sources.put(study.role.title, hex(raw))
        }
        val provenance = JSONObject().put("protocol", "nexus.sound.local-evidence/1").put("profile", "E05")
            .put("selections", selection).put("template", TEMPLATE).put("seed", seed)
            .put("projection", "initial-audio-codec-detached-flow/1").put("conditioning", "owned-typed-fields/1")
            .put("boundaries", boundaries).put("steps", STEPS).put("checkpoint", SLICE)
            .put("maximumStorageBytes", maximumStorageBytes)
            .put("scope", "unsealed-private-construction-and-study-retention")
        if (approvalScopeSha256 != null) {
            require(p.sha.matches(approvalScopeSha256) && approvalScopeSha256.any { it != '0' })
            provenance.put("approvalScopeSha256", approvalScopeSha256)
        }
        val binding = p.digest(provenance)
        val id = ByteArray(16) { i -> binding.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        id[6] = ((id[6].toInt() and 15) or 64).toByte()
        id[8] = ((id[8].toInt() and 63) or 128).toByte()
        val job = ByteBuffer.wrap(id).run { UUID(long, long).toString() }
        val pin = Pin(job, binding, inputs.map { it.waveSha256 }, inputs.map { it.rightsReceiptSha256 },maximumStorageBytes)
        return Bank(pin, sources, provenance, pages)
    }

    fun inspect(inputs: List<Study>, boundaries: String, heldOut: Set<String>, approvalScopeSha256: String? = null,
                maximumStorageBytes: Long = NexusCreatorSpans.LEGACY_BYTES): Pin =
        open(inputs.toList(), boundaries, heldOut, approvalScopeSha256,maximumStorageBytes).pin

    /** Inspecting bytes alone grants nothing. The caller must enforce live
     * rights, disjoint source/identity/work groups and approval of this exact
     * assignment for private retained construction, not evaluation or release.
     * The in-memory V1 container must pass through NexusCreatorSpans before JNI. */
    fun request(asset: ByteArray, inputs: List<Study>, boundaries: String, heldOut: Set<String>, approved: Pin,
                approvalScopeSha256: String? = null, permits: (Pin) -> Boolean): JSONObject {
        require(permits(approved))
        require(asset.size == GRAPH_BYTES)
        val graph = asset.copyOf()
        require(hash(graph) == TEMPLATE)
        val bank = open(inputs.toList(), boundaries, heldOut, approvalScopeSha256,approved.maximumStorageBytes)
        require(bank.pin == approved && permits(bank.pin)) { "Selection or authorization changed." }
        val template = JSONObject(graph.toString(Charsets.UTF_8))
        val architecture = template.getJSONObject("architecture")
        val stages = template.getJSONArray("stages")
        require(stages.length() == Role.entries.size &&
            Role.entries.all { stages.getJSONObject(it.ordinal).getString("entry") == it.component })
        val evidence = JSONObject().put("studies", bank.sources).put("declaredBoundaries", JSONArray(listOf(boundaries)))
        architecture.getJSONObject("source").put("approvalBinding", bank.pin.binding)
            .put("ownedAssets", JSONObject().put("tokenizer", JSONObject().put("merges", JSONArray()))
                .put("initialSound", evidence).put("soundSupervision", bank.provenance))
        val plan = JSONObject().put("steps", STEPS).put("checkpoint_every", SLICE).put("seed", seed)
            .put("learning_rate", 0.001).put("weight_decay", 0.01).put("gradient_clip", 1)
            .put("maximum_sample_bytes", 1 shl 20).put("device", "cpu").put("stages", stages)
        val authority = JSONObject().put("partition", "construction").put("learningAllowed", true)
            .put("sealedTruth", false).put("originals", JSONArray(bank.pin.hashes))
            .put("maximumStorageBytes",approved.maximumStorageBytes)
        return JSONObject().put("schema", "asterion.initial-native-acquisition/1")
            .put("job", bank.pin.job).put("profile", "E05").put("authority", authority)
            .put("proposal", JSONObject().put("architecture", architecture).put("acquisition", plan))
            .put("samples", bank.pages)
    }
}
