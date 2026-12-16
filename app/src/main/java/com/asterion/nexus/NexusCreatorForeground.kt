package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.DataInputStream

/** No acquisition by picker or grant alone. Reopen current authority
 * before reading any of the three separate local originals. */
internal class NexusCreatorForeground private constructor(
    private val reviewed: Review, private val active: CancellationSignal,
    internal val rememberSelection: Boolean
) : NexusForegroundIntake {
    override val profile = "E09"
    override val job = reviewed.pin.job
    override val binding = reviewed.pin.binding
    override val maximumStorageBytes = reviewed.approval.maximumStorageBytes
    internal val resuming get() = reviewed.resuming
    internal fun source() = NexusCreatorResume.Source(reviewed.owner, reviewed.approval.sheetSha, binding,
        (listOf(reviewed.sheet) + reviewed.media).map { NexusCorpusProtocol.digest(it.toString()) })
    override fun continuation()=NexusRetainedTrainingIntake.locator(this,listOf(reviewed.sheet)+reviewed.media,reviewed.owner)

    class Review internal constructor(
        val owner: String, val sheet: Uri, val media: List<Uri>,
        val approval: NexusCreatorApproval, val pin: NexusCreatorIntake.Pin,
        val resuming: NexusCreatorResume.Witness? = null
    ) {
        fun start(signal: CancellationSignal, remember: Boolean = false): NexusCreatorForeground {
            signal.throwIfCanceled()
            require(approval.current(System.currentTimeMillis()))
            require(resuming == null || remember)
            return NexusCreatorForeground(this, signal, remember)
        }
    }

    companion object {
        private fun bytes(c: Context, uri: Uri, signal: CancellationSignal, limit: Int): ByteArray {
            signal.throwIfCanceled()
            require(NexusCreatorWriting.local(c, uri) && NexusRetainedRead.has(c, uri))
            val source = NexusCreatorEvidence.read(c, uri, signal, motion = false, remaining = limit.toLong(), acquire = true)
            return checkNotNull(source.sample).also {
                require(source.evidence.getLong("length") == it.size.toLong() && NexusRetainedRead.has(c, uri))
                signal.throwIfCanceled()
            }
        }

        private fun permit(c: Context, sheet: Uri, owner: String, signal: CancellationSignal) = try {
            NexusCreatorApproval.read(bytes(c, sheet, signal, NexusCreatorApproval.MAX_BYTES), owner, System.currentTimeMillis())
        } catch (_: Exception) {
            signal.throwIfCanceled()
            throw NexusCreatorLessonSet.Problem("The Creator sheet could not be verified. Check the trusted owner key, permission dates and signed eight-lesson selection.")
        }

        private fun read(c: Context, media: List<Uri>, permission: NexusCreatorApproval, signal: CancellationSignal) =
            media.mapIndexed { i, uri ->
                require(permission.current(System.currentTimeMillis()))
                val limit = NexusCreatorIntake.bytes(i)
                val raw = bytes(c, uri, signal, limit)
                require(raw.size == limit &&
                    NexusCreatorIntake.hash(raw) == permission.roots.getValue(NexusCreatorIntake.media[i]))
                NexusCreatorIntake.Source(uri.toString(), raw)
            }

        internal fun restore(c:Context,refs:List<Uri>,owner:String,signal:CancellationSignal):NexusCreatorForeground{
            require(refs.size==4)
            val sheet=refs.first();val media=refs.drop(1)
            val permission=permit(c,sheet,owner,signal)
            val originals=read(c,media,permission,signal)
            return Review(owner,sheet,media,permission,NexusCreatorIntake.inspect(originals,permission)).start(signal)
        }

        internal fun resume(c: Context, source: NexusCreatorResume.Source,
                            witness: NexusCreatorResume.Witness, signal: CancellationSignal): Review {
            val files = NexusCreatorResume.documents(c, source, signal)
            val sheet = files.first()
            val media = files.drop(1)
            val permission = permit(c, sheet, source.owner, signal)
            if (permission.sheetSha != source.sheet)
                throw NexusCreatorLessonSet.Problem("The saved lesson sheet changed. Restore the exact signed sheet before resuming.")
            val originals = read(c, media, permission, signal)
            val pin = NexusCreatorIntake.inspect(originals, permission)
            require(pin.job == witness.address.job && pin.binding == source.binding)
            NexusCreatorSpans.review(c, "E09", pin.job, permission.maximumStorageBytes, signal)
            signal.throwIfCanceled()
            require(permission.current(System.currentTimeMillis()))
            return Review(source.owner, sheet, media, permission, pin, witness)
        }

        fun inspect(c: Context, files: List<Uri>, owner: String, signal: CancellationSignal,
                    unorderedMedia: Boolean = false): Review {
            require(files.size == 4 && files.distinct().size == 4 && files.all { NexusCreatorWriting.local(c, it) })
            signal.throwIfCanceled()
            val sheet = files.first()
            val media = files.drop(1)
            NexusRetainedRead.retain(c, sheet)
            val permission = permit(c, sheet, owner, signal)
            for (uri in media) {
                signal.throwIfCanceled()
                NexusRetainedRead.retain(c, uri)
            }
            val ordered = if (unorderedMedia) {
                val limit = NexusCreatorIntake.media.indices.maxOf { NexusCreatorIntake.bytes(it) }
                val inputs = media.map { uri ->
                    signal.throwIfCanceled()
                    require(permission.current(System.currentTimeMillis()))
                    NexusCreatorIntake.Source(uri.toString(), bytes(c, uri, signal, limit))
                }
                try {
                    NexusCreatorIntake.mediaOrder(inputs, permission.roots).map { media[it] }
                } catch (_: IllegalArgumentException) {
                    throw NexusCreatorLessonSet.Problem("The sheet is signed, but these observations do not match. Choose the exact image, audio and video supplied with it.")
                }
            } else media
            // Re-read through the ordinary per-role limits and live hash
            // checks. A change during matching can never sign another job.
            val sources = read(c, ordered, permission, signal)
            val pin = NexusCreatorIntake.inspect(sources, permission)
            NexusCreatorSpans.review(c,"E09",pin.job,permission.maximumStorageBytes,signal)
            signal.throwIfCanceled()
            require(permission.current(System.currentTimeMillis()))
            return Review(owner, sheet, ordered, permission, pin)
        }
    }

    /** Reacquire the draft lease only after runFull has released it. The
     * terminal registry must bind the same bytes reviewed and learned here. */
    fun retained(c: Context, result: JSONObject, signal: CancellationSignal): NexusGenesisJobs.CreatorStudy {
        recheck(c, signal)
        val study = NexusCreatorDrafts(c, job).exclusive {
            val input = checkNotNull(NexusCreatorTraining.fullTerminal(c, job, profile, signal))
            require(input.approval == binding && input.originals == reviewed.approval.roots.values.toSet() &&
                input.requestSha == result.get("requestSha256") && input.checkpointSha == result.get("checkpointSha256"))
            NexusGenesisJobs.creatorStudy(input, signal)
        }
        recheck(c, signal)
        return study
    }

    private fun reopen(c: Context, signal: CancellationSignal): Pair<NexusCreatorApproval, List<NexusCreatorIntake.Source>> {
        require(signal === active && reviewed.approval.current(System.currentTimeMillis()))
        val current = permit(c, reviewed.sheet, reviewed.owner, signal)
        require(current.scopeSha == reviewed.approval.scopeSha && current.sheetSha == reviewed.approval.sheetSha)
        val inputs = read(c, reviewed.media, current, signal)
        require(current.current(System.currentTimeMillis()))
        signal.throwIfCanceled()
        return current to inputs
    }

    override fun recheck(c: Context, signal: CancellationSignal) {
        reopen(c, signal)
    }

    override fun prepare(c: Context, signal: CancellationSignal): JSONObject {
        val (current, sources) = reopen(c, signal)
        val graphs = ByteArray(NexusCreatorIntake.GRAPH_BYTES)
        DataInputStream(c.assets.open(NexusCreatorIntake.ASSET)).use {
            it.readFully(graphs)
            require(it.read() == -1)
        }
        return NexusCreatorIntake.request(graphs, sources, current, reviewed.pin).also {
            signal.throwIfCanceled()
            require(current.current(System.currentTimeMillis()))
        }
    }
}
