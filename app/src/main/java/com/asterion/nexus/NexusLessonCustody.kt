package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean

/** Serialize admission of lesson and comparison originals across processes and profiles.
 * No keys, approval data, case identifiers or source content in this lock.
 * Order: take this lease, check other vaults one at a time, then recheck
 * and write one signed local record. No provider access or user prompt. */
internal object NexusLessonCustody {
    class Busy : IllegalStateException("Another private lesson is being saved. Try again when it finishes.")
    private val saving = AtomicBoolean(false)

    /**
     * Negative evidence only, derived from the exact scope reauthenticated
     * by advanceFull. Neither family labels nor ancestors become observations.
     * In particular, a signed Creator tensor is not its source photograph.
     * Its source can only be excluded when that lineage was actually supplied.
     */
    class Imported private constructor(
        val profile: String, val study: Set<String>, val reserved: Set<String>,
        val directReferences: Set<String>, private val start: Long, private val expires: Long
    ) {
        init {
            val p = NexusCorpusProtocol
            require(study.isNotEmpty() && study.none { it in reserved } && reserved.containsAll(directReferences))
            require((study + reserved).all { p.sha.matches(it) && it.any { digit -> digit != '0' } })
            require(start > 0 && expires > start)
        }
        fun current(now: Long) = now in start until expires

        companion object {
            fun creator(approval: NexusCreatorApproval) = Imported("E09", approval.teachingLineage.toSet(),
                approval.heldLineage.toSet(), emptySet(), approval.start, approval.end)

            fun visual(profile: String, binding: String, raw: String): Imported {
                val p = NexusCorpusProtocol
                require(profile in setOf("E01", "E02") && p.digest(raw) == binding)
                val scope = JSONObject(raw)
                require(scope.getString("schema") == "nexus.initial-visual-approval/1" &&
                    scope.getString("profile") == profile)
                val originals = mutableSetOf<String>()
                fun commitments(key: String): Set<String> {
                    val rows = scope.getJSONArray(key)
                    val pins = mutableSetOf<String>()
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONObject(i)
                        val sha = row.getString("sha256")
                        if (key == "heldOut") require(originals.add(sha))
                        pins.add(sha)
                        for (group in listOf("source", "identity", "work")) pins.add(row.getString(group))
                        val lineage = row.getJSONArray("lineage")
                        for (j in 0 until lineage.length()) pins.add(lineage.getString(j))
                    }
                    return pins
                }
                val study = commitments("selection")
                val reserved = commitments("heldOut")
                require(originals.isNotEmpty())
                return Imported(profile, study, reserved, originals.toSet(), scope.getLong("notBeforeUtcMs"),
                    scope.getLong("expiresAtUtcMs"))
            }
        }
    }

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
