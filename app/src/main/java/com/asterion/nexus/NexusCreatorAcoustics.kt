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
        val sha: String, val hz: Int, val channels: Int, val frames: Long, val split: Long,
        val prefix: FloatArray, val following: FloatArray,val projection:JSONObject?=null
    )
    private val windows = ArrayList<Window>()
    private val descriptors = ArrayList<NexusVoiceWindowSelection.Descriptor>()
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
            windows.add(Window(expected, hz, channels, frames.toLong(), split.toLong(),
                FloatArray(n) { mix(split - n + it) }, FloatArray(n) { mix(split + it) }))
            split - 16
        }, emit)
    }

    /** Exact audio observations from the owner's actual original (or its
     * verified decoded PCM representation). One shared analysis clock lets
     * an explicitly selected mixed-rate group teach the same acoustic head.
     * Only measured intervals are used; no silence, continuation or phone
     * labels are invented. The input's original/decoded clocks stay signed. */
    fun captureObserved(expected:String,frames:Long,projection:JSONObject,count:Int,check:()->Unit,
                        read:(Long)->Float,emit:(List<Number>,List<Number>)->Unit,diverse:Boolean=false){
        val hz=48_000
        require(p.sha.matches(expected)&&frames>=32&&count in 1..NexusCreatorCurriculum.STEPS)
        require(projection.getString("originalSha256")==expected&&projection.getLong("observedFrames")==frames&&
            projection.getInt("observedRate")==hz)
        require(windows.isEmpty()||windows.first().hz==hz&&windows.first().projection!=null)
        val n=minOf(4096L,(frames-2)/(2*stride)*stride).toInt()
        val first=maxOf(16,n).toLong()+2;val span=frames-n-first
        require(n>=12&&span>=0){"The actual recording is too short for an acoustic context pair."}
        fun sample(at:Long):Float{require(at in 0 until frames);return read(at).also{require(it.isFinite()&&it in -1f..1f)}}
        for(i in 0 until count){
            check();require(windows.size<NexusCreatorCurriculum.STEPS)
            val selected=if(diverse){
                val chosen=NexusVoiceWindowSelection.chooseDiverse(first,span,n,count,i,descriptors,check,::sample)
                descriptors.add(chosen.descriptor)
                NexusVoiceWindowSelection.Choice(chosen.split,chosen.witness)
            }else NexusVoiceWindowSelection.choose(first,span,n,count,i,check,::sample)
            val split=selected.split;val base=split-16
            // The context/prediction tensors still use only their exact
            // adjacent windows. A separate observed interval retains honest
            // acoustic/prosody measurements for later alignment, not labels.
            val intervalFirst=maxOf(0L,split-2400L);val intervalEnd=minOf(frames,split+2400L)
            val measurement=NexusVoiceProsodyObservation.measure(FloatArray((intervalEnd-intervalFirst).toInt()){sample(intervalFirst+it)},hz)
            val observed=p.copy(projection).put("observedAcoustics",measurement.put("firstFrame",intervalFirst).put("endFrame",intervalEnd))
                .put("windowSelection",selected.witness)
            windows.add(Window(expected,hz,1,frames,split,
                FloatArray(n){sample(split-n+it)},FloatArray(n){sample(split+it)},observed))
            val x=ArrayList<Number>();val y=ArrayList<Number>()
            for(j in base until split){
                x.add(hz/192000f);x.add(sample(j));x.add(sample(j-1));x.add(sample(j-2));y.add(sample(j+1))
            }
            for(j in base until split)x.add(sample(j))
            emit(x,y)
        }
    }

    fun observedCodecExtent():Int?=windows.takeIf{it.isNotEmpty()&&it.all{w->w.projection!=null}}?.minOf{it.prefix.size}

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
            if(window.projection!=null)fields.put("media",tensor(listOf(1,1,n)).put("values",JSONArray(prefix)))
            fields.put("laterAcoustics", tensor(listOf(1, n / stride, width)).put("values", target))
            manifest.put(JSONObject().put("sourceSha256", window.sha).put("sampleRate", window.hz)
                .put("sourceFrames", window.frames).put("sourceChannels", window.channels)
                .put("firstFrame", window.split - n).put("frames", n).put("targetStart", window.split)
                .apply{window.projection?.let{put("actualOriginalProjection",it)}})
        }
        source.put("acousticWindows", manifest).put("acousticEntry", "voice.transcription.context")
            .put("acousticSampling",if(windows.first().projection==null)"pcm16-channel-mean-next-block-samples-and-deltas/1"
                else "verified-original-observed-mono-48khz-next-block-samples-and-deltas/1")
        return n
    }

    fun bindStudio(samples:JSONArray,source:JSONObject,template:JSONObject){
        // Fixed shared production tensor geometry. Multiple genuine adjacent
        // windows are retained; unsupported short recordings are not padded.
        val n=4096
        require(windows.size==samples.length()&&windows.isNotEmpty())
        val manifest=JSONArray()
        val spectral=if(template.has("projection"))NexusVoiceSpectralObservation(template)else null
        for((i,w) in windows.withIndex()){
            require(w.prefix.size>=n&&w.following.size>=n&&w.projection!=null)
            val sample=samples.getJSONObject(i)
            require(sample.getJSONArray("evidence").getString(0)==w.sha)
            val future=w.following.take(n)
            sample.put("fields",JSONObject()
                .put("media",tensor(listOf(1,1,n)).put("values",JSONArray(w.prefix.takeLast(n))))
                .put("time",tensor(listOf(1)).put("values",JSONArray(listOf(0))))
                .put("native_mask",tensor(listOf(1,1,1,4)).put("values",JSONArray(listOf(1,1,1,1))))
                .put("future",tensor(listOf(1,1,n)).put("values",JSONArray(future)))
                .put("futureDeltaTarget",tensor(listOf(1,1,n-1)).put("values",JSONArray((1 until n).map{future[it]-future[it-1]}))))
            spectral?.bind(sample.getJSONObject("fields"),w.prefix.takeLast(n).toFloatArray(),future.toFloatArray())
            manifest.put(JSONObject().put("sourceSha256",w.sha).put("sampleRate",w.hz)
                .put("sourceFrames",w.frames).put("sourceChannels",w.channels).put("firstFrame",w.split-n)
                .put("frames",n).put("targetStart",w.split).put("actualOriginalProjection",w.projection))
        }
        source.put("acousticWindows",manifest)
        if(spectral!=null)source.put("spectralObservation","exact-authored-q20-magnitude-and-envelope/1")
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
