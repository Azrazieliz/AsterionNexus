package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * Files VoiceModel.speech_context (portable voice.transcription.context).
 * Give the acoustic encoder a self-supervised temporal task before any
 * independently transcribed examples exist. A four-frame stride predicts
 * four later PCM samples and their first differences, never a phone,
 * speaker identity, transcript or synthetic reference.
 */
internal class NexusCreatorAcoustics {
    private val p = NexusCorpusProtocol
    private data class Window(
        val sha: String, val hz: Int, val channels: Int, val frames: Int, val split: Int,
        val prefix: FloatArray, val following: FloatArray
    )
    private val windows = ArrayList<Window>()
    private val stride = 4
    private val width = 8

    fun capture(data: ByteArray, expected: String, count: Int, check: () -> Unit,
                emit: (List<Number>, List<Number>) -> Unit) {
        check()
        require(data.size in 44..4_194_304 && p.hex(MessageDigest.getInstance("SHA-256").digest(data)) == expected)
        NexusCreatorExamples.audio(data, count, check, { hz, channels, frames, i, mix ->
            require(windows.size < NexusCreatorCurriculum.STEPS &&
                (windows.isEmpty() || windows.first().hz == hz)) { "Use one exact sample clock per study" }
            // Reserve two real history samples for the original continuation
            // branch. Both it and the codec stop before the same boundary.
            val n = minOf(256, (frames - 2) / (2 * stride) * stride)
            val first = maxOf(16, n) + 2
            val span = frames - n - first
            require(n >= 12 && span >= 0)
            val split = first + if (count == 1) span / 2 else (span.toLong() * i / (count - 1)).toInt()
            windows.add(Window(expected, hz, channels, frames, split,
                FloatArray(n) { mix(split - n + it) }, FloatArray(n) { mix(split + it) }))
            split - 16
        }, emit)
    }

    private fun tensor(shape: List<Int>) = JSONObject().put("shape", JSONArray(shape)).put("dtype", "f32le")

    /** One graph shape per signed request. Short originals narrow the common
     * extent; never pad a target, cross files or resample the source clock. */
    private fun bind(samples: JSONArray, source: JSONObject): Int {
        require(windows.size == samples.length() && windows.isNotEmpty())
        val n = windows.minOf { it.prefix.size }
        val manifest = JSONArray()
        for ((i, window) in windows.withIndex()) {
            val sample = samples.getJSONObject(i)
            val evidence = sample.getJSONArray("evidence")
            require(evidence.length() == 1 && evidence.getString(0) == window.sha)
            val fields = sample.getJSONObject("fields")
            val prefix = window.prefix.takeLast(n)
            val later = window.following
            val target = JSONArray()
            var prior = prefix.last()
            for (at in 0 until n step stride) {
                for (j in at until at + stride) target.put(later[j].toDouble())
                for (j in at until at + stride) {
                    target.put((later[j] - prior).toDouble())
                    prior = later[j]
                }
            }
            fields.put("acousticMedia", tensor(listOf(1, 1, n)).put("values", JSONArray(prefix)))
                .put("laterAcoustics", tensor(listOf(1, n / stride, width)).put("values", target))
            manifest.put(JSONObject().put("sourceSha256", window.sha).put("sampleRate", window.hz)
                .put("sourceFrames", window.frames).put("sourceChannels", window.channels)
                .put("firstFrame", window.split - n).put("frames", n).put("targetStart", window.split))
        }
        source.put("acousticWindows", manifest).put("acousticEntry", "voice.transcription.context")
            .put("acousticSampling", "pcm16-channel-mean-next-block-samples-and-deltas/1")
        return n
    }

    /** Same stride-4 convolution, channel order, projection and parameter
     * keys as the enrolled one-level VoiceModel. No host model is loaded. */
    fun append(graph: JSONObject, declarations: JSONObject, samples: JSONArray, source: JSONObject) {
        val n = bind(samples, source)
        val spec = source.getJSONObject("ownedArchitecture")
        require(spec.getString("profile") == "E06" && spec.getInt("input_channels") == 1 &&
            spec.getInt("sample_rate") == windows.first().hz && spec.getInt("context_width") == width &&
            spec.getJSONArray("codec_widths").length() == 1 && spec.getJSONArray("codec_widths").getInt(0) == width)
        graph.getJSONObject("inputs").put("acousticMedia", tensor(listOf(1, 1, n)))
        val nodes = graph.getJSONArray("nodes")
        val edges = graph.getJSONObject("parameters")
        val count = n / stride
        fun param(slot: String, shape: List<Int>, span: Double): String {
            val id = "parameter/" + slot
            require(!declarations.has(id) && !edges.has(id))
            val init = if (span == 0.0) JSONObject().put("kind", "constant").put("value", 0)
                else JSONObject().put("kind", "uniform").put("low", -span).put("high", span)
            declarations.put(id, tensor(shape).put("trainable", true).put("initializer", init))
            edges.put(id, tensor(shape))
            return id
        }
        fun node(op: String, args: List<String>, shape: List<Int>, attrs: JSONObject = JSONObject()): String {
            val id = "acoustic/" + nodes.length().toString().padStart(8, '0')
            nodes.put(JSONObject().put("id", id).put("op", op).put("inputs", JSONArray(args))
                .put("shape", JSONArray(shape)).put("attrs", attrs))
            return id
        }
        val encoded = listOf(1, width, count)
        val aligned = listOf(1, count, width)
        val features = node("conv", listOf("acousticMedia",
            param("alignment_features.0.weight", listOf(width, 1, 9), sqrt(6.0 / ((width + 1) * 9))),
            param("alignment_features.0.bias", listOf(width), 0.0)), encoded,
            JSONObject().put("stride", JSONArray().put(stride)).put("padding", JSONArray().put(4)))
        val activated = node("silu", listOf(features), encoded)
        val sequence = node("transpose", listOf(activated), aligned,
            JSONObject().put("permutation", JSONArray(listOf(0, 2, 1))))
        val context = node("linear", listOf(sequence,
            param("transcription_context.weight", listOf(width, width), sqrt(6.0 / (width * 2))),
            param("transcription_context.bias", listOf(width), 0.0)), aligned)
        graph.getJSONObject("outputs").put("acousticContext", context)
    }
}
