package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.DataInputStream

/** No acquisition by picker or grant alone. Reopen current authority
 * before reading either separate, explicitly selected recording. */
internal class NexusVoiceForeground private constructor(
    private val reviewed: Review, private val active: CancellationSignal
) : NexusForegroundIntake {
    override val profile = "E06"
    override val job = reviewed.pin.job
    override val binding = reviewed.pin.binding
    override val maximumStorageBytes = reviewed.approval.maximumStorageBytes
    override fun continuation()=NexusRetainedTrainingIntake.locator(this,listOf(reviewed.sheet,reviewed.speech,reviewed.singing),reviewed.owner)

    class Review internal constructor(
        val owner: String, val sheet: Uri, val speech: Uri, val singing: Uri,
        val approval: NexusVoiceApproval, val pin: NexusVoiceIntake.Pin
    ) {
        fun start(signal: CancellationSignal): NexusVoiceForeground {
            signal.throwIfCanceled()
            require(approval.current(System.currentTimeMillis()))
            return NexusVoiceForeground(this, signal)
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

        private fun permit(c: Context, sheet: Uri, owner: String, signal: CancellationSignal) =
            NexusVoiceApproval.read(bytes(c, sheet, signal, NexusVoiceApproval.MAX_BYTES), owner, System.currentTimeMillis())

        private fun read(c: Context, speech: Uri, singing: Uri, permission: NexusVoiceApproval, signal: CancellationSignal) =
            listOf(speech, singing).mapIndexed { i, uri ->
                require(permission.current(System.currentTimeMillis()))
                val wave = bytes(c, uri, signal, NexusVoiceIntake.WAVE_BYTES)
                require(NexusVoiceIntake.hash(wave) == if (i == 0) permission.speech else permission.singing)
                NexusVoiceIntake.Source(uri.toString(), wave)
            }

        private fun retainedReview(c:Context,refs:List<Uri>,owner:String,signal:CancellationSignal,
                                   saved:NexusAudioStudySelection.Saved?=null):Review{
            require(refs.size==3&&refs.distinct().size==3)
            val (sheet,speech,singing)=refs
            val permission=permit(c,sheet,owner,signal)
            saved?.requireSheet(permission.sheetSha,permission.scopeSha)
            val sources=read(c,speech,singing,permission,signal)
            val pin=NexusVoiceIntake.inspect(sources,permission)
            signal.throwIfCanceled()
            require(permission.current(System.currentTimeMillis()))
            return Review(owner,sheet,speech,singing,permission,pin)
        }

        internal fun restore(c:Context,refs:List<Uri>,owner:String,signal:CancellationSignal):NexusVoiceForeground=
            retainedReview(c,refs,owner,signal).start(signal)

        fun reopenReview(c:Context,saved:NexusAudioStudySelection.Saved,signal:CancellationSignal):Review{
            require(saved.profile=="E06")
            val refs=NexusRetainedTrainingIntake.documents(c,saved.continuation(),signal)
            return retainedReview(c,refs,saved.owner,signal,saved).also{saved.requireSame(NexusAudioStudySelection.voice(it))}
        }

        fun inspect(c: Context, sheet: Uri, owner: String, speech: Uri, singing: Uri, signal: CancellationSignal,
            previewedSheetSha: String? = null): Review {
            val files = listOf(sheet, speech, singing)
            require(files.distinct().size == 3 && files.all { NexusCreatorWriting.local(c, it) })
            signal.throwIfCanceled()
            NexusRetainedRead.retain(c, sheet)
            val permission = permit(c, sheet, owner, signal)
            NexusAudioStudySheet.recheck(previewedSheetSha, permission.sheetSha)
            for (uri in listOf(speech, singing)) {
                signal.throwIfCanceled()
                NexusRetainedRead.retain(c, uri)
            }
            val sources = read(c, speech, singing, permission, signal)
            val pin = NexusVoiceIntake.inspect(sources, permission)
            NexusCreatorSpans.review(c,"E06",pin.job,permission.maximumStorageBytes,signal)
            signal.throwIfCanceled()
            require(permission.current(System.currentTimeMillis()))
            return Review(owner, sheet, speech, singing, permission, pin)
        }
    }

    private fun reopen(c: Context, signal: CancellationSignal): Pair<NexusVoiceApproval, List<NexusVoiceIntake.Source>> {
        require(signal === active && reviewed.approval.current(System.currentTimeMillis()))
        val current = permit(c, reviewed.sheet, reviewed.owner, signal)
        require(current.scopeSha == reviewed.approval.scopeSha && current.sheetSha == reviewed.approval.sheetSha)
        val inputs = read(c, reviewed.speech, reviewed.singing, current, signal)
        require(current.current(System.currentTimeMillis()))
        signal.throwIfCanceled()
        return current to inputs
    }

    override fun recheck(c: Context, signal: CancellationSignal) {
        reopen(c, signal)
    }

    override fun prepare(c: Context, signal: CancellationSignal): JSONObject {
        val (current, sources) = reopen(c, signal)
        val graphs = ByteArray(NexusVoiceIntake.GRAPH_BYTES)
        DataInputStream(c.assets.open(NexusVoiceIntake.ASSET)).use {
            it.readFully(graphs)
            require(it.read() == -1)
        }
        return NexusVoiceIntake.request(graphs, sources, current, reviewed.pin).also {
            signal.throwIfCanceled()
            require(current.current(System.currentTimeMillis()))
        }
    }
}
