package com.ailm.android.runtime

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.channels.FileChannel
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One ephemeral artwork input. Nothing in a task payload grants cleanup
 * authority. The companion marker stays locked across all reopens by native
 * decoders; a second process may recover an abandoned copy, never a live one.
 */
internal class ArtworkAnalysisStage private constructor(
    private val owner: Marker,
    val sha256: String,
    val bytes: Long,
) : Closeable {
    val file: File get() = owner.target
    override fun close() = owner.close()

    class Refused(val code: String) : IOException(code)

    private class Marker(val target: File, private val marker: File, private val lock: java.nio.channels.FileLock) : Closeable {
        private val closed = AtomicBoolean(false)

        override fun close() = release(true)

        fun release(ownsTarget: Boolean) {
            if (!closed.compareAndSet(false, true)) return
            try {
                if (!ownsTarget || !target.exists() || (target.isFile && target.canonicalFile == target && target.delete()))
                    marker.delete()
            } catch (_: IOException) {
                // Keep the marker for recovery. Never traverse a replacement.
            } finally {
                runCatching { lock.channel().close() }
            }
        }
    }

    companion object {
        private const val BUFFER = 64 * 1024
        // An unmetered, size-less provider must not stream until the entire
        // phone is full. Known-size originals use live free space instead.
        private const val UNKNOWN_MAX = 256L * 1024 * 1024
        private val markerPattern = Regex("""art-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(?:\.[a-z0-9]{1,10})?\.hold""")
        private val recovered = mutableSetOf<File>()

        private fun claim(marker: File): Marker? {
            if (!markerPattern.matches(marker.name) || !marker.isFile || marker.canonicalFile != marker) return null
            val channel = FileChannel.open(marker.toPath(), StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
            try {
                val lock = channel.tryLock()
                if (lock != null && marker.isFile && marker.canonicalFile == marker)
                    return Marker(File(marker.parentFile, marker.name.removeSuffix(".hold")), marker, lock)
            } catch (_: java.nio.channels.OverlappingFileLockException) {
                // Another call in this process still owns the copy.
            } catch (failure: Throwable) {
                channel.close()
                throw failure
            }
            channel.close()
            return null
        }

        @Synchronized
        internal fun recover(directory: File) {
            if (directory.name != "remote_ai" || directory.canonicalFile != directory || directory in recovered) return
            val markers = directory.listFiles { _, name -> markerPattern.matches(name) } ?: return
            for (file in markers) {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                try { claim(file)?.close() } catch (_: IOException) { /* no deletion without ownership */ }
            }
            recovered.add(directory)
        }

        fun copy(
            cache: File, filename: String, expectedBytes: Long,
            current: () -> Boolean,
            usable: (File) -> Long = { it.usableSpace },
            open: () -> InputStream?,
        ): ArtworkAnalysisStage {
            fun checkCurrent() {
                if (Thread.currentThread().isInterrupted || !current()) throw InterruptedIOException()
            }
            checkCurrent()
            val directory = File(cache.canonicalFile, "remote_ai")
            if ((!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) ||
                directory.canonicalFile != directory) throw Refused("scratch_unavailable")
            recover(directory)
            val initial = usable(directory)
            val reserve = maxOf(PersistentArtworkThumbnails.FREE_STORAGE_RESERVE, initial / 20)
            if (initial <= reserve) throw Refused("storage_pressure")
            if (expectedBytes > initial - reserve) throw Refused("source_needs_free_space")
            val limit = if (expectedBytes > 0L) expectedBytes else minOf(UNKNOWN_MAX, initial - reserve)
            val extension = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
                .takeIf { it != "hold" && it.matches(Regex("[a-z0-9]{1,10}")) }?.let { ".$it" }.orEmpty()
            val marker = File(directory, "art-" + java.util.UUID.randomUUID() + extension + ".hold")
            if (!marker.createNewFile()) throw Refused("scratch_unavailable")
            val lease = claim(marker) ?: throw Refused("scratch_unavailable")
            var keep = false
            var created = false
            try {
                val file = lease.target
                created = file.createNewFile()
                if (!created) throw Refused("scratch_unavailable")
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(BUFFER)
                var copied = 0L
                checkCurrent()
                val stream = open() ?: throw Refused("provider_returned_no_stream")
                stream.use { input ->
                    file.outputStream().use { output ->
                        var untilCheck = 0
                        var next = System.nanoTime()
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                            if (untilCheck <= 0 || System.nanoTime() - next >= 0) {
                                checkCurrent()
                                untilCheck = 1024 * 1024
                                next = System.nanoTime() + 500_000_000L
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) throw Refused("provider_zero_length_read")
                            if (System.nanoTime() - next >= 0) checkCurrent()
                            if (read > limit - copied)
                                throw Refused(if (expectedBytes > 0L) "source_size_mismatch"
                                    else if (limit == UNKNOWN_MAX) "unreported_length_limit" else "source_needs_free_space")
                            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                            val available = usable(directory)
                            if (available <= reserve || read > available - reserve) throw Refused("storage_pressure")
                            if (expectedBytes > 0 && expectedBytes - copied > available - reserve)
                                throw Refused("source_needs_free_space")
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            copied += read
                            untilCheck -= read
                        }
                    }
                }
                checkCurrent()
                if (copied == 0L) throw Refused("empty_source_stream")
                if (expectedBytes > 0L && copied != expectedBytes || !file.isFile || file.length() != copied)
                    throw Refused("source_size_mismatch")
                val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                return ArtworkAnalysisStage(lease, sha, copied).also { keep = true }
            } finally {
                if (!keep) lease.release(created)
            }
        }
    }
}
