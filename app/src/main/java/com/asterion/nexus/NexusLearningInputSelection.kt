package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** A pointer to the last explicitly saved/reviewed lesson. No read grant,
 * inspection, learning consent, independent evidence or native result is
 * restored from this record. Existing exact originals must be rechecked. */
internal object NexusLearningInputSelection {
    data class Saved(val references: List<Uri>, val hashes: List<String>,
                     val restrictions: String, val maximum: Long)
    private const val SCHEMA = "nexus.learning-input-selection/1"
    private const val MAX_RECORD = 128 * 1024
    private fun record(c: Context, profile: String): AtomicFile {
        require(profile in NexusIntegratedExecutables.profiles)
        val folder = File(c.noBackupFilesDir, "nexus-learning-selections").absoluteFile
        require(folder.canonicalFile == folder)
        require(folder.mkdirs() || folder.isDirectory)
        return AtomicFile(File(folder, "$profile.json"))
    }
    private fun checked(saved: Saved): Saved {
        require(saved.references.size in 1..16 && saved.references.distinct().size == saved.references.size &&
            saved.hashes.size == saved.references.size && saved.hashes.all { NexusCorpusProtocol.sha.matches(it) } &&
            saved.references.all { it.scheme == "content" && it.toString().length <= 8192 } &&
            NexusCorpusProtocol.utf8(saved.restrictions).size in 1..2048)
        NexusCreatorSpans.range(saved.maximum)
        return saved
    }
    fun save(c: Context, profile: String, saved: Saved, signal: CancellationSignal) {
        checked(saved)
        val row = JSONObject().put("schema", SCHEMA).put("profile", profile)
            .put("references", JSONArray(saved.references.map(Uri::toString)))
            .put("hashes", JSONArray(saved.hashes)).put("restrictions", saved.restrictions)
            .put("maximum", saved.maximum)
        val raw = NexusCorpusProtocol.utf8(row.toString())
        require(raw.size <= MAX_RECORD)
        signal.throwIfCanceled()
        val target = record(c, profile)
        val output = target.startWrite()
        try {
            output.write(raw)
            output.fd.sync()
            signal.throwIfCanceled()
            target.finishWrite(output)
        } catch (failure: Throwable) { target.failWrite(output); throw failure }
    }
    fun load(c: Context, profile: String, signal: CancellationSignal): Saved? {
        signal.throwIfCanceled()
        val input = try { record(c, profile).openRead() } catch (_: FileNotFoundException) { return null }
        val raw = input.use { it.readNBytes(MAX_RECORD + 1) }
        signal.throwIfCanceled()
        require(raw.size in 1..MAX_RECORD)
        val row = JSONObject(String(raw, Charsets.UTF_8))
        require(row.getString("schema") == SCHEMA && row.getString("profile") == profile)
        val refs = row.getJSONArray("references")
        val hashes = row.getJSONArray("hashes")
        require(refs.length() in 1..16 && refs.length() == hashes.length())
        return checked(Saved(List(refs.length()) { Uri.parse(refs.getString(it)) },
            List(hashes.length()) { hashes.getString(it) }, row.getString("restrictions"), row.getLong("maximum")))
    }
}
