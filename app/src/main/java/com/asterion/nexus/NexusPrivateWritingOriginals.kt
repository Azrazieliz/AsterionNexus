package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import com.asterion.nexus.NexusFirstWriting.Role
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption

/** Only same-process E07 reads this private authoring store. The retained
 * selection is a shortcut, not an Android grant, evidence or training consent. */
internal object NexusPrivateWritingOriginals {
    private val P = NexusCorpusProtocol
    private const val SCHEMA = "nexus.private-writing-selection/1"
    private const val MAX_POINTER = 4096
    private fun maximum()=NexusWritingIntake.sourceAllowance()
    private val pointerIO = Any()

    internal data class Pin(val role: Role, val sha: String) {
        init { require(P.sha.matches(sha)) }
        val name get() = role.name.lowercase(java.util.Locale.ROOT)
    }

    private fun root(c: Context) = File(c.noBackupFilesDir, "nexus-learning-originals").absoluteFile
    private fun authority(c: Context) = c.packageName + ".learning-originals"
    fun owns(c: Context, uri: Uri) = uri.scheme == "content" && uri.encodedAuthority == authority(c)
    private fun locator(c: Context, pin: Pin): Uri = Uri.Builder().scheme("content")
        .authority(authority(c)).appendPath("original").appendPath("E07")
        .appendPath(pin.name).appendPath(pin.sha).build()
    private fun pin(c: Context, uri: Uri, role: Role): Pin {
        require(owns(c, uri) && uri.pathSegments.size == 4 && uri.query == null && uri.fragment == null)
        return Pin(role, uri.pathSegments.last()).also { require(locator(c, it) == uri) }
    }

    private fun exact(file: File): File = file.also { require(it.isAbsolute && it.canonicalFile == it) }
    private fun folder(root: File, pin: Pin) = exact(File(exact(root), "E07/" + pin.name))
    private fun leaf(root: File, pin: Pin) = exact(File(folder(root, pin), pin.sha + ".txt"))

