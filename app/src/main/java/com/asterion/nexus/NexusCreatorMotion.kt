package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.math.*

/**
 * Local K06 authoring from calibrated digital observations. Neither a checker
 * nor precomputed joint tracks are inputs. Only public rig, camera, clocks
 * and frame pixels participate in solving motion. This intermediate is
 * editable and evaluable, not an accepted or signed Knowledge revision.
 */
internal object NexusCreatorMotion {
    private val p = NexusCorpusProtocol
    const val MAX_ARCHIVE = 16 * 1024 * 1024
    private const val MAX_FRAMES = 720
    private const val MAX_EXPANDED = 32 * 1024 * 1024
    private val png = Regex("frames/frame_[0-9]{4}\\.png")
    private val manifest = Regex("([a-f0-9]{64})  ([^\\s]+)")
    private val rgb = Regex("#[a-fA-F0-9]{6}")

    private fun digest(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** No extraction to disk and no execution of code/preview files. */
    private fun unpack(bytes: ByteArray, check: () -> Unit): Map<String, ByteArray> {
        require(bytes.size in 1..MAX_ARCHIVE) { "Motion archive exceeds 16 MiB" }
        val payload = HashMap<String, ByteArray>()
        val digests = HashMap<String, String>()
        var remaining = MAX_EXPANDED
        ZipInputStream(bytes.inputStream()).use { zip ->
            val block = ByteArray(16384)
            while (true) {
                check()
                val entry = zip.nextEntry ?: break
                val name = entry.name
                require(name.length in 1..160 && name !in digests && digests.size < 1024 &&
                    !name.contains('\\') && name.split('/').none { it.isBlank() || it == "." || it == ".." }) {
                    "Duplicate or unsafe entry in motion archive"
                }
                val save = png.matches(name) || name in setOf("MANIFEST.sha256", "camera.json", "rig_rest.json", "frame_times.csv")
                val limit = when {
                    !save -> MAX_EXPANDED
                    png.matches(name) -> 4 * 1024 * 1024
                    name.endsWith(".json") -> 64 * 1024
                    else -> 256 * 1024
                }
                val data = if (save) ByteArrayOutputStream() else null
                val hash = MessageDigest.getInstance("SHA-256")
                var size = 0
                while (true) {
                    check()
                    val n = zip.read(block)
                    if (n == -1) break
                    require(n in 1..min(remaining, limit - size)) { "Motion archive expanded beyond its bounded extent" }
                    size += n
                    remaining -= n
                    hash.update(block, 0, n)
                    data?.write(block, 0, n)
                }
                zip.closeEntry()
                digests[name] = p.hex(hash.digest())
                if (data != null) payload[name] = data.toByteArray()
            }
        }
        val lines = payload.remove("MANIFEST.sha256")?.toString(Charsets.UTF_8)
            ?: error("Choose a motion archive with the public frame manifest, rig and calibration")
        digests.remove("MANIFEST.sha256")
        for (line in lines.trimEnd().lineSequence()) {
            val (expected, path) = manifest.matchEntire(line)?.destructured ?: error("Invalid motion manifest")
            require(digests.remove(path) == expected) { "Motion archive contents do not match their manifest" }
        }
        require(digests.isEmpty()) { "Unbound motion archive contents" }
        return payload
    }

    private data class Point(val x: Double, val y: Double) {
        operator fun minus(b: Point) = Point(x - b.x, y - b.y)
        operator fun plus(b: Point) = Point(x + b.x, y + b.y)
        val length get() = hypot(x, y)
        val angle get() = atan2(y, x)
    }

    private class Camera(c: JSONObject) {
        val width = p.integer(c, "width_px", 32, 4096).toInt()
        val height = p.integer(c, "height_px", 32, 4096).toInt()
        private val m = c.getJSONArray("projection_world_to_image")
        private val a = m.getJSONArray(0)
        private val b = m.getJSONArray(1)
        private val xx = a.getDouble(0)
        private val xy = a.getDouble(1)
        private val yx = b.getDouble(0)
        private val yy = b.getDouble(1)
        private val dx = a.getDouble(3)
        private val dy = b.getDouble(3)
        private val det = xx * yy - xy * yx
        val pixel = max(hypot(xx, xy), hypot(yx, yy)) / abs(det)
        init {
            require(width * height <= 2_097_152 && c.getString("model") == "orthographic" &&
                c.getString("lens_distortion") == "none" && !c.getBoolean("rolling_shutter") &&
                m.length() == 2 && a.length() == 4 && b.length() == 4 &&
                a.getDouble(2) == 0.0 && b.getDouble(2) == 0.0 &&
                listOf(dx, dy, xx, xy, yx, yy, det, pixel).all { it.isFinite() } && abs(det) > 1e-8) {
                "This motion pass needs a calibrated orthographic XY camera"
            }
        }
        fun world(u: Double, v: Double) = Point(((u - dx) * yy - (v - dy) * xy) / det,
            ((v - dy) * xx - (u - dx) * yx) / det)
    }

    private class Marker(val color: Int) {
        var count = 0
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = 0
        var bottom = 0
        fun add(x: Int, y: Int) {
            count++
            left = min(left, x); right = max(right, x)
            top = min(top, y); bottom = max(bottom, y)
        }
        fun center(image: IntArray, camera: Camera): Point {
            require(count >= 16 && right - left <= 64 && bottom - top <= 64 &&
                left >= 3 && top >= 3 && right + 3 < camera.width && bottom + 3 < camera.height) {
                "A motion marker is clipped, missing or ambiguous"
            }
            // Infer the most frequent adjacent ring; only colors on its
            // linear segment to the disk core contribute subpixel coverage.
            val ring = HashMap<Int, Int>()
            for (y in top - 3..bottom + 3) for (x in left - 3..right + 3) {
                val value = image[y * camera.width + x] and 0xffffff
                if (value != color) ring[value] = (ring[value] ?: 0) + 1
            }
            val base = ring.entries.maxByOrNull { it.value }?.key ?: error("Marker has no visible edge")
            val r = base shr 16; val g = (base shr 8) and 255; val b = base and 255
            val dr = (color shr 16) - r; val dg = ((color shr 8) and 255) - g; val db = (color and 255) - b
            val norm = (dr * dr + dg * dg + db * db).toDouble()
            require(norm > 1.0)
            var weight = 0.0; var u = 0.0; var v = 0.0
            for (y in top - 3..bottom + 3) for (x in left - 3..right + 3) {
                val value = image[y * camera.width + x]
                val rr = ((value shr 16) and 255) - r
                val gg = ((value shr 8) and 255) - g
                val bb = (value and 255) - b
                val w = ((rr * dr + gg * dg + bb * db) / norm).coerceIn(0.0, 1.0)
                val er = rr - w * dr; val eg = gg - w * dg; val eb = bb - w * db
                if (er * er + eg * eg + eb * eb > 3.1) continue
                weight += w; u += (x + .5) * w; v += (y + .5) * w
            }
            require(weight >= count * .99 && weight <= count * 1.8 &&
                weight > .45 * (right - left + 1) * (bottom - top + 1)) { "Motion marker has no unique center" }
            return camera.world(u / weight, v / weight)
        }
    }

    private class Rig(val source: JSONObject) {
        val fps = p.integer(source, "fps", 1, 240).toInt()
        val count = p.integer(source, "frame_count", 4, MAX_FRAMES.toLong()).toInt()
        val first = source.getJSONArray("link_lengths_m").getDouble(0)
        val second = source.getJSONArray("link_lengths_m").getDouble(1)
        val colors = listOf("root", "elbow", "tip").map {
            val s = source.getJSONObject("landmark_materials_srgb").getString(it)
            require(rgb.matches(s))
            s.drop(1).toInt(16)
        }
        init {
            val joints = source.getJSONArray("joints")
            val names = listOf("Root", "Shoulder", "Elbow", "Tip")
            require(source.getString("units") == "m" && colors.distinct().size == 3 &&
                abs(source.getDouble("duration_s") * fps - count) < 1e-8 &&
                joints.length() == 4 && first in .0001..1000.0 && second in .0001..1000.0) {
                "Motion rig scale, clock or markers are inconsistent"
            }
            fun JSONArray.matches(vararg values: Double) =
                length() == values.size && values.indices.all { getDouble(it) == values[it] }
            for (i in names.indices) {
                val j = joints.getJSONObject(i)
                val length = when (i) { 2 -> first; 3 -> second; else -> 0.0 }
                require(j.getString("name") == names[i] &&
                    (if (i == 0) j.isNull("parent") && j.getBoolean("fixed") else j.getString("parent") == names[i - 1]) &&
                    j.getJSONArray("rest_translation_m").matches(length, 0.0, 0.0) &&
                    j.getJSONArray("rest_rotation_xyzw").matches(0.0, 0.0, 0.0, 1.0) &&
                    (i !in 1..2 || (j.getString("type") == "revolute" && j.getJSONArray("axis_local").matches(0.0, 0.0, 1.0)))) {
                    "Choose a planar, fixed-root two-link rig with local Z hinges"
                }
            }
        }
    }

    private fun unwrap(a: Double, prior: Double) = prior + atan2(sin(a - prior), cos(a - prior))
    private fun polar(length: Double, angle: Double) = Point(length * cos(angle), length * sin(angle))

    /** Joint-space fit minimizes both visible endpoint errors simultaneously. */
    private fun solve(elbow: Point, tip: Point, rig: Rig): DoubleArray {
        var a = elbow.angle
        var b = (tip - elbow).angle
        repeat(5) {
            val u = polar(rig.first, a); val v = polar(rig.second, b)
            val e = elbow - u; val t = tip - (u + v)
            val aa = 2 * rig.first * rig.first; val bb = rig.second * rig.second
            val ab = u.x * v.x + u.y * v.y; val d = aa * bb - ab * ab
            val x = u.x * (e.y + t.y) - u.y * (e.x + t.x)
            val y = v.x * t.y - v.y * t.x
            a += (x * bb - y * ab) / d; b += (y * aa - x * ab) / d
        }
        return doubleArrayOf(a, unwrap(b - a, 0.0))
    }

    /** Evaluable periodic Catmull-Rom controls; no frame lookup or rendered output replay. */
    fun evaluate(curve: JSONObject, seconds: Double): DoubleArray {
        val keys = curve.getJSONArray("controlsRadians")
        val n = keys.length()
        val t = seconds * curve.getInt("fps")
        require(n in 4..MAX_FRAMES && t.isFinite())
        val at = ((t % n) + n) % n
        val i = floor(at).toInt() % n; val f = at - floor(at)
        return DoubleArray(2) { channel ->
            fun value(delta: Int) = keys.getJSONArray((i + delta + n) % n).getDouble(channel)
            val b = value(0); val a = unwrap(value(-1), b); val c = unwrap(value(1), b)
            val d = unwrap(value(2), c)
            b + .5 * f * (c - a + f * (2 * a - 5 * b + 4 * c - d + f * (3 * (b - c) + d - a)))
        }
    }

    fun author(bytes: ByteArray, decode: (ByteArray, Int, Int) -> IntArray,
               check: () -> Unit, progress: (String) -> Unit,
               observe: ((index: Int, frames: Int, width: Int, height: Int, pixels: IntArray) -> Unit)? = null): JSONObject {
        val contents = unpack(bytes, check)
        val camera = Camera(JSONObject(contents.getValue("camera.json").toString(Charsets.UTF_8)))
        val rig = Rig(JSONObject(contents.getValue("rig_rest.json").toString(Charsets.UTF_8)))
        require(camera.pixel * 8 < min(rig.first, rig.second) &&
            rig.count.toLong() * camera.width * camera.height <= 400_000_000L) { "Motion sampling extent or scale unsupported" }
        val lines = contents.getValue("frame_times.csv").toString(Charsets.UTF_8).trimEnd().lines()
        require(lines.first() == "frame_index,file,time_numerator,time_denominator,time_s,png_sha256" &&
            lines.size == rig.count + 1 && contents.keys.count { png.matches(it) } == rig.count) { "Incomplete motion clock" }
        val keys = JSONArray()
        var worst = 0.0
        val observed = ArrayList<Pair<Point, Point>>(rig.count)
        for (index in 0 until rig.count) {
            check()
            if (index % 12 == 0) progress("Reconstructing motion " + (index + 1) + "/" + rig.count)
            val row = lines[index + 1].split(',')
            require(row.size == 6 && row[0].toInt() == index && row[1] == "frames/frame_" + index.toString().padStart(4, '0') + ".png" &&
                row[2].toInt() == index && row[3].toInt() == rig.fps &&
                abs(row[4].toDouble() - index.toDouble() / rig.fps) <= 1e-9) { "Unexpected motion time or frame order" }
            val raw = contents.getValue(row[1])
            require(digest(raw) == row[5] && raw.size > 33 &&
                raw.take(8) == listOf(-119,80,78,71,13,10,26,10).map { it.toByte() } &&
                raw[24].toInt() == 8 && raw[25].toInt() == 2) { "Expected bound lossless RGB frame" }
            val pixels = decode(raw, camera.width, camera.height)
            require(pixels.size == camera.width * camera.height)
            val markers = rig.colors.map { Marker(it) }
            val c0 = rig.colors[0]; val c1 = rig.colors[1]; val c2 = rig.colors[2]
            for (y in 0 until camera.height) {
                if (y % 64 == 0) check()
                for (x in 0 until camera.width) when (pixels[y * camera.width + x] and 0xffffff) {
                    c0 -> markers[0].add(x, y)
                    c1 -> markers[1].add(x, y)
                    c2 -> markers[2].add(x, y)
                }
            }
            val (root, elbow, tip) = markers.map { it.center(pixels, camera) }
            require(root.length < .5 * camera.pixel && abs(elbow.length - rig.first) < camera.pixel &&
                abs((tip - elbow).length - rig.second) < camera.pixel) { "Motion observations disagree with camera or rig" }
            val controls = solve(elbow, tip, rig)
            if (index > 0) for (j in 0..1) controls[j] = unwrap(controls[j], keys.getJSONArray(index - 1).getDouble(j))
            keys.put(JSONArray(controls.toList()))
            observed.add(elbow to tip)
            // E04 may measure the same authenticated pixels here. The K06
            // author and its independent verification remain unchanged.
            observe?.invoke(index, rig.count, camera.width, camera.height, pixels)
        }
        val curve = JSONObject().put("protocol", "nexus.creator.motion-controls/1")
            .put("basis", "periodic-catmull-rom").put("fps", rig.fps).put("controlsRadians", keys)
            .put("rig", rig.source).put("sourceSha256", digest(bytes))
            .put("cameraSha256", digest(contents.getValue("camera.json"))).put("clockSha256", digest(contents.getValue("frame_times.csv")))
        for ((i, pair) in observed.withIndex()) {
            val (a, b) = evaluate(curve, i.toDouble() / rig.fps)
            val elbow = polar(rig.first, a); val tip = elbow + polar(rig.second, a + b)
            worst = max(worst, max((elbow - pair.first).length, (tip - pair.second).length))
        }
        require(worst < camera.pixel) { "Reconstructed rig exceeds one projected pixel of residual" }
        return curve.put("maxObservationResidualM", worst)
    }
}
