package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/**
 * Bounded, independently authored component studies. These are learned
 * subproblems, never complete E01–E09 architectures or product acceptance.
 * The block follows Files owned/portable.py's typed position, RMS, attention
 * and gated FFN primitives. No supplied graph, weights, grades or local code
 * are loaded. Only signed, source-bound construction samples enter the ABI.
 */
internal class NexusCreatorCurriculum(
    private val job: String, private val profile: String,
    private val approvalBinding: String, private val originals: Int, private val studioAcoustic:JSONObject?=null,
    private val diverseAcoustic:Boolean=false
) {
    companion object {
        const val STEPS = 16
        const val CHECKPOINT = 4
        const val WIDTH = 16
        private const val SEQUENCE_WIDTH = 12
        private const val CONTEXT = 8
        private const val MEMORY = 4
        const val VOCAB = 264 // ByteTokenizer without merge rules: reserved 0..7, then 256 bytes.
    }
    private val p = NexusCorpusProtocol
    private val samples = JSONArray()
    private val roots = linkedSetOf<String>()
    private val temporalWindows = JSONArray()
    private val acoustic = if (profile == "E06") NexusCreatorAcoustics() else null
    private val sound = if (profile == "E05") NexusCreatorSound() else null
    private val declarations = JSONObject()
    private val edges = JSONObject()
    private val nodes = JSONArray()
    private val codec = if (profile in NexusCreatorCodec.supported) NexusCreatorCodec(profile) else null
    private val mesh = profile == "E03"
    private val geometryWindows = JSONArray()
    private val token = mesh || profile == "E07" || profile == "E09"
    private var subject: NexusCreatorSubject? = null
    private val predictionPort: String get() = when {
        subject != null -> "mask_logits"
        token -> "logits"
        else -> "prediction"
    }
    private val spatial = profile in setOf("E01", "E02", "E08")
    private val length = when {
        spatial -> 64
        mesh -> NexusCreatorGeometry.LENGTH
        token -> 24
        else -> 16
    }
    private val inputWidth = when (profile) {
        "E01", "E02", "E06" -> 4
        "E04", "E08" -> 6
        "E05" -> 5
        "E03", "E07", "E09" -> 1
        else -> error("Unknown execution profile")
    }
    private val outputWidth = when (profile) {
        "E01", "E02" -> 3
        "E04" -> 4
        "E05" -> 2
        "E06", "E08" -> 1
        else -> VOCAB
    }
    private val kind = when {
        token -> "cross_entropy"
        profile == "E08" -> "binary_cross_entropy"
        else -> "mse"
    }
    private val task: String get() = when (profile) {
        "E01" -> "drawing.srgb-flow"
        "E02" -> "scene.linear-radiance-flow"
        // Preserve the signed study key so an old normal-only job resumes
        // its original approved graph. New graph scope is in source.geometry.
        "E03" -> "geometry.surface-normal"
        "E04" -> "motion.continuation"
        "E05" -> "audio.stereo-continuation"
        "E06" -> "voice.waveform-continuation"
        "E07" -> "writing.next-literal"
        "E08" -> if (subject != null) "perception.subject-mask" else "perception.spatial-correspondence"
        "E09" -> "creator.structure-continuation"
        else -> error("Unknown execution profile")
    }
    private val inputShape = if (token) listOf(1, length) else listOf(1, length, inputWidth)
    private val targetShape = if (token) inputShape else listOf(1, length, outputWidth)
    private fun tensor(shape: List<Int>) = JSONObject().put("shape", JSONArray(shape)).put("dtype", "f32le")
    private fun tensor(shape: List<Int>, values: List<Number>): JSONObject {
        require(values.size == shape.fold(1, Int::times) && values.all { it.toFloat().isFinite() })
        return tensor(shape).put("values", JSONArray(values))
    }
    private fun parameter(name: String, shape: List<Int>, init: JSONObject): String {
        require(!declarations.has(name))
        declarations.put(name, tensor(shape).put("trainable", true).put("initializer", init))
        edges.put(name, tensor(shape))
        return name
    }
    private fun weights(name: String, size: Int, from: Int): String {
        val scale = sqrt(6.0 / (size + from))
        return parameter(name + ".weight", listOf(size, from),
            JSONObject().put("kind", "uniform").put("low", -scale).put("high", scale))
    }
    private fun node(op: String, inputs: List<String>, width: Int = WIDTH, attrs: JSONObject = JSONObject()): String {
        val id = "value/" + nodes.length().toString().padStart(8, '0')
        nodes.put(JSONObject().put("op", op).put("id", id).put("inputs", JSONArray(inputs))
            .put("shape", JSONArray(listOf(1, length, width))).put("attrs", attrs))
        return id
    }
    private fun linear(x: String, path: String, from: Int = WIDTH, to: Int = WIDTH) =
        node("linear", listOf(x, weights(path, to, from)), to)
    private fun norm(x: String, path: String): String {
        val scale = parameter(path + ".weight", listOf(WIDTH), JSONObject().put("kind", "constant").put("value", 1))
        return node("rms_norm", listOf(x, scale), attrs = JSONObject().put("epsilon", 1e-6))
    }
    /**
     * Exact Files NativeSequence path, including native memory attention.
     * E07 is its ordinary sequence entry. E09 adds the extra heads only
     * for separately consented operator studies; E03 appends only measured
     * geometry heads. Storage slots preserve the matching Files lowering
     * names and remain independent for each owner.
     */
    private fun sequenceSpec(): JSONObject = JSONObject().put("profile", profile)
        .put("width", SEQUENCE_WIDTH).put("depth", 1).put("heads", 2).put("latent_channels", 32)
        .put("codec_widths", JSONArray(listOf(128, 256, 512))).put("context_width", CONTEXT)
        .put("vocabulary", VOCAB).put("window", 256).put("memory_slots", 32).put("input_channels", 4)
        .put("sample_rate", 48000).put("region_classes", 256).put("instances", 128)
        .put("landmarks", 64).put("source_audio_channels", 2).put("version", 1)

    private fun sequence(waveform: JSONObject? = null): JSONObject {
        val root = "parameter/" + when {
            waveform != null -> "structure."
            profile == "E09" || mesh -> "program."
            else -> ""
        }
        val block = root + "blocks.0."
        val width = if (waveform != null) WIDTH else SEQUENCE_WIDTH
        val length = if (waveform != null) NexusCreatorSound.LENGTH else this.length
        fun build(op: String, args: List<String>, rows: Int = length, columns: Int = width,
                  attrs: JSONObject = JSONObject()): String {
            val name = "value/" + nodes.length().toString().padStart(8, '0')
            nodes.put(JSONObject().put("id", name).put("op", op).put("inputs", JSONArray(args))
                .put("shape", JSONArray(listOf(1, rows, columns))).put("attrs", attrs))
            return name
        }
        fun normAt(x: String, name: String): String {
            val scale = parameter(name + ".weight", listOf(width), JSONObject().put("kind","constant").put("value",1))
            return build("rms_norm", listOf(x, scale), attrs = JSONObject().put("epsilon", 1e-6))
        }
        fun projection(x: String, name: String, from: Int = width, to: Int = width, rows: Int = length) =
            build("linear", listOf(x, weights(name, to, from)), rows, to)
        fun attention(query: String, context: String, name: String, causal: Boolean): String {
            val rows = if (causal) length else MEMORY
            val channels = if (causal) width else CONTEXT
            val q = projection(query, name + ".q")
            val k = projection(context, name + ".k", channels, rows = rows)
            val v = projection(context, name + ".v", channels, rows = rows)
            val value = build("attention", listOf(q,k,v), attrs = JSONObject().put("heads",2).put("causal",causal))
            return projection(value, name + ".out")
        }
        val embedding = build("embedding", listOf("tokens", weights(root + "tokens", VOCAB, width)))
        val positions = build("position_grid", emptyList(), attrs = JSONObject().put("shape",
            JSONArray(listOf(1,length,width))).put("spatial", JSONArray(listOf(length))))
        var x = build("add", listOf(embedding, positions))
        val h = normAt(x, block + "norms.0")
        x = build("add", listOf(x, attention(h, h, block + "self_attention", true)))
        val q = normAt(x, block + "norms.1")
        x = build("add", listOf(x, attention(q, "native", block + "native_attention", false)))
        val next = normAt(x, block + "norms.2")
        val hidden = ((width * 8 / 3 + 63) / 64) * 64
        val up = projection(next, block + "ff.up", to = hidden)
        val gate = build("silu", listOf(projection(next, block + "ff.gate", to = hidden)), columns = hidden)
        val product = build("mul", listOf(up, gate), columns = hidden)
        x = build("add", listOf(x, projection(product, block + "ff.down", hidden)))
        val state = normAt(x, root + "norm")
        val logits = projection(state, root + "logits", to = VOCAB)
        val conversion = JSONObject().put("to", "f32").put("purpose", "lossless-integer-index").put("rounding", "exact")
            .put("from", JSONArray(listOf("int8","uint8","int16","uint16","int32","uint32","int64","uint64",
                "|i1","|u1","<i2",">i2","<u2",">u2","<i4",">i4","<u4",">u4","<i8",">i8","<u8",">u8")))
        val tokens = tensor(listOf(1, length)).put("conversion", conversion)
        val memory = tensor(listOf(1, MEMORY, CONTEXT))
        if (waveform != null) {
            // SoundModel.sound.context uses the same causal structure state.
            // Supervise its actual learned projection, not the mask/concat
            // plumbing used later when a qualified flow is present.
            require(profile == "E05")
            val weight = weights("parameter/score_context", CONTEXT, width)
            val bias = parameter("parameter/score_context.bias", listOf(CONTEXT),
                JSONObject().put("kind", "constant").put("value", 0))
            val response = build("linear", listOf(state, weight, bias), columns = CONTEXT)
            waveform.getJSONObject("inputs").put("tokens", tokens).put("native", memory)
            waveform.getJSONObject("outputs").put("scoreLogits", logits).put("scoreResponse", response)
            return waveform
        }
        return JSONObject().put("version", 1).put("origin", "asterion-developed")
            .put("inputs", JSONObject().put("tokens", tokens).put("native", memory))
            .put("parameters", edges).put("nodes", nodes).put("outputs", JSONObject().put("logits", logits))
            .put("numerical_policy", "ordered-cpu-f64-accumulation-f32-storage/v1")
            .put("entry", if (mesh) "geometry" else "sequence").put("owned_architecture", p.digest(sequenceSpec()))
    }

    private fun program(): JSONObject {
        if (token) return sequence()
        val stem = linear("x", "observation", inputWidth)
        val grid = node("position_grid", emptyList(), attrs = JSONObject()
            .put("shape", JSONArray(listOf(1, length, WIDTH)))
            .put("spatial", JSONArray(if (spatial) listOf(8, 8) else listOf(length))))
        val positioned = node("add", listOf(stem, grid))
        val h = norm(positioned, "norms.0")
        val qkv = listOf("q", "k", "v").map { linear(h, "self_attention." + it) }
        val attention = node("attention", qkv, attrs = JSONObject().put("heads", 2)
            .put("causal", !spatial))
        val residual = node("add", listOf(positioned, linear(attention, "self_attention.out")))
        val context = norm(residual, "norms.1")
        val up = linear(context, "ff.up", to = 32)
        val gate = node("silu", listOf(linear(context, "ff.gate", to = 32)), 32)
        val down = linear(node("mul", listOf(up, gate), 32), "ff.down", 32)
        val hidden = norm(node("add", listOf(residual, down)), "norm")
        val prediction = linear(hidden, "output", to = outputWidth)
        return JSONObject().put("version", 1).put("origin", "asterion-developed")
            .put("inputs", JSONObject().put("x", tensor(inputShape))).put("parameters", edges)
            .put("nodes", nodes).put("outputs", JSONObject().put("prediction", prediction))
    }
    private fun contract(role: String) = JSONObject().put("semantic_id", task + "." + role)
        .put("native_type", "tensor").put("schema_revision", "1")
    private fun architecture(): JSONObject {
        studioAcoustic?.let {
            require(profile=="E06")
            // Exact signed native graph admission distinguishes integer from
            // floating-point literal kinds (e.g. spectral scale 1000.0).
            // JSONObject.toString() normalizes integral doubles and would
            // corrupt the authored graph before the first optimizer step.
            return JSONObject(NexusSymbolicRequest.value(it.getJSONObject("architecture")).toString(Charsets.UTF_8)).also{arch->
                val source=arch.getJSONObject("source").put("approvalBinding",approvalBinding)
                checkNotNull(acoustic).bindStudio(samples,source,it)
            }
        }
        val boundary = JSONObject().put("owner_revision", "self").put("numeric_policy", "strict-reference-v1")
            .put("effects", JSONArray()).put("inputs", if (token)
                JSONObject().put("tokens", contract("literal-tokens")).put("native", contract("preceding-bytes"))
                else JSONObject().put("x", contract("source")))
            .put("outputs", JSONObject().put(predictionPort, contract("prediction")))
        val graph = if (subject == null) program() else NexusCreatorPerception.graph(declarations,nodes)
        val source = JSONObject().put("author", "asterion-developed").put("task", task)
            .put("approvalBinding", approvalBinding).put("purpose", "private-component-study")
            .put("preparation", "nexus-direct-originals/1")
        subject?.let {
            it.describe(source,samples)
            boundary.put("inputs",JSONObject().put("image",contract("image")).put("native",contract("image-context")))
            boundary.put("outputs",JSONObject().put("mask_logits",contract("subject-mask")))
        }
        val codecObservation=acoustic?.observedCodecExtent()
        codec?.let { coder ->
            codecObservation?.let{frames->coder.configureObservedVoiceExtent(frames);source.put("codecObservationFrames",frames)}
            coder.append(graph, declarations)
            source.put("ownedArchitecture", coder.architecture()).put("mediaRoot", coder.member)
                .put("codecEntries",JSONArray(listOf("codec.encode", "codec.decode")))
            boundary.getJSONObject("inputs").put("media", contract("original-media"))
            coder.responses.forEach { boundary.getJSONObject("outputs").put(it, contract(it)) }
        }
        sound?.let {
            it.bind(source, samples)
            sequence(graph)
            boundary.getJSONObject("inputs").put("tokens", contract("score-control-prefix"))
                .put("native", contract("prior-stereo-windows"))
            boundary.getJSONObject("outputs").put("scoreLogits", contract("next-gain-literal"))
                .put("scoreResponse", contract("next-stereo-window"))
        }
        acoustic?.let {
            it.append(graph, declarations, samples, source)
            boundary.getJSONObject("inputs").put("acousticMedia", contract("prior-mono-pcm"))
            boundary.getJSONObject("outputs").put("acousticContext", contract("acoustic-context"))
        }
        if (profile == "E04") {
            require(temporalWindows.length() == samples.length() && (0 until samples.length()).all { i ->
                temporalWindows.getJSONObject(i).getString("sourceSha256") ==
                    samples.getJSONObject(i).getJSONArray("evidence").getString(0)
            })
            source.put("temporalWindows", temporalWindows).put("temporalSampling", "sRGB-box-NCTHW/1")
        }
        if (mesh) {
            require(geometryWindows.length() == samples.length() && (0 until samples.length()).all { i ->
                geometryWindows.getJSONObject(i).getString("sourceSha256") ==
                    samples.getJSONObject(i).getJSONArray("evidence").getString(0)
            })
            NexusCreatorGeometry.append(graph, declarations, SEQUENCE_WIDTH)
            source.put("ownedArchitecture", sequenceSpec()).put("sequenceRoot", "program")
                .put("geometry", "measured-obj-program/1").put("geometryWindows", geometryWindows)
                .put("contextEncoding", "ordered-face-pair-bounds-area-perimeter/1")
            val inputs = boundary.getJSONObject("inputs")
            inputs.put("tokens", contract("preceding-events")).put("native", contract("mesh-context"))
            NexusCreatorGeometry.inputs.forEach { inputs.put(it, contract(it)) }
            NexusCreatorGeometry.outputs.forEach { boundary.getJSONObject("outputs").put(it, contract(it)) }
        } else if (token) source.put("ownedArchitecture", sequenceSpec())
            .put("sequenceRoot", if (profile == "E09") "program" else "")
            .put("contextEncoding", "preceding-literal-bytes-msb-bipolar/1")
        val limits = JSONObject().put("maximum_nodes", 64).put("maximum_parameters", 64)
            .put("maximum_tensor_elements", 16384).put("maximum_total_elements",if(codecObservation==null)65536 else 524288)
        return JSONObject().put("version", 1).put("kind", "native-graph").put("profile", profile)
            .put("source", source).put("limits", limits).put("parameters", declarations)
            .put("programs", JSONObject().put(task, graph)).put("boundaries", JSONObject().put(task, boundary))
    }
    private fun acquisition(): JSONObject {
        studioAcoustic?.let {
            return JSONObject().put("seed",approvalBinding.take(12).toLong(16)).put("steps",STEPS)
                .put("learning_rate",.001).put("weight_decay",.001).put("gradient_clip",1.0)
                .put("checkpoint_every",CHECKPOINT).put("device","cpu").put("maximum_sample_bytes",524288)
                .put("stages",it.getJSONArray("stages"))
        }
        val objective = JSONObject().put("kind", kind).put("output", predictionPort).put("target", "target").put("weight", 1)
        if (token) objective.put("class_axis", 2).put("ignore_index", -100)
        val stage = JSONObject().put("entry", task).put("corpus", "local").put("weight", 1)
            .put("inputs", if (token) JSONObject().put("tokens","input").put("native","native") else JSONObject().put("x", "input"))
            .put("objectives", JSONArray().put(objective))
        if (subject != null) stage.put("inputs",JSONObject().put("image","input").put("native","native"))
        if (mesh) {
            NexusCreatorGeometry.inputs.forEach { stage.getJSONObject("inputs").put(it, it) }
            NexusCreatorGeometry.objectives(stage.getJSONArray("objectives"))
        }
        codec?.let {
            stage.getJSONObject("inputs").put("media", "media")
            it.objectives(stage.getJSONArray("objectives"))
        }
        sound?.objectives(stage)
        if (acoustic != null) {
            stage.getJSONObject("inputs").put("acousticMedia", "acousticMedia")
            stage.getJSONArray("objectives").put(JSONObject().put("output", "acousticContext")
                .put("target", "laterAcoustics").put("kind", "mse").put("weight", 1))
        }
        return JSONObject().put("seed", approvalBinding.take(12).toLong(16)).put("steps", STEPS)
            .put("learning_rate", .001).put("weight_decay", .001).put("gradient_clip", 1.0)
            .put("checkpoint_every", CHECKPOINT).put("device", "cpu").put("maximum_sample_bytes",if(acoustic?.observedCodecExtent()==null)262144 else 524288)
            .put("stages", JSONArray().put(stage))
    }

    /** The archive is an explicit opt-in to a different study. Existing
     * plain-image studies keep their original task, source and graph. */
    fun perception(sha: String, data: ByteArray, count: Int,
                   image: (ByteArray) -> NexusCreatorExamples.Pixels,
                   frame: (ByteArray,Int,Int) -> IntArray, check: () -> Unit,
                   emit: (List<Number>,List<Number>) -> Unit) {
        require(profile == "E08")
        if (data.size >= 4 && data[0] == 80.toByte() && data[1] == 75.toByte() &&
            data[2] == 3.toByte() && data[3] == 4.toByte()) {
            val pairs = subject ?: NexusCreatorSubject().also { subject = it }
            pairs.add(data,sha,count,samples.length(),frame,check,emit)
        } else {
            require(subject == null)
            NexusCreatorExamples.image(image(data),profile,sha,count,emit)
        }
    }

    fun geometry(sha: String, data: ByteArray, count: Int, check: () -> Unit,
                 emit: (List<Number>, List<Number>) -> Unit) {
        require(mesh)
        NexusCreatorExamples.geometry(data, count, check) { coordinates, corners, window ->
            require(sha == window.getString("sourceSha256") && geometryWindows.length() == samples.length())
            geometryWindows.put(window)
            emit(coordinates, corners)
        }
    }

    /** Couple each codec window to its exact construction example and
     * independent evidence digest. A different frame clock needs a new job. */
    fun motion(sha: String, data: ByteArray, count: Int, decode: (ByteArray, Int, Int) -> IntArray,
               check: () -> Unit, progress: (String) -> Unit, emit: (List<Number>, List<Number>) -> Unit) {
        require(profile == "E04")
        NexusCreatorExamples.motion(data, count, decode, check, progress) { x, y, window ->
            require(sha == window.getString("sourceSha256") && temporalWindows.length() == samples.length())
            require(temporalWindows.length() == 0 ||
                temporalWindows.getJSONObject(0).getInt("fps") == window.getInt("fps")) {
                "One temporal codec cannot silently change its frame clock"
            }
            temporalWindows.put(window)
            emit(x, y)
        }
    }

    fun sound(sha: String, data: ByteArray, count: Int, check: () -> Unit,
              emit: (List<Number>, List<Number>) -> Unit) =
        checkNotNull(sound).capture(sha, data, count, check, emit)

    fun voice(sha: String, data: ByteArray, count: Int, check: () -> Unit,
              emit: (List<Number>, List<Number>) -> Unit) =
        checkNotNull(acoustic).capture(data, sha, count, check, emit)

    internal fun requiredAcousticFrames():Long{
        require(profile=="E06")
        return if(studioAcoustic!=null)NexusVoiceLibraryFoundation.STUDIO_FRAMES else NexusVoiceLibraryFoundation.COMPACT_FRAMES
    }

    fun voiceObserved(sha:String,frames:Long,projection:JSONObject,count:Int,check:()->Unit,read:(Long)->Float,
                      emit:(List<Number>,List<Number>)->Unit)=
        checkNotNull(acoustic).captureObserved(sha,frames,projection,count,check,read,emit,diverseAcoustic)

    /** Every selected original contributes at least one independently bound
     * sample. Do not silently drop unsupported inputs or invent negatives. */
    fun add(sha: String, prepare: (count: Int, emit: (List<Number>, List<Number>) -> Unit) -> Unit) {
        require(originals in 1..16 && roots.size < originals && p.sha.matches(sha) && sha !in roots)
        val count = STEPS / originals + if (roots.size < STEPS % originals) 1 else 0
        val before = samples.length()
        prepare(count) { x, y ->
            require(samples.length() - before < count)
            val fields = JSONObject()
            if (!mesh && subject == null) fields.put("target", tensor(targetShape, y))
            if (subject != null) {
                val model = NexusCreatorPerception
                val countImage = model.imageShape.fold(1, Int::times)
                fields.put("input", tensor(model.imageShape, x.take(countImage)))
                    .put("native", tensor(model.contextShape, x.drop(countImage)))
                    .put("target", tensor(model.targetShape, y))
            } else if (mesh) {
                NexusCreatorGeometry.bind(fields, x, y, geometryWindows.getJSONObject(samples.length()))
            } else if (token) {
                require(x.size == length + MEMORY && (x + y).all {
                    it.toInt() in 8 until VOCAB && it.toInt().toDouble() == it.toDouble()
                })
                val context = x.take(MEMORY).flatMap { item ->
                    val byte = item.toInt() - 8
                    List(CONTEXT) { j -> if ((byte shr (7 - j)) and 1 == 1) 1 else -1 }
                }
                fields.put("input", tensor(inputShape, x.drop(MEMORY).map { it.toInt() }).put("dtype", "int32"))
                    .put("native", tensor(listOf(1, MEMORY, CONTEXT), context))
            } else if (codec != null) {
                val n = inputShape.fold(1, Int::times)
                fields.put("input", tensor(inputShape, x.take(n)))
                codec.bind(fields, x.drop(n), x)
            } else fields.put("input", tensor(inputShape, x))
            samples.put(JSONObject().put("stage", "stage-0").put("evidence", JSONArray().put(sha)).put("fields", fields))
        }
        require(samples.length() - before == count)
        roots += sha
    }

    fun request(): JSONObject {
        require(p.uuid.matches(job) && p.sha.matches(approvalBinding) && roots.size == originals &&
            samples.length() == STEPS && nodes.length() == 0)
        val authority = JSONObject().put("partition", "construction").put("learningAllowed", true)
            .put("sealedTruth", false).put("originals", JSONArray(roots.toList()))
        return JSONObject().put("schema", "asterion.initial-native-acquisition/1").put("job", job)
            .put("profile", profile).put("authority", authority).put("samples", samples)
            .put("proposal", JSONObject().put("architecture", architecture()).put("acquisition", acquisition()))
    }

    /** Shared owned program for the separately admitted E09 creator heads.
     * No sample, initialized parameter or external plan is supplied here. */
    internal fun creatorProgram(): JSONObject {
        require(profile == "E09" && originals == 1 && nodes.length() == 0 && samples.length() == 0)
        return JSONObject().put("architecture",architecture()).put("acquisition",acquisition())
    }
}
