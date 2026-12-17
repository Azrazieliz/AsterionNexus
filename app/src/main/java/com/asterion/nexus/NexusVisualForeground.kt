package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.asterion.nexus.NexusVisualIntake.Profile
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream

/** External documents and personal owner-authored lessons re-enter the
 * same curriculum. Reopen, reauthorize and rehash every teaching original
 * before and after each native checkpoint. No held-out paths or pixels. */
internal class NexusVisualForeground private constructor(
    private val review: Review, private val permit: Uri?, private val proof: String,
    private val active: CancellationSignal, private val personal: NexusVisualLessonPermit.Approved? = null,
    private val projection: NexusVisualLessonSource.Projection? = null
) : NexusForegroundIntake {
    init { require((permit == null) == (personal != null)) }
    override val profile = review.mode.code
    override val job = review.pin.job
    override val binding = review.pin.binding
    override val maximumStorageBytes = review.pin.maximumStorageBytes
    val approvalScope get()=review.pin.scope
    internal val imported get() = personal == null
    override fun continuation():JSONObject=personal?.locator() ?: JSONObject().put("schema","nexus.visual-continuation/1")
        .put("profile",profile).put("job",job).put("binding",binding).put("scope",review.pin.scope)
        .put("maximum",maximumStorageBytes).put("roster",review.roster).put("boundaries",review.boundaries)
        .put("notBefore",review.notBefore).put("expires",review.expires).put("trusted",review.trusted)
        .put("references",JSONArray(review.documents.map{it.toString()})).put("permit",checkNotNull(permit).toString()).put("proof",proof)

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
            NexusCreatorSpans.review(c,mode.code,opened.pin.job,maximumStorageBytes,signal)
            return Review(mode, chosen, trusted, opened.roster, opened.pin, opened.selection.boundaries,
                opened.selection.notBefore, opened.selection.expires)
        }

        /** Never reacquire a URI grant in a worker. All sources and the open
         * construction license must still pass the exact foreground checks. */
        internal fun restore(c:Context,row:JSONObject,signal:CancellationSignal):NexusVisualForeground{
            if (row.getString("schema") == NexusVisualLessonPermit.LOCATOR)
                return personal(c, NexusVisualLessonVault.load(c, row), signal)
            val profile=Profile.entries.single{it.code==row.getString("profile")}
            val chosen=row.getJSONArray("references")
            require(chosen.length() in 2..9)
            fun location(raw:String)=Uri.parse(raw).also{
                signal.throwIfCanceled()
                require(it.toString()==raw&&NexusCreatorWriting.local(c,it)&&NexusRetainedRead.has(c,it)){
                    "Restore the exact original's authorized read before resuming."
                }
            }
            val files=List(chosen.length()){location(chosen.getString(it))}
            val permit=location(row.getString("permit"))
            require(files.distinct().size==files.size&&permit !in files)
            val pin=NexusVisualIntake.Pin(row.getString("job"),row.getString("scope"),row.getString("binding"),
                NexusCreatorSpans.range(row.getLong("maximum")))
            val review=Review(profile,files,row.getString("trusted"),row.getString("roster"),pin,
                row.getString("boundaries"),row.getLong("notBefore"),row.getLong("expires"))
            return NexusVisualForeground(review,permit,row.getString("proof"),signal).also{
                require(NexusCorpusProtocol.same(it.continuation(),row))
                it.recheck(c,signal)
            }
        }

        /** Phone-authored and externally supplied lessons share the very
         * same native curriculum, approval scope and revision journal. */
        internal fun personal(c: Context, permit: NexusVisualLessonPermit.Approved,
                              signal: CancellationSignal): NexusVisualForeground {
            signal.throwIfCanceled()
            check(NexusCreatorTraining.fullAvailable(permit.profile))
            val saved = NexusVisualLessonVault.load(c, permit.locator())
            val projection = saved.recipe.frame?.let { NexusVisualLessonSource.Projection(saved.recipe) }
            val verified = saved.recheck(c, signal, projection).first
            // Recheck current exclusion metadata once on entry to a run.
            // No raw holdout, scores, or opaque cross-vault lock per slice.
            NexusVisualLessonVault.admit(c, verified, saved.recipe, signal)
            val selection = verified.selection
            val review = Review(selection.profile, listOf(saved.uri), saved.trusted, verified.roster, verified.pin,
                selection.boundaries, selection.notBefore, selection.expires)
            return NexusVisualForeground(review, null, saved.proofSha, signal, saved, projection)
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
        personal?.let { saved ->
            val reopened = NexusVisualLessonVault.load(c, saved.locator()).recheck(c, signal, projection)
            require(reopened.first.pin == review.pin && reopened.first.roster == review.roster &&
                NexusVisualRights.hash(reopened.second) == proof)
            return reopened
        }
        val input = open(c, review.mode, review.documents, review.trusted, signal,maximumStorageBytes)
        require(input.roster == review.roster && input.pin == review.pin)
        val signature = read(c, checkNotNull(permit), 128, signal)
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
        personal?.let { NexusVisualLessonVault.requireFrozen(c, it.recipe) }
        val graph = ByteArray(review.mode.bytes)
        DataInputStream(c.assets.open(review.mode.asset)).use {
            it.readFully(graph)
            require(it.read() == -1)
        }
        return NexusVisualIntake.prepare(graph, input.selection, input.owner, review.pin, signature,
            System.currentTimeMillis(), prior,signal::throwIfCanceled)
    }
}
