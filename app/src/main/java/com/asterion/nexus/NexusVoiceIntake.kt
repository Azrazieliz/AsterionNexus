package com.asterion.nexus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

/** E06 accepts signed local supervision, never caller programs or
 * guessed speech. The three media pages leave all PCM projection to Files. */
internal object NexusVoiceIntake {
    const val ASSET = "asterion/voice-graphs-v1.json"
    const val TEMPLATE = "ee9274bb5dd644d5eb874c305a17cce7a96b5e338f607c44376190bd9be22c66"
    const val GRAPH_BYTES = 219658
    const val FRAMES = 1536
    const val WAVE_BYTES = 44 + FRAMES * 4
    /** Exact selected signed graph profiles. The legacy experiment stays
     * reopenable. The library production topology shares the acquired 48 kHz
     * acoustic/codec parameter dimensions and uses a one-second native window. */
    data class Topology(val asset:String,val sha:String,val graphBytes:Int,val rate:Int,val channels:Int,
                        val frames:Int,val phones:Int,val tokens:Int,val context:Int,val width:Int,
                        val latent:Int,val latentFrames:Int,val maximumSampleBytes:Int,val maximumObservationBytes:Int){
        val waveBytes:Int get()=44+frames*channels*2
    }
    val legacy=Topology(ASSET,TEMPLATE,GRAPH_BYTES,8000,2,FRAMES,4,384,512,4,2,768,1 shl 20,65536)
    val library=Topology("asterion/voice-graphs-library48k-v2.json","c7514afc8a12100cad82e70733c916f3a1eb6582ae174f8172cc6202211ba9fa",
        268857,48000,1,48000,32,1024,2048,8,4,24000,4 shl 20,3 shl 20)
    // A genuinely independent, directly authored higher-capacity topology.
    // Previously signed v1/v2 sheets still resolve their exact graph bytes.
    val studio=Topology("asterion/voice-graphs-studio48k-v3.json","7e3f9eeb7042d7be23250262ceffb66f147e7945a9d44c445f7e9bcb5b7f0889",
        1235753,48000,1,48000,32,1024,2048,128,16,1500,4 shl 20,3 shl 20)
    val concert=Topology("asterion/voice-graphs-concert48k-v1.json","c13c9551d46abd67522236fd9b8c768921a4da50cb6a98378954037641ac4f43",
        1626302,48000,1,48000,32,1024,2048,128,16,1500,4 shl 20,3 shl 20)
    val symphonic=Topology("asterion/voice-graphs-symphonic48k-v1.json","a93b44866d44f254c25f0d2472ae9f5ac76b65874c1a0503711c5d476535ecd2",
        1865092,48000,1,48000,32,1024,2048,128,16,1500,4 shl 20,3 shl 20)
    // Fresh deployable suffix source editions keep the same exact graph and
    // trainable tensor catalogue, but add an explicit observed-validity
    // objective. Approval pins are SHA-256 of decompressed canonical bytes.
    val studioSuffix=studio.copy(asset="asterion/voice-graphs-studio48k-v4.json.gz",
        sha="a6f859612d8d86ba1c2974298c46d2b67099ecdebaf3a3aaad21b58976032b21",graphBytes=1235857)
    val concertSuffix=concert.copy(asset="asterion/voice-graphs-concert48k-v2.json.gz",
        sha="20b7b53e0ab41d3f5f3d396ee606b7e937e05c493e901689e265e68263fe21d2",graphBytes=1626406)
    val symphonicSuffix=symphonic.copy(asset="asterion/voice-graphs-symphonic48k-v2.json.gz",
        sha="90432b136ac8d68d4c6bc04cd9ccdc0a5b828e3e07541cc435728afecc1ea139",graphBytes=1865196)
    val studioPitch=studioSuffix.copy(asset="asterion/voice-graphs-studio48k-v5.json.gz",
        sha="353abf0374c60e22b955fbf46d969b26c026498e2840f9dad3591ef7a50b4d4c",graphBytes=1235919)
    val concertPitch=concertSuffix.copy(asset="asterion/voice-graphs-concert48k-v3.json.gz",
        sha="9666d480d3c67658704c6ffbc758113fa7a69d3871c3e6877156e3489efd4379",graphBytes=1626468)
    val symphonicPitch=symphonicSuffix.copy(asset="asterion/voice-graphs-symphonic48k-v3.json.gz",
        sha="72f84e023fe446ac75092f05d9797ce915932acd244978e2f17e32fd5f67169e",graphBytes=1865258)
    val studioRelativePitch=studioPitch.copy(asset="asterion/voice-graphs-studio48k-v6.json.gz",
        sha="639eeced10fb8f8a466cde0cf8ba877ce73695b9d2be0535a2df3cdb41df98c6",graphBytes=1235928)
    val concertRelativePitch=concertPitch.copy(asset="asterion/voice-graphs-concert48k-v4.json.gz",
        sha="1a9b13c37168a77fc0b76c5de31975a387a4b8f37367e54c7b0e1287143b33b5",graphBytes=1626477)
    val symphonicRelativePitch=symphonicPitch.copy(asset="asterion/voice-graphs-symphonic48k-v4.json.gz",
        sha="29ffa5ccc8583c18af310d7b70329bdad5c5c6d3a5c07d0820302373403ef515",graphBytes=1865267)
    val studioSpectrum=studioRelativePitch.copy(asset="asterion/voice-graphs-studio48k-v7.json.gz",
        sha="3d98ab9ce8c0d2eed9fb8a0acf8e98f9cdb48c9ede54e69bb64a51a4be6be767",graphBytes=1235998)
    val concertSpectrum=concertRelativePitch.copy(asset="asterion/voice-graphs-concert48k-v5.json.gz",
        sha="f213169c2f30e755e4aa096e5317dc14afbcb51bbf8bac7396763c1afdc8c721",graphBytes=1626547)
    val symphonicSpectrum=symphonicRelativePitch.copy(asset="asterion/voice-graphs-symphonic48k-v5.json.gz",
        sha="d00e7f603b0e2d2b85ee4e69513242d303781a1347fccb773848fd62bf80aa04",graphBytes=1865337)
    val studioTail=studioSpectrum.copy(asset="asterion/voice-graphs-studio48k-v8.json.gz",
        sha="21490a8e145ed556161f6f0540239d498a561de753e35a882cff5e172b9cda0c",graphBytes=1236055)
    val concertTail=concertSpectrum.copy(asset="asterion/voice-graphs-concert48k-v6.json.gz",
        sha="6adab990c29fac315ff65f59bd7dd01e30d15db26aace817d1d450bc0e2e6ba2",graphBytes=1626604)
    val symphonicTail=symphonicSpectrum.copy(asset="asterion/voice-graphs-symphonic48k-v6.json.gz",
        sha="c6991e63fc72690e7d4c0759e4b0e28bdda10bc117001042f084bcab4cd3e44d",graphBytes=1865394)
    val studioSinging=studioTail.copy(asset="asterion/voice-graphs-studio48k-v9.json.gz",
        sha="541446252a648648f56a0d25621ede7f8edda567be2690ab0b0a1bbbf30ee8c1",graphBytes=1236127)
    val concertSinging=concertTail.copy(asset="asterion/voice-graphs-concert48k-v7.json.gz",
        sha="55eb51e714c0ea3e0c23a7402f1c8f9351e0631ead27f0354abc25bc57875fb1",graphBytes=1626676)
    val symphonicSinging=symphonicTail.copy(asset="asterion/voice-graphs-symphonic48k-v7.json.gz",
        sha="deea5ded4bca2522883f782c54410034777eca8968342ce68eca3c7c10b14f4d",graphBytes=1865466)
    val studioScored=studioSinging.copy(asset="asterion/voice-graphs-studio48k-v10.json.gz",
        sha="74cb6e43c725c8d3ae11b0b7e1aa9a31cd3abb21322a6398ba3077fb69c4ef87",graphBytes=1236209)
    val concertScored=concertSinging.copy(asset="asterion/voice-graphs-concert48k-v8.json.gz",
        sha="1bd9eebc8be96909e1ba3af25efc838d1f2fff790ba6f860f7adc4ffea95cb2b",graphBytes=1626757)
    val symphonicScored=symphonicSinging.copy(asset="asterion/voice-graphs-symphonic48k-v8.json.gz",
        sha="41da3f67d30478a2a24129446eb2b9ce5742c1947c5bf46ec5909624ef6652d6",graphBytes=1865547)
    val orchestralScored=symphonicScored.copy(asset="asterion/voice-graphs-orchestral48k-v1.json.gz",
        sha="e0d9f95b718b4c6cad82bfed771d0e3884e318697ebb2a074678a52db9e159e4",graphBytes=2069935)
    val studioLexical=studioScored.copy(asset="asterion/voice-graphs-studio48k-v11.json.gz",
        sha="341d6483bef9703c782501c4e2f73aa771e2d881bce982b840d4920db23cada4",graphBytes=1236285)
    val concertLexical=concertScored.copy(asset="asterion/voice-graphs-concert48k-v9.json.gz",
        sha="0eb0e728e3d39680b693aeb773de11b836d95d6cbf885dbb51a860ba6e8e7947",graphBytes=1626833)
    val symphonicLexical=symphonicScored.copy(asset="asterion/voice-graphs-symphonic48k-v9.json.gz",
        sha="bfdd66c1fad53686451c61c9d43faac2733f414686a386dd017932570ca79e94",graphBytes=1865623)
    val orchestralLexical=orchestralScored.copy(asset="asterion/voice-graphs-orchestral48k-v2.json.gz",
        sha="0a432e7f43f4d95805e0ec1d054785001dcd39e26f3eefdabeae5b9902f9b79c",graphBytes=2070011)
    // Identical acquired graph tensors, a new optional native delivery-controller source.
    val studioDelivery=studioLexical.copy(asset="asterion/voice-graphs-studio48k-v11-delivery.json.gz",
        sha="6c406db365e5864c1d6159dde8a405bf3ad0e0c0b79fc5df8e90df9caa355b95",graphBytes=1236352)
    val concertDelivery=concertLexical.copy(asset="asterion/voice-graphs-concert48k-v9-delivery.json.gz",
        sha="1ab8e73e836a58fdbf5e009d05da26acba35e3c49447ec67a8aa76d53e301b93",graphBytes=1626900)
    val symphonicDelivery=symphonicLexical.copy(asset="asterion/voice-graphs-symphonic48k-v9-delivery.json.gz",
        sha="572ae4bd44ee8753e26e9aecc2ccba90c52171a97f8e7b7e7b1afdc805e8b113",graphBytes=1865690)
    val orchestralDelivery=orchestralLexical.copy(asset="asterion/voice-graphs-orchestral48k-v2-delivery.json.gz",
        sha="30a7fc6203d533eac248a32c27cfab1b3ec9e1b8415f3402507d215654702d6e",graphBytes=2070078)
    val concertMixedCodec=concertDelivery.copy(asset="asterion/voice-graphs-concert48k-v9-mixed-codec.json.gz",
        sha="9ab4f87c589c5c6370d985c0e6b14d9cd2f06b221b832e015405a38f5bf4f4b2",graphBytes=1626993)
    val orchestralMixedCodec=orchestralDelivery.copy(asset="asterion/voice-graphs-orchestral48k-v2-mixed-codec.json.gz",
        sha="1aedde01183685dc262c4f1b2d08a98bcbd2746f752330551a8201515deadeb5",graphBytes=2070171)
    val studioMixedCodec=studioDelivery.copy(asset="asterion/voice-graphs-studio48k-v11-mixed-codec.json.gz",
        sha="73081b6381d5d5fdd8b2f2fa1b3a9304661f78666e7f472aa4c1e97bcb063372",graphBytes=1236445)
    val symphonicMixedCodec=symphonicDelivery.copy(asset="asterion/voice-graphs-symphonic48k-v9-mixed-codec.json.gz",
        sha="146b19022e8da951376dd82a9f85d8ad6aea8156f5a9e1698b891367e118e1f1",graphBytes=1865783)
    val mixedCodecTiers=listOf(studioMixedCodec,concertMixedCodec,symphonicMixedCodec,orchestralMixedCodec)
    val studioTiers=listOf(studio,concert,symphonic,studioSuffix,concertSuffix,symphonicSuffix,studioPitch,concertPitch,symphonicPitch,studioRelativePitch,concertRelativePitch,symphonicRelativePitch,studioSpectrum,concertSpectrum,symphonicSpectrum,studioTail,concertTail,symphonicTail,studioSinging,concertSinging,symphonicSinging,studioScored,concertScored,symphonicScored,orchestralScored,studioLexical,concertLexical,symphonicLexical,orchestralLexical,studioDelivery,concertDelivery,symphonicDelivery,orchestralDelivery)+mixedCodecTiers
    val modernTiers=listOf(library)+studioTiers
    data class Capacity(val parameters:Long,val minimumWorkspace:Long){
        val checkpointBytes get()=Math.multiplyExact(parameters,20L)
        val additionalRollbackBytes get()=checkpointBytes
        fun fits(storage:Long,memory:Long)=storage>=Math.addExact(checkpointBytes,additionalRollbackBytes)&&memory>=minimumWorkspace
    }
    fun capacity(top:Topology):Capacity?=when(top){
        orchestralScored,orchestralLexical,orchestralDelivery,orchestralMixedCodec->Capacity(8_946_476_622L,2L shl 30)
        concert,concertSuffix,concertPitch,concertRelativePitch,concertSpectrum,concertTail,concertSinging,concertScored,concertLexical,concertDelivery,concertMixedCodec->Capacity(1_061_282_126L,512L shl 20)
        symphonic,symphonicSuffix,symphonicPitch,symphonicRelativePitch,symphonicSpectrum,symphonicTail,symphonicSinging,symphonicScored,symphonicLexical,symphonicDelivery,symphonicMixedCodec->Capacity(2_208_910_414L,768L shl 20)
        else->null
    }
    fun directTier(storage:Long,memory:Long)=listOf(orchestralMixedCodec,symphonicMixedCodec,concertMixedCodec).firstOrNull{capacity(it)?.fits(storage,memory)==true}?:studioMixedCodec

