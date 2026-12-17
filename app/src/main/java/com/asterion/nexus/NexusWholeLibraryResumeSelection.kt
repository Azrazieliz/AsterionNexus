package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/**
 * Durable navigation only. Android's saved task state can disappear on a
 * force-stop. Keep one exact address per visual profile without persisting
 * an instruction to start. Any selected address must still be in the
 * separately authenticated, non-withdrawn and non-expired approval list.
 */
internal object NexusWholeLibraryResumeSelection {
    private const val SCHEMA = "nexus.whole-library-last-selection/1"
    private const val LIMIT = 4096L
    internal sealed interface Hint {
        data object Absent : Hint
        data object Unverified : Hint
        data class Saved(val address: String) : Hint
    }
    internal data class Open(val address: String?, val lastUnavailable: Boolean = false)

    private fun valid(address: String) = NexusCorpusProtocol.sha.matches(address) && address.any { it != '0' }

    internal fun choose(active: List<String>, restored: String?, durable: Hint): Open {
        require(active.all(::valid) && active.distinct().size == active.size)
        // A stale task bundle cannot substitute another active scope for the
        // last exact durable selection. Multiple unrelated approvals are a
        // choice, not a reason to default to the newest one.
        return when (durable) {
            is Hint.Saved -> if (durable.address in active) Open(durable.address) else Open(null,true)
            Hint.Unverified -> Open(null,true)
            Hint.Absent -> when {
                restored != null -> if (restored in active) Open(restored) else Open(null,true)
                active.size == 1 -> Open(active.single())
                else -> Open(null)
            }
        }
    }

    private fun file(c: Context,profile: String): AtomicFile {
        require(NexusLibraryLearningApproval.supports(profile))
        val root = c.noBackupFilesDir.canonicalFile
        val path = File(root,"nexus-whole-library-last-$profile.json")
        for (f in listOf(path,File(path.path + ".bak"),File(path.path + ".new")))
            require(f.canonicalFile == f && (!f.exists() || f.isFile) && f.length() <= LIMIT)
        return AtomicFile(path)
    }

    /** Reads one bounded private navigation record, never opens an original,
     * renews a key or runs a native optimizer. Called off the main thread. */
    @Synchronized fun read(c: Context,profile: String,signal: CancellationSignal): Hint {
        signal.throwIfCanceled()
        val out = try {
            val location = file(c,profile)
            if (!location.baseFile.exists() && !File(location.baseFile.path+".bak").exists()) return Hint.Absent
            val key = NexusExecutableKeys.existingOperator() ?: return Hint.Unverified
            val raw = location.openRead().use { input ->
                val length = input.channel.size()
                require(length in 1..LIMIT)
                ByteArray(length.toInt()).also {
                    java.io.DataInputStream(input).readFully(it)
                    require(input.read() == -1)
                }
            }
            val split = raw.indexOf(10.toByte())
            require(split in 1..256)
            val proof = android.util.Base64.decode(raw.copyOfRange(0,split),android.util.Base64.NO_WRAP)
            require(java.security.Signature.getInstance("SHA256withECDSA").run {
                initVerify(key);update(raw,split+1,raw.size-split-1);verify(proof)
            })
            val row = JSONObject(String(raw,split+1,raw.size-split-1,Charsets.UTF_8))
            require(row.keys().asSequence().toSet() == setOf("schema","profile","approvalSha256") &&
                row.get("schema") == SCHEMA && row.get("profile") == profile)
            val address = row.getString("approvalSha256")
            require(valid(address))
            Hint.Saved(address)
        } catch (_: Exception) { Hint.Unverified }
        signal.throwIfCanceled()
        return out
    }

    /** One explicit selection/start only. Reopening UI never re-saves a
     * hint as a valid approval; neither the hint nor its signature is one. */
    @Synchronized fun remember(c: Context,profile: String,address: String,signal: CancellationSignal) {
        require(valid(address))
        val approval = NexusWholeLibraryApproval.requireLibraryActive(c,address,signal)
        require(approval.profile == profile && approval.approvalSha256 == address)
        val f = file(c,profile)
        if (read(c,profile,signal) == Hint.Saved(address)) return
        val body = JSONObject().put("schema",SCHEMA).put("profile",profile).put("approvalSha256",address)
        if (NexusPhoneBudget.spendable(c.noBackupFilesDir) < LIMIT * 2)
            throw NexusLibraryLearningApproval.Unavailable("Not enough space to save this Library session’s place.")
        signal.throwIfCanceled()
        NexusPhoneReview.save(f,body)
        check(read(c,profile,signal) == Hint.Saved(address))
    }
}
