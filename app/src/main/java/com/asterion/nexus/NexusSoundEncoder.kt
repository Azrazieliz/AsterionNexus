package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Starter-window detached targets only. Evaluates the fixed, freshly
 * initialized E05 audio.codec.encoder or E06 waveform.codec.encoder on
 * actual study PCM before training. Each profile keeps its pinned widths.
 * Not a checkpoint loader, inference service or persistent model. Parameters
 * use Files' named-counter initializer (owned_training.rs); the only
 * stochastic observations are separate, source-pinned noise/time draws.
 */
internal class NexusSoundEncoder(private val seed: Long, private val profile: String = "E05") {
    init { require(profile == "E05" || profile == "E06") }
    private val frames = if (profile == "E05") NexusSoundIntake.FRAMES else NexusVoiceIntake.FRAMES
    private val widths = if (profile == "E05") listOf(4, 8, 8) else listOf(4)
    private val stem = if (profile == "E05") "audio" else "waveform"
    private val p = NexusCorpusProtocol
    private val weights = mutableMapOf<String, FloatArray>()

    private class Stream(key: String) {
        private val hash = MessageDigest.getInstance("SHA-256")
        private val prefix = key.toByteArray(Charsets.US_ASCII)
        private val counter = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)

        fun uniform(index: Int, lane: Int): Double {
            hash.update(prefix)
            counter.putLong(0, index.toLong())
            counter.putLong(8, lane.toLong())
            val digest = hash.digest(counter.array())
            val word = ByteBuffer.wrap(digest).order(ByteOrder.LITTLE_ENDIAN).long
            return ((word ushr 11).toDouble() + 0.5) / (1L shl 53).toDouble()
        }

        fun gaussian(index: Int, scale: Double = 1.0): Float =
            (scale * StrictMath.sqrt(-2.0 * StrictMath.log(uniform(index, 0))) *
                StrictMath.cos(2.0 * StrictMath.PI * uniform(index, 1))).toFloat()
    }

    private fun kernel(layer: String, output: Int, input: Int, size: Int) = weights.getOrPut(layer) {
        val scale = StrictMath.sqrt(1.0 / (input * size))
        // These known ASCII descriptors have only decimal scales in
        // [0.17,0.36]. Do not let Android quote '/' or reorder JSON keys.
        val spec = """{"initializer":{"kind":"normal","mean":0,"standard_deviation":$scale},"name":"parameter/$stem.codec.encoder.$layer.weight","seed":$seed,"shape":[$output,$input,$size]}"""
        val domain = p.utf8("native-acquisition-initializer")
        val body = p.utf8(spec)
        val hash = MessageDigest.getInstance("SHA-256")
        fun length(n: Int) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(n.toLong()).array()
        hash.update(p.utf8("ASTERION/request/v1\u0000"))
        hash.update(length(domain.size))
        hash.update(domain)
        hash.update(length(body.size))
        val stream = Stream(p.hex(hash.digest(body)))
        FloatArray(output * input * size) { stream.gaussian(it, scale) }
    }

    // Channel-major, bias initialized to zero. Accumulate in f64 and round
    // each output edge to f32, including normalization before SiLU.
    private fun conv(x: Array<FloatArray>, name: String, out: Int, size: Int, stride: Int): Array<FloatArray> {
        val weights = kernel(name, out, x.size, size)
        val width = x.first().size
        val pad = if (size == 1) 0 else 1
        return Array(out) { channel ->
            FloatArray((width + 2 * pad - size) / stride + 1) { t ->
                var value = 0.0
                for (i in x.indices) {
                    val offset = (channel * x.size + i) * size
                    for (k in 0 until size) {
                        val j = t * stride + k - pad
                        if (j in 0 until width) value += x[i][j].toDouble() * weights[offset + k]
                    }
                }
                value.toFloat()
            }
        }
    }

    // The pinned widths divide 32, so one group per channel and fresh
    // GroupNorm affine slots are exactly one and zero.
    private fun activate(x: Array<FloatArray>) = Array(x.size) { i ->
        val row = x[i]
        val mean = row.average()
        var square = 0.0
        for (sample in row) {
            val delta = sample - mean
            square += delta * delta
        }
        val divisor = StrictMath.sqrt(square / row.size + 1e-5)
        FloatArray(row.size) { j ->
            val z = ((row[j] - mean) / divisor).toFloat().toDouble()
            (z / (1.0 + StrictMath.exp(-z))).toFloat()
        }
    }

    fun encode(pcm: FloatArray): FloatArray {
        require(pcm.size == frames * 2 && pcm.all { it.isFinite() && it in -1f..1f })
        var x = Array(2) { pcm.copyOfRange(it * frames, (it + 1) * frames) }
        for ((i, width) in widths.withIndex()) {
            val layer = 2 * i
            val skip = conv(x, layer.toString(), width, 4, 2)
            val first = conv(activate(skip), "${layer + 1}.first", width, 3, 1)
            val second = conv(activate(first), "${layer + 1}.second", width, 3, 1)
            x = Array(width) { c -> FloatArray(skip[c].size) { j -> skip[c][j] + second[c][j] } }
        }
        val latent = conv(x, (widths.size * 2).toString(), 2, 1, 1)
        val extent = frames / (1 shl widths.size)
        return FloatArray(extent * 2) { latent[it / extent][it % extent] }
            .also { require(it.all(Float::isFinite)) }
    }

    data class Flow(val time: Float, val state: FloatArray, val velocity: FloatArray)
    fun project(pcm: FloatArray, waveSha: String): Flow {
        val target = encode(pcm)
        val draw = Stream(p.digest("nexus.${profile.lowercase()}.detached-flow/1:$seed:$waveSha"))
        // Open interval on a reproducible 23-bit grid, distinct counter
        // lane from the two Gaussian uniforms at each coordinate.
        val time = ((draw.uniform(0, 2) * 8388608).toInt().coerceAtMost(8388607) + 0.5f) / 8388608f
        val noise = FloatArray(target.size) { draw.gaussian(it) }
        return Flow(time, FloatArray(target.size) { (1f - time) * noise[it] + time * target[it] },
            FloatArray(target.size) { target[it] - noise[it] })
    }
}
