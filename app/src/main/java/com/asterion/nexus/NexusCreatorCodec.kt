package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Exact composition of Files portable.codec_encode and codec_decode with
 * networks.MediaCodec's convolution/normalization slots. Encoder and decoder
 * share a real latent edge; the reconstruction loss reaches both. These short
 * windows cover sample reconstruction, not long-form spectral qualification.
 */
internal class NexusCreatorCodec(val profile: String) {
    companion object {
        val supported = setOf("E01", "E02", "E04", "E05", "E06")
        const val FRAMES = 4
        const val SIDE = 8
    }
    private val image = profile == "E01" || profile == "E02"
    private val channels = when (profile) { "E06" -> 1; "E05" -> 2; else -> 4 }
    private val animation = profile == "E04"
    private var voiceExtent=16
    private val spatial get() = when {
        animation -> listOf(FRAMES, SIDE, SIDE)
        image -> listOf(SIDE, SIDE)
        profile=="E06" -> listOf(voiceExtent)
        else -> listOf(16)
    }
    private val axes = spatial.size
    private val mediaShape get() = listOf(1, channels) + spatial
    private val hidden = 8
    private val latent = 4
    private val half get() = spatial.map { it / 2 }
    val member = when (profile) { "E05" -> "audio"; "E06" -> "waveform"; else -> "" }
    private val prefix = "parameter/" + if (member.isEmpty()) "codec." else member + ".codec."
    private var sampleRate: Int? = null
    // Axis 2 is time, not height, for E04. A delta never crosses a
    // window, channel or archive boundary. The original clock stays signed.
    private val differences = when {
        animation -> mapOf(2 to "dt")
        image -> mapOf(2 to "dy", 3 to "dx")
        else -> emptyMap()
    }
    val responses = listOf("reconstruction") + differences.values
    fun configureObservedVoiceExtent(frames:Int){
        require(profile=="E06"&&frames in 12..4096&&frames%4==0)
        voiceExtent=frames
    }
    fun architecture(): JSONObject = JSONObject().put("profile", profile)
        .put("width", 16).put("depth", 1).put("heads", 2).put("latent_channels", latent)
        .put("codec_widths", JSONArray(listOf(hidden))).put("context_width", 8).put("vocabulary", 264)
        .put("window", 256).put("memory_slots", 32).put("input_channels", channels)
        .put("sample_rate", if (image || animation) 48000 else checkNotNull(sampleRate))
        .put("region_classes", 256).put("instances", 128).put("landmarks", 64)
        .put("source_audio_channels", 2).put("version", 1)

    private fun tensor(shape: List<Int>) = JSONObject().put("shape", JSONArray(shape)).put("dtype", "f32le")
    private fun values(shape: List<Int>, data: List<Number>): JSONObject {
        require(data.size == shape.fold(1, Int::times) && data.all { it.toFloat().isFinite() })
        return tensor(shape).put("values", JSONArray(data))
    }
    private fun differenceShape(axis: Int) = mediaShape.mapIndexed { i, n -> if (i == axis) n - 1 else n }

    /** The extra data are directly measured clean channel-major originals,
     * not decoder predictions, noisy state or a second media authority. */
    fun bind(fields: JSONObject, clean: List<Number>, source: List<Number>) {
        if (!image && !animation) {
            val hz = (source.first().toDouble() * 192000).roundToInt()
            require(hz in 8000..192000 && (sampleRate == null || sampleRate == hz)) {
                "One waveform codec cannot silently change its sample clock"
            }
            sampleRate = hz
        }
        fields.put("media", values(mediaShape, clean))
        for ((axis, port) in differences) {
            val axisLength = spatial[axis - 2]
            val stride = mediaShape.drop(axis + 1).fold(1, Int::times)
            val changes = ArrayList<Number>()
            for (i in clean.indices) if (i / stride % axisLength < axisLength - 1)
                changes.add(clean[i + stride].toFloat() - clean[i].toFloat())
            fields.put(port, values(differenceShape(axis), changes))
        }
    }

