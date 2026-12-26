package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/** E08 consumes one exact photograph or drawing and a separate, explicit
 * observation sheet. Never infer class membership, identity or missing
 * coverage from a filename, an image, or an earlier recognition result. */
internal object NexusRecognitionIntake {
    const val ASSET = "asterion/recognition-graphs-v1.json"
    const val TEMPLATE = "fa93624061a58e29ed275ae53c6e625b30ebd54e3a12031348e92ca11caed3f6"
    const val TEMPLATE_SIZE = 225481
    const val WIDE_ASSET="asterion/recognition-graphs-v2.json"
    const val WIDE_TEMPLATE="bd84af8ade9bfcc3baf6bf62e6c7ab6940af54928794d890866c352d4279b568"
    const val WIDE_SIZE=283355
    const val LEGACY_IMAGE_LIMIT=480*1024
    // Leave room for typed observation fields in the 4 MiB authenticated sample page.
    const val IMAGE_LIMIT=(NexusJournalWire.SAMPLE-256*1024)/2
    const val LABEL_LIMIT = 128 * 1024
    private val p = NexusCorpusProtocol
    private val roles = listOf("perception", "native-observation", "native-conditioning", "observation-correction")
    data class SourcePin(val original:String,val labels:String,val codec:String)
    data class Pin(val job:String,val binding:String,val original:String,val labels:String,val codec:String,
                   val maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES,val wide:Boolean=false,
                   val sources:List<SourcePin> = listOf(SourcePin(original,labels,codec)),val capacityTier:String="historic")
    private data class Study(val pin:Pin,val fields:List<List<JSONObject>>)

