package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/** Host-produced sample pages, distinct from native tensor/optimizer pages.
 * No document URI, caller path or path supplied by a sample crosses JNI. */
internal class NexusCreatorSpans(private val root: File, create: Boolean = true) {
    companion object {
        const val MAX_BYTES = 128L * 1024 * 1024
        const val SCHEMA = "asterion.initial-native-acquisition/2"
        private const val PAGE = 1024 * 1024

        /** Only the caller's verified native observation names a sample.
         * No directory creation, discovery, tensor read or provider access. */
        fun observed(base: File, job: String, sha: String): ByteArray {
            require(NexusCorpusProtocol.uuid.matches(job))
            val folder = File(base.canonicalFile, "nexus-creator-components/$job/spans")
            val spans = NexusCreatorSpans(folder, create = false)
            val extent = spans.path(sha).length()
            require(extent in 1..PAGE.toLong())
            return spans.verify(sha, extent.toInt())
        }
    }
    private val p = NexusCorpusProtocol
    init {
        require(root.canonicalFile == root && (root.isDirectory || (create && root.mkdir())))
    }

    private fun digest(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun path(sha: String): File {
        require(p.sha.matches(sha))
        return File(root, "sample-" + sha + ".json").also { require(it.canonicalFile == it) }
    }
    private fun verify(sha: String, size: Int): ByteArray {
        val page = path(sha)
        require(size in 1..PAGE && Files.isRegularFile(page.toPath(), LinkOption.NOFOLLOW_LINKS) && page.length() == size.toLong())
        val bytes = ByteArray(size)
        DataInputStream(page.inputStream()).use {
            it.readFully(bytes)
            require(it.read() == -1)
        }
        require(digest(bytes) == sha) { "A retained original sample page changed" }
        return bytes
    }
    private fun retain(bytes: ByteArray): String {
        require(bytes.size in 1..PAGE)
        val sha = digest(bytes)
        val dest = path(sha)
        if (!dest.exists()) {
            val tmp = File.createTempFile("staging-", ".pending", root.parentFile)
            try {
                FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
                // Link rather than overwrite if a prior exact page survived.
                try { Files.createLink(dest.toPath(), tmp.toPath()) }
                catch (_: java.nio.file.FileAlreadyExistsException) { /* verify below */ }
            } finally { tmp.delete() }
        }
        verify(sha, bytes.size)
        return sha
    }

    /** Order is the stage sampler's authority, even for duplicate data. */
    fun stage(source: JSONObject, check: () -> Unit): JSONObject {
        require(source.getString("schema") == "asterion.initial-native-acquisition/1")
        val rows = source.getJSONArray("samples")
        require(rows.length() in 1..4096)
        var budget = MAX_BYTES
        val manifest = JSONArray()
        for (i in 0 until rows.length()) {
            check()
            val sample = rows.getJSONObject(i)
            val bytes = NexusSymbolicRequest.sampleBytes(source,sample)
            require(bytes.size <= budget)
            budget -= bytes.size
            val sha = retain(bytes)
            manifest.put(JSONObject().put("stage", sample.getString("stage")).put("evidence", sample.getJSONArray("evidence"))
                .put("sampleSha256", sha).put("sampleBytes", bytes.size))
        }
        val authority = p.copy(source.getJSONObject("authority")).put("maximumStorageBytes", MAX_BYTES)
        return JSONObject().put("schema", SCHEMA).put("job", source.getString("job"))
            .put("profile", source.getString("profile")).put("authority", authority)
            .put("proposal", source.getJSONObject("proposal")).put("samples", manifest)
    }

    fun recheck(request: JSONObject) {
        require(request.getString("schema") == SCHEMA &&
            request.getJSONObject("authority").getLong("maximumStorageBytes") == MAX_BYTES)
        val rows = request.getJSONArray("samples")
        require(rows.length() in 1..4096)
        var budget = MAX_BYTES
        for (i in 0 until rows.length()) {
            val ref = rows.getJSONObject(i)
            require(!ref.has("fields"))
            val size = p.integer(ref, "sampleBytes", 1, PAGE.toLong()).toInt()
            require(size <= budget)
            budget -= size
            verify(ref.getString("sampleSha256"), size)
        }
    }
}
