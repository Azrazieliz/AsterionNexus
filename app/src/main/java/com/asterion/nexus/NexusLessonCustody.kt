package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean

/** Serialize admission of personal originals across processes and profiles.
 * No keys, approval data, case identifiers or source content in this lock.
 * Order: take this lease, check other vaults one at a time, then recheck
 * and write one signed local record. No provider access or user prompt. */
internal object NexusLessonCustody {
    class Busy : IllegalStateException("Another private lesson is being saved. Try again when it finishes.")
    private val saving = AtomicBoolean(false)

    fun <T> enroll(c: Context, signal: CancellationSignal, admit: () -> T): T {
        signal.throwIfCanceled()
        val lock = c.noBackupFilesDir.canonicalFile.toPath().resolve("nexus-lesson-custody-v1.lock")
        // POSIX locks are process-wide: even closing a *different* file
        // descriptor for this inode can release another thread's lock.
        if (!saving.compareAndSet(false, true)) throw Busy()
        try {
            return FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS).use { channel ->
                val lease = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
                if (lease == null) throw Busy()
                lease.use {
                    signal.throwIfCanceled()
                    admit()
                }
            }
        } finally { saving.set(false) }
    }
}
