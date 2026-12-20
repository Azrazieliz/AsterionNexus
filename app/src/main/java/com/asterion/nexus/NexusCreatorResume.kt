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
                       val step: Int, val checkpoint: String, val maximumStorageBytes: Long) {
        // The signed step-zero request and the current owner approval must
        // still give the same ceiling. This measures existing spans only.
        // Another optimizer allocation needs its own live capacity check.
        fun verifyRetained(base:File,job:String,maximum:Long,signal:CancellationSignal?=null) {
            require(job==address.job && maximum==maximumStorageBytes) {
                "The saved Creator storage approval changed. Reopen the exact lesson."
            }
            NexusCreatorSpans.verifyRetained(base,job,maximum,signal)
        }
    }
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

    internal fun recoveryAddress(state:JSONObject,ownsIdleLease:Boolean):Address? =
        address(state,false) ?: if(ownsIdleLease)address(state,true) else null

    private fun withSelector(c:Context,selected:Address?):Address? {
        selected?:return null
        val file = File(c.noBackupFilesDir.canonicalFile, "nexus-creator-components/${selected.job}/$FILE")
        val backup = File(file.path + ".bak")
        return selected.takeIf { file.canonicalFile == file && backup.canonicalFile == backup && (file.isFile || backup.isFile) }
    }

    /** Navigation hint only. Do not initialize a key, read document bytes
     * or trust a file until the owner explicitly reopens the selection. A
     * cold screen need not wait for the background startup repair to label
     * an idle previous execution interrupted. */
    fun available(c: Context): Address? =
        withSelector(c,NexusIntegratedExecutables.creatorSelection(c,false))
            ?: NexusIntegratedExecutables.tryExistingLearningLease(c,"E09"){availableWhileLeased(c)}

    /** Only for a caller already inside the genuine E09 learning lease.
     * Reacquiring that file lock would look like another active owner. */
    internal fun availableWhileLeased(c:Context):Address? =
        withSelector(c,NexusIntegratedExecutables.creatorRecoverySelection(c))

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

    /** Held in the foreground draft only. It carries no permission and is
     * invalidated by another signed scope, checkpoint or address. Batches
     * let Android return the WAV and the frames from different folders. */
    class MissingAccess(val recovery: Recovery) : IllegalArgumentException()

    data class Recovery(
        val job: String, val source: Source, val witness: Witness?,
        val missing: List<String>, val chosen: List<String> = emptyList()
    ) {
        init {
            schema(source.documents.size)
            require(p.uuid.matches(job) && (witness == null || job == witness.address.job))
            require(source.documents.distinct() == source.documents)
            require(missing.isNotEmpty() && missing == source.documents.filter { it in missing })
            require(chosen.size <= source.documents.size && chosen.distinct() == chosen &&
                chosen.all { p.digest(it) in source.documents })
        }

        private val pins get() = chosen.map { p.digest(it) }
        val remaining get() = source.documents.indices.filter { i ->
            source.documents[i] in missing && source.documents[i] !in pins
        }
        val ready get() = remaining.isEmpty()

        fun add(batch: List<String>): Recovery {
            if (batch.isEmpty() || batch.size > source.documents.size || batch.distinct() != batch ||
                batch.any { it.length > 8192 || p.digest(it) !in source.documents })
                throw NexusCreatorLessonSet.Problem("Use the same files in their original locations. No replacements were accepted.")
            return copy(chosen = (chosen + batch).distinct())
        }

        fun requireExact(expectedJob: String, expected: Source, progress: Witness?) {
            if (!ready || job != expectedJob || source != expected || witness != progress)
                throw NexusCreatorLessonSet.Problem("Creator’s saved progress changed. Review the current lesson again.")
        }

        /** Call only after reopening the signed scope and byte-checking
         * every original. Never expand a picker result to a folder grant. */
        fun retain(c: Context, ordered: List<Uri>, signal: CancellationSignal) {
            require(ready && ordered.map { p.digest(it.toString()) } == source.documents)
            val fresh = chosen.toSet()
            require(fresh.all { text -> ordered.any { it.toString() == text } })
            for (uri in ordered) {
                signal.throwIfCanceled()
                require(NexusCreatorWriting.local(c, uri))
                if (uri.toString() in fresh) NexusRetainedRead.retain(c, uri)
                else require(NexusRetainedRead.has(c, uri))
            }
            signal.throwIfCanceled()
        }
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

    fun documents(c: Context, job: String, source: Source, signal: CancellationSignal,
                  witness: Witness? = null, recovery: Recovery? = null): List<Uri> {
        signal.throwIfCanceled()
        recovery?.requireExact(job, source, witness)
        val picked = recovery?.chosen.orEmpty()
        val grants = c.contentResolver.persistedUriPermissions.asSequence().filter {
            signal.throwIfCanceled()
            it.isReadPermission && it.uri.encodedAuthority == "com.android.externalstorage.documents"
        }.map { it.uri.toString() }.filter { p.digest(it) in source.documents }.toList()
        val missing = source.documents.filterNot { pin -> grants.any { p.digest(it) == pin } }
        if (missing.any { pin -> picked.none { p.digest(it) == pin } })
            throw MissingAccess(Recovery(job, source, witness, missing, picked))
        val ordered = resolve(source.documents, (grants + picked.filterNot { it in grants }).asSequence())
        return ordered.map { text ->
            signal.throwIfCanceled()
            Uri.parse(text).also { uri ->
                require(NexusCreatorWriting.local(c, uri))
                if (text !in picked && !NexusRetainedRead.has(c, uri))
                    throw NexusCreatorLessonSet.Problem("Android read access changed. Review your saved lesson again.")
            }
        }
    }
}
