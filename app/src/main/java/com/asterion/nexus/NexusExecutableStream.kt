package com.asterion.nexus

import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.DigestInputStream
import java.security.MessageDigest

/** NEXEXE01 is a single, uncompressed stream. There are no archive paths,
 * executable installers, external references or package-supplied permissions. */
internal object NexusExecutableStream {
    val roles = (1..9).map { "E0$it" }
    private val magic = "NEXEXE01".toByteArray(Charsets.US_ASCII)
    private val allowed = roles.map { "$it.asterion" }.toSet() + setOf("manifest.json", "grant.json", "receipt.json")
    const val MAX_MANIFEST = 65536
    private val p = NexusCorpusProtocol
    class Rejected(val explanation: String) : IOException(explanation)

    fun save(file: File, write: (FileOutputStream) -> Unit) {
        check(file.canonicalFile == file && file.createNewFile())
        FileOutputStream(file).use { output ->
            write(output)
            output.fd.sync()
        }
        check(file.setReadOnly())
    }

    /** Caller supplies only a private staging directory. Verification of every
     * independent owner, native signature and live route follows this pass. */
    fun receive(input: InputStream, directory: File, maximum: Long, packSha256: String, manifestSha256: String,
                pins: (String) -> List<String>, cancel: () -> Unit, progress: (String) -> Unit): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val wire = DataInputStream(DigestInputStream(input, hash))
        cancel()
        require(maximum >= 12 && p.sha.matches(packSha256) && p.sha.matches(manifestSha256))
        val mark = ByteArray(8)
        wire.readFully(mark)
        if (!mark.contentEquals(magic)) throw Rejected("Select the original Nexus Executable pack.")
        val n = wire.readInt()
        require(n in 1..MAX_MANIFEST && n <= maximum - 12)
        val raw = ByteArray(n)
        wire.readFully(raw)
        val manifest = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString()
        if (!p.equalSecret(p.digest(manifest), manifestSha256)) throw Rejected("The roster differs from the owner's pin.")
        val expected = pins(manifest)
        require(expected.size == roles.size && expected.distinct().size == roles.size && expected.all(p.sha::matches))
        var remaining = maximum - 12 - n
        val buffer = ByteArray(64 * 1024)
        roles.forEachIndexed { index, role ->
            cancel()
            progress("$role · Reading original ${index + 1} of 9")
            require(remaining >= 8)
            remaining -= 8
            val length = wire.readLong()
            if (length !in 200L..remaining) throw Rejected("$role has an invalid size or exceeds the approved limit.")
            if (length > directory.usableSpace / 2) throw Rejected("Not enough private storage to import $role safely.")
            remaining -= length
            val digest = MessageDigest.getInstance("SHA-256")
            save(File(directory, "$role.asterion")) { output ->
                var left = length
                while (left > 0) {
                    cancel()
                    val count = wire.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    require(count > 0)
                    output.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                    left -= count
                }
            }
            if (!p.equalSecret(p.hex(digest.digest()), expected[index])) throw Rejected("$role differs from the pinned original.")
        }
        cancel()
        if (wire.read() != -1 || !p.equalSecret(p.hex(hash.digest()), packSha256))
            throw Rejected("The pack differs from the owner's exact SHA-256.")
        return manifest
    }

    private fun discard(pending: File) {
        if (!pending.exists()) return
        check(pending.canonicalFile == pending && pending.isDirectory)
        for (f in requireNotNull(pending.listFiles())) {
            check(f.name in allowed && f.canonicalFile == f && f.isFile && f.delete())
        }
        check(pending.delete())
    }

    /** Per-digest advisory lock spans staging, native reopening and the only
     * visibility change. A process death leaves a hidden staging directory or
     * a complete pack. Neither a retry nor a second importer rewrites a pack. */
    fun <T> publish(root: File, id: String, sync: (File) -> Unit, cancel: () -> Unit,
                    existing: (File) -> T, stage: (File) -> T): T {
        require(p.sha.matches(id) && root.canonicalFile == root && root.isDirectory)
        val lock = File(root, ".$id.lock")
        require(lock.canonicalFile == lock)
        return RandomAccessFile(lock, "rw").use { guard ->
            val lease = guard.channel.tryLock() ?: throw Rejected("This pack is already being imported.")
            lease.use {
                cancel()
                val target = File(root, id)
                require(target.canonicalFile == target)
                if (target.exists()) return existing(target)
                val temp = File(root, ".$id.incoming")
                discard(temp)
                check(temp.mkdir())
                try {
                    val result = stage(temp)
                    check(requireNotNull(temp.list()).toSet() == allowed)
                    sync(temp)
                    cancel()
                    check(!target.exists() && temp.renameTo(target))
                    sync(root)
                    result
                } finally {
                    if (temp.exists()) discard(temp)
                }
            }
        }
    }
}
