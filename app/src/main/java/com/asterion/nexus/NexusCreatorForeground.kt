package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.DataInputStream
import java.io.ByteArrayOutputStream

/** No acquisition by picker or grant alone. Reopen current authority
 * before reading any of the three separate local originals. */
internal class NexusCreatorForeground private constructor(
    private val reviewed: Review, private val active: CancellationSignal,
    internal val rememberSelection: Boolean,
    internal val purpose: NexusCreatorAdvance.Purpose?
) : NexusForegroundIntake {
    override val profile = "E09"
    override val job = reviewed.pin.job
    override val binding = reviewed.pin.binding
    override val maximumStorageBytes = reviewed.approval.maximumStorageBytes
    internal val resuming get() = reviewed.resuming
    internal val personal get() = reviewed.personal
    internal val approval get() = reviewed.approval
    internal fun source() = NexusCreatorResume.Source(reviewed.owner, reviewed.approval.sheetSha, binding,
        reviewed.documents.map { NexusCorpusProtocol.digest(it.toString()) })
    override fun continuation():JSONObject {
        require(personal==null) { "Personal motion lessons are only approved for the foreground." }
        return NexusRetainedTrainingIntake.locator(this,reviewed.documents,reviewed.owner)
    }

    class Review internal constructor(
        val owner: String, documents: List<Uri>,
        val approval: NexusCreatorApproval, val pin: NexusCreatorIntake.Pin,
        val resuming: NexusCreatorResume.Witness? = null,
        val personal: NexusCreatorPersonalVault.Record? = null
    ) {
        val documents=documents.toList()
        init {
            require(this.documents.size==(if(personal==null)4 else NexusCreatorPersonalLesson.COUNT))
            require(this.documents.distinct()==this.documents)
            if(personal!=null)require(personal.owner==owner&&personal.sheet==approval.sheetSha&&
                personal.job==pin.job&&personal.binding==pin.binding&&pin.derivative=="K06"&&
                personal.recipe.addresses==this.documents.map{NexusCorpusProtocol.digest(it.toString())})
        }
        fun start(signal: CancellationSignal, remember: Boolean = false,
                  purpose:NexusCreatorAdvance.Purpose?=null): NexusCreatorForeground {
            signal.throwIfCanceled()
            require(approval.current(System.currentTimeMillis()))
            // A conditional offer is only a grant to project the next
            // request. It can never enter the ordinary foreground runner.
            require(purpose !is NexusCreatorAdvance.Offer)
            require(!remember || purpose!=null)
            if(personal!=null || resuming!=null)require(remember && purpose is NexusCreatorAdvance.Private)
            return NexusCreatorForeground(this, signal, remember,purpose)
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
                val limit = NexusCreatorIntake.bytes(i,permission.graph)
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
            return Review(owner,refs,permission,NexusCreatorIntake.inspect(originals,permission)).start(signal)
        }

        private fun restoreReadAccess(c: Context, files: List<Uri>, source: NexusCreatorResume.Source,
                                      witness: NexusCreatorResume.Witness, recovery: NexusCreatorResume.Recovery,
                                      signal: CancellationSignal) {
            recovery.requireExact(witness.address.job, source, witness)
            fun selected(uri: Uri, limit: Int): ByteArray {
                require(NexusCreatorWriting.local(c, uri))
                val output = ByteArrayOutputStream()
                NexusBaselineDocuments.reading(c, uri, signal) {
                    NexusBaselineDocuments.copy(it, output, limit.toLong(), signal::throwIfCanceled)
                }
                return output.toByteArray()
            }
            // Temporary picker access only. The independently pinned owner and
            // unchanged signed sheet must verify before touching any media.
            val proof = selected(files.first(), NexusCreatorApproval.MAX_BYTES)
            val auth = NexusCreatorApproval.read(proof, source.owner, System.currentTimeMillis())
            if (auth.sheetSha != source.sheet)
                throw NexusCreatorLessonSet.Problem("The saved lesson sheet changed. Select the original signed sheet.")
            val inputs = files.drop(1).mapIndexed { i, uri ->
                require(auth.current(System.currentTimeMillis()))
                val limit = NexusCreatorIntake.bytes(i,auth.graph)
                val raw = selected(uri, limit)
                if (raw.size != limit || NexusCreatorIntake.hash(raw) != auth.roots.getValue(NexusCreatorIntake.media[i]))
                    throw NexusCreatorLessonSet.Problem("An observation has changed. Restore the original files before continuing.")
                NexusCreatorIntake.Source(uri.toString(), raw)
            }
            val pin = NexusCreatorIntake.inspect(inputs, auth)
            require(pin.job == witness.address.job && pin.binding == source.binding)
            witness.verifyRetained(c.noBackupFilesDir.canonicalFile,pin.job,auth.maximumStorageBytes,signal)
            require(auth.current(System.currentTimeMillis()) && witness.address == NexusCreatorResume.availableWhileLeased(c))
            if (!NexusImprovementCampaign.personalCreatorAvailable(c))
                throw NexusCreatorLessonSet.Problem("Finish the active Creator campaign before restoring this foreground lesson.")
            recovery.retain(c, files, signal)
        }

        internal fun resume(c: Context, source: NexusCreatorResume.Source,
                            witness: NexusCreatorResume.Witness, signal: CancellationSignal,
                            recovery: NexusCreatorResume.Recovery? = null): Review {
            val job = witness.address.job
            val files = NexusCreatorResume.documents(c, job, source, signal, witness, recovery)
            if (files.size == NexusCreatorPersonalLesson.COUNT)
                return NexusCreatorPersonalPermit.restore(c, job, source, files, signal, witness, recovery)
            require(files.size == 4)
            if (recovery != null) restoreReadAccess(c, files, source, witness, recovery, signal)
            val sheet = files.first()
            val media = files.drop(1)
            val permission = permit(c, sheet, source.owner, signal)
            if (permission.sheetSha != source.sheet)
                throw NexusCreatorLessonSet.Problem("The saved lesson sheet changed. Restore the exact signed sheet before resuming.")
            val originals = read(c, media, permission, signal)
            val pin = NexusCreatorIntake.inspect(originals, permission)
            require(pin.job == job && pin.binding == source.binding)
            witness.verifyRetained(c.noBackupFilesDir.canonicalFile,pin.job,permission.maximumStorageBytes,signal)
            signal.throwIfCanceled()
            require(permission.current(System.currentTimeMillis()))
            return Review(source.owner, files, permission, pin, witness)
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
                val limit = NexusCreatorIntake.media.indices.maxOf { NexusCreatorIntake.bytes(it,permission.graph) }
                val inputs = media.map { uri ->
                    signal.throwIfCanceled()
                    require(permission.current(System.currentTimeMillis()))
                    NexusCreatorIntake.Source(uri.toString(), bytes(c, uri, signal, limit))
                }
                try {
                    NexusCreatorIntake.mediaOrder(inputs, permission.roots,permission.graph).map { media[it] }
                } catch (_: IllegalArgumentException) {
                    throw NexusCreatorLessonSet.Problem("The sheet is signed, but these observations do not match. Choose the exact image, audio and video supplied with it.")
                }
            } else media
            // Re-read through the ordinary per-role limits and live hash
            // checks. A change during matching can never sign another job.
            val sources = read(c, ordered, permission, signal)
            val pin = NexusCreatorIntake.inspect(sources, permission)
            NexusCreatorSpans.review(c,"E09",pin.job,permission.maximumStorageBytes,signal,
                NexusCreatorTraining.creatorParentCapacityForReview(c,pin.job,signal))
            signal.throwIfCanceled()
            require(permission.current(System.currentTimeMillis()))
            return Review(owner, listOf(sheet)+ordered, permission, pin)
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
        val (current,inputs)=reviewed.personal?.let {
            NexusCreatorPersonalPermit.reopen(c,it,reviewed.documents,signal)
        } ?: run {
            val approved=permit(c, reviewed.documents.first(), reviewed.owner, signal)
            require(approved.scopeSha==reviewed.approval.scopeSha && approved.sheetSha==reviewed.approval.sheetSha)
            approved to read(c, reviewed.documents.drop(1), approved, signal)
        }
        require(current.scopeSha == reviewed.approval.scopeSha && current.sheetSha == reviewed.approval.sheetSha)
        require(current.current(System.currentTimeMillis()))
        signal.throwIfCanceled()
        return current to inputs
    }

    override fun recheck(c: Context, signal: CancellationSignal) {
        reopen(c, signal)
    }

    override fun prepare(c: Context, signal: CancellationSignal): JSONObject {
        val (current, sources) = reopen(c, signal)
        val graph=current.graph
        val graphs = ByteArray(graph.bytes)
        DataInputStream(c.assets.open(graph.asset)).use {
            it.readFully(graphs)
            require(it.read() == -1)
        }
        return NexusCreatorIntake.request(graphs, sources, current, reviewed.pin).also {
            signal.throwIfCanceled()
            require(current.current(System.currentTimeMillis()))
        }
    }
}
