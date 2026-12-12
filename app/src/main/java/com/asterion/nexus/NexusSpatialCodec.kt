package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlin.math.abs
import org.json.JSONObject

/** Full-frame noninterlaced RGBA8 only. Preserve unpremultiplied samples
 * including transparent colour and exact APNG clocks. Files independently
 * decodes the retained originals again; no Android thumbnail path is used. */
internal object NexusSpatialCodec {
    private val s = NexusSpatialIntake
    private val p = NexusCorpusProtocol
    private const val W = NexusSpatialIntake.SIZE
    private const val AREA = W * W

    // Geometry's native still projector rounds at both f32 operations.
    // Animation verifies a single final rounding of the f64 expression.
    private fun signedUnit(code: Int, animation: Boolean): Float =
        if (animation) (code / 127.5 - 1.0).toFloat() else code / 127.5f - 1f

    private fun inflate(data: ByteArray): ByteArray {
        val width = W * 4
        val raw = ByteArray((width + 1) * W + 1)
        val z = Inflater()
        try {
            z.setInput(data)
            var n = 0
            while (!z.finished()) {
                val count = z.inflate(raw,n,raw.size-n)
                require(count > 0 && n + count < raw.size)
                n += count
            }
            require(n == raw.size - 1 && z.remaining == 0)
        } finally { z.end() }
        val out = ByteArray(AREA*4)
        for (row in 0 until W) {
            val filter = raw[row*(width+1)].toInt()
            for (x in 0 until width) {
                val pos = row*width+x
                fun get(offset: Int) = out[pos-offset].toInt() and 255
                val left = if (x >= 4) get(4) else 0
                val up = if (row > 0) get(width) else 0
                val prev = if (x >= 4 && row > 0) get(width+4) else 0
                val predictor = when (filter) {
                    0 -> 0
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    4 -> {
                        val target = left + up - prev
                        val a = abs(target-left)
                        val b = abs(target-up)
                        val c = abs(target-prev)
                        if (a <= b && a <= c) left else if (b <= c) up else prev
                    }
                    else -> error("Invalid PNG predictor")
                }
                out[pos] = (raw[pos+row+1] + predictor).toByte()
            }
        }
        return out
    }

    /** N[C]THW, or NCHW for a single texture. A clip must be entirely
     * covered by its original labels. Never trim, interpolate or invent time. */
    fun read(raw: ByteArray, notes: JSONObject?, check: () -> Unit): FloatArray {
        val b = ByteBuffer.wrap(raw)
        require(b.long == 0x89504e470d0a1a0aUL.toLong())
        val count = if (notes == null) 1 else s.FRAMES
        val clocks = notes?.getJSONArray("durations")
        require(clocks == null || clocks.length() == count)
        val frames = mutableListOf<ByteArray>()
        val blocks = ByteArrayOutputStream()
        var header = false
        var srgb = false
        var animation = false
        var seq = 0
        var controls = 0
        fun finish() {
            require(blocks.size() > 0 && frames.size < count)
            frames.add(inflate(blocks.toByteArray()))
            blocks.reset()
        }
        while (b.remaining() >= 12) {
            check()
            val n = b.int
            require(n >= 0 && n <= b.remaining()-8)
            val start = b.position()
            val end = start+4+n
            val tag = b.int
            require(CRC32().also { it.update(raw,start,n+4) }.value.toInt() == b.getInt(end))
            if (!header) {
                require(tag == 0x49484452 && n == 13 && b.int == W && b.int == W &&
                    b.int == 0x08060000 && b.get().toInt() == 0)
                header = true
            } else when (tag) {
                0x73524742 -> { require(!srgb && !animation && blocks.size() == 0 && n == 1 && b.get().toInt() == 0); srgb = true }
                0x6163544c -> {
                    require(notes != null && !animation && blocks.size() == 0 && n == 8 && b.int == count)
                    require((b.int.toLong() and 0xffffffffL) == p.integer(notes,"plays",0,0xffffffffL))
                    animation = true
                }
                0x6663544c -> {
                    require(animation && controls < count && n == 26 && b.int == seq++)
                    if (controls > 0) finish()
                    require(b.int == W && b.int == W && b.int == 0 && b.int == 0)
                    val num = b.short.toInt() and 65535
                    val den = (b.short.toInt() and 65535).let { if (it == 0) 100 else it }
                    val clock = requireNotNull(clocks).getJSONObject(controls++)
                    s.exact(clock,"numerator","denominator")
                    require(num > 0 && num * p.integer(clock,"denominator",1,0xffffffffL) ==
                        den * p.integer(clock,"numerator",1,0xffffffffL))
                    require(b.short.toInt() == 0) { "Choose full unblended digital frames." }
                }
                0x49444154 -> {
                    require(n > 0 && (notes == null || controls == 1))
                    blocks.write(raw,b.position(),n)
                }
                0x66644154 -> {
                    require(controls > 1 && n > 4 && b.int == seq++)
                    blocks.write(raw,b.position(),n-4)
                }
                0x49454e44 -> {
                    require(n == 0 && end+4 == raw.size && (notes == null || controls == count))
                    finish()
                    require(frames.size == count && (count == 1 || frames.drop(1).any { !it.contentEquals(frames.first()) }))
                    return FloatArray(4*count*AREA) { i ->
                        val code = frames[(i / AREA) % count][4*(i % AREA) + i/(count*AREA)].toInt() and 255
                        signedUnit(code, notes != null)
                    }
                }
                else -> error("Unsupported spatial image metadata")
            }
            b.position(end+4)
        }
        error("Incomplete spatial image")
    }

