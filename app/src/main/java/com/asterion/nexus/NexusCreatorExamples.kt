package com.asterion.nexus

import org.json.JSONObject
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
        require(data.size in 32..4_194_304)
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
        operator fun minus(v: Vertex) = Vertex(x-v.x, y-v.y, z-v.z)
        fun cross(v: Vertex) = Vertex(y*v.z-z*v.y, z*v.x-x*v.z, x*v.y-y*v.x)
        val length get() = sqrt(x*x + y*y + z*z)
        fun addTo(out: MutableList<Number>, scale: Double) {
            out.add((x/scale).toFloat()); out.add((y/scale).toFloat()); out.add((z/scale).toFloat())
        }
    }

    /** Read indexed geometry only. Do not follow OBJ material references. */
    fun geometry(data: ByteArray, count: Int, check: () -> Unit, emit: (List<Number>, List<Number>) -> Unit) {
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
            val at = offset(faces.size - 16, i, count)
            val x = ArrayList<Number>(); val y = ArrayList<Number>()
            for (j in 0..15) {
                val f = faces[at+j]
                val a = vertices[f[0]]; val u = vertices[f[1]] - a; val v = vertices[f[2]] - a
                val normal = u.cross(v)
                require(normal.length > 1e-12 * u.length * v.length)
                a.addTo(x, scale); u.addTo(x, scale); v.addTo(x, scale)
                normal.addTo(y, normal.length)
            }
            emit(x, y)
        }
    }

    fun motion(curve: JSONObject, count: Int, emit: (List<Number>, List<Number>) -> Unit) {
        val fps = curve.getInt("fps")
        val n = curve.getJSONArray("controlsRadians").length()
        require(n >= 17)
        for (i in 0 until count) {
            val at = offset(n - 17, i, count)
            val x = ArrayList<Number>(); val y = ArrayList<Number>()
            fun state(j: Int) = NexusCreatorMotion.evaluate(curve, (at + j).toDouble() / fps)
            for (j in 0..15) {
                val prev = state(j - 1); val current = state(j); val next = state(j + 1)
                for (k in 0..1) {
                    x.add(StrictMath.sin(current[k]).toFloat()); x.add(StrictMath.cos(current[k]).toFloat())
                    x.add(StrictMath.sin(current[k] - prev[k]).toFloat())
                    y.add(StrictMath.sin(next[k]).toFloat()); y.add(StrictMath.cos(next[k]).toFloat())
                }
            }
            emit(x, y)
        }
    }

    /** Retain the actual stereo relationship for Sound; Voice uses a single
     * downmixed channel, not an asserted speaker identity or transcript. */
    fun audio(data: ByteArray, voice: Boolean, count: Int, emit: (List<Number>, List<Number>) -> Unit) {
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(i: Int) = String(data, i, 4, Charsets.US_ASCII)
        require(data.size in 44..4_194_304 && tag(0) == "RIFF" && tag(8) == "WAVE" &&
            b.getInt(4) == data.size - 8)
        var at = 12; var channels = 0; var hz = 0; var start = -1; var frames = 0
        while (at + 8 <= data.size) {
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
        for (i in 0 until count) {
            val base = 2 + offset(frames - 19, i, count)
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
