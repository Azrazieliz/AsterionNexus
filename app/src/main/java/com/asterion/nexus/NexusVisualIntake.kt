package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import java.util.zip.CRC32

/**
 * Pure E01/E02 preparation. No picker, journal, signer, key generation, JNI,
 * model import or publication. The host supplies the independently pinned
 * owner SPKI, current time and a freshly checked rights/partition roster.
 * Graph bytes are pinned separately. A permit is only for this exact private
 * training selection, never for a first revision or independent acceptance.
 */
internal object NexusVisualIntake {
    private val p = NexusCorpusProtocol
    const val FLOW = "asterion.initial-owned-codec-flow/1"
    private const val STUDY = "asterion.initial-visual-supervision/1"
    private const val MAX_IMAGE = 128 * 1024
    const val STEPS = 12

    enum class Profile(val code: String, val template: String, val asset: String, val bytes: Int, val direct: String) {
        IMAGE("E01", NexusImageIntake.TEMPLATE, NexusImageIntake.ASSET,
            188085, "analytic-drawing"),
        RADIOMETRIC("E02", NexusRadiometricIntake.TEMPLATE, NexusRadiometricIntake.ASSET,
            223337, "radiometric-construction")
    }

    /** All group, lineage and receipt identifiers are exact digest pins.
     * Held-out inputs are commitments only: no held-out bytes or paths. */
    data class Provenance(val sha256: String, val source: String, val identity: String, val work: String,
                          val lineage: List<String>, val receipt: String) {
        internal fun groups() = listOf(source, identity, work)
        internal fun roots() = lineage + sha256
    }
    data class Original(val role: String, val reference: String, val data: ByteArray, val provenance: Provenance)
    data class Selection(val profile: Profile, val originals: List<Original>, val heldOut: List<Provenance>,
                         val boundaries: String, val notBefore: Long, val expires: Long,
                         val maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES)
    data class Pin(val job: String, val scope: String, val binding: String,
                   val maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES)
    private data class Open(val pin: Pin, val entries: Map<String, Original>, val fit: List<String>)

    private fun hash(raw: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    private fun digest(value: String) = value.also { require(p.sha.matches(it) && it.any { c -> c != '0' }) }
    private fun text(raw: ByteArray) = raw.toString(Charsets.UTF_8).also { require(p.utf8(it).contentEquals(raw)) }
    private fun plain(value: String, limit: Int) = value.isNotBlank() && value.length <= limit &&
        value.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' || it == '\ufeff' } &&
        p.utf8(value).let { it.size <= limit && it.toString(Charsets.UTF_8) == value }

    private fun Provenance.record(): JSONObject {
        require(lineage.size <= 32 && roots().distinct().size == roots().size)
        (groups() + roots() + receipt).forEach { digest(it) }
        return JSONObject().put("sha256", sha256).put("source", source).put("identity", identity)
            .put("work", work).put("lineage", JSONArray(lineage)).put("rightsReceipt", receipt)
    }

    /** Bound syntax before handing any nesting to a recursive parser.
     * Compact JSON is an input contract: never rewrite the stored original. */
    internal fun document(raw: ByteArray): JSONObject {
        val value = text(raw)
        var depth = 0
        var quoted = false
        var escaped = false
        for (c in value) {
            when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                c == '"' -> quoted = !quoted
                quoted -> Unit
                c == '{' || c == '[' -> require(++depth <= 24)
                c == '}' || c == ']' -> require(--depth >= 0)
            }
        }
        require(depth == 0 && !quoted && Json.parseToJsonElement(value).toString() == value)
        return JSONObject(value)
    }

    /** No downsampling, orientation metadata, animation or ambiguous colour
     * transforms in this grid-specific profile. Files still decodes every
     * selected PNG and rechecks the exact protected codes itself. */
    private fun image(raw: ByteArray):Pair<Int,Int> {
        require(raw.size in 57..MAX_IMAGE)
        val data = ByteBuffer.wrap(raw)
        require(data.long == 0x89504e470d0a1a0aUL.toLong())
        var height=0;var width=0
        var first = true
        var payload = false
        while (data.remaining() >= 12) {
            val n = data.int
            require(n >= 0 && n <= data.remaining() - 8)
            val at = data.position()
            val tag = data.int
            val end = at + 4 + n
            val crc = CRC32().also { it.update(raw, at, n + 4) }.value
            require(data.getInt(end) == crc.toInt())
            if (first) {
                require(tag == 0x49484452 && n == 13)
                width=data.int;height=data.int
                require(width in 16..128&&height in 16..128&&height%8==0&&width%8==0&&width*height<=8192){
                    "Use multiples of eight, 16–128 per side and at most 8192 pixels in the acquired grid"
                }
                require(data.int == 0x08060000 && data.get().toInt() == 0)
                first = false
            } else if (tag == 0x49444154) {
                require(n > 0)
                payload = true
            } else {
                require(tag == 0x49454e44 && payload && n == 0 && end + 4 == raw.size)
                return height to width
            }
            data.position(end + 4)
        }
        error("Missing final PNG chunk")
    }

