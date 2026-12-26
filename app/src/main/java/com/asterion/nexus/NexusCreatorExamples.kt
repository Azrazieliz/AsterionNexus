package com.asterion.nexus

import org.json.JSONObject
import com.asterion.nexus.NexusCreatorCodec.Companion.FRAMES
import com.asterion.nexus.NexusCreatorCodec.Companion.SIDE
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.*

/** Profile-specific construction examples derived from the exact selected
 * bytes. All labels are measured or self-supervised. No recognition identity,
 * case verdict, permissions or checker answers can originate here. */
internal object NexusCreatorExamples {
    data class Pixels(val width: Int, val height: Int, val argb: IntArray)

    private fun offset(limit: Int, i: Int, count: Int) =
        if (count == 1) limit / 2 else (limit.toLong() * i / (count - 1)).toInt()

    fun text(data: ByteArray, structured: Boolean, count: Int, emit: (List<Number>, List<Number>) -> Unit) {
        // A 29-byte window is the numerical training format, not a document size ceiling.
        require(data.size >= 29 && count in 1..NexusCreatorCurriculum.STEPS)
        NexusJournalWire.admit(data.size,Int.MAX_VALUE,4)
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data))
        require(text.none { it.isISOControl() && !it.isWhitespace() } && text.any { !it.isWhitespace() })
        // This is a structure-continuation objective, not permission to load
        // or execute a plan, program, model, template or command.
        if (structured) require(text.any { it in "{[(<" } && text.any { it in "}])>" })
        for (i in 0 until count) {
            val at = offset(data.size - 29, i, count)
            fun token(index: Int) = (data[at + index].toInt() and 255) + 8
            // Four preceding bytes are native context. No target or later
            // byte is ever an attention key in that context.
            emit(List(28) { token(it) }, List(24) { token(it + 5) })
        }
    }

    private fun channel(p: Int, j: Int, linear: Boolean): Double {
        val v = ((p shr (16 - 8 * j)) and 255) / 255.0
        return when {
            !linear -> v
            v <= .04045 -> v / 12.92
            else -> StrictMath.pow((v + .055) / 1.055, 2.4)
        }
    }

    fun image(pixels: Pixels, profile: String, sha: String, count: Int, emit: (List<Number>, List<Number>) -> Unit) {
        val (w, h, argb) = pixels
        require(w in 8..1024 && h in 8..1024 && w * h == argb.size)
        val linear = profile == "E02"
        val correspondence = profile == "E08"
        val random = Random(sha.take(15).toLong(16))
        val side = min(w, h)
        for (i in 0 until count) {
            // Alternating whole-field and local windows. Randomness is
            // deterministic input corruption only; targets use real pixels.
            val size = if (i % 2 == 0) side else max(8, side / 2)
            val left = random.nextInt(w - size + 1); val top = random.nextInt(h - size + 1)
            val patch = IntArray(64) {
                val x = left + ((it % 8) * 2 + 1) * size / 16
                val y = top + ((it / 8) * 2 + 1) * size / 16
                argb[y * w + x]
            }
            require(patch.all { it ushr 24 == 255 }) { "Choose an opaque study image" }
            val x = ArrayList<Number>(); val y = ArrayList<Number>()
            val t = (i + .5) / count
            for (j in patch.indices) {
                if (correspondence) {
                    // Same observed region vs a genuinely different region
                    // in this image. This is not a class or identity label.
                    val matched = random.nextBoolean()
                    var other = j
                    if (!matched) {
                        val shift = random.nextInt(64)
                        other = (0 until 64).map { (it + shift) % 64 }.first { k ->
                            (0..2).any { abs(channel(patch[k], it, false) - channel(patch[j], it, false)) > .08 }
                        }
                    }
                    val gain = .9 + .2 * random.nextDouble()
                    for (ch in 0..2) x.add(channel(patch[j], ch, false).toFloat())
                    for (ch in 0..2) x.add((channel(patch[other], ch, false) * gain).coerceIn(0.0,1.0).toFloat())
                    y.add(if (matched) 1 else 0)
                } else {
                    for (ch in 0..2) {
                        val clean = 2 * channel(patch[j], ch, linear) - 1
                        val noise = random.nextGaussian()
                        x.add(((1 - t) * noise + t * clean).toFloat())
                        y.add((clean - noise).toFloat())
                    }
                    x.add(t.toFloat())
                }
            }
            if (!correspondence) {
                for (ch in 0..2) for (color in patch) x.add((2 * channel(color, ch, linear) - 1).toFloat())
                for (color in patch) x.add((color ushr 24) / 255f)
            }
            emit(x, y)
        }
    }

    private data class Vertex(val x: Double, val y: Double, val z: Double) {
        val length get() = sqrt(x*x + y*y + z*z)
        fun addTo(out: MutableList<Number>, scale: Double) {
            out.add((x/scale).toFloat()); out.add((y/scale).toFloat()); out.add((z/scale).toFloat())
        }
    }

    /** Read indexed geometry only. Do not follow OBJ material references. */
    fun geometry(data: ByteArray, count: Int, check: () -> Unit,
                 emit: (List<Number>, List<Number>, JSONObject) -> Unit) {
        require(data.size in 1..4_194_304 && count in 1..NexusCreatorCurriculum.STEPS)
        val sha = NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(data))
        val vertices = ArrayList<Vertex>()
        val faces = ArrayList<IntArray>()
        val space = Regex("\\s+")
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data))
        var scale = 0.0
        for ((i, line) in text.lineSequence().withIndex()) {
            require(i < 250000 && line.length <= 2048)
            if (i % 256 == 0) check()
            val parts = line.substringBefore('#').trim().split(space)
            when (parts.first()) {
                "v" -> {
                    require(parts.size >= 4 && vertices.size < 100000)
                    val point = Vertex(parts[1].toDouble(), parts[2].toDouble(), parts[3].toDouble())
                    require(point.length.isFinite() && point.length <= 1e12)
                    vertices.add(point)
                    scale = max(scale, point.length)
                }
                "f" -> {
                    require(parts.size == 4 && faces.size < 150000)
                    faces.add(IntArray(3) { j ->
                        val k = parts[j+1].substringBefore('/').toInt()
                        val index = if (k < 0) vertices.size + k else k - 1
                        require(index in vertices.indices)
                        index
                    })
                }
            }
        }
        require(faces.size >= 16 && scale > 0.0)
        for (i in 0 until count) {
            check()
            val at = offset(faces.size - NexusCreatorGeometry.FACES, i, count)
            val points = ArrayList<Number>()
            val corners = ArrayList<Number>()
            val originals = linkedMapOf<Int, Int>()
            for (j in 0 until NexusCreatorGeometry.FACES) {
                for (vertex in faces[at+j]) corners.add(originals.getOrPut(vertex) {
                    vertices[vertex].addTo(points, scale)
                    originals.size
                })
            }
            // All indices here are zero-based. The scale and source index
            // mapping recover the original OBJ frame, not a stand-in mesh.
            emit(points, corners, JSONObject().put("sourceSha256", sha).put("firstFace", at)
                .put("sourceVertices", org.json.JSONArray(originals.keys.toList()))
                .put("sourceScale", scale))
        }
    }

    /** Area-average the original 8-bit RGB camera observations, not the
     * inferred joint track. Every source pixel belongs to exactly one cell;
     * a thin edge or marker cannot disappear between sample centers. */
    private fun frame(width: Int, height: Int, pixels: IntArray, check: () -> Unit): FloatArray {
        val plane = SIDE * SIDE
        val out = FloatArray(plane * 4)
        for (row in 0 until SIDE) for (col in 0 until SIDE) {
            val left = col * width / SIDE; val right = (col + 1) * width / SIDE
            val top = row * height / SIDE; val bottom = (row + 1) * height / SIDE
            var r = 0; var g = 0; var b = 0
            for (y in top until bottom) {
                if (y % 64 == 0) check()
                for (x in left until right) {
                    val pixel = pixels[y * width + x]
                    require(pixel ushr 24 == 255) { "Expected opaque camera pixels" }
                    r += (pixel ushr 16) and 255
                    g += (pixel ushr 8) and 255
                    b += pixel and 255
                }
            }
            val scale = 2.0 / ((right - left) * (bottom - top) * 255)
            val index = row * SIDE + col
            out[index] = (r * scale - 1).toFloat()
            out[plane + index] = (g * scale - 1).toFloat()
            out[plane * 2 + index] = (b * scale - 1).toFloat()
            out[plane * 3 + index] = 1f
        }
        return out
    }

    /** Only selected construction frames are reduced during K06 observation.
     * Retain at most 64 small fields, not another archive or decoded movie.
     * The withheld next frame never participates in the input clip. */
    fun motion(data: ByteArray, count: Int, decode: (ByteArray, Int, Int) -> IntArray, check: () -> Unit,
               progress: (String) -> Unit, emit: (List<Number>, List<Number>, JSONObject) -> Unit) {
        require(count in 1..NexusCreatorCurriculum.STEPS)
        val fields = mutableMapOf<Int, FloatArray>()
        val wanted = mutableSetOf<Int>()
        var width = 0; var height = 0
        val curve = NexusCreatorMotion.author(data, decode, check, progress) { index, frames, w, h, pixels ->
            if (index == 0) {
                require(frames >= 17)
                width = w; height = h
                for (i in 0 until count) {
                    val next = offset(frames - 17, i, count) + 16
                    wanted.addAll(next - FRAMES until next)
                }
            }
            if (index in wanted) fields[index] = frame(w, h, pixels, check)
        }
        val fps = curve.getInt("fps")
        val controls = curve.getJSONArray("controlsRadians")
        val n = controls.length()
        require(fields.keys == wanted)
        for (i in 0 until count) {
            check()
            val at = offset(n - 17, i, count)
            val x = ArrayList<Number>(); val y = ArrayList<Number>()
            // The curve is periodic for playback, not for acquisition.
            // At tick zero no prior velocity was observed; wrapping would
            // expose the target pose on a minimum-length (17 frame) clip.
            fun state(j: Int) = controls.getJSONArray(at + j)
            for (j in 0..15) {
                val prev = if (at + j == 0) state(j) else state(j - 1)
                val current = state(j); val next = state(j + 1)
                for (k in 0..1) {
                    val angle = current.getDouble(k)
                    x.add(StrictMath.sin(angle).toFloat()); x.add(StrictMath.cos(angle).toFloat())
                    x.add(StrictMath.sin(angle - prev.getDouble(k)).toFloat())
                    y.add(StrictMath.sin(next.getDouble(k)).toFloat()); y.add(StrictMath.cos(next.getDouble(k)).toFloat())
                }
            }
            val first = at + 16 - FRAMES
            for (channel in 0..3) for (t in first until first + FRAMES) {
                val field = fields.getValue(t)
                val base = channel * SIDE * SIDE
                for (cell in 0 until SIDE * SIDE) x.add(field[base + cell])
            }
            val window = JSONObject().put("firstFrame", first).put("frames", FRAMES).put("fps", fps)
                .put("sourceFrames", n).put("width", width).put("height", height)
            for (key in listOf("sourceSha256", "cameraSha256", "clockSha256"))
                window.put(key, curve.getString(key))
            emit(x, y, window)
        }
    }

    class Stereo(val hz: Int, val channels: Int, val frames: Int, val channel: (Int, Int) -> Float)

    /** Retain the actual stereo relationship for Sound; Voice uses a single
     * downmixed channel, not an asserted speaker identity or transcript. */
    fun audio(data: ByteArray, count: Int, check: () -> Unit,
              context: ((Int, Int, Int, Int, (Int) -> Float) -> Int)? = null,
              emit: (List<Number>, List<Number>) -> Unit,
              stereo: ((Stereo, Int) -> Int)? = null) {
        require(count in 1..NexusCreatorCurriculum.STEPS && (stereo == null || context == null))
        val voice = context != null
        check()
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(i: Int) = String(data, i, 4, Charsets.US_ASCII)
        require(data.size in 44..4_194_304 && tag(0) == "RIFF" && tag(8) == "WAVE" &&
            b.getInt(4) == data.size - 8)
        var at = 12; var channels = 0; var hz = 0; var start = -1; var frames = 0
        while (at + 8 <= data.size) {
            check()
            val kind = tag(at); val size = b.getInt(at + 4)
            at += 8
            require(size in 0..data.size - at)
            when (kind) {
                "fmt " -> {
                    require(channels == 0 && size >= 16 && b.getShort(at).toInt() == 1 && b.getShort(at + 14).toInt() == 16)
                    channels = b.getShort(at + 2).toInt(); hz = b.getInt(at + 4)
                    require(channels in 1..2 && hz in 8000..192000 && b.getShort(at+12).toInt() == channels * 2 &&
                        b.getInt(at+8) == hz * channels * 2)
                }
                "data" -> {
                    require(channels > 0 && size % (2 * channels) == 0 && start == -1)
                    start = at; frames = size / (2 * channels)
                }
            }
            at += size + (size and 1)
        }
        require(at == data.size && frames >= 32)
        fun channel(i: Int, j: Int) = b.getShort(start + (i * channels + (j % channels)) * 2) / 32768f
        fun mix(i: Int) = (channel(i, 0) + channel(i, 1)) * .5f
        val pcm = Stereo(hz, channels, frames, ::channel)
        for (i in 0 until count) {
            check()
            val base = context?.invoke(hz, channels, frames, i, ::mix) ?: stereo?.invoke(pcm, i)
                ?: (2 + offset(frames - 19, i, count))
            require(base in 2..frames - 17)
            val x = ArrayList<Number>(); val y = ArrayList<Number>()
            for (j in base until base+16) {
                x.add(hz / 192000f)
                if (voice) {
                    x.add(mix(j)); x.add(mix(j-1)); x.add(mix(j-2)); y.add(mix(j+1))
                } else for (ch in 0..1) {
                    x.add(channel(j, ch)); x.add(channel(j, ch) - channel(j-1, ch)); y.add(channel(j+1, ch))
                }
            }
            if (voice) for (j in base until base+16) x.add(mix(j))
            else for (ch in 0..1) for (j in base until base+16) x.add(channel(j, ch))
            emit(x, y)
        }
    }
}
