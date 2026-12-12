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
    private val approvalBinding: String, private val originals: Int
) {
    companion object {
        const val STEPS = 16
        const val CHECKPOINT = 4
        const val WIDTH = 16
        const val VOCAB = 264 // ByteTokenizer without merge rules: reserved 0..7, then 256 bytes.
    }
    private val p = NexusCorpusProtocol
    private val samples = JSONArray()
    private val roots = linkedSetOf<String>()
    private val declarations = JSONObject()
    private val edges = JSONObject()
    private val nodes = JSONArray()
    private val token = profile == "E07" || profile == "E09"
    private val spatial = profile in setOf("E01", "E02", "E08")
    private val length = when {
        spatial -> 64
        token -> 24
        else -> 16
    }
    private val inputWidth = when (profile) {
        "E01", "E02", "E06" -> 4
        "E03" -> 9
        "E04", "E08" -> 6
        "E05" -> 5
        "E07", "E09" -> 1
        else -> error("Unknown execution profile")
    }
    private val outputWidth = when (profile) {
        "E01", "E02", "E03" -> 3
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
    private val task = when (profile) {
        "E01" -> "drawing.srgb-flow"
        "E02" -> "scene.linear-radiance-flow"
        "E03" -> "geometry.surface-normal"
        "E04" -> "motion.continuation"
        "E05" -> "audio.stereo-continuation"
        "E06" -> "voice.waveform-continuation"
        "E07" -> "writing.next-literal"
        "E08" -> "perception.spatial-correspondence"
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
    private fun program(): JSONObject {
        val stem = if (token) node("embedding", listOf("x", weights("tokens", VOCAB, WIDTH)))
            else linear("x", "observation", inputWidth)
        val grid = node("position_grid", emptyList(), attrs = JSONObject()
            .put("shape", JSONArray(listOf(1, length, WIDTH)))
            .put("spatial", JSONArray(if (spatial) listOf(8, 8) else listOf(length))))
        val positioned = node("add", listOf(stem, grid))
        val h = norm(positioned, "norms.0")
        val qkv = listOf("q", "k", "v").map { linear(h, "self_attention." + it) }
        val attention = node("attention", qkv, attrs = JSONObject().put("heads", 2)
            .put("causal", !spatial && profile != "E03"))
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
        val boundary = JSONObject().put("owner_revision", "self").put("numeric_policy", "strict-reference-v1")
            .put("effects", JSONArray()).put("inputs", JSONObject().put("x", contract("source")))
            .put("outputs", JSONObject().put("prediction", contract("prediction")))
        val graph = program()
        val source = JSONObject().put("author", "asterion-developed").put("task", task)
            .put("approvalBinding", approvalBinding).put("purpose", "private-component-study")
            .put("preparation", "nexus-direct-originals/1")
        val limits = JSONObject().put("maximum_nodes", 64).put("maximum_parameters", 64)
            .put("maximum_tensor_elements", 16384).put("maximum_total_elements", 65536)
        return JSONObject().put("version", 1).put("kind", "native-graph").put("profile", profile)
            .put("source", source).put("limits", limits).put("parameters", declarations)
            .put("programs", JSONObject().put(task, graph)).put("boundaries", JSONObject().put(task, boundary))
    }
    private fun acquisition(): JSONObject {
        val objective = JSONObject().put("kind", kind).put("output", "prediction").put("target", "target").put("weight", 1)
        if (token) objective.put("class_axis", 2).put("ignore_index", -100)
        val stage = JSONObject().put("entry", task).put("corpus", "local").put("weight", 1)
            .put("inputs", JSONObject().put("x", "input")).put("objectives", JSONArray().put(objective))
        return JSONObject().put("seed", approvalBinding.take(12).toLong(16)).put("steps", STEPS)
            .put("learning_rate", .001).put("weight_decay", .001).put("gradient_clip", 1.0)
            .put("checkpoint_every", CHECKPOINT).put("device", "cpu").put("maximum_sample_bytes", 262144)
            .put("stages", JSONArray().put(stage))
    }

    /** Every selected original contributes at least one independently bound
     * sample. Do not silently drop unsupported inputs or invent negatives. */
    fun add(sha: String, prepare: (count: Int, emit: (List<Number>, List<Number>) -> Unit) -> Unit) {
        require(originals in 1..16 && roots.size < originals && p.sha.matches(sha) && sha !in roots)
        val count = STEPS / originals + if (roots.size < STEPS % originals) 1 else 0
        val before = samples.length()
        prepare(count) { x, y ->
            require(samples.length() - before < count)
            val fields = JSONObject().put("input", tensor(inputShape, x)).put("target", tensor(targetShape, y))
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
}