    private fun open(selection: Selection, owner: ByteArray): Open {
        val profile = selection.profile
        val radiometric = profile == Profile.RADIOMETRIC
        require(owner.size == 91 && p.hex(owner).startsWith("3059301306072a8648ce3d020106082a8648ce3d03010703420004"))
        require(selection.notBefore > 0 && selection.expires > selection.notBefore && plain(selection.boundaries, 1024))
        require(selection.originals.size in 4..7 && selection.heldOut.size in 1..64)
        val entries = selection.originals.map {
            val max = when (it.role) {
                "annotation" -> 16384
                "source", "target", "fit-1", "fit-2" -> MAX_IMAGE
                else -> 6144
            }
            require(it.data.size in 1..max && plain(it.reference, 2048) && it.provenance.lineage.size <= 32)
            it.copy(data = it.data.clone(), provenance = it.provenance.copy(lineage = it.provenance.lineage.toList()))
        }
        val allowed = entries.map { it.provenance }
        val held = selection.heldOut.map { require(it.lineage.size <= 32); it.copy(lineage = it.lineage.toList()) }
        val permitted = JSONArray(entries.map {
            require(hash(it.data) == it.provenance.sha256)
            it.provenance.record().put("role", it.role).put("reference", p.digest(it.reference))
        })
        val excluded = JSONArray(held.map { it.record() })
        require((allowed + held).map { it.sha256 }.distinct().size == allowed.size + held.size)
        require(allowed.flatMap { it.roots() }.intersect(held.flatMap { it.roots() }.toSet()).isEmpty())
        require(allowed.flatMap { it.groups() }.intersect(held.flatMap { it.groups() }.toSet()).isEmpty())
        require(entries.map { it.reference }.distinct().size == entries.size)
        val map = entries.associateBy { it.role }
        val fit = if (radiometric) listOf("target", "fit-1") + listOfNotNull("fit-2".takeIf { it in map })
            else emptyList()
        val roles = listOf("source", "target", "annotation", profile.direct) +
            if (radiometric) listOf("radiometric-inverse") + fit.drop(1) else emptyList()
        require(entries.map { it.role } == roles)
        fun sha(key: String) = map.getValue(key).provenance.sha256
        val dims=(listOf("source", "target") + fit.drop(1)).map { image(map.getValue(it).data) }.distinct().singleOrNull()
            ?:error("Source, target and every camera view must use the same grid")
        val note = document(map.getValue("annotation").data)
        require(note.keys().asSequence().toSet() == setOf("schema", "profile", "source", "target", "fit",
            "teaching", "brief", "construction", "coverage"))
        require(note.get("schema") == STUDY && note.get("profile") == profile.code &&
            note.get("source") == sha("source") && note.get("target") == sha("target"))
        val views = note.getJSONArray("fit")
        require((0 until views.length()).map { views.get(it) } == fit.map { sha(it) })
        require(plain(note.get("brief") as String, 46) && note.getJSONObject("construction").length() > 0)
        val coverage = note.get("coverage") as String
        require(coverage.length == dims.first * dims.second && coverage.all { it in "PE?" } && 'E' in coverage && 'P' in coverage)
        val teachers = note.getJSONObject("teaching")
        require(teachers.length() == if (radiometric) 2 else 1)
        require(teachers.get(profile.direct) == sha(profile.direct))
        val answer = document(map.getValue(profile.direct).data)
        if (radiometric) {
            require(teachers.get("radiometric-inverse") == sha("radiometric-inverse"))
            val inverse = document(map.getValue("radiometric-inverse").data)
            val native = inverse.getJSONObject("native")
            val cameras = native.getJSONArray("cameras")
            val exposure = native.getJSONArray("exposures")
            require(cameras.length() == fit.size && exposure.length() == fit.size &&
                p.same(answer.getJSONObject("camera"), cameras.getJSONObject(0)) &&
                p.same(answer.getJSONObject("scene"), native.getJSONObject("scene")))
            for (i in fit.indices) {
                val value = (exposure.get(i) as Number).toDouble()
                require(value.isFinite() && value > 0 && cameras.getJSONObject(i).length() > 0)
            }
            require(inverse.getJSONArray("parameters").length() > 0 && inverse.getJSONArray("directions").length() > 0)
        } else require(plain(answer.get("op") as String, 64))
        val scope = p.canonical(JSONObject().put("schema", "nexus.initial-visual-approval/1")
            .put("profile", profile.code).put("ownerSpkiPin", hash(owner)).put("template", profile.template)
            .put("selection", permitted).put("heldOut", excluded).put("boundaries", selection.boundaries)
            .put("notBeforeUtcMs", selection.notBefore).put("expiresAtUtcMs", selection.expires)
            .put("projection", FLOW).put("steps", STEPS).put("checkpoint", 1)
            .put("maximumStorageBytes", NexusCreatorSpans.range(selection.maximumStorageBytes))
            .put("scope", "unsealed-private-construction-and-study-retention"))
        val binding = p.digest(scope)
        val id = ByteArray(16) { i -> binding.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        id[6] = ((id[6].toInt() and 15) or 64).toByte()
        id[8] = ((id[8].toInt() and 63) or 128).toByte()
        return Open(Pin(ByteBuffer.wrap(id).run { UUID(long, long) }.toString(), scope, binding,selection.maximumStorageBytes), map, fit)
    }

    /** Inspection never learns merges, stages pages or grants training. */
    fun inspect(selection: Selection, pinnedOwnerSpki: ByteArray): Pin = open(selection, pinnedOwnerSpki.clone()).pin

    fun requireCurrent(selection: Selection, pinnedOwnerSpki: ByteArray, approved: Pin, signature: ByteArray, now: Long) {
        require(now >= selection.notBefore && now < selection.expires && signature.size in 1..128)
        val owner = pinnedOwnerSpki.clone()
        require(open(selection, owner).pin == approved)
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(owner))
        require(key.encoded.contentEquals(owner) && Signature.getInstance("SHA256withECDSA").run {
            initVerify(key); update(p.utf8(approved.scope)); verify(signature.clone())
        })
    }

