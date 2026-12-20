package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.DataInputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Inspection is read-only. Consent belongs to a single foreground action,
 * not the document grant, a former checkpoint or a restored activity. */
internal class NexusSoundForeground private constructor(private val selected: Review) : NexusForegroundIntake {
    override val profile = "E05"
    override val job = selected.pin.job
    override val binding = selected.pin.binding
    override val maximumStorageBytes = selected.permission.maximumStorageBytes
    override fun continuation()=NexusRetainedTrainingIntake.locator(this,listOf(selected.sheet)+selected.recordings,selected.owner)
    private val active = AtomicBoolean(true)
    fun stop() { active.set(false) }

    class Review internal constructor(
        internal val owner: String, internal val sheet: Uri, internal val recordings: List<Uri>,
        internal val orderedReferences: List<String>, internal val permission: NexusSoundApproval,
        internal val pin: NexusSoundIntake.Pin
    ) {
        fun start(): NexusSoundForeground {
            require(permission.current(System.currentTimeMillis()))
            return NexusSoundForeground(this)
        }
    }

    companion object {
        private fun bytes(c: Context, uri: Uri, signal: CancellationSignal, limit: Int): ByteArray {
            signal.throwIfCanceled()
            require(NexusCreatorWriting.local(c, uri) && NexusRetainedRead.has(c, uri))
            val source = NexusCreatorEvidence.read(c, uri, signal, motion = false,
                remaining = limit.toLong(), acquire = true)
            signal.throwIfCanceled()
            return checkNotNull(source.sample)
        }

        private fun permission(c: Context, sheet: Uri, owner: String, signal: CancellationSignal): NexusSoundApproval =
            NexusSoundApproval.read(bytes(c, sheet, signal, NexusSoundApproval.MAX_BYTES), owner, System.currentTimeMillis())

        private fun studies(c: Context, recordings: List<Uri>, permit: NexusSoundApproval, signal: CancellationSignal) =
            permit.ordered(recordings.map {
                NexusSoundApproval.Source(it.toString(), bytes(c, it, signal, NexusSoundIntake.WAVE_BYTES))
            })

        private fun retainedReview(c:Context,refs:List<Uri>,owner:String,signal:CancellationSignal,
                                   saved:NexusAudioStudySelection.Saved?=null):Review{
            require(refs.size==7&&refs.distinct().size==7)
            val sheet=refs.first();val recordings=refs.drop(1)
            val permit=permission(c,sheet,owner,signal)
            saved?.requireSheet(permit.sheetSha,permit.scopeSha)
            val sources=studies(c,recordings,permit,signal)
            val pin=NexusSoundIntake.inspect(sources,permit.boundaries,permit.heldOut,permit.scopeSha,permit.maximumStorageBytes)
            signal.throwIfCanceled()
            require(permit.current(System.currentTimeMillis()))
            return Review(owner,sheet,recordings,sources.map{it.reference},permit,pin)
        }

        internal fun restore(c:Context,refs:List<Uri>,owner:String,signal:CancellationSignal):NexusSoundForeground=
            retainedReview(c,refs,owner,signal).start()

        fun reopenReview(c:Context,saved:NexusAudioStudySelection.Saved,signal:CancellationSignal):Review{
            require(saved.profile=="E05")
            val refs=NexusRetainedTrainingIntake.documents(c,saved.continuation(),signal)
            return retainedReview(c,refs,saved.owner,signal,saved).also{saved.requireSame(NexusAudioStudySelection.sound(it))}
        }

        fun inspect(c: Context, sheet: Uri, owner: String, originals: List<Uri>, signal: CancellationSignal,
            previewedSheetSha: String? = null): Review {
            val selected = originals.toList()
            require(selected.size == 6 && (selected + sheet).distinct().size == 7 &&
                (selected + sheet).all { NexusCreatorWriting.local(c, it) })
            signal.throwIfCanceled()
            NexusRetainedRead.retain(c, sheet)
            val permit = permission(c, sheet, owner, signal)
            NexusAudioStudySheet.recheck(previewedSheetSha, permit.sheetSha)
            for (uri in selected) {
                signal.throwIfCanceled()
                NexusRetainedRead.retain(c, uri)
            }
            val sources = studies(c, selected, permit, signal)
            val pin = NexusSoundIntake.inspect(sources, permit.boundaries, permit.heldOut, permit.scopeSha,permit.maximumStorageBytes)
            NexusCreatorSpans.review(c,"E05",pin.job,permit.maximumStorageBytes,signal)
            signal.throwIfCanceled()
            require(permit.current(System.currentTimeMillis()))
            return Review(owner, sheet, selected, sources.map { it.reference }, permit, pin)
        }
    }

