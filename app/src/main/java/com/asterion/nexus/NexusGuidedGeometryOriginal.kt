package com.asterion.nexus

import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Ordinary self-contained GLB → exact bounded digital construction window.
 * This is a declared derivative of an actual selected model, not recovered
 * anatomy, physical depth or independent reference evidence. The source
 * vertex ordinals, rest joints, camera and every derived hash are retained in
 * the lesson receipt. No model or target geometry is synthesized here. */
internal object NexusGuidedGeometryOriginal {
    private val s = NexusSpatialIntake
    private const val SIDE = NexusSpatialIntake.SIZE
    // Same exact-acquisition cap as NexusCreatorEvidence; no partial sample
    // can masquerade as a complete GLB.
    const val MAX_BYTES = 4 shl 20
    data class Window(val inputs: Map<String, ByteArray>, val provenance: JSONObject,
                      val jointNames: List<String>, val preview: IntArray)

    private class Glb(raw: ByteArray, val check: () -> Unit) {
        private val document = NexusGltfAdmission.inspect(raw)
        val root: JSONObject = document.json()
        private val binary = ByteBuffer.wrap(raw, document.offset(), document.length()).slice().order(ByteOrder.LITTLE_ENDIAN)
        val nodes = root.getJSONArray("nodes")
        private val parents = IntArray(nodes.length()) { -1 }
        private val world = arrayOfNulls<DoubleArray>(nodes.length())
        private val visiting = mutableSetOf<Int>()
        init {
            require(raw.size <= MAX_BYTES && nodes.length() in 1..4096)
            require((root.optJSONArray("extensionsRequired")?.length() ?: 0) == 0) {
                "Use a self-contained uncompressed GLB for this learning route."
            }
            for (i in 0 until nodes.length()) {
                check()
                val children = nodes.getJSONObject(i).optJSONArray("children") ?: continue
                for (j in 0 until children.length()) {
                    val child = children.getInt(j)
                    require(child in parents.indices && parents[child] == -1) { "The source rig has ambiguous parents." }
                    parents[child] = i
                }
            }
        }
        private fun identity() = DoubleArray(16) { if (it % 5 == 0) 1.0 else 0.0 }
        private fun vector(node: JSONObject, field: String, default: DoubleArray): DoubleArray {
            val array = node.optJSONArray(field) ?: return default
            require(array.length() == default.size)
            return DoubleArray(array.length()) { array.getDouble(it).also { x -> require(x.isFinite()) } }
        }
        fun transform(id: Int): DoubleArray {
            require(id in parents.indices)
            world[id]?.let { return it }
            require(visiting.add(id) && visiting.size <= 64) { "The source rig hierarchy is cyclic or too deep." }
            check()
            val node = nodes.getJSONObject(id)
            val local = if (node.has("matrix")) {
                require(!node.has("translation") && !node.has("rotation") && !node.has("scale"))
                vector(node, "matrix", identity()).also { require(it[3] == 0.0 && it[7] == 0.0 && it[11] == 0.0 && it[15] == 1.0) }
            } else {
                val t = vector(node, "translation", doubleArrayOf(0.0, 0.0, 0.0))
                val q = vector(node, "rotation", doubleArrayOf(0.0, 0.0, 0.0, 1.0))
                val scale = vector(node, "scale", doubleArrayOf(1.0, 1.0, 1.0))
                require(abs(q.sumOf { it * it } - 1.0) <= .00001 && scale.all { it > 0.0 })
                val (x, y, z, w) = q.toList()
                identity().apply {
                    this[0] = (1 - 2 * y * y - 2 * z * z) * scale[0]
                    this[1] = (2 * x * y + 2 * z * w) * scale[0]
                    this[2] = (2 * x * z - 2 * y * w) * scale[0]
                    this[4] = (2 * x * y - 2 * z * w) * scale[1]
                    this[5] = (1 - 2 * x * x - 2 * z * z) * scale[1]
                    this[6] = (2 * y * z + 2 * x * w) * scale[1]
                    this[8] = (2 * x * z + 2 * y * w) * scale[2]
                    this[9] = (2 * y * z - 2 * x * w) * scale[2]
                    this[10] = (1 - 2 * x * x - 2 * y * y) * scale[2]
                    this[12] = t[0]; this[13] = t[1]; this[14] = t[2]
                }
            }
            val full = if (parents[id] < 0) local else {
                val parent = transform(parents[id])
                DoubleArray(16) { index ->
                    val row = index % 4; val column = index / 4
                    (0..3).sumOf { parent[it * 4 + row] * local[column * 4 + it] }
                }
            }
            require(full.all { it.isFinite() && abs(it) < 1e15 })
            visiting.remove(id); world[id] = full
            return full
        }
        fun parent(id: Int) = parents[id]
        fun accessor(id: Int, expected: String, width: Int, maximum: Int): List<DoubleArray> {
            check()
            val accessor = root.getJSONArray("accessors").getJSONObject(id)
            require(accessor.getString("type") == expected && !accessor.has("sparse") && accessor.has("bufferView")) {
                "This learning route needs ordinary stored model attributes; sparse attributes are preserved but unsupported here."
            }
            val count = accessor.getInt("count")
            require(count in 1..maximum)
            val view = root.getJSONArray("bufferViews").getJSONObject(accessor.getInt("bufferView"))
            require(!view.has("extensions")) { "Compressed model attributes need a different supported import route." }
            val component = accessor.getInt("componentType")
            val bytes = when (component) { 5121 -> 1; 5123 -> 2; 5125, 5126 -> 4; else -> error("Unsupported model component format.") }
            val normalized = accessor.optBoolean("normalized", false)
            val start = view.optLong("byteOffset", 0) + accessor.optLong("byteOffset", 0)
            val stride = view.optInt("byteStride", width * bytes)
            require(stride >= width * bytes && start >= 0 && start + (count - 1L) * stride + width * bytes <= binary.limit())
            return List(count) { i ->
                if (i % 1024 == 0) check()
                DoubleArray(width) { axis ->
                    val at = (start + i.toLong() * stride + axis * bytes).toInt()
                    when (component) {
                        5121 -> (binary.get(at).toInt() and 255).toDouble() / if (normalized) 255.0 else 1.0
                        5123 -> (binary.getShort(at).toInt() and 65535).toDouble() / if (normalized) 65535.0 else 1.0
                        5125 -> (binary.getInt(at).toLong() and 0xffffffffL).toDouble()
                        else -> binary.getFloat(at).toDouble()
                    }.also { require(it.isFinite()) }
                }
            }
        }
        fun image(index: Int): ByteArray {
            val image = root.getJSONArray("images").getJSONObject(index)
            require(!image.has("uri") && image.getString("mimeType") in setOf("image/png", "image/jpeg"))
            val view = root.getJSONArray("bufferViews").getJSONObject(image.getInt("bufferView"))
            val start = view.optInt("byteOffset", 0)
            val size = view.getInt("byteLength")
            require(start >= 0 && size in 1..MAX_BYTES && start.toLong() + size <= binary.limit())
            return ByteArray(size).also { bytes -> binary.duplicate().apply { position(start) }.get(bytes) }
        }
    }

