package com.azrael.galleryflow

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.os.StatFs
import android.util.AtomicFile
import android.util.JsonWriter
import com.asterion.nexus.NexusCorpusProtocol
import com.asterion.nexus.NexusNativeOutputGrant
import com.asterion.nexus.NexusPhoneBudget
import com.asterion.nexus.NexusVerifiedNativeExport
import com.azrael.pixivdumpsync.SourceIndexParser
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.io.Writer
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID

internal enum class CatalogFormat(val suffix: String, val mime: String) {
    JSON("json", "application/json"), CSV("csv", "text/csv")
}

internal object CatalogFields {
    // A spreadsheet formula remains executable even inside a quoted field.
    fun csv(value: String): String {
        val leading = value.firstOrNull { !it.isWhitespace() && !it.isISOControl() && it != '\uFEFF' }
        val protect = leading != null && leading in "=+-@＝＋－＠"
        return (if (protect) "\"'" else "\"") + value.replace("\"", "\"\"") + "\""
    }

    fun localAuthority(authority: String?): Boolean =
        authority == "com.android.externalstorage.documents" || authority == "com.android.providers.downloads.documents"

    fun portableUrl(value: String): String? =
        value.takeIf { SourceIndexParser.safe(it) && GalleryListing.retainable(it) }
}

/** One private immutable snapshot per format. It grants no monitoring, upload
 * or storage authority. Before the first public byte, bind the selected local
 * document by digest. Re-entry requires an explicit selection of that document.
 * The portable export implementation owns its separate write/readback journal. */
internal class ExportManager(context: Context, private val format: CatalogFormat) {
    private val app = context.applicationContext
    private val root get() = File(app.noBackupFilesDir, "gallery-catalog-export").canonicalFile
    private val stage get() = File(root, format.suffix + ".snapshot")
    private val state get() = AtomicFile(File(root, format.suffix + ".json"))

    data class Snapshot(val id: String, val created: Long, val rows: Long, val bytes: Long,
                        val sha256: String, val destination: String?, val verified: Boolean)

