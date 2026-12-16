package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A foreground shortcut, not a continuation grant. The acquisition signer
 * pins only digests of previously approved SAF addresses. The picker,
 * owner signature, retained read, predecessor, journal and review remain
 * independently necessary. Never used by a worker or as model evidence.
 */
internal object NexusCreatorResume {
    const val FILE = "creator-selection.signed"
    private const val SCHEMA = "nexus.creator-foreground-selection/1"
    private const val PERSONAL = "nexus.creator-foreground-personal-motion/1"
    private fun schema(count:Int)=when(count){
        4 -> SCHEMA
        NexusCreatorPersonalLesson.COUNT -> PERSONAL
        else -> error("Unexpected Creator selection")
    }
    private val p = NexusCorpusProtocol
    private fun hash(id: String) = id.also { require(p.sha.matches(it) && it.any { digit -> digit != '0' }) }

    data class Address(val identity: String, val job: String, val producer: String, val origin: String)
    data class Witness(val address: Address, val request: String, val refinement: String, val record: String,
                       val step: Int, val checkpoint: String)
    data class Source(val owner: String, val sheet: String, val binding: String, val documents: List<String>)

    /** Read this identity only while holding its existing state lock. A
     * historical or completed job is not the current interrupted selection. */
    fun address(state: JSONObject, running: Boolean): Address? {
        require(state.get("profile") == "E09" && p.uuid.matches(state.getString("identity")))
        val learning = state.optJSONObject("learning") ?: return null
        val phase = learning.getString("state")
        if (if (running) phase != "running" else phase !in setOf("paused", "failed", "interrupted")) return null
        if ((state.optJSONArray("candidates")?.length() ?: 0) > 0) return null
        val job = learning.getString("job")
        require(p.uuid.matches(job))
        val earlier = state.optJSONObject("acquisition")
        if (earlier?.getString("job") == job) return null
        val list = state.getJSONArray("revisions")
        val producer = if (list.length() == 0) "" else hash(list.getString(list.length() - 1))
        return Address(state.getString("identity"), job, producer, earlier?.let { p.digest(it) }.orEmpty())
    }

    /** Navigation hint only. Do not initialize a key, read document bytes
     * or trust a file until the owner explicitly reopens the selection. */
    fun available(c: Context): Address? {
        val paused = NexusIntegratedExecutables.creatorSelection(c, false) ?: return null
        val file = File(c.noBackupFilesDir.canonicalFile, "nexus-creator-components/${paused.job}/$FILE")
        val backup = File(file.path + ".bak")
        return paused.takeIf { file.canonicalFile == file && backup.canonicalFile == backup && (file.isFile || backup.isFile) }
    }

    fun record(address: Address, request: String, refinement: String, source: Source): JSONObject {
        require(p.uuid.matches(address.identity) && p.uuid.matches(address.job))
        if (address.producer.isNotEmpty()) hash(address.producer)
        if (address.origin.isNotEmpty()) hash(address.origin)
        require(source.documents.distinct() == source.documents)
        return JSONObject().put("schema", schema(source.documents.size)).put("profile", "E09")
            .put("identity", address.identity).put("job", address.job)
            .put("producer", address.producer).put("origin", address.origin)
            .put("request", hash(request)).put("refinement", hash(refinement))
            .put("owner", hash(source.owner)).put("sheet", hash(source.sheet))
            .put("binding", hash(source.binding)).put("documents", JSONArray(source.documents.map(::hash)))
    }

    fun verify(row: JSONObject, address: Address, request: String, refinement: String, binding: String): Source {
        val docs = row.getJSONArray("documents")
        require(row.getString("schema")==schema(docs.length()))
        val source = Source(row.getString("owner"), row.getString("sheet"), binding, List(docs.length()) { docs.getString(it) })
        require(p.same(row, record(address, request, refinement, source)))
        return source
    }

    internal fun resolve(digests: List<String>, retained: Sequence<String>): List<String> {
        schema(digests.size)
        require(digests.distinct() == digests)
        val matches = mutableMapOf<String, String>()
        for (reference in retained) {
            val digest = p.digest(reference)
            if (digest in digests) require(matches.put(digest, reference) == null)
        }
        return digests.map { matches[it] ?: throw NexusCreatorLessonSet.Problem(
            "A saved document is no longer available. Restore access to the same originals and try again.") }
    }

    fun documents(c: Context, source: Source, signal: CancellationSignal): List<Uri> {
        signal.throwIfCanceled()
        val grants = c.contentResolver.persistedUriPermissions.asSequence().filter {
            signal.throwIfCanceled()
            it.isReadPermission && it.uri.encodedAuthority == "com.android.externalstorage.documents"
        }.map { it.uri.toString() }
        return resolve(source.documents, grants).map {
            signal.throwIfCanceled()
            Uri.parse(it).also { uri -> require(NexusCreatorWriting.local(c, uri) && NexusRetainedRead.has(c, uri)) }
        }
    }
}
