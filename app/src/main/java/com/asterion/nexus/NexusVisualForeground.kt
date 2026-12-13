package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.asterion.nexus.NexusVisualIntake.Profile
import org.json.JSONObject
import java.io.DataInputStream

/** UI retains only the chosen local references and their review, not pixels,
 * signed permits or held-out material. Reopen, reauthorize and rehash every
 * original before and after each native checkpoint. */
internal class NexusVisualForeground private constructor(
    private val review: Review, private val permit: Uri, private val proof: String,
    private val active: CancellationSignal
) : NexusForegroundIntake {
    override val profile = review.mode.code
    override val job = review.pin.job
    override val binding = review.pin.binding
    override val maximumStorageBytes = review.pin.maximumStorageBytes
    val approvalScope get()=review.pin.scope

    class Review internal constructor(
        val mode: Profile, val documents: List<Uri>, val trusted: String,
        val roster: String, val pin: NexusVisualIntake.Pin, val boundaries: String,
        val notBefore: Long, val expires: Long
    )

    companion object {
        private fun read(c: Context, uri: Uri, limit: Int, signal: CancellationSignal): ByteArray {
            signal.throwIfCanceled()
            require(NexusCreatorWriting.local(c, uri))
            val source = NexusCreatorEvidence.read(c, uri, signal, motion = false, remaining = limit.toLong(), acquire = true)
            val bytes = checkNotNull(source.sample)
            require(bytes.size.toLong() == source.evidence.getLong("length") && NexusRetainedRead.has(c, uri))
            return bytes
        }

        private fun open(c: Context, mode: Profile, documents: List<Uri>, trusted: String,
                         signal: CancellationSignal,maximumStorageBytes:Long): NexusVisualRights.Open {
            val roles = NexusVisualRights.roles(mode, documents.size == 8)
            require(documents.size == roles.size + 1 && documents.distinct().size == documents.size)
            val raw = read(c, documents.last(), NexusVisualRights.LIMIT, signal)
            val originals = roles.mapIndexed { i, role ->
                val max = when (role) {
                    "source", "target", "fit-1", "fit-2" -> 128 * 1024
                    "annotation" -> 16384
                    else -> 6144
                }
                NexusVisualRights.Source(role, documents[i].toString(), read(c, documents[i], max, signal))
            }
            return NexusVisualRights.open(mode, originals, raw, trusted,maximumStorageBytes).also { signal.throwIfCanceled() }
        }

        fun inspect(c: Context, mode: Profile, documents: List<Uri>, trusted: String, signal: CancellationSignal,
                    maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES): Review {
            check(NexusCreatorTraining.fullAvailable(mode.code))
            val chosen = documents.toList()
            require(chosen.size == NexusVisualRights.roles(mode, chosen.size == 8).size + 1 &&
                chosen.distinct().size == chosen.size && chosen.all { NexusCreatorWriting.local(c, it) })
            chosen.forEach { signal.throwIfCanceled(); NexusRetainedRead.retain(c, it) }
            val opened = open(c, mode, chosen, trusted, signal,maximumStorageBytes)
            NexusCreatorSpans.admit(c.noBackupFilesDir.canonicalFile,opened.pin.job,maximumStorageBytes)
            return Review(mode, chosen, trusted, opened.roster, opened.pin, opened.selection.boundaries,
                opened.selection.notBefore, opened.selection.expires)
        }

        fun authorize(c: Context, review: Review, permit: Uri, signal: CancellationSignal): NexusVisualForeground {
            signal.throwIfCanceled()
            check(NexusCreatorTraining.fullAvailable(review.mode.code))
            require(permit !in review.documents && NexusCreatorWriting.local(c, permit))
            NexusRetainedRead.retain(c, permit)
            val proof = NexusVisualRights.hash(read(c, permit, 128, signal))
            return NexusVisualForeground(review, permit, proof, signal).also { it.recheck(c, signal) }
        }
    }

    private fun reopen(c: Context, signal: CancellationSignal): Pair<NexusVisualRights.Open, ByteArray> {
        require(signal === active)
        signal.throwIfCanceled()
        check(NexusCreatorTraining.fullAvailable(profile))
        val input = open(c, review.mode, review.documents, review.trusted, signal,maximumStorageBytes)
        require(input.roster == review.roster && input.pin == review.pin)
        val signature = read(c, permit, 128, signal)
        require(NexusVisualRights.hash(signature) == proof)
        return input to signature
    }

    override fun recheck(c: Context, signal: CancellationSignal) {
        val (input, signature) = reopen(c, signal)
        NexusVisualIntake.requireCurrent(input.selection, input.owner, review.pin, signature, System.currentTimeMillis())
        signal.throwIfCanceled()
    }

    override fun prepare(c:Context,signal:CancellationSignal)=prepareVisual(c,signal,null)
    fun prepareVisual(c: Context, signal: CancellationSignal,prior:JSONObject?): JSONObject {
        val (input, signature) = reopen(c, signal)
        val graph = ByteArray(review.mode.bytes)
        DataInputStream(c.assets.open(review.mode.asset)).use {
            it.readFully(graph)
            require(it.read() == -1)
        }
        return NexusVisualIntake.prepare(graph, input.selection, input.owner, review.pin, signature,
            System.currentTimeMillis(), prior,signal::throwIfCanceled)
    }
}