    private class Stream(key: String) {
        private val hash = MessageDigest.getInstance("SHA-256")
        private val prefix = key.toByteArray(Charsets.US_ASCII)
        private val counter = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        fun draw(index: Int, lane: Int): Double {
            hash.update(prefix)
            counter.putLong(0,index.toLong()).putLong(8,lane.toLong())
            val bits = ByteBuffer.wrap(hash.digest(counter.array())).order(ByteOrder.LITTLE_ENDIAN).long
            return ((bits ushr 11).toDouble()+.5) / (1L shl 53).toDouble()
        }
        fun gaussian(i: Int, scale: Double = 1.0) = (scale * StrictMath.sqrt(-2.0 * StrictMath.log(draw(i,0))) *
            StrictMath.cos(2.0 * StrictMath.PI * draw(i,1))).toFloat()
    }

    /** Execute the initial owned 2D/3D codec encoder, not a pooled proxy or an
     * external latent supplied by the selected document. Fixed graph: stride 2,
     * two residual convolutions with per-channel GroupNorm+SiLU, then 1x1. */
    fun encode(media: FloatArray, animation: Boolean, check: () -> Unit): FloatArray {
        val inputFrames = if (animation) s.FRAMES else 1
        require(media.size == inputFrames * AREA * 4 && media.all { it in -1f..1f })
        val frames = if (animation) inputFrames/2 else 1
        val side = W/2
        val area = side*side
        val size = frames*area
        fun conv(x: FloatArray, name: String, k: Int, stride: Int, inputs: Int, outputs: Int): FloatArray {
            val dt = if (animation) k else 1
            val pad = if (k == 1) 0 else 1
            val scale = StrictMath.sqrt(1.0/(inputs*dt*k*k))
            val shape = if (animation) "[$outputs,$inputs,$k,$k,$k]" else "[$outputs,$inputs,$k,$k]"
            val stem = if (animation) "codec" else "surface_texture.codec"
            val body = p.utf8("""{"initializer":{"kind":"normal","mean":0,"standard_deviation":$scale},"name":"parameter/$stem.encoder.$name.weight","seed":${s.SEED},"shape":$shape}""")
            val domain = p.utf8("native-acquisition-initializer")
            fun len(n: Int) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(n.toLong()).array()
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update(p.utf8("ASTERION/request/v1\u0000"))
            hash.update(len(domain.size)); hash.update(domain); hash.update(len(body.size))
            val stream = Stream(p.hex(hash.digest(body)))
            val weights = FloatArray(inputs*outputs*dt*k*k) { stream.gaussian(it,scale) }
            val width = stride*side
            val times = if (animation) frames*stride else 1
            val out = FloatArray(outputs*size)
            for (c in 0 until outputs) {
                check()
                for (i in 0 until size) {
                    val t = if (animation) i/area*stride-pad else 0
                    val y = i%area/side*stride-pad
                    val u = i%side*stride-pad
                    var v = 0.0
                    var at = c*inputs*dt*k*k
                    for (ch in 0 until inputs) for (a in t until t+dt) for (b in y until y+k) for (d in u until u+k) {
                        if (a in 0 until times && b in 0 until width && d in 0 until width)
                            v += x[((ch*times+a)*width+b)*width+d].toDouble() * weights[at]
                        at++
                    }
                    out[c*size+i] = v.toFloat()
                }
            }
            return out
        }
        fun activation(x: FloatArray): FloatArray {
            val out = FloatArray(x.size)
            for (i in x.indices step size) {
                val row = x.copyOfRange(i,i+size)
                val mean = row.average()
                val scale = StrictMath.sqrt(row.sumOf { (it-mean)*(it-mean) }/size + .00001)
                for (j in row.indices) {
                    val value = ((row[j]-mean)/scale).toFloat().toDouble()
                    out[i+j] = (value/(1+StrictMath.exp(-value))).toFloat()
                }
            }
            return out
        }
        val skip = conv(media,"0",4,2,4,8)
        val first = conv(activation(skip),"1.first",3,1,8,8)
        val residual = conv(activation(first),"1.second",3,1,8,8)
        for (i in skip.indices) skip[i] += residual[i]
        return conv(skip,"2",1,1,8,4).also { require(it.all(Float::isFinite)) }
    }

    fun flow(fields: JSONObject, latent: FloatArray, hash: String, role: String) {
        val random = Stream(p.digest("nexus.spatial-detached/1:${s.SEED}:$role:$hash"))
        val t = ((random.draw(0,2)*8388608).toInt()+.5f)/8388608f
        val noise = FloatArray(latent.size) { random.gaussian(it) }
        val shape = if (role == "surface-flow") listOf(1,4,8,8) else listOf(1,4,4,8,8)
        fields.put("time",s.tensor(listOf(1),listOf(t)))
            .put("state",s.tensor(shape,latent.indices.map { (1-t)*noise[it]+t*latent[it] }))
            .put("target_velocity",s.tensor(shape,latent.indices.map { latent[it]-noise[it] }))
    }
}