    private fun <T> exclusive(operation: () -> T): T {
        val dir = root
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory)
        return RandomAccessFile(File(dir, format.suffix + ".lock"), "rw").use { file ->
            val lock = file.channel.tryLock() ?: throw IOException("Another catalog operation is active")
            lock.use { operation() }
        }
    }

    private fun read(): Snapshot? {
        val raw = try { state.openRead() } catch (_: FileNotFoundException) { return null }
        val record = raw.use {
            require(it.channel.size() in 1L..2048L)
            JSONObject(it.readBytes().toString(Charsets.UTF_8))
        }
        require(record.getString("schema") == "gallery-catalog-copy/1" && record.getString("format") == format.name)
        val value = Snapshot(record.getString("id"), record.getLong("created"), record.getLong("rows"),
            record.getLong("bytes"), record.getString("sha256"), record.optString("destination").ifBlank { null },
            record.getBoolean("verified"))
        require(UUID.fromString(value.id).toString() == value.id && value.rows >= 0 && value.bytes > 0 &&
            NexusCorpusProtocol.sha.matches(value.sha256) &&
            (value.destination == null || NexusCorpusProtocol.sha.matches(value.destination)) &&
            (!value.verified || value.destination != null))
        return value
    }

    private fun persist(snapshot: Snapshot): Snapshot {
        val record = JSONObject().put("schema", "gallery-catalog-copy/1").put("format", format.name)
            .put("id", snapshot.id).put("created", snapshot.created).put("rows", snapshot.rows)
            .put("bytes", snapshot.bytes).put("sha256", snapshot.sha256)
            .put("destination", snapshot.destination).put("verified", snapshot.verified)
        val receipt = state
        val stream = receipt.startWrite()
        try {
            stream.write(record.toString().toByteArray(Charsets.UTF_8))
            receipt.finishWrite(stream)
        } catch (e: Throwable) { receipt.failWrite(stream); throw e }
        check(read() == snapshot)
        return snapshot
    }

    fun snapshot(): Snapshot? = exclusive {
        val current = read()
        // Uncommitted staging after a kill, or a completed snapshot whose
        // process ended after durable verification but before private cleanup.
        if (current == null || current.verified) stage.delete()
        current
    }

    fun discard(shown: Snapshot) = exclusive {
        check(!shown.verified && read() == shown)
        state.delete()
        check(read() == null)
        check(!stage.exists() || stage.delete())
        // No deletion, replacement or authority change on the selected document.
    }

    fun prepare(previous: Snapshot?, signal: CancellationSignal): Snapshot = exclusive {
        require(read() == previous && previous?.verified != false)
        val file = stage
        check(file.canonicalFile == file && (!file.exists() || file.delete()))
        val sha = MessageDigest.getInstance("SHA-256")
        val created = System.currentTimeMillis()
        val rows: Long
        try {
            FileOutputStream(file).use { output ->
                val limited = object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        signal.throwIfCanceled()
                        if (length.toLong() > NexusPhoneBudget.spendable(file.parentFile!!))
                            throw IOException("Not enough private storage beside the phone reserve")
                        output.write(bytes, offset, length)
                    }
                }
                val buffer = BufferedOutputStream(DigestOutputStream(limited, sha), 128 * 1024)
                val writer = OutputStreamWriter(buffer, Charsets.UTF_8)
                rows = GalleryDb(app).use { db -> writeCatalog(db, writer, signal) }
                writer.close()
                output.fd.sync()
            }
            val bytes = file.length()
            val digest = NexusCorpusProtocol.hex(sha.digest())
            file.inputStream().use {
                NexusVerifiedNativeExport.transfer(it, null, bytes, digest, signal::throwIfCanceled)
            }
            persist(Snapshot(UUID.randomUUID().toString(), created, rows, bytes, digest, null, false))
        } catch (e: Throwable) {
            // Never remove a stage that might already have a pending receipt.
            if (runCatching { read() == previous }.getOrDefault(false)) file.delete()
            throw e
        }
    }

    private fun writeCatalog(db: GalleryDb, out: Writer, signal: CancellationSignal): Long {
        var rows = 0L
        val json = if (format == CatalogFormat.JSON) JsonWriter(out).apply {
            beginObject(); name("schema").value("gallery-catalog/2")
            name("omitted").value("media links, local locators, restricted URLs, errors, cursors and event payloads")
        } else null
        db.exportRows(json != null, signal) { table, cursor ->
            val names = cursor.columnNames
            if (json != null) json.name(table).beginArray()
            else {
                out.write(names.joinToString(",") { CatalogFields.csv(it) })
                out.write("\r\n")
            }
            while (cursor.moveToNext()) {
                signal.throwIfCanceled()
                rows = Math.addExact(rows, 1L)
                if (json != null) {
                    json.beginObject()
                    for ((index, name) in names.withIndex()) {
                        json.name(name)
                        when (cursor.getType(index)) {
                            Cursor.FIELD_TYPE_NULL -> json.nullValue()
                            Cursor.FIELD_TYPE_INTEGER -> json.value(cursor.getLong(index))
                            Cursor.FIELD_TYPE_FLOAT -> json.value(cursor.getDouble(index))
                            Cursor.FIELD_TYPE_STRING -> {
                                val raw = cursor.getString(index)
                                val value = if (name == "canonical_url") CatalogFields.portableUrl(raw) else raw
                                if (value == null) json.nullValue() else json.value(value)
                            }
                            else -> throw IOException("Unsupported catalog column")
                        }
                    }
                    json.endObject()
                } else {
                    for (index in names.indices) {
                        if (index > 0) out.write(",")
                        out.write(CatalogFields.csv(cursor.getString(index).orEmpty()))
                    }
                    out.write("\r\n")
                }
            }
            json?.endArray()
        }
        json?.endObject()
        return rows
    }

    fun publish(awaiting: String, target: Uri, flags: Int, signal: CancellationSignal): Snapshot = exclusive {
        val current = checkNotNull(read())
        // A second activity may have bound the same ticket since this picker
        // was opened. A fresh-create result cannot turn into a resumed write.
        require(!current.verified && awaiting == current.pickerKey())
        require(target.scheme == "content" && CatalogFields.localAuthority(target.encodedAuthority) &&
            target.encodedQuery == null && target.encodedFragment == null && !DocumentsContract.isTreeUri(target))
        val identity = NexusNativeOutputGrant.identity(app, target)
        val required = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        require(NexusNativeOutputGrant.admitted(flags, required, identity, emptyList()))
        val key = NexusVerifiedNativeExport.destinationKey(identity)
        val prior = NexusVerifiedNativeExport.hasPrior(app, identity)
        if (current.destination == null) {
            require(!prior)
            NexusNativeOutputGrant.requireEmpty(app, target, signal)
        } else require(key == current.destination)
        val fd = app.contentResolver.openFileDescriptor(target, "r", signal) ?: throw IOException("Missing local output")
        fd.use {
            val length = it.statSize
            require(length in 0..current.bytes && (prior || length == 0L))
            // Query the volume behind the live, owner-selected document, not
            // the private stage's volume or a filename from provider metadata.
            val usable = StatFs("/proc/self/fd/" + it.fd).availableBytes
            require(current.bytes - length <= NexusPhoneBudget.spendableFrom(usable))
        }
        val bound = if (current.destination == null) persist(current.copy(destination = key)) else current
        signal.throwIfCanceled()
        NexusVerifiedNativeExport.copy(app, stage, bound.bytes, bound.sha256, target, emptyList(), signal,
            "gallery-catalog/" + format.name + "/" + bound.id, resume = prior)
        val confirmed = persist(bound.copy(verified = true))
        stage.delete()
        confirmed
    }
}

internal fun ExportManager.Snapshot.pickerKey() = id + ":" + destination.orEmpty()
