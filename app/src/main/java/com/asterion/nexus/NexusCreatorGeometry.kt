package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/**
 * Supervised part of Files GeometryModel: program events, positions, unit
 * normals and three independent face pointers. Never infer material, rig,
 * UV or joint labels from bare OBJ geometry. This is not a mesh export.
 */
internal object NexusCreatorGeometry {
    const val FACES = 8
    private const val VERTICES = FACES * 3
    const val LENGTH = VERTICES + FACES + 3 // PART ... CLOSE END, after the start marker
    private const val IGNORE = -100
    private val pointShape = listOf(1, LENGTH, 3)
    private val vertexShape = listOf(1, VERTICES, 3)
    private val maskShape = listOf(1, 1, 1, VERTICES)
    val inputs = listOf("vertices", "pointerMask")
    val outputs = listOf("coordinates", "normals", "vertex_pointer")

    private fun tensor(shape: List<Int>) = JSONObject().put("shape", JSONArray(shape)).put("dtype", "f32le")
    private fun values(shape: List<Int>, values: List<Number>, indices: Boolean = false): JSONObject {
        require(values.size == shape.fold(1, Int::times) && values.all { it.toFloat().isFinite() })
        return tensor(shape).put("values", JSONArray(values)).apply { if (indices) put("dtype", "int32") }
    }

    /** Face order, winding and shared indices are taken from the original,
     * not guessed by welding equal vertex positions. The sequence never
     * asks GeometryModel to construct one face twice. Repeated OBJ records
     * remain explicitly mapped to their first event in the signed window. */
    fun bind(fields: JSONObject, coordinates: List<Number>, indices: List<Number>, window: JSONObject) {
        val n = coordinates.size / 3
        require(n in 3..VERTICES && n * 3 == coordinates.size && indices.size == FACES * 3)
        require(window.getJSONArray("sourceVertices").length() == n)
        val xyz = coordinates.map { it.toDouble() }
        val vertices = xyz.chunked(3)
        val faces = mutableListOf<List<Int>>()
        val references = JSONArray()
        val normals = Array(n) { DoubleArray(3) }
        val context = mutableListOf<Double>()
        fun length(v: DoubleArray) = sqrt(v.sumOf { it * it })
        fun delta(i: Int, j: Int) = DoubleArray(3) { vertices[i][it] - vertices[j][it] }
        for (pair in indices.chunked(6)) {
            val corners = pair.map { it.toInt().also { i -> require(i in 0 until n) } }
            var area = 0.0
            var perimeter = 0.0
            for (triangle in corners.chunked(3)) {
                val (a, b, c) = triangle
                val u = delta(b, a)
                val v = delta(c, a)
                val cross = DoubleArray(3) { axis ->
                    val j = (axis + 1) % 3
                    val k = (axis + 2) % 3
                    u[j] * v[k] - u[k] * v[j]
                }
                val magnitude = length(cross)
                require(magnitude > 1e-12 * length(u) * length(v)) { "Degenerate OBJ triangle" }
                area += magnitude / 2
                perimeter += length(u) + length(v) + length(delta(c, b))
                val previous = faces.indexOfFirst { it.containsAll(triangle) }
                if (previous >= 0) {
                    val face = faces[previous]
                    require(face[(face.indexOf(a) + 1) % 3] == b) { "Conflicting OBJ face winding" }
                    references.put(previous)
                } else {
                    references.put(faces.size)
                    faces += triangle
                    // Twice the area times the face normal. Only direct
                    // observations in this window contribute to a vertex.
                    for (i in triangle) for (j in 0..2) normals[i][j] += cross[j]
                }
            }
            // Four coarse context rows; no target events or pointer labels
            // are embedded into the autoregressive token input.
            for (axis in 0..2) context.add(corners.minOf { vertices[it][axis] })
            for (axis in 0..2) context.add(corners.maxOf { vertices[it][axis] })
            context.add(area)
            context.add(perimeter)
        }
        window.put("faceEvents", references)

        // Files owned/geometry.py: START=1 END=2 PART=8 VERTEX=9 FACE=10 CLOSE=14.
        val targets = MutableList(LENGTH) { IGNORE }
        val positions = MutableList(3 * LENGTH) { 0.0 }
        val positionValid = MutableList(3 * LENGTH) { 0 }
        val orientations = MutableList(3 * LENGTH) { 0.0 }
        val normalValid = MutableList(3 * LENGTH) { 0 }
        val pointers = MutableList(3 * LENGTH) { IGNORE }
        targets[0] = 8
        for (i in vertices.indices) {
            val row = i + 1
            targets[row] = 9
            val magnitude = length(normals[i])
            for (axis in 0..2) {
                val j = row * 3 + axis
                positions[j] = vertices[i][axis]
                positionValid[j] = 1
                if (magnitude > 0) {
                    orientations[j] = normals[i][axis] / magnitude
                    normalValid[j] = 1
                }
            }
        }
        require(normalValid.any { it == 1 })
        for ((i, face) in faces.withIndex()) {
            val row = 1 + n + i
            targets[row] = 10
            for (c in 0..2) pointers[row * 3 + c] = face[c]
        }
        targets[1 + n + faces.size] = 14
        targets[2 + n + faces.size] = 2
        val tokens = List(LENGTH) { if (it == 0) 1 else targets[it-1].coerceAtLeast(0) }
        fields.put("input", values(listOf(1, LENGTH), tokens, true))
            .put("target", values(listOf(1, LENGTH), targets, true))
            .put("native", values(listOf(1, 4, 8), context))
            .put("vertices", values(vertexShape, xyz + List(3 * (VERTICES - n)) { 0.0 }))
            .put("pointerMask", values(maskShape, List(VERTICES) { if (it < n) 0 else -1_000_000_000 }))
            .put("coordinates", values(pointShape, positions))
            .put("coordinates_valid", values(pointShape, positionValid))
            .put("normals", values(pointShape, orientations))
            .put("normals_valid", values(pointShape, normalValid))
            .put("vertex_target", values(pointShape, pointers, true))
    }

