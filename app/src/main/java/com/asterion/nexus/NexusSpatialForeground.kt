package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.DataInputStream

/** No service or background entry. Reopen local documents by the selected
 * retained SAF grants. Only immutable hashes and route identity survive a read. */
internal class NexusSpatialForeground private constructor(
    private val documents: List<Uri>, val reviewed: NexusSpatialIntake.Pin
) : NexusForegroundIntake {
    override val profile = reviewed.profile
    override val job = reviewed.job
    override val binding = reviewed.binding
    override val maximumStorageBytes = reviewed.maximumStorageBytes

    companion object {
        private val s = NexusSpatialIntake
        private fun read(c: Context, profile: String, documents: List<Uri>, signal: CancellationSignal): Map<String,ByteArray> {
            val roles = s.sources(profile)
            require(documents.size == roles.size && documents.distinct().size == roles.size)
            return roles.mapIndexed { index, role ->
                signal.throwIfCanceled()
                val uri = documents[index]
                require(NexusCreatorWriting.local(c,uri))
                role.role to requireNotNull(NexusCreatorEvidence.read(c,uri,signal,motion=false,
                    remaining=role.limit.toLong(),acquire=true).sample)
            }.toMap()
        }

        /** Explicit local inspection only; no journal, key or native call. */
        fun inspect(c: Context, profile: String, selected: List<Uri>, owner: String,
                    signal: CancellationSignal): NexusSpatialForeground {
            val documents = selected.toList()
            require(documents.size == s.sources(profile).size && documents.distinct().size == documents.size)
            require(documents.all { NexusCreatorWriting.local(c,it) })
            documents.forEach { signal.throwIfCanceled(); NexusRetainedRead.retain(c,it) }
            val inputs = read(c,profile,documents,signal)
            val reviewed = s.inspect(profile,documents.map(Uri::toString),inputs,owner,System.currentTimeMillis())
            NexusCreatorSpans.admit(c.noBackupFilesDir.canonicalFile,reviewed.job,reviewed.maximumStorageBytes)
            signal.throwIfCanceled()
            return NexusSpatialForeground(documents,reviewed)
        }
    }

    override fun recheck(c: Context, signal: CancellationSignal) {
        val inputs = read(c,profile,documents,signal)
        require(s.inspect(profile,documents.map(Uri::toString),inputs,reviewed.owner,System.currentTimeMillis()) == reviewed)
        signal.throwIfCanceled()
    }

    override fun prepare(c: Context, signal: CancellationSignal): JSONObject {
        val inputs = read(c,profile,documents,signal)
        val raw = ByteArray(if (profile == "E03") 305834 else 260553)
        DataInputStream(c.assets.open(s.asset(profile))).use { it.readFully(raw); require(it.read() == -1) }
        return s.request(raw,documents.map(Uri::toString),inputs,reviewed,System.currentTimeMillis(),signal::throwIfCanceled)
    }
}