    private fun live(signal: CancellationSignal) {
        signal.throwIfCanceled()
        check(active.get() && selected.permission.current(System.currentTimeMillis()))
    }

    private fun reopen(c: Context, signal: CancellationSignal): List<NexusSoundIntake.Study> {
        live(signal)
        val current = permission(c, selected.sheet, selected.owner, signal)
        require(current.sheetSha == selected.permission.sheetSha && current.scopeSha == selected.permission.scopeSha)
        val studies = studies(c, selected.recordings, current, signal)
        require(studies.map { it.reference } == selected.orderedReferences &&
            studies.map { it.waveSha256 } == selected.pin.hashes &&
            studies.map { it.rightsReceiptSha256 } == selected.pin.rightsReceipts)
        live(signal)
        return studies
    }

    override fun recheck(c: Context, signal: CancellationSignal) {
        reopen(c, signal)
    }

    override fun prepare(c: Context, signal: CancellationSignal): JSONObject {
        val sources = reopen(c, signal)
        val graphs = c.assets.open(NexusSoundIntake.ASSET).use { input ->
            ByteArray(NexusSoundIntake.GRAPH_BYTES).also {
                DataInputStream(input).readFully(it)
                require(input.read() == -1)
            }
        }
        val permit = selected.permission
        return NexusSoundIntake.request(graphs, sources, permit.boundaries, permit.heldOut, selected.pin,
            permit.scopeSha) { live(signal); it == selected.pin }
    }

    /** Never show completion based on a UI counter alone. Check the exact
     * independent, terminal E05 registry without selecting a resolver. */
    fun verifiedStep(c: Context, receipt: JSONObject, signal: CancellationSignal, integrated: Boolean): Int {
        live(signal)
        require(receipt.get("profile") == profile && receipt.get("job") == job &&
            receipt.get("approvalBinding") == binding && receipt.get("steps") == NexusSoundIntake.STEPS &&
            receipt.get("packageCreated") == false && receipt.get("accepted") == false &&
            receipt.get("qualityVerified") == false)
        val step = receipt.get("step") as Int
        val complete = step == NexusSoundIntake.STEPS
        require(step in 4..NexusSoundIntake.STEPS && step % NexusSoundIntake.SLICE == 0 &&
            receipt.get("complete") == complete)
        val request = NexusGenesisInput.hash(receipt.get("requestSha256") as String)
        val checkpoint = NexusGenesisInput.hash(receipt.get("checkpointSha256") as String)
        if (complete && integrated) {
            // Embedded Sound reopens its own signed terminal checkpoint.
            // Legacy Sound/Writing pair issuance is separate and is not
            // required just to review the saved Sound lesson.
            NexusCreatorDrafts(c, job).exclusive {
                val input = checkNotNull(NexusCreatorTraining.fullTerminal(c, job, profile, signal))
                require(input.profile == profile && input.job == job && input.approval == binding &&
                    input.requestSha == request && input.checkpointSha == checkpoint)
            }
        } else if (complete) {
            val member = checkNotNull(NexusGenesisJobs.soundPairSource(c, profile, job, signal)).member
            require(member.profile == profile && member.job == job && member.approval == binding &&
                member.request == request && member.checkpoint == checkpoint)
        }
        recheck(c, signal)
        return step
    }
}