    internal fun bytesFor(pin: Pin, raw: ByteArray): ByteArray = raw.also {
        require(raw.size in 1..maximum() && P.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw)) == pin.sha) {
            "The exact saved Writing original is unavailable or changed."
        }
    }

    internal fun verify(root: File, pin: Pin, check: () -> Unit): ByteArray {
        check()
        val file = leaf(root, pin)
        val before = Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        val allowance=maximum()
        require(before.isRegularFile && before.size() in 1L..allowance.toLong())
        val raw = file.inputStream().use { it.readNBytes(Math.addExact(before.size().toInt(),1)) }
        check()
        val after = Files.readAttributes(leaf(root, pin).toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        require(after.isRegularFile && after.size() == before.size() && raw.size.toLong() == before.size() &&
            before.fileKey() == after.fileKey() && before.lastModifiedTime() == after.lastModifiedTime())
        return bytesFor(pin, raw).also { check() }
    }

    fun read(c: Context, uri: Uri, role: Role, signal: CancellationSignal): ByteArray =
        verify(root(c), pin(c, uri, role), signal::throwIfCanceled)

    internal fun encode(pins: List<Pin>): ByteArray {
        require(pins.map { it.role } == Role.entries && pins.map { it.sha }.distinct().size == Role.entries.size)
        return P.utf8(JSONObject().put("schema", SCHEMA).put("originals",
            JSONArray(pins.map { JSONObject().put("role", it.name).put("sha256", it.sha) })).toString())
    }

    internal fun decode(raw: ByteArray): List<Pin> {
        require(raw.size in 1..MAX_POINTER)
        val row = JSONObject(String(raw, Charsets.UTF_8))
        require(row.keys().asSequence().toSet() == setOf("schema", "originals") && row.getString("schema") == SCHEMA)
        val refs = row.getJSONArray("originals")
        require(refs.length() == Role.entries.size)
        return Role.entries.map { role ->
            val selected = refs.getJSONObject(role.ordinal)
            require(selected.keys().asSequence().toSet() == setOf("role", "sha256"))
            Pin(role, selected.getString("sha256")).also { require(selected.getString("role") == it.name) }
        }.also { require(it.map(Pin::sha).distinct().size == it.size) }
    }

    private fun pointer(root: File) = AtomicFile(exact(File(exact(File(exact(root), "E07")), "last-authored.json")))

    private fun save(root: File, pin: Pin, bytes: ByteArray, signal: CancellationSignal) {
        val dir = folder(root, pin)
        require(dir.mkdirs() || dir.isDirectory)
        val target = leaf(root, pin)
        if (!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            require(NexusPhoneBudget.spendable(dir) >= bytes.size.toLong() + 8192) {
                "Make room on the phone before saving these Writing originals."
            }
            val pending = File.createTempFile("writing-", ".pending", dir)
            try {
                FileOutputStream(pending).use { it.write(bytes); it.fd.sync() }
                require(pending.setReadOnly())
                signal.throwIfCanceled()
                // Losing a race must reopen the exact immutable original,
                // never replace it or fall back to another teaching document.
                try { Os.link(pending.absolutePath, target.absolutePath) }
                catch (existing: ErrnoException) { if (existing.errno != OsConstants.EEXIST) throw existing }
                val fd = Os.open(dir.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
                try {
                    require(OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
                    Os.fsync(fd)
                } finally { Os.close(fd) }
            } finally { pending.delete() }
        }
        require(verify(root, pin, signal::throwIfCanceled).contentEquals(bytes))
    }

    /** Publish the reopen pointer only after all four exact files survive
     * independent readback. An interrupted attempt keeps the older pointer. */
    fun saveLesson(c: Context, text: List<String>, signal: CancellationSignal): List<NexusWrittenOriginal> {
        require(text.size == Role.entries.size)
        val root = root(c)
        val inputs = Role.entries.map { role ->
            val original = P.utf8(text[role.ordinal])
            require(original.size in 1..maximum() && String(original, Charsets.UTF_8) == text[role.ordinal])
            Pin(role, P.digest(text[role.ordinal])) to original
        }
        val pins = inputs.map { it.first }
        val raw = encode(pins)
        for ((pin, bytes) in inputs) {
            signal.throwIfCanceled()
            save(root, pin, bytes, signal)
        }
        synchronized(pointerIO) {
            signal.throwIfCanceled()
            val file = pointer(root)
            val out = file.startWrite()
            try { out.write(raw); out.fd.sync(); signal.throwIfCanceled(); file.finishWrite(out) }
            catch (e: Exception) { file.failWrite(out); throw e }
            require(file.openRead().use { it.readNBytes(MAX_POINTER + 1) }.contentEquals(raw)) {
                "The saved Writing selection could not be confirmed."
            }
        }
        return pins.map { NexusWrittenOriginal(locator(c, it), it.sha) }
    }

    /** Exact derived study bytes are kept separately from the owner's
     * manual last-authored pointer. Source authority is the verified
     * Library teacher proof, never the existence of these private files. */
    internal fun saveDerivedLesson(c:Context,text:List<String>,signal:CancellationSignal):List<NexusWrittenOriginal>{
        require(text.size==Role.entries.size)
        val root=root(c)
        return Role.entries.map{role->
            val original=P.utf8(text[role.ordinal]);val pin=Pin(role,P.digest(text[role.ordinal]))
            require(original.size in 1..maximum()&&String(original,Charsets.UTF_8)==text[role.ordinal])
            save(root,pin,original,signal)
            NexusWrittenOriginal(locator(c,pin),pin.sha)
        }
    }
    fun reopenLesson(c: Context, signal: CancellationSignal): List<NexusWrittenOriginal>? {
        signal.throwIfCanceled()
        val root = root(c)
        val raw = synchronized(pointerIO) {
            val stream = try { pointer(root).openRead() } catch (_: FileNotFoundException) { return null }
            stream.use { it.readNBytes(MAX_POINTER + 1) }
        }
        return decode(raw).map { pin ->
            verify(root, pin, signal::throwIfCanceled)
            NexusWrittenOriginal(locator(c, pin), pin.sha)
        }.also { signal.throwIfCanceled() }
    }
}