    // Restrict growth to the causal suffix of the pinned graph. Inverse
    // memory may have exactly as many rows as the old query window.
    private fun growDecoder(graph:JSONObject,old:Int,next:Int){
        val tokens=graph.getJSONObject("inputs").getJSONObject("tokens").getJSONArray("shape")
        require(tokens.length()==2&&tokens.getInt(1)==old&&next in (old+1)..512)
        val rows=graph.getJSONArray("nodes")
        val changing=mutableSetOf("tokens")
        var position=false
        var causal=false
        for(i in 0 until rows.length()){
            val node=rows.getJSONObject(i)
            val op=node.getString("op")
            val args=node.getJSONArray("inputs")
            val attrs=node.getJSONObject("attrs")
            val grid=op=="position_grid"&&changing.size>1&&attrs.getJSONArray("spatial").toString()=="[$old]"
            if(!grid&&(0 until args.length()).none{args.getString(it) in changing})continue
            val shape=node.getJSONArray("shape")
            require(shape.length()==3&&shape.getInt(0)==1&&shape.getInt(1)==old)
            if(grid){
                require(!position)
                position=true
                attrs.getJSONArray("shape").put(1,next)
                attrs.getJSONArray("spatial").put(0,next)
            }else{
                require(args.getString(0) in changing&&op in setOf("embedding","add","linear","rms_norm","silu","mul","attention"))
                if(op=="attention"&&args.getString(1) in changing){
                    require(attrs.getBoolean("causal")&&args.getString(2) in changing)
                    causal=true
                }
            }
            shape.put(1,next)
            changing.add(node.getString("id"))
        }
        require(causal&&position&&graph.getJSONObject("outputs").getString("logits") in changing)
        tokens.put(1,next)
    }

    /** A V1 in-process container only. Stage it with NexusCreatorSpans before
     * the authorized host signs any immutable V2 request. No URI crosses JNI. */
    fun request(asset: ByteArray, selection: Selection, pinnedOwnerSpki: ByteArray, approved: Pin,
                signature: ByteArray, now: Long, check: () -> Unit): JSONObject =
        prepare(asset,selection,pinnedOwnerSpki,approved,signature,now,null,check)

