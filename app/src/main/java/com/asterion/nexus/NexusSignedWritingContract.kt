package com.asterion.nexus

import org.json.JSONObject

/** E07 consumes only the typed readback of its authenticated native task.
 * Parsing this shape never approves a package, receiver or trust root. */
internal object NexusSignedWritingContract {
    private val p = NexusCorpusProtocol
    val profiles = setOf("K01", "K02", "K03", "K04")
    private val sourceFields = listOf("profile", "namespace", "revision", "sha256", "bytes", "manifestChunk")
    private fun JSONObject.exact(vararg fields: String) = require(keys().asSequence().toSet() == fields.toSet())
    private fun JSONObject.long(key: String) = when (val value = get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> error("Expected exact signed Writing integer")
    }
    private fun literal(value: Any) = (value as String).also {
        require(it.isNotBlank() && '\u0000' !in it && String(p.utf8(it), Charsets.UTF_8) == it) {
            "The approved Writing task must contain complete UTF-8 directions."
        }
    }
    fun carrier(value: JSONObject) = JSONObject().also { pin ->
        sourceFields.forEach { pin.put(it, value.get(it)) }
        require(pin.get("profile") in profiles && p.uuid.matches(pin.getString("namespace")) && pin.long("bytes") > 0)
        listOf("revision", "sha256", "manifestChunk").forEach { require(p.sha.matches(pin.getString(it))) }
    }
    data class PriorPassage(val id:String,val file:String,val bytes:Long,val sha:String,val section:Int){
        init{require(p.uuid.matches(id)&&file=="output-0.txt"&&bytes>0L&&p.sha.matches(sha)&&section>0)}
        fun locator()=JSONObject().put("id",id).put("file",file).put("bytes",bytes).put("sha256",sha)
    }
    data class Accepted(val opening: String, val continuations: List<String>, private val receipt: String,
                        private val pinnedSources: List<String>, val notBefore: Long, val expiresAt: Long,
                        val revision:PriorPassage?=null) {
        fun provenance() = JSONObject(receipt)
        fun requireCurrent(now: Long) = require(now in notBefore until expiresAt) { "Choose a current approved Writing task." }
        fun requireSources(sources: List<JSONObject>) {
            require(pinnedSources.size == sources.size && pinnedSources.indices.all { i ->
                p.same(JSONObject(pinnedSources[i]), sources[i])
            }) { "This task requires a different approved Writing Knowledge selection. No document was started." }
        }
    }
    fun fromNative(result: JSONObject, selected: JSONObject, receiver: JSONObject, project: String, now: Long): Accepted {
        result.exact("schema", "carrier", "task", "taskDigest", "body")
        val proved = carrier(selected)
        require(result.get("schema") == "nexus.signed-task-readback/1" &&
            p.same(result.getJSONObject("carrier"), proved) && receiver.get("profile") == "E07")
        val body = result.getJSONObject("body")
        body.exact("schema", "purpose", "issuer", "epoch", "notBefore", "expiresAt", "carrier", "receiver", "project", "sources", "request")
        val id = result.getString("task")
        val namespace = proved.getString("namespace")
        require(id.startsWith("$namespace:") && p.uuid.matches(id.removePrefix("$namespace:")))
        require(p.sha.matches(result.getString("taskDigest")))
        val issuer = body.getString("issuer")
        require(p.uuid.matches(issuer) && issuer != namespace && issuer != receiver.getString("namespace"))
        val start = body.long("notBefore")
        val expiry = body.long("expiresAt")
        require(start >= 0L && now in start until expiry && body.long("epoch") >= 0L)
        require(body.get("schema") == "nexus.signed-task/1" && body.get("purpose") == "run" && body.get("project") == project &&
            p.same(body.getJSONObject("receiver"), receiver) && p.same(body.getJSONObject("carrier"),
                JSONObject().put("profile", proved.get("profile")).put("namespace", namespace).put("object", id)))
        val sources = body.getJSONArray("sources")
        val pinned = List(sources.length()) { i ->
            val row = sources.getJSONObject(i)
            row.exact("role", *sourceFields.toTypedArray())
            require(row.get("role") == "conditioning")
            p.canonical(carrier(row).put("role", "conditioning"))
        }
        val request = body.getJSONObject("request")
        val revision=if(request.has("revisionOf")||request.has("section")){
            request.exact("instruction","revisionOf","section")
            val prior=request.getJSONObject("revisionOf")
            prior.exact("id","file","bytes","sha256")
            val ordinal=request.long("section")
            require(ordinal in 1..Int.MAX_VALUE.toLong())
            PriorPassage(prior.get("id") as String,prior.get("file") as String,prior.long("bytes"),
                prior.get("sha256") as String,ordinal.toInt())
        }else null
        if(revision==null)request.exact("instruction","continuations")
        val continuations=if(revision!=null)emptyList()else request.getJSONArray("continuations").let{rows->
            List(rows.length()){i->literal(rows.get(i))}
        }
        val receipt = JSONObject().put("schema", "nexus.retained-signed-task/1").put("task", id)
            .put("taskDigest", result.get("taskDigest")).put("issuer", issuer).put("expiresAt", expiry)
            .put("carrier", proved).put("receiver", receiver).put("project", project).put("sources", sources)
        revision?.let{receipt.put("revisionOf",it.locator()).put("section",it.section)}
        return Accepted(literal(request.get("instruction")),continuations,p.canonical(receipt),pinned,start,expiry,revision)
    }
}