    fun topology(sha:String)=(listOf(legacy)+modernTiers).singleOrNull{it.sha==sha}?:error("Unknown owned Voice acquisition topology.")
    const val STEPS = 16
    const val SLICE = 4
    private val p = NexusCorpusProtocol
    val roles = listOf("phonology", "singing-score", "singing-alignment", "vocal-identity-construction",
        "speech-transcription", "acoustic-alignment", "performance", "waveform-codec", "waveform-flow")
    /** The existing native schedule is cyclic in exact stage order. A
     * detached flow lesson must see a committed codec checkpoint, and both
     * spoken/song codec roots must have been visited before the target for
     * each enrolled flow root. Compute the minimum complete course from
     * actual roster counts and signed checkpoint interval, not a demo cap. */
    internal fun minimumMixedCourse(checkpoint:Int,spokenFlow:Boolean,spokenPerformance:Boolean=false):Int{
        require(!spokenPerformance||spokenFlow)
        val count=roles.size+if(spokenPerformance)1 else 0
        val codec=roles.indexOf("waveform-codec");val flow=roles.indexOf("waveform-flow")
        require(checkpoint>0&&flow/checkpoint*checkpoint>codec){"The checkpoint interval must commit the first codec lesson before any flow target."}
        var codecVisits=0;var flowVisits=0
        val delivered=BooleanArray(if(spokenFlow)2 else 1)
        var step=0
        while(!delivered.all{it}){
            if(step%count==codec)codecVisits++
            if(step%count==flow){
                val boundary=step/checkpoint*checkpoint
                // Codec visits through the last committed slice, not the
                // current slice's uncommitted updates.
                val committed=if(boundary>codec)(boundary-1-codec)/count+1 else 0
                if(committed>=2)delivered[flowVisits%delivered.size]=true
                flowVisits++
            }
            step=Math.addExact(step,1)
        }
        require(codecVisits>=2)
        return step
    }
    data class Source(val reference: String, val wave: ByteArray)
    data class Parent(val job:String,val request:String,val checkpoint:String){
        init{require(p.uuid.matches(job)&&p.sha.matches(request)&&p.sha.matches(checkpoint))}
        fun wire()=JSONObject().put("job",job).put("requestSha256",request).put("checkpointSha256",checkpoint)
        companion object{fun read(row:JSONObject)=Parent(row.getString("job"),row.getString("requestSha256"),row.getString("checkpointSha256"))}
    }
    data class Pin(val job: String, val binding: String, val speech: String, val singing: String,val parent:Parent?=null)
    private data class Bank(val pin: Pin, val pages: JSONArray, val assets: JSONObject, val roots: JSONArray)

    fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun frames(raw: ByteArray, sung: Boolean,top:Topology): Int {
        val stride=top.channels*2
        require(raw.size in (44+stride)..top.waveBytes && (raw.size - 44) % stride == 0 && expectedWindow(raw,sung,top))
        val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(s: String) = s.all { b.get().toInt() == it.code }
        require(tag("RIFF") && b.int == raw.size - 8 && tag("WAVEfmt ") && b.int == 16 &&
            b.short.toInt() == 1 && b.short.toInt() == top.channels && b.int == top.rate && b.int == top.rate*stride &&
            b.short.toInt() == stride && b.short.toInt() == 16 && tag("data") && b.int == raw.size - 44)
        return (raw.size - 44) / stride
    }

    private fun expectedWindow(raw:ByteArray,sung:Boolean,top:Topology)=!sung||raw.size==top.waveBytes

    private fun exact(value: JSONObject, vararg fields: String) {
        require(value.keys().asSequence().toSet() == fields.toSet())
    }

    private fun field(shape: List<Int>, values: JSONArray, index: Boolean): JSONObject {
        require(values.length() == shape.fold(1, Int::times))
        for (i in 0 until values.length()) {
            val value = values.get(i)
            require(if (index) (value is Int || value is Long) && (value as Number).toLong() in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
                else value is Number && value.toDouble().isFinite() && value.toFloat().isFinite())
        }
        return JSONObject().put("shape", JSONArray(shape)).put("dtype", if (index) "int32" else "f32le")
            .put("values", values)
    }

