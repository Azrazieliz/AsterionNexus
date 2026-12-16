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

/** An independently selected P-256 owner key and a detached approval of
 * named, exact local construction originals. No paths, caller graphs,
 * parameters, evaluation samples or publication grants are accepted. */
internal object NexusSpatialIntake {
    private val p = NexusCorpusProtocol
    const val SIZE = 16
    const val FRAMES = 8
    const val TOKENS = 96
    const val CONTEXT = 48
    const val NODES = 4
    const val LABEL = 16
    const val SEED = 311074L
    const val SCOPE = "unsealed-private-construction-and-study-retention"
    data class Source(val role: String, val label: String, val limit: Int)
    data class Pin(val profile: String, val binding: String, val job: String, val owner: String,
                   val expires: Long, val limits: String, val hashes: List<String>,
                   val maximumStorageBytes: Long = NexusCreatorSpans.LEGACY_BYTES)
    private val checks = listOf(Source("owner", "Trusted owner public key · P-256 SPKI", 91),
        Source("approval", "Signed study scope and rights roster · JSON", 65536),
        Source("signature", "Owner signature · DER", 128))

    fun sources(profile: String) = checks + when (profile) {
        "E03" -> listOf(Source("mesh", "Measured surface and rig · JSON", 1 shl 18),
            Source("reference", "Reference · 16 × 16 PNG", 65536),
            Source("depth", "Fit depth and projection · JSON", 1 shl 17),
            Source("texture", "UV texture · 16 × 16 PNG", 65536))
        "E04" -> listOf(Source("clip", "Eight-frame digital clip · 16 × 16 APNG", 1 shl 17),
            Source("annotations", "Timing, plans and correction labels · JSON", 1 shl 16))
        else -> error("Unsupported spatial profile")
    }
    fun asset(profile: String) = when (profile) {
        "E03" -> NexusGeometryIntake.ASSET
        "E04" -> NexusAnimationIntake.ASSET
        else -> error("Unsupported spatial profile")
    }
    private fun template(profile: String) = if (profile == "E03") NexusGeometryIntake.TEMPLATE else NexusAnimationIntake.TEMPLATE
    fun hash(raw: ByteArray): String = p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    fun hex(raw: ByteArray): String {
        val chars = "0123456789abcdef"
        return String(CharArray(2*raw.size) { i ->
            val byte = raw[i/2].toInt() and 255
            chars[if (i % 2 == 0) byte ushr 4 else byte and 15]
        })
    }
    private fun pin(s: String) = s.also { require(p.sha.matches(it) && it.any { c -> c != '0' }) }
    fun text(raw: ByteArray): String = raw.toString(Charsets.UTF_8).also { require(p.utf8(it).contentEquals(raw)) }
    fun exact(row: JSONObject, vararg names: String) = require(row.keys().asSequence().toSet() == names.toSet())

    fun document(raw: ByteArray): JSONObject {
        val s = text(raw)
        var depth = 0
        var escaped = false
        var quoted = false
        for (c in s) when {
            escaped -> escaped = false
            quoted && c == '\\' -> escaped = true
            c == '"' -> quoted = !quoted
            quoted -> Unit
            c in "[{" -> require(++depth <= 24)
            c in "]}" -> require(--depth >= 0)
        }
        // Require strict compact JSON, including single-valued keys, while
        // retaining the exact original for both the hash and Files replay.
        require(!quoted && depth == 0 && Json.parseToJsonElement(s).toString() == s)
        return JSONObject(s)
    }

