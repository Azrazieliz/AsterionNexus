package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import kotlin.math.PI

/**
 * Private work only. This namespace must never be enumerated as a signed
 * first edition, published file, review receipt, or native authority.
 * The run lock serializes recovery and edits across workers. An edit writes
 * its immutable body before advancing the head, preserving every parent.
 */
internal class NexusCreatorDrafts(c: Context, private val id: String) {
    private val p = NexusCorpusProtocol
    private val root = File(c.noBackupFilesDir, "nexus-creator-drafts").canonicalFile
    private val dir = File(root, id)
    init {
        require(p.uuid.matches(id) && root.parentFile == c.noBackupFilesDir.canonicalFile &&
            dir.canonicalFile == dir && (dir.isDirectory || dir.mkdirs() || dir.isDirectory))
    }
    private fun file(name: String) = File(dir, name).also { require(it.canonicalFile == it) }

    fun <T> exclusive(block: () -> T): T = RandomAccessFile(file("write.lock"), "rw").use { lock ->
        val held = try { lock.channel.tryLock() } catch (_: java.nio.channels.OverlappingFileLockException) { null }
        checkNotNull(held) { "A Creator job is updating this exact draft. Try again after it stops." }
        try { block() } finally { held.release() }
    }

    private fun read(name: String): String? {
        val target = AtomicFile(file(name))
        return try {
            target.openRead().use {
                val n = it.channel.size()
                require(n in 1..1_048_576L) { "Invalid Creator checkpoint extent" }
                val bytes = ByteArray(n.toInt())
                java.io.DataInputStream(it).readFully(bytes)
                require(it.read() == -1)
                String(bytes, Charsets.UTF_8)
            }
        } catch (missing: FileNotFoundException) {
            if (target.baseFile.exists()) throw missing
            null
        }
    }

    private fun write(name: String, text: String) {
        val data = p.utf8(text)
        require(data.size in 1..1_048_576)
        val target = AtomicFile(file(name))
        val out = target.startWrite()
        try {
            out.write(data)
            target.finishWrite(out)
        } catch (e: Throwable) {
            target.failWrite(out)
            throw e
        }
        check(read(name) == text) { "The Creator checkpoint could not be read back" }
    }

    /** Must be called under exclusive(). The binding is immutable from the
     * first byte read, even if an activation dies between two originals. */
    fun open(binding: String): JSONObject {
        require(p.sha.matches(binding))
        val prior = read("work.json")
        if (prior != null) return JSONObject(prior).also {
            require(it.getString("binding") == binding && it.getString("id") == id) {
                "This request already has different source or objective pins. Start a new request."
            }
        }
        val fresh = JSONObject().put("id", id).put("binding", binding).put("sources", JSONArray())
        write("work.json", fresh.toString())
        return fresh
    }

    /** Background reopen cannot create input authority or add another source. */
    fun requireOpening(binding:String,count:Int):JSONObject{
        require(p.sha.matches(binding)&&count in 1..16)
        return JSONObject(checkNotNull(read("work.json"))).also{
            require(it.getString("binding")==binding&&it.getString("id")==id&&it.getJSONArray("sources").length()==count)
        }
    }

    fun pin(work: JSONObject, index: Int, source: JSONObject) {
        val rows = work.getJSONArray("sources")
        if (index < rows.length()) {
            val prior = rows.getJSONObject(index)
            require(prior.getString("sha256") == source.getString("sha256") &&
                prior.getLong("length") == source.getLong("length") &&
                prior.getString("reference") == source.getString("reference")) {
                "Original " + (index + 1) + " changed. Restore it or start a separate request."
            }
        } else {
            require(index == rows.length() && index < 16)
            require((0 until index).none { rows.getJSONObject(it).getString("sha256") == source.getString("sha256") }) {
                "The same original was selected twice. Include each exact original once."
            }
            rows.put(source)
            write("work.json", work.toString())
        }
    }

    private fun body(digest: String): JSONObject {
        require(p.sha.matches(digest))
        val text = checkNotNull(read("motion-" + digest + ".json")) { "Missing motion revision" }
        require(p.digest(text) == digest) { "The motion draft changed on disk" }
        return JSONObject(text).also {
            require(it.getString("protocol") == "nexus.creator.motion-controls/1" && it.getString("job") == id)
            it.put("draftDigest", digest)
        }
    }

    fun motion(request: String? = null): JSONObject? {
        val head = read("motion.head") ?: return null
        require(p.sha.matches(head))
        val row = body(request ?: head)
        val work = JSONObject(checkNotNull(read("work.json")))
        require(row.getString("sourceSha256") == work.getJSONArray("sources").getJSONObject(0).getString("sha256") &&
            row.getString("binding") == work.getString("binding"))
        return row
    }

    private fun commit(curve: JSONObject): JSONObject {
        val encoded = curve.toString()
        val key = p.digest(encoded)
        val name = "motion-" + key + ".json"
        val existing = read(name)
        if (existing == null) write(name, encoded) else check(existing == encoded)
        val saved = body(key)
        write("motion.head", key)
        return saved
    }

    fun initial(work: JSONObject, curve: JSONObject): JSONObject {
        check(read("motion.head") == null)
        check(curve.getString("sourceSha256") == work.getJSONArray("sources").getJSONObject(0).getString("sha256"))
        return commit(curve.put("job", id).put("binding", work.getString("binding")).put("edition", 1))
    }

    fun edit(basis: String, frame: Int, shoulder: Double, elbow: Double): JSONObject {
        val live = checkNotNull(motion())
        require(live.getString("draftDigest") == basis) { "The motion draft changed. Reopen the current revision." }
        val edition = live.getInt("edition")
        require(edition in 1..255) { "This motion draft has reached its retained revision limit" }
        require(shoulder in -100 * PI..100 * PI && elbow in -100 * PI..100 * PI)
        val keys = live.getJSONArray("controlsRadians")
        require(frame in 0 until keys.length())
        val old = keys.getJSONArray(frame)
        if (old.getDouble(0) == shoulder && old.getDouble(1) == elbow) return live
        keys.put(frame, JSONArray(listOf(shoulder, elbow)))
        live.remove("draftDigest")
        live.remove("maxObservationResidualM") // the old fit is not a measurement of an edited curve
        return commit(live.put("parentDraftDigest", basis).put("edition", edition + 1).put("editedFrame", frame))
    }
}
