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
        .apply{reviewed.pin.parent?.let{put("acousticParent",it.wire())}}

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
            require(NexusVoiceLibrarySource.permitted(c,uri) && NexusRetainedRead.has(c, uri))
            if(NexusVoiceLibrarySource.library(c,uri))return NexusVoiceLibrarySource.read(c,uri,limit,signal)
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
                val wave = bytes(c, uri, signal, permission.topology.waveBytes)
                require(NexusVoiceIntake.hash(wave) == if (i == 0) permission.speech else permission.singing)
                NexusVoiceIntake.Source(uri.toString(), wave)
            }

        private fun retainedReview(c:Context,refs:List<Uri>,owner:String,signal:CancellationSignal,
                                   saved:NexusAudioStudySelection.Saved?=null,parent:NexusVoiceIntake.Parent?=saved?.voiceParent):Review{
            require(refs.size==3&&refs.distinct().size==3)
            val (sheet,speech,singing)=refs
            val permission=permit(c,sheet,owner,signal)
            saved?.requireSheet(permission.sheetSha,permission.scopeSha)
            val sources=read(c,speech,singing,permission,signal)
            val pin=NexusVoiceIntake.inspect(sources,permission,parent)
            signal.throwIfCanceled()
            require(permission.current(System.currentTimeMillis()))
            return Review(owner,sheet,speech,singing,permission,pin)
        }

        internal fun restore(c:Context,refs:List<Uri>,owner:String,signal:CancellationSignal,parent:NexusVoiceIntake.Parent?=null):NexusVoiceForeground=
            retainedReview(c,refs,owner,signal,parent=parent).start(signal)

        fun reopenReview(c:Context,saved:NexusAudioStudySelection.Saved,signal:CancellationSignal):Review{
            require(saved.profile=="E06")
            val refs=NexusRetainedTrainingIntake.documents(c,saved.continuation(),signal)
            return retainedReview(c,refs,saved.owner,signal,saved).also{saved.requireSame(NexusAudioStudySelection.voice(it))}
        }

        private fun acousticFoundation(c:Context,permission:NexusVoiceApproval,signal:CancellationSignal):NexusVoiceIntake.Parent?{
            if(permission.topology !in NexusVoiceIntake.modernTiers)return null
            val studio=permission.topology in NexusVoiceIntake.studioTiers
            val edition=when(permission.topology){
                NexusVoiceIntake.concert->NexusVoiceTopologyTransition.CONCERT
                NexusVoiceIntake.symphonic->NexusVoiceTopologyTransition.SYMPHONIC
                NexusVoiceIntake.studio->NexusVoiceTopologyTransition.STUDIO
                NexusVoiceIntake.studioSuffix->NexusVoiceTopologyTransition.STUDIO_SUFFIX
                NexusVoiceIntake.concertSuffix->NexusVoiceTopologyTransition.CONCERT_SUFFIX
                NexusVoiceIntake.symphonicSuffix->NexusVoiceTopologyTransition.SYMPHONIC_SUFFIX
                NexusVoiceIntake.studioPitch->NexusVoiceTopologyTransition.STUDIO_PITCH
                NexusVoiceIntake.concertPitch->NexusVoiceTopologyTransition.CONCERT_PITCH
                NexusVoiceIntake.symphonicPitch->NexusVoiceTopologyTransition.SYMPHONIC_PITCH
                NexusVoiceIntake.studioRelativePitch->NexusVoiceTopologyTransition.STUDIO_RELATIVE_PITCH
                NexusVoiceIntake.concertRelativePitch->NexusVoiceTopologyTransition.CONCERT_RELATIVE_PITCH
                NexusVoiceIntake.symphonicRelativePitch->NexusVoiceTopologyTransition.SYMPHONIC_RELATIVE_PITCH
                NexusVoiceIntake.studioSpectrum->NexusVoiceTopologyTransition.STUDIO_SPECTRUM
                NexusVoiceIntake.concertSpectrum->NexusVoiceTopologyTransition.CONCERT_SPECTRUM
                NexusVoiceIntake.symphonicSpectrum->NexusVoiceTopologyTransition.SYMPHONIC_SPECTRUM
                NexusVoiceIntake.studioTail->NexusVoiceTopologyTransition.STUDIO_TAIL
                NexusVoiceIntake.concertTail->NexusVoiceTopologyTransition.CONCERT_TAIL
                NexusVoiceIntake.symphonicTail->NexusVoiceTopologyTransition.SYMPHONIC_TAIL
                NexusVoiceIntake.studioLexical,NexusVoiceIntake.studioDelivery,NexusVoiceIntake.studioMixedCodec->NexusVoiceTopologyTransition.STUDIO_LEXICAL
                NexusVoiceIntake.concertLexical,NexusVoiceIntake.concertDelivery,NexusVoiceIntake.concertMixedCodec->NexusVoiceTopologyTransition.CONCERT_LEXICAL
                NexusVoiceIntake.symphonicLexical,NexusVoiceIntake.symphonicDelivery,NexusVoiceIntake.symphonicMixedCodec->NexusVoiceTopologyTransition.SYMPHONIC_LEXICAL
                NexusVoiceIntake.orchestralLexical,NexusVoiceIntake.orchestralDelivery,NexusVoiceIntake.orchestralMixedCodec->NexusVoiceTopologyTransition.ORCHESTRAL_LEXICAL
                NexusVoiceIntake.orchestralScored->NexusVoiceTopologyTransition.ORCHESTRAL_SCORED
                NexusVoiceIntake.studioScored->NexusVoiceTopologyTransition.STUDIO_SCORED
                NexusVoiceIntake.concertScored->NexusVoiceTopologyTransition.CONCERT_SCORED
                NexusVoiceIntake.symphonicScored->NexusVoiceTopologyTransition.SYMPHONIC_SCORED
                NexusVoiceIntake.studioSinging->NexusVoiceTopologyTransition.STUDIO_SINGING
                NexusVoiceIntake.concertSinging->NexusVoiceTopologyTransition.CONCERT_SINGING
                NexusVoiceIntake.symphonicSinging->NexusVoiceTopologyTransition.SYMPHONIC_SINGING
                else->NexusVoiceTopologyTransition.LIBRARY
            }
            val previous=NexusIntegratedExecutables.operationalJournal(c,"E06")
            if(previous!=null&&NexusCreatorTraining.fullVoiceTopology(c,previous.getString("job"),signal)==edition)return null
            // Preserve a previously independently compared self-training
            // foundation. Otherwise a studio intake can now start from the
            // production-compatible ordinary Library acoustic lineage.
            // Neither makes unlabelled recordings authoritative speech or
            // performer supervision; those roles still come from this intake.
            NexusSelfTraining.acousticFoundation(c,signal,studio)?.let{return it}
            // A real independently observed locally selected acoustic head
            // uses the same native foundation contract. Actual signed speech
            // and singing supervision still controls the full Voice course.
            NexusLocalVoiceCurriculum.latestParent(c,studio,signal)?.let{return it}
            val scope=NexusLibraryNativeTraining.exactSource("",NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))?:return null
            if(NexusArtworkTrainingSetup.voiceAcousticConsent(c,scope.account)==null)return null
            val parent=NexusArtworkPartitions.latestVoiceAcousticParent(c,scope.account,studio)?:return null
            NexusCreatorDrafts(c,parent.job).exclusive{
                val actual=NexusCreatorTraining.acousticTerminal(c,parent.job,signal)
                require(actual.getString("requestSha256")==parent.request&&actual.getString("checkpointSha256")==parent.checkpoint)
            }
            return parent
        }

        fun inspect(c: Context, sheet: Uri, owner: String, speech: Uri, singing: Uri, signal: CancellationSignal,
            previewedSheetSha: String? = null): Review {
            val files = listOf(sheet, speech, singing)
            require(files.distinct().size == 3 && files.all { NexusVoiceLibrarySource.permitted(c,it) })
            signal.throwIfCanceled()
            NexusRetainedRead.retain(c, sheet)
            val permission = permit(c, sheet, owner, signal)
            NexusAudioStudySheet.recheck(previewedSheetSha, permission.sheetSha)
            for (uri in listOf(speech, singing)) {
                signal.throwIfCanceled()
                NexusRetainedRead.retain(c, uri)
            }
            val sources = read(c, speech, singing, permission, signal)
            val pin = NexusVoiceIntake.inspect(sources, permission,acousticFoundation(c,permission,signal))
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
        val graphs = ByteArray(current.topology.graphBytes)
        val stream=c.assets.open(current.topology.asset)
        DataInputStream(if(current.topology.asset.endsWith(".gz"))java.util.zip.GZIPInputStream(stream)else stream).use {
            it.readFully(graphs)
            require(it.read() == -1)
        }
        return NexusVoiceIntake.request(graphs, sources, current, reviewed.pin).also {
            signal.throwIfCanceled()
            require(current.current(System.currentTimeMillis()))
        }
    }
}