    private fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun plain(value: String, limit: Int): ByteArray = p.utf8(value).also {
        require(it.size in 1..limit && it.toString(Charsets.UTF_8) == value && value.isNotBlank() &&
            value.none { ch -> ch.isISOControl() || ch == '\ufeff' || ch in '\u202a'..'\u202e' || ch in '\u2066'..'\u2069' })
    }
    private fun codec(raw: ByteArray) = when {
        raw.size >= 33 && p.hex(raw.copyOfRange(0, 8)) == "89504e470d0a1a0a" -> "png"
        raw.size >= 4 && p.hex(raw.copyOfRange(0, 3)) == "ffd8ff" -> "jpeg"
        raw.size >= 16 && String(raw, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(raw, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
        else -> error("Choose a PNG, JPEG or WebP original.")
    }

    private fun JSONObject.exact(names: Set<String>) = apply { require(keys().asSequence().toSet() == names) }

    /** Reject duplicate keys and excessive nesting before the Android parser.
     * Hash the complete original, including whitespace, never the projection. */
    private fun document(raw: ByteArray): JSONObject {
        val text = raw.toString(Charsets.UTF_8)
        require(p.utf8(text).contentEquals(raw))
        var depth = 0
        var quoted = false
        var escaped = false
        val compact = buildString {
            for (c in text) {
                if (!quoted && c in " \r\n\t") continue
                append(c)
                when {
                    escaped -> escaped = false
                    quoted && c == '\\' -> escaped = true
                    c == '"' -> quoted = !quoted
                    quoted -> Unit
                    c == '{' || c == '[' -> require(++depth <= 5)
                    c == '}' || c == ']' -> require(--depth >= 0)
                }
            }
        }
        require(depth == 0 && !quoted && Json.parseToJsonElement(text).toString() == compact)
        return JSONObject(text)
    }

    private fun tensor(shape: List<Int>, values: List<Number>, index: Boolean = false): JSONObject {
        require(values.size == shape.fold(1, Int::times))
        return JSONObject().put("shape", JSONArray(shape)).put("dtype", if (index) "int32" else "f32le")
            .put("values", JSONArray(values))
    }

    private fun observation(sheet: JSONObject, field: String, vararg shape: Int): JSONObject {
        val raw = sheet.getJSONArray(field)
        require(raw.length() == shape.fold(1, Int::times))
        val values = (0 until raw.length()).map {
            val value = raw.get(it) as Number
            val v = value.toDouble()
            require(v.isFinite() && v.toFloat().isFinite())
            when {
                field == "classes" -> require((value is Int || value is Long) && (v == -100.0 || v in 0.0..3.0))
                field.endsWith("valid") -> require(v == 0.0 || v == 1.0)
                field in setOf("box_variance", "depth_variance", "inverse_depth") -> require(v >= 0.0)
                field != "fields" -> require(v in 0.0..1.0)
            }
            value
        }
        if (field.endsWith("valid")) require(values.any { it.toDouble() == 1.0 })
        if (field == "classes") require(values.any { it.toInt() != -100 })
        return tensor(listOf(1) + shape.toList(), values, field == "classes")
    }

    private fun encode(value: String, capacity: Int) = plain(value, capacity).map { (it.toInt() and 255) + 8 }
    private fun pad(bytes: List<Int>, capacity: Int, fill: Int = 0) = bytes + List(capacity - bytes.size) { fill }
    private fun tokens(text: String, extent: Int) =
        tensor(listOf(1, extent), pad(encode(text, extent), extent), true)

    private fun fields(sheet: JSONObject,wide:Boolean=false): List<JSONObject> {
        val q=if(wide)8 else 2;val grid=if(wide)32 else 8;val capacity=if(wide)128 else 32
        val measurements = sheet.getJSONObject(roles[0])
        val first = JSONObject().put("brief_tokens", tokens(measurements.get("brief") as String, capacity))
        fun measured(vararg names: String, dims: IntArray) {
            for (name in names) first.put(name, observation(measurements, name, *dims))
        }
        measured("masks", "mask_valid", dims = intArrayOf(q, grid, grid))
        measured("knownness", "knownness_valid", "classes", dims = intArrayOf(q))
        measured("boxes", "boxes_valid", dims = intArrayOf(q, 4))
        if(!wide)measured("box_variance",dims=intArrayOf(q,4))
        measured("positions", "positions_valid", dims = intArrayOf(q, 2, 2))
        measured("visibility", "visibility_valid", dims = intArrayOf(q, 2, 1))
        if(!wide)measured("inverse_depth", "depth_valid", "depth_variance", dims = intArrayOf(1, 8, 8))
        measurements.exact(first.keys().asSequence().toSet() - "brief_tokens" + "brief")
        val construction = sheet.getJSONObject("construction").exact(setOf("labels", "fields", "valid", "adjacency"))
        val labels = construction.getJSONArray("labels")
        require(labels.length() == q)
        val rows = tensor(listOf(1, q, 16), (0 until q).flatMap { pad(encode(labels.get(it) as String, 16), 16) }, true)
        val features = observation(construction, "fields", q, 16)
        val adjacency = observation(construction, "adjacency", q, q)
        val valid = observation(construction, "valid", q)
        return listOf(first) + roles.drop(1).mapIndexed { i, role ->
            val extra = listOf("", "condition", "prior")[i]
            val entry = sheet.getJSONObject(role).exact(setOf("brief", "response") + listOf(extra).filter { it.isNotEmpty() })
            val brief = entry.get("brief") as String
            val response = entry.get("response") as String
            require(response != brief && (extra.isEmpty() || response != entry.get(extra)))
            val output = encode(response, capacity-1)
            JSONObject().put("labels", rows).put("fields", features).put("adjacency", adjacency).put("valid", valid)
                .put("brief_tokens", tokens(brief, if (extra.isEmpty()) capacity else capacity/2))
                .put("tokens", tensor(listOf(1, capacity), pad(listOf(1) + output, capacity), true))
                .put("targets", tensor(listOf(1, capacity), pad(output + 2, capacity, -100), true))
                .apply { if (extra.isNotEmpty()) put(extra + "_tokens", tokens(entry.get(extra) as String, capacity/2)) }
        }
    }

    internal fun observations(image: String, raw: ByteArray): List<JSONObject> {
        require(raw.size in 1..LABEL_LIMIT && p.sha.matches(image))
        val sheet = document(raw).exact(setOf("schema", "source", "construction") + roles)
        val wide=sheet.get("schema")=="nexus.initial-recognition-observations/2"
        require((wide||sheet.get("schema")=="nexus.initial-recognition-observations/1")&&sheet.get("source")==image)
        require(wide||raw.size<=32*1024)
        return fields(sheet,wide)
    }

    private fun study(refs:List<String>,raw:List<ByteArray>,limits:String,maximum:Long,capacityTier:String="historic"):Study{
        NexusCreatorSpans.range(maximum)
        require(refs.size in 2..8&&refs.size%2==0&&refs.distinct().size==refs.size&&raw.size==refs.size)
        refs.forEach{plain(it,8192)}
        plain(limits,2048);require(limits.trim()==limits)
        val fields=ArrayList<List<JSONObject>>()
        val modes=ArrayList<Boolean>()
        val sources=raw.chunked(2).map{pair->
            val (image,annotation)=pair
            require(image.size in 1..IMAGE_LIMIT&&annotation.size in 1..LABEL_LIMIT)
            val sha=hash(image);val labels=hash(annotation)
            fields.add(observations(sha,annotation))
            val wide=document(annotation).get("schema")=="nexus.initial-recognition-observations/2"
            require(wide||image.size<=LEGACY_IMAGE_LIMIT)
            modes.add(wide)
            SourcePin(sha,labels,codec(image))
        }
        require(sources.map{it.original}.distinct().size==sources.size&&sources.map{it.labels}.distinct().size==sources.size)
        require(modes.distinct().size==1&&(sources.size==1||modes.first())){"Use wider 2D observations for a multiple-picture study."}
        val wide=modes.first();val first=sources.first()
        val tier=NexusE08CapacityTiers.get(if(wide)capacityTier else "historic")
        // Preserve the exact historic single-pair binding; an ordered batch
        // has its own identity and every observation is independently bound.
        val identity=JSONObject().put("protocol",if(sources.size==1)"nexus.recognition.local-evidence/1" else "nexus.recognition.local-evidence/2")
            .put("profile","E08").put("source",first.original).put("annotation",first.labels)
            .put("references",JSONArray(refs.map{p.digest(it)})).put("template",if(wide)tier.fullSha else TEMPLATE)
            .put("boundaries",limits).put("steps",16).put("checkpoint",4).put("maximumStorageBytes",maximum)
            .put("scope","unsealed-private-construction-and-study-retention")
        if(sources.size>1)identity.put("sources",JSONArray(sources.map{v->JSONObject().put("original",v.original).put("annotation",v.labels).put("codec",v.codec)}))
        val binding=p.digest(identity);val id=ByteArray(16){i->binding.substring(i*2,i*2+2).toInt(16).toByte()}
        id[6]=((id[6].toInt() and 15) or 64).toByte();id[8]=((id[8].toInt() and 63) or 128).toByte()
        return Study(Pin(ByteBuffer.wrap(id).run{UUID(long,long)}.toString(),binding,first.original,first.labels,first.codec,maximum,wide,sources,tier.id),fields)
    }

    fun inspect(refs: List<String>, raw: List<ByteArray>, limits: String,
                maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES,capacityTier:String="historic") = study(refs, raw, limits,maximumStorageBytes,capacityTier).pin

    fun request(asset: ByteArray, refs: List<String>, raw: List<ByteArray>, limits: String, approved: Pin): JSONObject {
        val tier=NexusE08CapacityTiers.get(approved.capacityTier)
        require(asset.size == (if(approved.wide)tier.fullBytes else TEMPLATE_SIZE) && hash(asset) == (if(approved.wide)tier.fullSha else TEMPLATE))
        val checked = study(refs, raw, limits,approved.maximumStorageBytes,approved.capacityTier)
        require(checked.pin == approved)
        val template = JSONObject(asset.toString(Charsets.UTF_8))
        val architecture = template.getJSONObject("architecture")
        require(architecture.getJSONObject("source").optString("recognitionCapacityTier","historic")==tier.id)
        val catalog=JSONObject().apply{approved.sources.forEach{put(it.original,it.codec)}}
        val assets = JSONObject().put("tokenizer", JSONObject().put("merges", JSONArray()))
            .put("initialRecognition", catalog)
        architecture.getJSONObject("source").put("approvalBinding", approved.binding).put("ownedAssets", assets)
        val plan = JSONObject().put("steps", 16).put("checkpoint_every", 4)
            .put("seed", approved.binding.take(12).toLong(16)).put("learning_rate", 0.001)
            .put("weight_decay", 0.01).put("gradient_clip", 1.0).put("maximum_sample_bytes", 1 shl 20)
            .put("device", "cpu").put("stages", template.getJSONArray("stages"))
        // E08's original catalog accepts only exact media. The independent
        // annotation is bound via approvalBinding and all four signed pages.
        val roots = JSONArray(approved.sources.map{it.original})
        val authority = JSONObject().put("partition", "construction").put("learningAllowed", true)
            .put("sealedTruth", false).put("originals", roots).put("maximumStorageBytes",approved.maximumStorageBytes)
        val digits="0123456789abcdef"
        val compressed=approved.sources.indices.map{i->buildString(raw[2*i].size*2){
            for(v in raw[2*i]){append(digits[(v.toInt() and 255) ushr 4]);append(digits[v.toInt() and 15])}
        }}
        val rows=JSONArray()
        for(role in roles.indices)for(i in approved.sources.indices){
            rows.put(JSONObject().put("stage","stage-$role").put("evidence",JSONArray().put(approved.sources[i].original))
                .put("recognition",compressed[i]).put("fields",checked.fields[i][role]))
        }
        return JSONObject().put("schema", "asterion.initial-native-acquisition/1")
            .put("job", approved.job).put("profile", "E08").put("authority", authority)
            .put("proposal", JSONObject().put("architecture", architecture).put("acquisition", plan)).put("samples", rows)
    }
}
