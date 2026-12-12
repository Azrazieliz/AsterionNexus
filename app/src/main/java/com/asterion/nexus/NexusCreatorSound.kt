package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * SoundModel.structure generates a score control, while its score_context
 * projection predicts the measured response at the same causal boundary.
 * Only normalized source-envelope gain is observable here. This is not a
 * mixer's gain history, a score transcription or a stem attribution.
 */
internal class NexusCreatorSound {
    companion object {
        // A PCM16 magnitude / 32768 has at most 15 decimal places. Leave
        // room for the exact opening of a Files source.gain control and ','.
        private const val PREFIX = "{\"gain\":"
        const val LENGTH = 26
        private const val DECISION = PREFIX.length - 1
        private const val BYTE_OFFSET = 8
    }

    private val p = NexusCorpusProtocol
    private data class Window(val record: JSONObject, val memory: List<Double>, val response: List<Double>)
    private val windows = ArrayList<Window>()

    private fun measure(pcm: NexusCreatorExamples.Stereo, start: Int, n: Int, check: () -> Unit): List<Double> {
        val result = ArrayList<Double>()
        for (c in 0..1) {
            var sum = 0.0; var square = 0.0; var peak = 0.0; var variation = 0.0
            var previous = 0.0
            for (i in 0 until n) {
                if (i % 256 == 0) check()
                val x = pcm.channel(start + i, c).toDouble()
                sum += x
                square += x * x
                peak = max(peak, abs(x))
                if (i > 0) variation += abs(x - previous)
                previous = x
            }
            result.add(sum / n)
            result.add(sqrt(square / n))
            result.add(peak)
            result.add(variation / (n - 1))
        }
        return result
    }

    fun capture(sha: String, data: ByteArray, count: Int, check: () -> Unit,
                emit: (List<Number>, List<Number>) -> Unit) {
        check()
        require(data.size in 44..4_194_304 && p.hex(MessageDigest.getInstance("SHA-256").digest(data)) == sha)
        NexusCreatorExamples.audio(data, count, check, emit = emit, stereo = { pcm, i ->
            require(windows.size < NexusCreatorCurriculum.STEPS)
            // Four chronological blocks up to 20 ms each condition the next
            // block. Short originals narrow the clock; no resampling/padding.
            val hop = minOf(pcm.hz / 50, pcm.frames / 5)
            val extent = hop * 4
            val span = pcm.frames - extent - hop
            val start = if (count == 1) span / 2 else (span.toLong() * i / (count - 1)).toInt()
            val cut = start + extent
            val memory = (0..3).flatMap { measure(pcm, start + hop * it, hop, check) }
            val response = measure(pcm, cut, hop, check)
            val record = JSONObject().put("sourceSha256", sha).put("sampleRate", pcm.hz)
                .put("sourceChannels", pcm.channels).put("sourceFrames", pcm.frames)
                .put("firstFrame", start).put("blockFrames", hop).put("targetStart", cut)
            windows.add(Window(record, memory, response))
            cut - 16 // original causal continuation and codec share the last observed 16 frames
        })
    }

    private fun tensor(shape: List<Int>, values: List<Number>, dtype: String = "f32le"): JSONObject {
        require(shape.fold(1, Int::times) == values.size && values.all { it.toFloat().isFinite() })
        return JSONObject().put("shape", JSONArray(shape)).put("dtype", dtype).put("values", JSONArray(values))
    }

    fun bind(source: JSONObject, samples: JSONArray) {
        require(windows.size == samples.length() && windows.isNotEmpty())
        val spec = source.getJSONObject("ownedArchitecture")
        require(spec.getString("profile") == "E05" && spec.getInt("input_channels") == 2 &&
            spec.getInt("context_width") == 8 && spec.getInt("width") == NexusCreatorCurriculum.WIDTH &&
            spec.getInt("vocabulary") == NexusCreatorCurriculum.VOCAB)
        val manifest = JSONArray()
        for ((i, row) in windows.withIndex()) {
            val sample = samples.getJSONObject(i)
            val evidence = sample.getJSONArray("evidence")
            require(evidence.length() == 1 && evidence.getString(0) == row.record.getString("sourceSha256") &&
                row.record.getInt("sampleRate") == spec.getInt("sample_rate"))
            manifest.put(row.record)
            val magnitude = max(row.response[2], row.response[6])
            val gain = BigDecimal.valueOf(magnitude).stripTrailingZeros().toPlainString()
            val literal = PREFIX + gain + ","
            require(literal.length <= LENGTH)
            // Native ByteTokenizer, no merges. Right padding never predicts
            // a value. Train on digits, decimal point and the real delimiter,
            // not the constant syntax of the control or an invented note.
            val tokens = List(LENGTH) { j -> if (j < literal.length - 1) literal[j].code + BYTE_OFFSET else 0 }
            val labels = List(LENGTH) { j ->
                if (j >= DECISION && j + 1 < literal.length) literal[j + 1].code + BYTE_OFFSET else -100
            }
            // Only the row BEFORE the first digit may predict the response.
            // Later teacher-forced digits would reveal the future peak.
            val response = List(LENGTH * 8) { j -> if (j / 8 == DECISION) row.response[j % 8] else 0.0 }
            val valid = List(LENGTH * 8) { j -> if (j / 8 == DECISION) 1 else 0 }
            sample.getJSONObject("fields")
                .put("scoreTokens", tensor(listOf(1,LENGTH), tokens, "int32"))
                .put("scoreLabels", tensor(listOf(1,LENGTH), labels))
                .put("scoreMemory", tensor(listOf(1,4,8), row.memory))
                .put("scoreTarget", tensor(listOf(1,LENGTH,8), response))
                .put("scoreValid", tensor(listOf(1,LENGTH,8), valid))
        }
        source.put("scoreWindows", manifest).put("sequenceRoot", "structure")
            .put("scoreControl", "observed-pcm16-stereo-peak-envelope/1")
            .put("contextEncoding", "per-channel-mean-rms-peak-absolute-change/1")
    }

    fun objectives(stage: JSONObject) {
        stage.getJSONObject("inputs").put("tokens", "scoreTokens").put("native", "scoreMemory")
        stage.getJSONArray("objectives")
            .put(JSONObject().put("kind", "cross_entropy").put("weight", 1)
                .put("output", "scoreLogits").put("target", "scoreLabels")
                .put("class_axis", 2).put("ignore_index", -100))
            .put(JSONObject().put("kind", "mse").put("weight", 1)
                .put("output", "scoreResponse").put("target", "scoreTarget").put("validity", "scoreValid"))
    }
}