    /** Assembly uses a separate codec. slot prefix from the continuation
     * study; it cannot bind to or borrow another profile's parameters. */
    fun append(graph: JSONObject, declarations: JSONObject) {
        val edges = graph.getJSONObject("parameters")
        val nodes = graph.getJSONArray("nodes")
        val ports = graph.getJSONObject("outputs")
        graph.getJSONObject("inputs").put("media", tensor(mediaShape))
        val spatialHidden = listOf(1, hidden) + half
        val latentShape = listOf(1, latent) + half
        fun param(slot: String, shape: List<Int>, init: JSONObject): String {
            val id = prefix + slot
            require(!declarations.has(id) && !edges.has(id))
            declarations.put(id, tensor(shape).put("trainable",true).put("initializer",init))
            edges.put(id, tensor(shape))
            return id
        }
        fun node(op: String, args: List<String>, shape: List<Int>, attributes: JSONObject = JSONObject()): String {
            val id = "codec/" + nodes.length().toString().padStart(8, '0')
            nodes.put(JSONObject().put("id",id).put("op",op).put("shape",JSONArray(shape))
                .put("inputs",JSONArray(args)).put("attrs",attributes))
            return id
        }
        fun init(value: Int) = JSONObject().put("kind","constant").put("value",value)
        fun conv(x: String, slot: String, inChannels: Int, outShape: List<Int>, kernel: Int,
                 stride: Int = 1, padding: Int = 0, transpose: Boolean = false): String {
            val outChannels = outShape[1]
            val dims = (if (transpose) listOf(inChannels, outChannels) else listOf(outChannels, inChannels)) +
                List(axes) { kernel }
            val scale = sqrt(6.0 / ((inChannels + outChannels) * dims.drop(2).fold(1, Int::times)))
            val w = param(slot + ".weight", dims, JSONObject().put("kind","uniform").put("low",-scale).put("high",scale))
            val b = param(slot + ".bias", listOf(outChannels), init(0))
            return node(if (transpose) "conv_transpose" else "conv", listOf(x,w,b), outShape,
                JSONObject().put("stride",JSONArray(List(axes) { stride })).put("padding",JSONArray(List(axes) { padding })))
        }
        fun residual(x: String, slot: String): String {
            fun normalize(input: String, name: String): String {
                val weight = param(slot + name + ".weight", listOf(hidden), init(1))
                val bias = param(slot + name + ".bias", listOf(hidden), init(0))
                val norm = node("group_norm", listOf(input,weight,bias), spatialHidden,
                    JSONObject().put("epsilon",1e-5).put("groups",hidden))
                return node("silu", listOf(norm), spatialHidden)
            }
            val first = conv(normalize(x,".norm1"), slot + ".first", hidden, spatialHidden, 3, padding = 1)
            val second = conv(normalize(first,".norm2"), slot + ".second", hidden, spatialHidden, 3, padding = 1)
            return node("add", listOf(x, second), spatialHidden)
        }
        val down = conv("media", "encoder.0", channels, spatialHidden, 4, stride = 2, padding = 1)
        val encoded = conv(residual(down, "encoder.1"), "encoder.2", hidden, latentShape, 1)
        val initial = conv(encoded, "decoder.0", latent, spatialHidden, 1)
        val output = conv(residual(initial, "decoder.1"), "decoder.2", hidden, mediaShape,
            4, stride = 2, padding = 1, transpose = true)
        ports.put("reconstruction", output)
        for ((axis, port) in differences) {
            val shape = differenceShape(axis)
            fun slice(offset: Int) = node("slice", listOf(output), shape, JSONObject().put("shape",JSONArray(shape))
                .put("start",JSONArray(List(shape.size) { i -> if (i == axis) offset else 0 })))
            val difference = node("sub", listOf(slice(1),slice(0)), shape)
            ports.put(port, difference)
        }
        graph.put("owned_architecture", NexusCorpusProtocol.digest(architecture()))
    }

    fun objectives(rows: JSONArray) {
        for (port in responses) rows.put(JSONObject().put("output",port).put("kind","l1").put("weight",1)
            .put("target",if (port == "reconstruction") "media" else port))
    }
}