    /** Same parameter names, dimensions and edges as owned/portable.py's
     * geometry entry, restricted to measured heads. The final addition
     * masks right-hand padding; it never scores a nonexistent vertex. */
    fun append(graph: JSONObject, declarations: JSONObject, width: Int) {
        val nodes = graph.getJSONArray("nodes")
        val params = graph.getJSONObject("parameters")
        val ports = graph.getJSONObject("outputs")
        val last = nodes.getJSONObject(nodes.length() - 1)
        require(last.getString("id") == ports.getString("logits") &&
            last.getJSONArray("inputs").getString(1) == "parameter/program.logits.weight")
        val state = last.getJSONArray("inputs").getString(0)
        graph.getJSONObject("inputs").put("vertices", tensor(vertexShape)).put("pointerMask", tensor(maskShape))
        fun param(slot: String, shape: List<Int>, init: JSONObject): String {
            val id = "parameter/" + slot
            require(!declarations.has(id) && !params.has(id))
            declarations.put(id, tensor(shape).put("trainable", true).put("initializer", init))
            params.put(id, tensor(shape))
            return id
        }
        fun node(op: String, inputs: List<String>, shape: List<Int>, attrs: JSONObject = JSONObject()): String {
            val id = "geometry/" + nodes.length().toString().padStart(8, '0')
            nodes.put(JSONObject().put("id", id).put("op", op).put("inputs", JSONArray(inputs))
                .put("shape", JSONArray(shape)).put("attrs", attrs))
            return id
        }
        fun linear(input: String, slot: String, from: Int, to: Int, rows: Int, bias: Boolean = true): String {
            val scale = sqrt(6.0 / (from + to))
            val args = mutableListOf(input, param("$slot.weight", listOf(to, from),
                JSONObject().put("kind", "uniform").put("low", -scale).put("high", scale)))
            if (bias) args.add(param("$slot.bias", listOf(to), JSONObject().put("kind","constant").put("value",0)))
            return node("linear", args, listOf(1, rows, to))
        }
        fun reshape(input: String, shape: List<Int>) =
            node("reshape", listOf(input), shape, JSONObject().put("shape", JSONArray(shape)))
        ports.put("coordinates", linear(state, "coordinates", width, 3, LENGTH))
        val normals = linear(state, "normals", width, 3, LENGTH)
        ports.put("normals", node("unit_norm", listOf(normals), pointShape, JSONObject().put("epsilon", 1e-12)))
        val projected = linear("vertices", "vertex_encoding.0", 3, width, VERTICES)
        val encoded = linear(node("silu", listOf(projected), listOf(1, VERTICES, width)),
            "vertex_encoding.2", width, width, VERTICES)
        val q = linear(state, "pointer_query", width, 3 * width, LENGTH, false)
        val queries = reshape(q, listOf(1, LENGTH * 3, width))
        val keys = node("transpose", listOf(encoded), listOf(1, width, VERTICES),
            JSONObject().put("permutation", JSONArray(listOf(0, 2, 1))))
        val shape = listOf(1, LENGTH * 3, VERTICES)
        val scores = node("batch_matmul", listOf(queries, keys), shape)
        val scaled = node("div", listOf(scores), shape, JSONObject().put("scalar", sqrt(width.toDouble())))
        val output = listOf(1, LENGTH, 3, VERTICES)
        ports.put("vertex_pointer", node("add", listOf(reshape(scaled, output), "pointerMask"), output))
    }

    fun objectives(rows: JSONArray) {
        for (port in listOf("coordinates", "normals")) rows.put(JSONObject().put("output", port)
            .put("kind", "mse").put("target", port).put("weight", 1).put("validity", port + "_valid"))
        rows.put(JSONObject().put("output", "vertex_pointer").put("kind", "cross_entropy")
            .put("class_axis", 3).put("ignore_index", IGNORE).put("weight", 1).put("target","vertex_target"))
    }
}