    /** The native verifier reconstructs the exact signed UTF-8 envelope.
     * Teacher bytes must not be reserialized through JSONObject. */
    private fun sequence(raw: String, role: String,top:Topology): JSONObject {
        val pair = Json.parseToJsonElement(raw).jsonObject
        val context = pair.getValue("captured_context").jsonObject
        val label = pair.getValue("value").jsonObject
        require(context.isNotEmpty() && label.isNotEmpty() && context != label)
        require(raw == "{\"captured_context\":" + context + ",\"component\":\"" + role + "\",\"value\":" + label + "}")
        fun tokens(value: String) = p.utf8(value).map { (it.toInt() and 255) + 8 }
        fun literal(data: List<Int>, n: Int, fill: Int = 0): JSONObject {
            require(data.size <= n)
            return field(listOf(1, n), JSONArray(data + List(n - data.size) { fill }), true)
        }
        val answer = tokens(label.toString())
        return JSONObject().put("brief_tokens", literal(listOf(1) + tokens(context.toString()) + 2, top.context))
            .put("tokens", literal(listOf(1) + answer, top.tokens))
            .put("targets", literal(answer + 2, top.tokens, -100))
    }

    internal fun controls(raw: String, component: String, wave: String, phones: Set<Int>, hop: Int,top:Topology): JSONObject {
        val doc = JSONObject(raw)
        exact(doc, "schema", "component", "waveSha256", "observations")
        val derived = doc.get("schema") == "asterion.voice-flow-source/1"
        val measuredPerformance = doc.get("schema") == "asterion.voice-performance-source/1"
        require((doc.get("schema") == "asterion.voice-controls/1" ||
            (derived && component == "waveform-flow" && top in modernTiers) ||
            (measuredPerformance && component == "performance" && top in modernTiers)) &&
            doc.get("component") == component && doc.get("waveSha256") == wave)
        val measured = doc.getJSONObject("observations")
        val spelling = Json.parseToJsonElement(raw).jsonObject.getValue("observations").jsonObject
        val result = JSONObject()
        fun bind(name: String, vararg dims: Int) {
            val values = measured.getJSONArray(name)
            // Signed control fields and staged sample numerics must match
            // exactly, including integral versus floating-point identity.
            require(Json.parseToJsonElement(p.canonical(values)) == spelling.getValue(name))
            result.put(name, field(dims.toList(), values, name in setOf("phones", "brief_tokens", "register")))
        }
        bind("phones", 1, top.phones)
        bind("brief_tokens", 1, top.context)
        val performance = component == "performance"
        if (measuredPerformance) {
            // Human/source annotations describe articulation and score. Native
            // measures actual pitch, duration and acoustic features from the
            // enrolled recording. No hand-prepared feature or target matrix.
            for(name in listOf("start","end","voiced","effort","register","note_hz"))bind(name,1,top.phones)
        } else if (performance) {
            for (name in listOf("log_duration", "phone_valid", "log_hz", "voiced", "effort", "register",
                "observed_log_note_ratio", "note_valid")) bind(name, 1, top.phones)
            bind("acoustic", 1, top.phones, top.width)
            bind("acoustic_valid", 1, top.phones, top.width)
        } else {
            bind("start", 1, top.phones)
            bind("end", 1, top.phones)
            bind("identity", 1, top.phones, top.width)
            // The compact form retains only genuinely observed conditions.
            // Native obtains the velocity from the enrolled waveform and its
            // currently acquired codec, not externally prepared latent arrays.
            if (!derived) {
                bind("time", 1)
                for (name in listOf("source", "state", "target_velocity")) bind(name, 1, top.latent, top.latentFrames)
            }
        }
        require(measured.length() == result.length())
        val ids = measured.getJSONArray("phones")
        var padded = false
        var last = 0.0
        for (i in 0 until top.phones) {
            val id = ids.getInt(i)
            require(if (id == 0) i != 0 else !padded && id in phones)
            padded = padded || id == 0
            if (performance && !measuredPerformance) {
                require(measured.getJSONArray("phone_valid").getDouble(i) == if (padded) 0.0 else 1.0)
            } else if (!padded) {
                val start = measured.getJSONArray("start").getDouble(i)
                val end = measured.getJSONArray("end").getDouble(i)
                require(start >= last && end > start && end * hop <= top.frames)
                last = end
            }
        }
        return result
    }

