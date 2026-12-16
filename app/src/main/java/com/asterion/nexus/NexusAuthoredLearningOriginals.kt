package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/** Owner-authored teaching documents, saved only by an explicit foreground
 * action. They do not enter the Library, search index, upload queue, or any
 * evidence/permission ledger. Reopening one never authorizes learning. */
internal object NexusAuthoredLearningOriginals {
    const val MAX_BYTES = 256 * 1024
    data class Saved(val uri: Uri, val sha: String)
    internal data class Original(val file: File, val profile: String, val role: String,
                                 val sha: String, val bytes: Long)

    private fun authority(c: Context) = c.packageName + ".learning-originals"
    private fun hash(raw: ByteArray) = NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    private fun parts(profile: String, role: String, sha: String) =
        profile in NexusIntegratedExecutables.profiles &&
            role.matches(Regex("[a-z][a-z0-9-]{0,47}")) && NexusCorpusProtocol.sha.matches(sha)

    private fun uri(c: Context, profile: String, role: String, sha: String): Uri =
        Uri.Builder().scheme("content").authority(authority(c)).appendPath("original")
            .appendPath(profile).appendPath(role).appendPath(sha).build()

    fun belongs(c: Context, selected: Uri) = selected.scheme == "content" && selected.authority == authority(c)

    internal fun resolve(c: Context, selected: Uri): Original {
        require(belongs(c, selected) && selected.pathSegments.size == 4 &&
            selected.pathSegments.first() == "original" && selected.query == null && selected.fragment == null)
        val (_, profile, role, sha) = selected.pathSegments
        require(parts(profile, role, sha) && selected == uri(c, profile, role, sha))
        val root = File(c.noBackupFilesDir, "nexus-learning-originals").absoluteFile
        val folder = File(File(root, profile), role).absoluteFile
        val file = File(folder, "$sha.txt").absoluteFile
        require(root.canonicalFile == root && folder.canonicalFile == folder && file.canonicalFile == file &&
            Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() in 1..MAX_BYTES.toLong())
        return Original(file, profile, role, sha, file.length())
    }

    fun local(c: Context, selected: Uri) = runCatching { resolve(c, selected); true }.getOrDefault(false)

    fun read(c: Context, selected: Uri, signal: CancellationSignal): ByteArray {
        signal.throwIfCanceled()
        val original = resolve(c, selected)
        val raw = original.file.inputStream().use { input ->
            signal.setOnCancelListener { runCatching { input.close() } }
            try {
                signal.throwIfCanceled()
                input.readNBytes(MAX_BYTES + 1)
            } finally { signal.setOnCancelListener(null) }
        }
        signal.throwIfCanceled()
        require(raw.size.toLong() == original.bytes && raw.size <= MAX_BYTES &&
            hash(raw) == original.sha && resolve(c, selected) == original) {
            "The exact saved teaching document is unavailable or changed."
        }
        return raw
    }

    /** A retry can reopen this exact authored revision. No existing file,
     * provider grant, publication hold, or same-name document is replaced. */
    fun saveText(c: Context, profile: String, role: String, text: String, signal: CancellationSignal): Saved {
        val raw = NexusCorpusProtocol.utf8(text)
        require(raw.size in 1..MAX_BYTES && String(raw, Charsets.UTF_8) == text)
        val sha = hash(raw)
        require(parts(profile, role, sha))
        signal.throwIfCanceled()
        val root = File(c.noBackupFilesDir, "nexus-learning-originals").absoluteFile
        val folder = File(File(root, profile), role).absoluteFile
        require(root.canonicalFile == root && folder.canonicalFile == folder)
        require(folder.mkdirs() || folder.isDirectory)
        val selected = uri(c, profile, role, sha)
        val target = File(folder, "$sha.txt")
        if (!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            require(NexusPhoneBudget.spendable(folder) >= raw.size.toLong() + 8192) {
                "Make room on the phone before saving these teaching originals."
            }
            val pending = File.createTempFile("authored-", ".pending", folder)
            try {
                FileOutputStream(pending).use { output ->
                    output.write(raw)
                    output.fd.sync()
                }
                require(pending.setReadOnly())
                signal.throwIfCanceled()
                try { Os.link(pending.absolutePath, target.absolutePath) }
                catch (existing: ErrnoException) { if (existing.errno != OsConstants.EEXIST) throw existing }
                val fd = Os.open(folder.absolutePath, OsConstants.O_RDONLY or OsConstants.O_DIRECTORY, 0)
                try { Os.fsync(fd) } finally { Os.close(fd) }
            } finally { pending.delete() }
        }
        require(read(c, selected, signal).contentEquals(raw))
        return Saved(selected, sha)
    }
}

/** Private immutable bytes only. No path, write, caller-supplied grant or
 * externally accessible teaching material is exposed through this provider. */
class NexusAuthoredLearningProvider : ContentProvider() {
    override fun onCreate() = true
    private fun selected(uri: Uri): NexusAuthoredLearningOriginals.Original {
        require(Binder.getCallingUid() == Process.myUid())
        return NexusAuthoredLearningOriginals.resolve(checkNotNull(context), uri)
    }
    override fun getType(uri: Uri): String { selected(uri); return "text/plain" }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val original = selected(uri)
        val columns = projection?.map { it }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map { when (it) {
                OpenableColumns.DISPLAY_NAME -> "${original.profile}-${original.role}.txt"
                OpenableColumns.SIZE -> original.bytes
                else -> null
            } })
        }
    }
    override fun openFile(uri: Uri, mode: String) = openFile(uri, mode, null)
    override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        require(mode == "r")
        val original = selected(uri)
        NexusAuthoredLearningOriginals.read(checkNotNull(context), uri, signal ?: CancellationSignal())
        return ParcelFileDescriptor.open(original.file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