    private fun approval(profile: String, inputs: Map<String, ByteArray>, owner: String, now: Long): JSONObject {
        val sources = sources(profile)
        require(inputs.keys == sources.map { it.role }.toSet())
        for (s in sources) require(inputs.getValue(s.role).size in 1..s.limit)
        val der = inputs.getValue("owner")
        require(der.size == 91 && p.hex(der).startsWith("3059301306072a8648ce3d020106082a8648ce3d03010703420004") &&
            hash(der) == pin(owner)) { "The owner key differs from the independent fingerprint." }
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
        val raw = inputs.getValue("approval")
        require(key.encoded.contentEquals(der) && Signature.getInstance("SHA256withECDSA").run {
            initVerify(key); update(raw); verify(inputs.getValue("signature"))
        }) { "The owner signature does not cover this study." }
        val auth = document(raw)
        val fields = listOf("schema", "profile", "ownerSpkiPin", "scope", "template", "notBeforeUtcMs",
            "expiresAtUtcMs", "selection", "heldOut", "boundaries", "steps", "checkpoint", "maximumStorageBytes")
        exact(auth, *(if (profile == "E03") fields + "teaching" else fields).toTypedArray())
        require(auth.get("schema") == "nexus.spatial-study-approval/1" && auth.get("profile") == profile &&
            auth.get("scope") == SCOPE && auth.get("ownerSpkiPin") == owner && auth.get("template") == template(profile) &&
            auth.get("steps") == 16 && auth.get("checkpoint") == 4)
        NexusCreatorSpans.scopeMaximum(auth)
        val start = p.integer(auth,"notBeforeUtcMs",1,Long.MAX_VALUE)
        val end = p.integer(auth,"expiresAtUtcMs",1,Long.MAX_VALUE)
        require(now >= start && now < end) { "This approval is not currently valid." }
        require(p.utf8(p.text(auth, "boundaries", 1024)).size <= 2048)
        val selected = auth.getJSONArray("selection")
        val excluded = auth.getJSONArray("heldOut")
        require(selected.length() == sources.size - checks.size && excluded.length() in 1..64)
        val ids = mutableSetOf<String>()
        val used = mutableSetOf<String>()
        fun provenance(row: JSONObject, role: String?) {
            val names = listOf("sha256", "source", "identity", "work", "lineage", "rightsReceipt")
            exact(row, *(if (role == null) names else names + "role").toTypedArray())
            val digest = pin(row.get("sha256") as String)
            require(ids.add(digest))
            pin(row.get("rightsReceipt") as String)
            val lineage = row.getJSONArray("lineage")
            require(lineage.length() <= 32)
            val roots = (0 until lineage.length()).map { pin(lineage.get(it) as String) }
            require(roots.distinct() == roots && digest !in roots)
            val all = roots + digest + listOf("source","identity","work").map { pin(row.get(it) as String) }
            if (role == null) require(all.none { it in used }) { "Construction overlaps independent evaluation." }
            else {
                require(row.get("role") == role && hash(inputs.getValue(role)) == digest) { "Wrong or changed $role original." }
                used.addAll(all)
            }
        }
        sources.drop(checks.size).forEachIndexed { index, source -> provenance(selected.getJSONObject(index), source.role) }
        for (i in 0 until excluded.length()) provenance(excluded.getJSONObject(i), null)
        return auth
    }

    /** File-picker order and filenames are not identities. Recover the roles
     * from the expected digests, then inspect() verifies the same independent
     * owner key, detached signature, expiry, limits and held-out separation. */
    fun ordered(profile:String,raw:List<ByteArray>,owner:String,check:()->Unit):List<Int>{
        val roles=sources(profile)
        require(raw.size==roles.size && raw.all{it.isNotEmpty()} && p.sha.matches(owner))
        val digests=raw.map{check();hash(it)}
        require(digests.distinct().size==digests.size){"Choose each study file only once."}
        val key=digests.indexOf(owner).also{require(it>=0){"The trusted public key is missing."}}
        val approvals=raw.indices.mapNotNull{i->
            check()
            if(i==key || raw[i].size>checks[1].limit || raw[i][0]!='{'.code.toByte())null
            else runCatching{document(raw[i])}.getOrNull()
                ?.takeIf{it.optString("schema")=="nexus.spatial-study-approval/1" &&
                    it.optString("profile")==profile && it.optString("ownerSpkiPin")==owner}
                ?.let{ i to it }
        }
        val (approval,scope)=approvals.singleOrNull()
            ?:error("Choose the one signed scope matching this tool and trusted key.")
        val roster=scope.getJSONArray("selection")
        require(roster.length()==roles.size-checks.size)
        val data=roles.drop(checks.size).mapIndexed{i,role->
            check()
            val entry=roster.getJSONObject(i)
            require(entry.getString("role")==role.role)
            val index=digests.indexOf(entry.getString("sha256"))
            require(index>=0 && index!=key && index!=approval && raw[index].size<=role.limit){
                "The exact ${role.role} original is missing or changed."
            }
            index
        }
        require(data.distinct().size==data.size)
        val signature=raw.indices.single{it!=key && it!=approval && it !in data}
        require(raw[signature].size<=checks[2].limit){"The detached signature is missing."}
        return listOf(key,approval,signature)+data
    }

    fun inspect(profile: String, refs: List<String>, inputs: Map<String, ByteArray>, owner: String, now: Long): Pin {
        val auth = approval(profile, inputs, owner, now)
        require(refs.size == inputs.size && refs.distinct().size == refs.size && refs.all { it.isNotBlank() })
        val hashes = sources(profile).map { hash(inputs.getValue(it.role)) }
        val binding = p.digest(JSONObject().put("schema","nexus.spatial-local-assignment/1").put("profile", profile)
            .put("references", JSONArray(refs.map { p.digest(it) })).put("sha256", JSONArray(hashes)))
        val id = ByteArray(16) { i -> binding.substring(2*i, 2*i+2).toInt(16).toByte() }
        id[6] = ((id[6].toInt() and 15) or 64).toByte()
        id[8] = ((id[8].toInt() and 63) or 128).toByte()
        return Pin(profile,binding,ByteBuffer.wrap(id).run { UUID(long,long) }.toString(), owner,
            auth.getLong("expiresAtUtcMs"), auth.getString("boundaries"), hashes, NexusCreatorSpans.scopeMaximum(auth))
    }