    private fun open(inputs: List<Source>, permit: NexusVoiceApproval,parent:Parent?=null): Bank {
        require(inputs.size == 2 && inputs.map { it.reference }.distinct().size == 2)
        val speech = inputs[0]
        val sung = inputs[1]
        val top=permit.topology
        require(parent==null||top in modernTiers)
        val extent = frames(speech.wave, false,top)
        frames(sung.wave, true,top)
        require(hash(speech.wave) == permit.speech && hash(sung.wave) == permit.singing)
        val catalog = JSONObject()
        val pages = JSONArray()
        val roots = linkedSetOf(permit.speech, permit.singing)
        val speechHex = p.hex(speech.wave)
        val singingHex = p.hex(sung.wave)
        for ((i, role) in roles.withIndex()) {
            val page = JSONObject().put("stage", "stage-$i")
            val evidence = JSONArray()
            if (i == 7) {
                evidence.put(permit.singing)
                page.put("voice", JSONObject().put("waveHex", singingHex))
            } else {
                val raw = permit.observations.getValue(role)
                val sha = p.digest(raw)
                require(roots.add(sha))
                if (i == 4 || i == 5) {
                    val doc = JSONObject(raw)
                    require(doc.get("schema") == "asterion.voice-observation/1" && doc.get("waveSha256") == permit.speech)
                    if (i == 4) {
                        exact(doc, "schema", "waveSha256", "transcription")
                        val observed = doc.getJSONObject("transcription")
                        val text = observed.get("text") as String
                        require(text.isNotBlank() && p.utf8(p.canonical(observed)).size < top.tokens)
                        val events = observed.getJSONArray("events")
                        require(events.length() > 0)
                        var previous = 0
                        for (j in 0 until events.length()) {
                            val event = events.getJSONObject(j)
                            val first = p.integer(event, "startSample", previous.toLong(), extent.toLong() - 1).toInt()
                            p.integer(event, "endSample", first.toLong() + 1, extent.toLong())
                            previous = first
                        }
                    } else {
                        exact(doc, "schema", "waveSha256", "phones")
                        val ids = doc.getJSONArray("phones")
                        require(ids.length() in 1..top.phones && (0 until ids.length()).all { (ids.get(it) as Int) in permit.phones })
                    }
                    evidence.put(permit.speech).put(sha)
                    page.put("voice", JSONObject().put("waveHex", speechHex).put("annotationUtf8", raw))
                } else {
                    evidence.put(sha)
                    catalog.put(sha, raw)
                    page.put("fields", if (i < 4) sequence(raw, role,top)
                        else controls(raw, role, permit.singing, permit.phones, permit.hop,top))
                }
            }
            pages.put(page.put("evidence", evidence))
            if(i==7&&top in mixedCodecTiers){
                // The ordinary codec now learns the same verified spoken
                // original that drives transcription/alignment. Its native
                // target support comes from the real WAV clock, not padding.
                pages.put(JSONObject().put("stage","stage-$i").put("evidence",JSONArray(listOf(permit.speech)))
                    .put("voice",JSONObject().put("waveHex",speechHex)))
            }
        }
        val voice = JSONObject().put("observations", catalog).put("declaredBoundaries", JSONArray(listOf(permit.boundaries)))
        permit.observations["speech-waveform-flow"]?.let{raw->
            require(top in mixedCodecTiers)
            val doc=JSONObject(raw)
            require(doc.getString("schema")=="asterion.voice-flow-source/1")
            val sha=p.digest(raw);require(roots.add(sha));catalog.put(sha,raw)
            val fields=controls(raw,"waveform-flow",permit.speech,permit.phones,permit.hop,top)
            val labels=JSONObject(permit.observations.getValue("acoustic-alignment")).getJSONArray("phones")
            val ids=fields.getJSONObject("phones").getJSONArray("values")
            for(i in 0 until top.phones)require(ids.getInt(i)==if(i<labels.length())labels.getInt(i)else 0)
            val ends=fields.getJSONObject("end").getJSONArray("values")
            for(i in 0 until labels.length())require(ends.getDouble(i)*permit.hop<=extent)
            val identity=fields.getJSONObject("identity").getJSONArray("values")
            for(i in 0 until identity.length())require(identity.getDouble(i)==0.0)
            val transcript=permit.observations.getValue("speech-transcription")
            val alignment=permit.observations.getValue("acoustic-alignment")
            val transcriptPin=p.digest(transcript);val alignmentPin=p.digest(alignment)
            catalog.put(transcriptPin,transcript).put(alignmentPin,alignment)
            voice.put("spokenFlow",JSONObject().put("policy","asterion.voice-observed-spoken-flow/1")
                .put("flow",sha).put("transcription",transcriptPin).put("alignment",alignmentPin))
            pages.put(JSONObject().put("stage","stage-${roles.indexOf("waveform-flow")}").put("evidence",JSONArray(listOf(sha))).put("fields",fields))
            permit.observations["speech-performance"]?.let{performanceRaw->
                val perf=JSONObject(performanceRaw)
                require(perf.getString("schema")=="asterion.voice-performance-source/1")
                val perfSha=p.digest(performanceRaw);require(roots.add(perfSha));catalog.put(perfSha,performanceRaw)
                val measured=controls(performanceRaw,"performance",permit.speech,permit.phones,permit.hop,top)
                for(name in listOf("phones","brief_tokens","start","end"))
                    require(p.same(fields.getJSONObject(name),measured.getJSONObject(name)))
                val note=measured.getJSONObject("note_hz").getJSONArray("values")
                require((0 until note.length()).all{note.getDouble(it)==0.0})
                val voiced=measured.getJSONObject("voiced").getJSONArray("values")
                val register=measured.getJSONObject("register").getJSONArray("values")
                val voicedAnnotated=(0 until voiced.length()).any{voiced.getDouble(it)==1.0}
                val pitchSupported=permit.spokenPitchSupervision?:voicedAnnotated
                require(!pitchSupported||voicedAnnotated)
                val registerSupported=(0 until register.length()).any{register.getInt(it)!=-100}
                voice.put("spokenPerformance",JSONObject().put("policy","asterion.voice-observed-spoken-performance/1")
                    .put("performance",perfSha).put("pitch",pitchSupported).put("register",registerSupported))
                pages.put(JSONObject().put("stage","stage-${roles.size}").put("evidence",JSONArray(listOf(perfSha))).put("fields",measured))
            }
        }
        val assets = JSONObject().put("tokenizer", JSONObject().put("merges", JSONArray()))
            .put("phone_inventory", JSONArray(permit.inventory)).put("acoustic_hop_samples", permit.hop)
            .put("initialVoice", voice)
        val binding = p.digest(JSONObject().put("schema", "nexus.voice.local-evidence/1").put("profile", "E06")
            .put("scope", permit.scopeSha).put("template", top.sha)
            .put("references", JSONArray(inputs.map { p.digest(it.reference) }))
            .put("originals", JSONArray(roots.sorted())).apply{parent?.let{put("acousticInitialization",it.wire())}})
        val id = ByteArray(16) { i -> binding.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        id[6] = ((id[6].toInt() and 15) or 64).toByte()
        id[8] = ((id[8].toInt() and 63) or 128).toByte()
        return Bank(Pin(ByteBuffer.wrap(id).run { UUID(long, long) }.toString(), binding, permit.speech, permit.singing,parent),
            pages, assets, JSONArray(roots.sorted()))
    }

    fun inspect(inputs: List<Source>, permit: NexusVoiceApproval,parent:Parent?=null) = open(inputs, permit,parent).pin

    fun request(asset: ByteArray, inputs: List<Source>, permit: NexusVoiceApproval, approved: Pin): JSONObject {
        val top=permit.topology
        require(asset.size == top.graphBytes && hash(asset) == top.sha)
        val bank = open(inputs, permit,approved.parent)
        require(bank.pin == approved)
        val template = JSONObject(asset.toString(Charsets.UTF_8))
        val architecture = template.getJSONObject("architecture")
        architecture.getJSONObject("source").put("ownedAssets", bank.assets).put("approvalBinding", approved.binding)
            .apply{approved.parent?.let{put("acousticInitialization",it.wire())}}
        val stages=template.getJSONArray("stages")
        if(JSONObject(permit.observations.getValue("performance")).getString("schema")=="asterion.voice-performance-source/1"){
            val losses=stages.getJSONObject(roles.indexOf("performance")).getJSONArray("objectives")
            val pitch=(0 until losses.length()).map(losses::getJSONObject).single{it.getString("output")=="hz"}
            require(pitch.getString("validity")=="voiced")
            pitch.put("validity","pitch_valid")
        }
        bank.assets.getJSONObject("initialVoice").optJSONObject("spokenPerformance")?.let{spoken->
            val index=roles.indexOf("performance")
            val stage=p.copy(stages.getJSONObject(index))
            val old=stage.getJSONArray("objectives")
            val kept=JSONArray()
            for(i in 0 until old.length()){
                val loss=old.getJSONObject(i)
                if(loss.getString("output")=="note_delta"||
                    loss.getString("output")=="hz"&&!spoken.getBoolean("pitch")||
                    loss.getString("output")=="register_logits"&&!spoken.getBoolean("register"))continue
                if(loss.getString("output")=="hz")loss.put("validity","pitch_valid")
                kept.put(loss)
            }
            stage.put("objectives",kept);stages.put(stage)
            val components=architecture.getJSONObject("source").getJSONArray("acquisitionComponents")
            components.put(p.copy(components.getJSONObject(index)))
        }
        val plan = JSONObject().put("steps", permit.courseSteps).put("checkpoint_every", permit.checkpointSteps)
            .put("seed", approved.binding.take(12).toLong(16)).put("learning_rate", 0.001)
            .put("weight_decay", 0.01).put("gradient_clip", 1.0).put("maximum_sample_bytes", top.maximumSampleBytes)
            .put("device", "cpu").put("stages", stages)
        return JSONObject().put("schema", "asterion.initial-native-acquisition/1").put("profile", "E06")
            .put("job", approved.job).put("samples", bank.pages)
            .put("authority", JSONObject().put("partition", "construction").put("learningAllowed", true)
                .put("sealedTruth", false).put("originals", bank.roots)
                .put("maximumStorageBytes",permit.maximumStorageBytes))
            .put("proposal", JSONObject().put("architecture", architecture).put("acquisition", plan))
    }
}