    private fun png(pixels: IntArray): ByteArray {
        require(pixels.size == SIDE * SIDE)
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.writeLong(0x89504e470d0a1a0aUL.toLong())
        fun chunk(name: String, body: ByteArray) {
            val tag = name.toByteArray(Charsets.US_ASCII)
            data.writeInt(body.size); data.write(tag); data.write(body)
            data.writeInt(CRC32().also { it.update(tag); it.update(body) }.value.toInt())
        }
        chunk("IHDR", ByteBuffer.allocate(13).putInt(SIDE).putInt(SIDE).putInt(0x08060000).put(0).array())
        chunk("sRGB", byteArrayOf(0))
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { stream ->
            for (y in 0 until SIDE) {
                stream.write(0)
                for (x in 0 until SIDE) {
                    val pixel = pixels[y * SIDE + x]
                    stream.write(pixel ushr 16 and 255); stream.write(pixel ushr 8 and 255)
                    stream.write(pixel and 255); stream.write(pixel ushr 24 and 255)
                }
            }
        }
        chunk("IDAT", compressed.toByteArray()); chunk("IEND", byteArrayOf())
        return out.toByteArray()
    }

    fun read(raw: ByteArray, check: () -> Unit): Window {
        require(raw.size in 28..MAX_BYTES)
        val model = Glb(raw, check)
        val root = model.root
        val meshes = root.getJSONArray("meshes")
        require(meshes.length() == 1) { "Choose a GLB with one mesh for this bounded learning route." }
        val instances = (0 until model.nodes.length()).filter { model.nodes.getJSONObject(it).has("mesh") }
        require(instances.size == 1 && model.nodes.getJSONObject(instances.single()).getInt("mesh") == 0) {
            "This route needs one unambiguous mesh instance."
        }
        val instance = model.nodes.getJSONObject(instances.single())
        val transform = model.transform(instances.single())
        require(transform.indices.all { abs(transform[it] - if (it % 5 == 0) 1.0 else 0.0) < 1e-8 }) {
            "Apply the mesh object's transform in the model before this bounded learning import; the original is unchanged."
        }
        require(instance.has("skin")) { "The selected model has no actual skin. Nexus will not invent its joints or weights." }
        val skin = root.getJSONArray("skins").getJSONObject(instance.getInt("skin"))
        val palette = skin.getJSONArray("joints")
        require(palette.length() == 4) { "This learning window currently supports an actual four-joint skin." }
        val paletteIds = List(4) { palette.getInt(it) }
        require(paletteIds.distinct().size == 4)
        val jointParents = paletteIds.map { node ->
            var parent = model.parent(node)
            var extent = 0
            while (parent >= 0 && parent !in paletteIds) { require(extent++ < 64); parent = model.parent(parent) }
            parent
        }
        require(jointParents.count { it < 0 } == 1) { "The supplied skin must have one actual root." }
        val ordered = mutableListOf<Int>()
        repeat(4) {
            val next = paletteIds.singleOrNull { id -> id !in ordered &&
                (jointParents[paletteIds.indexOf(id)] < 0 || jointParents[paletteIds.indexOf(id)] in ordered) }
                ?: paletteIds.firstOrNull { id -> id !in ordered &&
                    (jointParents[paletteIds.indexOf(id)] < 0 || jointParents[paletteIds.indexOf(id)] in ordered) }
                ?: error("The supplied skin hierarchy cannot be ordered.")
            ordered.add(next)
        }
        val primitives = meshes.getJSONObject(0).getJSONArray("primitives")
        require(primitives.length() == 1) { "Choose a single-primitive GLB for this learning window." }
        val primitive = primitives.getJSONObject(0)
        require(primitive.optInt("mode", 4) == 4 && primitive.has("indices") && !primitive.has("targets") && !primitive.has("extensions")) {
            "This learning route supports indexed triangles without morph or compression extensions."
        }
        val attributes = primitive.getJSONObject("attributes")
        require(listOf("POSITION", "NORMAL", "TEXCOORD_0", "JOINTS_0", "WEIGHTS_0").all(attributes::has) &&
            !attributes.has("JOINTS_1") && !attributes.has("WEIGHTS_1")) {
            "The source needs its actual normals, UVs and one four-lane joint/weight set. Missing data is not guessed."
        }
        val vertices = model.accessor(attributes.getInt("POSITION"), "VEC3", 3, 65536)
        val normals = model.accessor(attributes.getInt("NORMAL"), "VEC3", 3, 65536)
        val uv = model.accessor(attributes.getInt("TEXCOORD_0"), "VEC2", 2, 65536)
        val joints = model.accessor(attributes.getInt("JOINTS_0"), "VEC4", 4, 65536)
        val weights = model.accessor(attributes.getInt("WEIGHTS_0"), "VEC4", 4, 65536)
        require(vertices.size >= 8 && listOf(normals.size, uv.size, joints.size, weights.size).all { it == vertices.size })
        val indices = model.accessor(primitive.getInt("indices"), "SCALAR", 1, 196608).map {
            require(it[0] == floor(it[0]) && it[0] >= 0 && it[0] < vertices.size); it[0].toInt()
        }
        require(indices.size % 3 == 0)
        val selected = indices.asSequence().distinct().take(8).toList()
        require(selected.size == 8) { "The source needs at least eight actual referenced vertices." }
        val faces = indices.chunked(3).filter { row -> row.all { it in selected } }.take(96)
        require(faces.isNotEmpty() && faces.all { it.distinct().size == 3 })
        val skinWeights = selected.map { id ->
            val row = DoubleArray(4)
            for (lane in 0..3) {
                val joint = joints[id][lane]
                val weight = weights[id][lane]
                require(joint == floor(joint) && joint in 0.0..3.0 && weight in 0.0..1.0)
                row[ordered.indexOf(paletteIds[joint.toInt()])] += weight
            }
            require(abs(row.sum() - 1.0) < .00001) { "The actual source weights must sum to one; Nexus will not repair them silently." }
            row
        }
        fun finite(a: DoubleArray) = JSONArray(a.map { it.toFloat().toDouble().also { n -> require(n.isFinite()) } })
        val transforms = ordered.map(model::transform)
        val inverse = if (skin.has("inverseBindMatrices"))
            model.accessor(skin.getInt("inverseBindMatrices"), "MAT4", 16, 4).also { require(it.size == 4) }
        else List(4) { DoubleArray(16) { i -> if (i % 5 == 0) 1.0 else 0.0 } }
        // A rest view may use the source's positions only when the actual
        // skin rest palette leaves them in that frame. Do not silently drop
        // nontrivial bind deformation or manufacture a different rig.
        for (i in paletteIds.indices) {
            val world = model.transform(paletteIds[i])
            val bind = inverse[i]
            for (column in 0..3) for (row in 0..3) {
                val value = (0..3).sumOf { world[it * 4 + row] * bind[column * 4 + it] }
                require(abs(value - if (row == column) 1.0 else 0.0) <= 1e-4) {
                    "This model's rest skin deforms its bind surface. That deformation is preserved but unsupported by this learning importer."
                }
            }
        }
        val material = root.optJSONArray("materials")?.let { list ->
            if (primitive.has("material")) list.getJSONObject(primitive.getInt("material")) else JSONObject()
        } ?: JSONObject()
        require(material.optString("alphaMode", "OPAQUE") == "OPAQUE" && !material.has("extensions")) {
            "This digital-depth route currently supports opaque standard materials."
        }
        val pbr = material.optJSONObject("pbrMetallicRoughness") ?: JSONObject()
        fun numericArray(row: JSONObject, name: String, defaults: List<Double>): List<Double> {
            val array = row.optJSONArray(name) ?: return defaults
            require(array.length() == defaults.size)
            return List(defaults.size) { array.getDouble(it).also { n -> require(n.isFinite() && n in 0.0..1.0) } }
        }
        val tint = numericArray(pbr, "baseColorFactor", listOf(1.0, 1.0, 1.0, 1.0))
        val emissive = numericArray(material, "emissiveFactor", listOf(0.0, 0.0, 0.0))
        val materialFeatures = tint + listOf(pbr.optDouble("metallicFactor", 1.0), pbr.optDouble("roughnessFactor", 1.0)) +
            emissive + listOf(material.optDouble("alphaCutoff", .5), if (material.optBoolean("doubleSided")) 1.0 else 0.0, 1.0)
        require(materialFeatures.all { it.isFinite() && it in 0.0..1.0 })
        val texture = IntArray(SIDE * SIDE) { -1 }
        pbr.optJSONObject("baseColorTexture")?.let { binding ->
            require(binding.optInt("texCoord", 0) == 0 && !binding.has("extensions"))
            val tex = root.getJSONArray("textures").getJSONObject(binding.getInt("index"))
            tex.optInt("sampler", -1).takeIf { it >= 0 }?.let { id ->
                val sampler = root.getJSONArray("samplers").getJSONObject(id)
                require(sampler.optInt("wrapS", 10497) == 10497 && sampler.optInt("wrapT", 10497) == 10497)
            }
            val source = model.image(tex.getInt("source"))
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(source, 0, source.size, options)
            require(options.outWidth in 1..2048 && options.outHeight in 1..2048 &&
                options.outWidth.toLong() * options.outHeight <= 2L * 1024 * 1024) { "The embedded texture exceeds this lesson's decoding allowance." }
            options.inJustDecodeBounds = false; options.inScaled = false; options.inPremultiplied = false
            val bitmap = checkNotNull(BitmapFactory.decodeByteArray(source, 0, source.size, options))
            try {
                for (y in 0 until SIDE) { check(); for (x in 0 until SIDE)
                    texture[y * SIDE + x] = bitmap.getPixel((x * bitmap.width / SIDE).coerceAtMost(bitmap.width - 1),
                        (y * bitmap.height / SIDE).coerceAtMost(bitmap.height - 1)) or (0xff shl 24)
                }
            } finally { bitmap.recycle() }
        }
        val mesh = JSONObject().put("surface", JSONObject()
            .put("coordinates", JSONArray(selected.map { finite(vertices[it]) }))
            .put("normals", JSONArray(selected.map { finite(normals[it]) }))
            .put("uv", JSONArray(selected.map { finite(uv[it]) }))
            .put("material", JSONArray().put(JSONArray(materialFeatures.map { it.toFloat().toDouble() })))
            .put("skin_weights", JSONArray(skinWeights.map(::finite)))
            .put("joint", JSONArray(transforms.map { m -> finite(doubleArrayOf(m[12], m[13], m[14],
                m[0], m[1], m[2], m[4], m[5], m[6], m[8], m[9], m[10], m[3], m[7], m[11], m[15])) })))
            .put("triangles", JSONArray(faces.map { row -> JSONArray(row.map(selected::indexOf)) }))
            .put("parents", JSONArray(ordered.map { id -> jointParents[paletteIds.indexOf(id)].let {
                if (it < 0) JSONObject.NULL else ordered.indexOf(it)
            } }))
        val points = selected.map { vertices[it] }
        val lo = DoubleArray(3) { axis -> points.minOf { it[axis] } }
        val hi = DoubleArray(3) { axis -> points.maxOf { it[axis] } }
        val span = (0..2).maxOf { hi[it] - lo[it] }
        require(span.isFinite() && span > 1e-8)
        val cx = (lo[0] + hi[0]) / 2; val cy = (lo[1] + hi[1]) / 2
        val eye = hi[2] + span * 2
        val focal = 20.0
        val depths = DoubleArray(SIDE * SIDE) { Double.POSITIVE_INFINITY }
        val reference = IntArray(SIDE * SIDE)
        val projection = listOf(listOf(focal, 0.0, -7.5, 7.5 * eye - focal * cx),
            listOf(0.0, -focal, -7.5, 7.5 * eye + focal * cy), listOf(0.0, 0.0, -1.0, eye))
        fun sample(u: Double, v: Double): Int {
            val x = floor((u - floor(u)) * SIDE).toInt().coerceIn(0, SIDE - 1)
            val y = floor((v - floor(v)) * SIDE).toInt().coerceIn(0, SIDE - 1)
            val pixel = texture[y * SIDE + x]
            fun channel(shift: Int, factor: Double): Int {
                val encoded = (pixel ushr shift and 255) / 255.0
                val linear = if (encoded <= .04045) encoded / 12.92 else ((encoded + .055) / 1.055).pow(2.4)
                val tinted = linear * factor
                val srgb = if (tinted <= .0031308) 12.92 * tinted else 1.055 * tinted.pow(1.0 / 2.4) - .055
                return kotlin.math.round(srgb * 255).toInt().coerceIn(0, 255)
            }
            return (0xff shl 24) or (channel(16, tint[0]) shl 16) or (channel(8, tint[1]) shl 8) or channel(0, tint[2])
        }
        for (face in faces) {
            check()
            val vertices3 = face.map { vertices[it] }
            val z = vertices3.map { eye - it[2] }
            val x = vertices3.indices.map { focal * (vertices3[it][0] - cx) / z[it] + 7.5 }
            val y = vertices3.indices.map { 7.5 - focal * (vertices3[it][1] - cy) / z[it] }
            val den = (y[1] - y[2]) * (x[0] - x[2]) + (x[2] - x[1]) * (y[0] - y[2])
            if (abs(den) < 1e-12) continue
            // glTF front winding is CCW before the top-left image Y flip.
            // Do not turn a single-sided surface into a two-sided source.
            if (!material.optBoolean("doubleSided", false) && den > 0) continue
            for (py in 0 until SIDE) for (px in 0 until SIDE) {
                val a = ((y[1] - y[2]) * (px - x[2]) + (x[2] - x[1]) * (py - y[2])) / den
                val b = ((y[2] - y[0]) * (px - x[2]) + (x[0] - x[2]) * (py - y[2])) / den
                val c = 1 - a - b
                if (min(a, min(b, c)) < -1e-9) continue
                val reciprocal = a / z[0] + b / z[1] + c / z[2]
                val depth = 1 / reciprocal
                val at = py * SIDE + px
                if (depth >= depths[at]) continue
                depths[at] = depth
                val u = (a * uv[face[0]][0] / z[0] + b * uv[face[1]][0] / z[1] + c * uv[face[2]][0] / z[2]) / reciprocal
                val v = (a * uv[face[0]][1] / z[0] + b * uv[face[1]][1] / z[1] + c * uv[face[2]][1] / z[2]) / reciprocal
                reference[at] = sample(u, v)
            }
        }
        require(depths.count(Double::isFinite) >= 3) { "This source window has no usable front-facing depth at the current lesson size." }
        val sha = s.hash(raw)
        val projectionIdentity = "digital-glb-rest-window:$sha"
        val depth = JSONObject().put("schema", "asterion.depth-observations/1").put("depthConvention", "projective-denominator")
            .put("imageOrigin", "top-left-pixel-centers").put("lengthUnit", "m").put("frame", "glb-model-space")
            .put("measurementState", "owned-inferred").put("sourceGroup", projectionIdentity)
            .put("projection", JSONArray(projection.map { JSONArray(it) })).put("width", SIDE).put("height", SIDE)
            .put("depth", JSONArray(depths.map { if (it.isFinite()) it else JSONObject.NULL }))
            .put("valid", JSONArray(depths.map(Double::isFinite)))
            .put("confidence", JSONArray(depths.map { if (it.isFinite()) 1.0 else 0.0 }))
            .put("sigma", JSONArray(depths.map { if (it.isFinite()) max(span * 1e-5, Math.ulp(it) * 32) else JSONObject.NULL }))
            .put("freeDepth", JSONArray(List(SIDE * SIDE) { JSONObject.NULL }))
            .put("calibration", JSONObject().put("schema", "nexus.digital-glb-rest-render/1")
                .put("sourceSha256", sha).put("sourceVertices", JSONArray(selected)).put("frontRestView", true)
                .put("physicalMeasurement", false).put("roundoffBound", "max(window span × 1e-5, 32 depth ulps)"))
            .put("independentPartition", JSONObject().put("schema", "asterion.depth-independent-partition/1")
                .put("role", "fit").put("sourceWork", projectionIdentity).put("captureLineage", JSONArray().put(sha)))
        val inputs = linkedMapOf("mesh" to NexusGuidedSpatialTeaching.bytes(mesh), "reference" to png(reference),
            "depth" to NexusGuidedSpatialTeaching.bytes(depth), "texture" to png(texture))
        val names = ordered.mapIndexed { i, node ->
            model.nodes.getJSONObject(node).optString("name").trim()
                .takeIf { it.isNotBlank() && NexusCorpusProtocol.utf8(it).size <= s.LABEL } ?: "joint ${i + 1}"
        }.let { if (it.distinct().size == 4) it else List(4) { i -> "joint ${i + 1}" } }
        val provenance = JSONObject().put("schema", "nexus.digital-glb-learning-window/1").put("sourceSha256", sha)
            .put("sourceBytes", raw.size).put("mesh", 0).put("primitive", 0).put("sourceVertices", JSONArray(selected))
            .put("sourceJointNodes", JSONArray(ordered)).put("restPoseOnly", true)
            .put("rendering", "unlit opaque front view; exact selected triangles; nearest 16 by 16 base-color texture projection")
            .put("independentEvidence", false).put("physicalDepth", false)
            .put("derived", JSONObject().apply { inputs.forEach { (role, bytes) -> put(role, s.hash(bytes)) } })
        check()
        return Window(inputs, provenance, names, reference)
    }
}