    fun prepare(asset:ByteArray,selection:Selection,pinnedOwnerSpki:ByteArray,approved:Pin,
                signature:ByteArray,now:Long,prior:JSONObject?,check:()->Unit):JSONObject {
        check()
        val owner = pinnedOwnerSpki.clone()
        requireCurrent(selection, owner, approved, signature, now)
        val opened = open(selection, owner)
        require(opened.pin == approved)
        val profile = selection.profile
        require(asset.size == profile.bytes)
        val exact = asset.clone()
        require(hash(exact) == profile.template)
        val template = JSONObject(text(exact))
        val stages = template.getJSONArray("stages")
        val architecture = template.getJSONObject("architecture")
        val source = architecture.getJSONObject("source")
        val selected = source.getJSONObject("imageProfile")
        selected.put("originalProjection", "asterion.initial-image-originals/1").put("flowProjection", FLOW)
        val inputs = opened.entries
        val (h,w)=image(inputs.getValue("source").data)
        NexusVisualGrid.adapt(architecture,h,w,prior)
        fun sha(role: String) = inputs.getValue(role).provenance.sha256
        val teachers = listOfNotNull(inputs[profile.direct], inputs["radiometric-inverse"])
        val docs=teachers.map{it.data}
        val vocab=source.getJSONObject("ownedArchitecture").getInt("vocabulary")
        val lexer=if(prior==null)NexusVisualTokenizer.acquire(docs,vocab,check)else{
            val rules=prior.getJSONObject("ownedAssets").getJSONObject("tokenizer").getJSONArray("merges")
            NexusVisualTokenizer.reuse(docs,vocab,rules,check)
        }
        for((i,teacher)in teachers.withIndex()){
            val inverse=i==1
            val key=if(inverse)"tokenCapacity" else "token_capacity"
            fun window(row:JSONObject)=if(inverse)row.getJSONObject("inverse")else row
            val original=window(selected).getInt(key)
            val inherited=prior?.let{window(it.getJSONObject("imageProfile")).getInt(key)}?:original
            val extent=maxOf(original,inherited,((lexer.required(i)+31)/32)*32)
            require(extent<=512){"The complete teaching example exceeds 512 decoder positions with this vocabulary"}
            if(extent>original){
                growDecoder(architecture.getJSONObject("programs").getJSONObject(teacher.role),original,extent)
                window(selected).put(key,extent)
            }
        }
        val catalog = JSONObject()
        val pins = (listOf("source", "target") + opened.fit.drop(1)).associateWith { role ->
            check()
            catalog.put(sha(role), "png")
            val raw = inputs.getValue(role).data
            val chars = "0123456789abcdef"
            val encoded = CharArray(raw.size * 2) { i ->
                val byte = raw[i / 2].toInt() and 255
                chars[if (i % 2 == 0) byte ushr 4 else byte and 15]
            }
            JSONObject().put("sha256", sha(role)).put("bytes", String(encoded))
        }
        source.put("approvalBinding", approved.binding).put("ownedAssets", JSONObject()
            .put("tokenizer", JSONObject().put("merges", lexer.merges)).put("initialImages", catalog)
            .put("initialImageSupervision", text(inputs.getValue("annotation").data)))
        val rows = JSONArray()
        for (i in 0 until stages.length()) {
            check()
            val role = stages.getJSONObject(i).getString("corpus")
            val evidence = mutableSetOf(sha("annotation"))
            val fields = JSONObject()
            val page = JSONObject().put("stage", "stage-$i").put("fields", fields)
            fun bind(port: String, item: String) {
                evidence.add(sha(item))
                val originals = page.optJSONObject("imageOriginals") ?: JSONObject().also { page.put("imageOriginals", it) }
                originals.put(port, pins.getValue(item))
            }
            when (role) {
                "codec", "image-flow", "realistic-image-flow", "radiometric-construction" -> bind("media", "target")
                "native-conditioning" -> { bind("source", "source"); bind("media", "target") }
                "edit-localization" -> { bind("image", "source"); evidence.add(sha("target")) }
                "analytic-drawing" -> Unit
                "radiometric-inverse" -> {
                    val views = JSONArray()
                    for (key in opened.fit) { evidence.add(sha(key)); views.put(pins.getValue(key)) }
                    while (views.length() < selected.getJSONObject("inverse").getInt("maximumViews")) views.put(JSONObject.NULL)
                    page.put("fitOriginals", views)
                }
                else -> error("Unknown visual stage")
            }
            if (role == profile.direct || role == "radiometric-inverse") {
                val capacity = if (role == profile.direct) selected.getInt("token_capacity")
                    else selected.getJSONObject("inverse").getInt("tokenCapacity")
                evidence.add(sha(role))
                lexer.teach(fields, if (role == profile.direct) 0 else 1, capacity)
            }
            rows.put(page.put("evidence", JSONArray(evidence.sorted())))
        }
        val plan = JSONObject().put("steps", STEPS).put("checkpoint_every", 1)
            .put("seed", approved.binding.take(12).toLong(16)).put("learning_rate", 0.001)
            .put("weight_decay", 0.01).put("gradient_clip", 1).put("maximum_sample_bytes", 1 shl 20)
            .put("device", "cpu").put("stages", stages)
        val authority = JSONObject().put("partition", "construction").put("learningAllowed", true)
            .put("sealedTruth", false).put("originals", JSONArray(inputs.values.map { it.provenance.sha256 }))
            .put("maximumStorageBytes",approved.maximumStorageBytes)
        check()
        return JSONObject().put("schema", "asterion.initial-native-acquisition/1")
            .put("job", approved.job).put("profile", profile.code).put("authority", authority)
            .put("proposal", JSONObject().put("architecture", architecture).put("acquisition", plan)).put("samples", rows)
    }
}
