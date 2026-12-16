package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/** Serialize admission of personal originals across processes and profiles.
 * No keys, approval data, case identifiers or source content in this lock.
 * Order: take this lease, check other vaults one at a time, then recheck
 * and write one signed local record. No provider access or user prompt. */
internal object NexusLessonCustody {
    class Busy : IllegalStateException("Another private lesson is being saved. Try again when it finishes.")

    fun <T> enroll(c: Context, signal: CancellationSignal, admit: () -> T): T {
        signal.throwIfCanceled()
        val lock = c.noBackupFilesDir.canonicalFile.toPath().resolve("nexus-lesson-custody-v1.lock")
        return FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS).use { channel ->
            val lease = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
            if (lease == null) throw Busy()
            lease.use {
                signal.throwIfCanceled()
                admit()
            }
        }
    }
}
