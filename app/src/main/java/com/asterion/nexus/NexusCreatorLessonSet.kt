package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale

/** Resolve a local handoff without learning from a filename or trusting a
 * key embedded in it. A size is only enough to identify the document to
 * authenticate first. No original bytes can be read by the batch selector. */
internal object NexusCreatorLessonSet {
    class Problem(message: String) : IllegalArgumentException(message)
    private val mediaSizes = NexusCreatorIntake.media.indices.map { NexusCreatorIntake.bytes(it).toLong() }
    private val publicPrefix = "3059301306072a8648ce3d020106082a8648ce3d03010703420004"

    internal fun sheetIndex(lengths: List<Long>): Int {
        // The signed 13-source declaration alone contains 65 SHA-256
        // fields, before the observation lessons. It cannot be a raw page.
        val index = lengths.indices.singleOrNull { lengths[it] > mediaSizes.max() }
        if (index == null || lengths.size != mediaSizes.size + 1 ||
            lengths[index] > NexusCreatorApproval.MAX_BYTES ||
            lengths.filterIndexed { i, _ -> i != index }.sorted() != mediaSizes.sorted())
            throw Problem("Choose the signed Creator sheet and its three prepared originals. Ordinary photos, songs and movies are not lesson files.")
        return index
    }

    internal fun fingerprint(raw: ByteArray): String {
        require(raw.size in 1..512)
        val text = raw.toString(Charsets.US_ASCII).trim(' ', '\n', '\r', '\t')
        val pin = text.lowercase(Locale.ROOT)
        if (NexusCorpusProtocol.sha.matches(pin) && pin.any { it != '0' }) return pin
        val der = if (raw.size == 91) raw else {
            val lines = text.lines()
            require(lines.size >= 3 && lines.first() == "-----BEGIN PUBLIC KEY-----" &&
                lines.last() == "-----END PUBLIC KEY-----")
            val encoded = lines.drop(1).dropLast(1).onEach { require(it.isNotBlank()) }.joinToString("")
            Base64.getDecoder().decode(encoded).also { require(Base64.getEncoder().encodeToString(it) == encoded) }
        }
        require(der.size == 91 && NexusCorpusProtocol.hex(der).startsWith(publicPrefix))
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
        require(key.encoded.contentEquals(der))
        return NexusCreatorIntake.hash(der)
    }

    /** The owner must be identified by a separate handoff. The key file
     * is read only for foreground confirmation and never retained as a
     * permission or substituted for the approval sheet's real signature. */
    fun owner(c: Context, trusted: Uri?, typed: String, files: List<Uri>, signal: CancellationSignal): String {
        if (trusted == null) return typed.also {
            if (!NexusCorpusProtocol.sha.matches(it) || it.all { ch -> ch == '0' })
                throw Problem("Use the owner’s independently supplied SHA-256 fingerprint.")
        }
        return try {
            signal.throwIfCanceled()
            require(typed.isEmpty() && trusted !in files && NexusCreatorWriting.local(c, trusted))
            val out = ByteArrayOutputStream()
            NexusBaselineDocuments.reading(c, trusted, signal) {
                NexusBaselineDocuments.copy(it, out, 512L, signal::throwIfCanceled)
            }
            fingerprint(out.toByteArray()).also { signal.throwIfCanceled() }
        } catch (_: Exception) {
            signal.throwIfCanceled()
            throw Problem("Choose the separate trusted public key (P-256 DER or PEM) or a file containing only its SHA-256 fingerprint. Never use a private key or the lesson sheet.")
        }
    }

    fun ordered(c: Context, files: List<Uri>, signal: CancellationSignal): List<Uri> {
        val doc = DocumentsContract.Document.COLUMN_DOCUMENT_ID
        val size = DocumentsContract.Document.COLUMN_SIZE
        val flags = DocumentsContract.Document.COLUMN_FLAGS
        val lengths = try {
            require(files.size == 4 && files.distinct().size == files.size && files.all { NexusCreatorWriting.local(c, it) })
            files.map { uri ->
                signal.throwIfCanceled()
                checkNotNull(c.contentResolver.query(uri, arrayOf(doc, size, flags), null, null, null, signal)).use { cursor ->
                    require(cursor.moveToFirst() && cursor.getString(0) == DocumentsContract.getDocumentId(uri) &&
                        !cursor.isNull(1) && !cursor.isNull(2) &&
                        cursor.getInt(2) and DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT == 0)
                    val length = cursor.getLong(1)
                    require(!cursor.moveToNext())
                    length
                }
            }
        } catch (_: Exception) {
            signal.throwIfCanceled()
            throw Problem("Couldn’t identify the sheet on this phone. Choose the documents separately from device storage.")
        }
        val sheet = sheetIndex(lengths)
        signal.throwIfCanceled()
        return listOf(files[sheet]) + files.filterIndexed { i, _ -> i != sheet }
    }
}