    fun request(asset: ByteArray, refs: List<String>, raw: Map<String, ByteArray>, approved: Pin, now: Long,
                check: () -> Unit): JSONObject {
        check()
        val profile = approved.profile
        val inputs = raw.mapValues { it.value.clone() }
        require(inspect(profile,refs,inputs,approved.owner,now) == approved)
        return compile(asset, profile, inputs, approved.job, approved.binding, approved.limits,
            approved.maximumStorageBytes, approved.hashes.drop(checks.size), check)
    }

    /** The ordinary app lesson has its own local consent receipt. It must not
     * impersonate a detached owner signature or manufacture held-out work.
     * Both routes use the same production sample compiler and native checks. */
    internal fun guidedRequest(asset: ByteArray, profile: String, inputs: Map<String, ByteArray>,
                               job: String, binding: String, limits: String, maximum: Long,
                               originals: List<String>, check: () -> Unit): JSONObject {
        require(profile in setOf("E03", "E04") && p.uuid.matches(job) && p.sha.matches(binding))
        require(originals.size in 2..4 && originals.distinct().size == originals.size && originals.all(p.sha::matches))
        require(limits.isNotBlank())
        NexusCreatorSpans.range(maximum)
        return compile(asset, profile, inputs, job, binding, limits, maximum, originals, check)
    }

    private fun compile(asset: ByteArray, profile: String, inputs: Map<String, ByteArray>, job: String,
                        binding: String, limits: String, maximum: Long, originals: List<String>,
                        check: () -> Unit): JSONObject {
        check()
        require(asset.size in 1..(512 shl 10) && hash(asset) == template(profile))
        val t = JSONObject(text(asset))
        val stages = t.getJSONArray("stages")
        val arch = t.getJSONObject("architecture")
        val assets = JSONObject().put("tokenizer",JSONObject().put("merges",JSONArray()))
        val samples = when (profile) {
            "E03" -> NexusGeometryIntake.project(inputs, assets, limits, stages, check)
            "E04" -> NexusAnimationIntake.project(inputs, assets, limits, stages, check)
            else -> error("Unsupported spatial profile")
        }
        arch.getJSONObject("source").put("approvalBinding",binding).put("ownedAssets",assets)
        val plan = JSONObject().put("steps",16).put("checkpoint_every",4).put("seed",SEED)
            .put("learning_rate",.001).put("weight_decay",.01).put("gradient_clip",1)
            .put("maximum_sample_bytes",1 shl 20).put("device","cpu").put("stages",stages)
        val authority = JSONObject().put("partition","construction").put("learningAllowed",true)
            .put("sealedTruth",false).put("originals",JSONArray(originals))
            .put("maximumStorageBytes",maximum)
        check()
        return JSONObject().put("schema","asterion.initial-native-acquisition/1").put("job",job)
            .put("profile",profile).put("authority",authority).put("samples",samples)
            .put("proposal",JSONObject().put("architecture",arch).put("acquisition",plan))
    }

    fun tensor(shape: List<Int>, values: List<Number>, integer: Boolean = false): JSONObject {
        require(values.size == shape.fold(1, Int::times))
        val data = JSONArray()
        values.forEach { v ->
            if (integer) data.put(v.toInt()) else data.put(v.toFloat().toDouble().also { require(it.isFinite()) })
        }
        return JSONObject().put("shape",JSONArray(shape)).put("dtype",if (integer) "int32" else "f32le").put("values",data)
    }
    fun codes(word: String, cap: Int): List<Int> {
        val bytes = p.utf8(word)
        require(word.isNotBlank() && bytes.size <= cap && text(bytes) == word)
        return bytes.map { 8 + (it.toInt() and 255) }
    }
    fun teach(fields: JSONObject, instruction: String, plan: String?) {
        val brief = listOf(1) + codes(instruction,CONTEXT-2) + 2
        fields.put("brief_tokens",tensor(listOf(1,CONTEXT),brief + List(CONTEXT-brief.size){0},true))
        if (plan != null) {
            val ids = codes(plan,TOKENS-1)
            fields.put("tokens",tensor(listOf(1,TOKENS),listOf(1) + ids + List(TOKENS-ids.size-1){0},true))
            fields.put("targets",tensor(listOf(1,TOKENS),ids + 2 + List(TOKENS-ids.size-1){-100}))
        }
    }
}
