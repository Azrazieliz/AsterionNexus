package com.asterion.nexus

import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Read-only receipt for an ordinary first physical AND logical commit.
 * No discovery metadata is used as proof of a first revision or of competence. */
internal object NexusFirstRevision {
    private val P = NexusCorpusProtocol

    // history reports signed logical parents. It does not report a previous physical
    // trailer. Observe only the final fixed frame; the locked Files reader admits
    // its locator, signature, whole-file hash, roots and every reachable record.
    internal fun firstTrailer(frame: ByteArray, physical: Long, manifest: String) {
        require(frame.size == 112 && physical >= 200 && P.sha.matches(manifest))
        val data = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        var crc = -1
        for (i in 0 until 104) {
            crc = crc xor (frame[i].toInt() and 255)
            repeat(8) { crc = (crc ushr 1) xor (if ((crc and 1) != 0) 0x82f63b78.toInt() else 0) }
        }
        require(frame.copyOfRange(0, 8).contentEquals("ASTRCMT1".toByteArray(Charsets.US_ASCII)) &&
            data.getInt(104) == crc.inv() && data.getInt(108) == 0 && data.getLong(96) == physical &&
            data.getLong(8) >= 32 && data.getLong(16) >= 56 &&
            data.getLong(16) <= physical - 112 - data.getLong(8) &&
            P.hex(frame.copyOfRange(56, 88)) == manifest) { "The physical commit is incomplete or differs from its signed manifest." }
        require(data.getLong(88) == -1L) { "The selected file contains a previous physical commit." }
    }

    fun verify(file: File, runtime: NativePackage, profile: String, namespace: String,
               revision: String, sha256: String, maximumBytes: Long): JSONObject {
        val extent = file.length()
        require(file.isAbsolute && file.canonicalFile == file && file.isFile && extent in 200L..maximumBytes)
        require(P.uuid.matches(namespace) && P.sha.matches(revision) && P.sha.matches(sha256) &&
            profile.matches(Regex("K0[1-7]|E0[1-9]")))
        fun call(method: String, configure: (JSONObject) -> Unit = {}): JSONObject {
            val request = JSONObject().put("method", method).put("namespace", namespace).put("revision", revision)
            configure(request)
            return JSONObject(runtime.request(request.toString()))
        }
        fun exact(row: JSONObject) = row.getString("profile") == profile &&
            row.getString("namespace") == namespace && row.getString("revision") == revision
        val opened = call("capabilities")
        require(exact(opened) && opened.getString("protocol") == "asterion.native/1" &&
            opened.getString("authority") == "Authorized" && opened.getString("preservedBaselineSha256") == sha256 &&
            !opened.getBoolean("edit") && !opened.getBoolean("tasks") && !opened.getBoolean("compute")) {
            "The original needs a trusted, physically pinned read-only opening."
        }
        val observed = call("verifyClosure") {
            it.put("semanticTables", true).put("history", false).put("includeOptional", false)
                .put("maximumClosureBytes", maximumBytes)
        }
        val report = observed.getJSONObject("report")
        val closure = observed.getJSONObject("closure")
        val tables = observed.getJSONObject("semanticTables")
        require(observed.getBoolean("complete") && exact(report) && report.getString("authority") == "authorized-for-observation" &&
            report.getLong("committedBytes") == extent && report.getLong("physicalBytes") == extent &&
            report.getLong("ignoredTailBytes") == 0L && !report.getBoolean("retainedLogicalRevision") &&
            !report.getBoolean("mechanismsExecuted") && closure.getBoolean("complete") &&
            !closure.getBoolean("includeReplay") && !closure.getBoolean("includeOptional") &&
            P.sha.matches(closure.getString("closureDigest")) && closure.getLong("chunks") > 0 &&
            listOf("objects", "mechanisms").all { role ->
                val table = tables.getJSONObject(role)
                table.getBoolean("complete") && table.getLong("entries") > 0
            }) { "The signed source or its reachable object and mechanism tables are incomplete." }
        val history = call("history") { it.put("limit", 1) }
        val entries = history.getJSONArray("revisions")
        require(history.getBoolean("complete") && entries.length() == 1 &&
            entries.getJSONObject(0).getString("revision") == revision &&
            entries.getJSONObject(0).getJSONArray("parents").length() == 0) { "Expected the first signed logical revision." }
        val manifest = report.getString("signedManifestChunk")
        RandomAccessFile(file, "r").use { input ->
            require(input.length() == extent)
            input.seek(extent - 112)
            val trailer = ByteArray(112)
            input.readFully(trailer)
            firstTrailer(trailer, extent, manifest)
        }
        return JSONObject().put("profile", profile).put("namespace", namespace).put("revision", revision)
            .put("manifestChunk", manifest).put("candidateSha256", sha256)
            .put("closureDigest", closure.getString("closureDigest"))
    }
}
