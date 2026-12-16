package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.DataInputStream

/** Reopen local documents by the selected
 * retained SAF grants. Only immutable hashes and route identity survive a read. */
internal class NexusSpatialForeground private constructor(
    val documents: List<Uri>, val reviewed: NexusSpatialIntake.Pin
) : NexusForegroundIntake {
    override val profile = reviewed.profile
    override val job = reviewed.job
    override val binding = reviewed.binding
    override val maximumStorageBytes = reviewed.maximumStorageBytes
    override fun continuation()=NexusRetainedTrainingIntake.locator(this,documents,reviewed.owner)

    companion object {
        private val s = NexusSpatialIntake
        private fun read(c: Context, profile: String, documents: List<Uri>, signal: CancellationSignal): Map<String,ByteArray> {
            val roles = s.sources(profile)
            require(documents.size == roles.size && documents.distinct().size == roles.size)
            return roles.mapIndexed { index, role ->
                signal.throwIfCanceled()
                val uri = documents[index]
                require(NexusCreatorWriting.local(c,uri)&&NexusRetainedRead.has(c,uri))
                role.role to requireNotNull(NexusCreatorEvidence.read(c,uri,signal,motion=false,
                    remaining=role.limit.toLong(),acquire=true).sample)
            }.toMap()
        }

        internal fun restore(c:Context,profile:String,documents:List<Uri>,owner:String,signal:CancellationSignal):NexusSpatialForeground{
            val raw=read(c,profile,documents,signal)
            val pin=s.inspect(profile,documents.map(Uri::toString),raw,owner,System.currentTimeMillis())
            return NexusSpatialForeground(documents,pin)
        }

        /** Explicit local inspection only; no journal, key or native call. */
        fun inspect(c: Context, profile: String, selected: List<Uri>, owner: String,
                    signal: CancellationSignal): NexusSpatialForeground {
            val documents = selected.toList()
            require(documents.size == s.sources(profile).size && documents.distinct().size == documents.size)
            require(documents.all { NexusCreatorWriting.local(c,it) })
            documents.forEach { signal.throwIfCanceled(); NexusRetainedRead.retain(c,it) }
            return admit(c,profile,documents,read(c,profile,documents,signal),owner,signal)
        }

        /** This is the same inspection as the ordered picker. Check only
         * exact local document grants after explicit inspection consent. */
        fun inspectBatch(c:Context,profile:String,selected:List<Uri>,owner:String,
                         signal:CancellationSignal):NexusSpatialForeground {
            val roles=s.sources(profile)
            val maximum=roles.maxOf{it.limit}.toLong()
            val inputs=selected.toList()
            require(inputs.size==roles.size && inputs.distinct().size==inputs.size &&
                inputs.all{NexusCreatorWriting.local(c,it)})
            val bytes=inputs.map{uri->
                signal.throwIfCanceled()
                NexusRetainedRead.retain(c,uri)
                checkNotNull(NexusCreatorEvidence.read(c,uri,signal,motion=false,remaining=maximum,acquire=true).sample)
            }
            val order=s.ordered(profile,bytes,owner,signal::throwIfCanceled)
            val documents=order.map(inputs::get)
            val ordered=roles.indices.associate{index->roles[index].role to bytes[order[index]]}
            return admit(c,profile,documents,ordered,owner,signal)
        }

        private fun admit(c:Context,profile:String,documents:List<Uri>,inputs:Map<String,ByteArray>,
                          owner:String,signal:CancellationSignal):NexusSpatialForeground {
            val reviewed=s.inspect(profile,documents.map(Uri::toString),inputs,owner,System.currentTimeMillis())
            NexusCreatorSpans.review(c,profile,reviewed.job,reviewed.maximumStorageBytes,signal)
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
