package com.asterion.nexus

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections

/** Distinct foreground E07 authorization. A legacy component task is not a
 * source of consent; it can never reach this entry by resuming its journal. */
internal object NexusCreatorWriting {
    const val CONTINUATION_SCHEMA = "nexus.writing-continuation/1"
    class Invalid(reason: String) : IllegalArgumentException(reason)

    class Selection internal constructor(originals: List<Uri>, val boundaries: String,
                                         inspected: NexusWritingIntake.Pin,val libraryTeacher:JSONObject?=null) {
        val originals: List<Uri> = Collections.unmodifiableList(originals.toList())
        val hashes: List<String> = Collections.unmodifiableList(inspected.hashes.toList())
        val job = inspected.job
        val records = inspected.records
        val binding = inspected.binding
        val maximumStorageBytes = inspected.maximumStorageBytes
        internal val pin = inspected.copy(hashes = hashes)
        internal fun continuation()=JSONObject().put("schema",CONTINUATION_SCHEMA)
            .put("profile","E07").put("job",job).put("binding",binding).put("maximum",maximumStorageBytes)
            .put("references",JSONArray(originals.map{it.toString()})).put("boundaries",boundaries)
            .apply{if(pin.graph!=NexusWritingGraphProfiles.LEGACY)put("graphProfile",pin.graph.id)
                libraryTeacher?.let{put("libraryTeacher",NexusCorpusProtocol.copy(it))}}
    }

    private const val STORAGE = "com.android.externalstorage.documents"
    private val volume = Regex("primary|[A-Fa-f0-9]{4}-[A-Fa-f0-9]{4}|[A-Fa-f0-9]{8}(?:-[A-Fa-f0-9]{4}){3}-[A-Fa-f0-9]{12}")

    internal fun localDocumentId(id: String): Boolean {
        val path = id.substringAfter(':', "")
        return id.length <= 2048 && volume.matches(id.substringBefore(':')) &&
            path.none { it.isISOControl() || it == '\\' || it == ':' } &&
            path.split('/').none { it.isBlank() || it == "." || it == ".." }
    }

    /** EXTRA_LOCAL_ONLY is advisory. Reject tree, cloud and partner
     * providers before requesting or using any durable grant. */
    fun local(c: Context, uri: Uri): Boolean {
        if (uri.scheme != "content" || uri.encodedAuthority != STORAGE || uri.toString().length > 8192 ||
            uri.query != null || uri.fragment != null || uri.pathSegments.size != 2 ||
            uri.pathSegments.first() != "document") return false
        val provider = c.packageManager.resolveContentProvider(STORAGE, 0) ?: return false
        val flags = provider.applicationInfo?.flags ?: return false
        val id = uri.pathSegments.last()
        return provider.packageName == "com.android.externalstorage" &&
            flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 &&
            localDocumentId(id) && DocumentsContract.buildDocumentUri(STORAGE, id) == uri
    }

    fun retainForInspection(c: Context, uri: Uri) {
        if (NexusPrivateWritingOriginals.owns(c, uri)) return // The ordered read below verifies the exact role and bytes.
        if (!local(c, uri)) throw Invalid("Choose device text files or examples authored in Nexus.")
        NexusRetainedRead.retain(c, uri)
    }

    private fun requireExternalReads(c: Context, originals: List<Uri>) {
        require(originals.filterNot { NexusPrivateWritingOriginals.owns(c, it) }.all { local(c, it) && NexusRetainedRead.has(c, it) }) {
            "Restore the exact original's authorized read in the app before resuming."
        }
    }

    private fun read(c: Context, originals: List<Uri>, signal: CancellationSignal): List<NexusCreatorEvidence.Source> {
        val roles = NexusFirstWriting.Role.entries
        if (originals.size != roles.size || originals.distinct().size != roles.size)
            throw Invalid("Choose four different Writing originals.")
        requireExternalReads(c, originals)
        return originals.mapIndexed { index, uri ->
            signal.throwIfCanceled()
            if (NexusPrivateWritingOriginals.owns(c, uri))
                NexusCreatorEvidence.readPrivateWriting(c, uri, roles[index], signal)
            else NexusCreatorEvidence.read(c, uri, signal, motion = false,
                remaining = NexusWritingIntake.sourceAllowance().toLong(), acquire = true,completeSample=true)
        }
    }

    /** Inspect exact bytes for the confirmation screen. No journal, signing
     * key, native call or background task is created by inspection. */
    fun inspect(c: Context, originals: List<Uri>, boundaries: String, signal: CancellationSignal,
                maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES): Selection {
        NexusWritingIntake.boundary(boundaries)
        val selected = originals.toList()
        val raw = read(c, selected, signal).map { checkNotNull(it.sample) }
        val pin = NexusWritingIntake.inspect(selected.map { it.toString() }, raw, boundaries,maximumStorageBytes,
            NexusWritingGraphRouting.full(c,maximumStorageBytes,signal,allowSharedFoundation=true))
        // Inspection may need to reopen an already witnessed checkpoint.
        // Its actual storage is checked there; a promise of future workspace
        // belongs only to fresh enrollment or the next new numerical slice.
        signal.throwIfCanceled()
        return Selection(selected, boundaries, pin)
    }

    /** The regular one-button Library Train grants source-derived studies,
     * not manual teaching documents. Freeze the exact role payload and
     * original evidence in the approved input binding. */
    internal fun inspectDerived(c:Context,refs:List<Uri>,proof:JSONObject,signal:CancellationSignal,maximum:Long):Selection{
        NexusWritingLibraryTeacher.requireLive(c,proof,signal)
        val text=NexusWritingLibraryTeacher.verify(proof)
        val raw=read(c,refs,signal).map{checkNotNull(it.sample)}
        require(raw.zip(text).all{(bytes,literal)->bytes.contentEquals(NexusCorpusProtocol.utf8(literal))})
        val studyBoundary=NexusWritingNarrativeLesson.boundary(proof.getString("schema"))
        val boundaries=(if(studyBoundary!=null)
            studyBoundary+" no invented semantic claims or independently verified literary judgment. Evidence "
            else "Source-derived literal ordering, continuation and reversible repair; no independently verified literary judgment. Evidence ")+
            NexusCorpusProtocol.digest(proof)
        val graph=if(NexusIntegratedExecutables.acquisition(c,"E07")==null)
            NexusWritingGraphRouting.libraryParent(c,proof.getJSONObject("foundation"),signal)
            else NexusWritingGraphRouting.full(c,maximum,signal)
        val pin=NexusWritingIntake.inspect(refs.map(Uri::toString),raw,boundaries,maximum,graph)
        return Selection(refs,boundaries,pin,NexusCorpusProtocol.copy(proof))
    }
    /** First native Writer from an immutable neutral original-language
     * course. Admit the best existing source-supported graph within current
     * physical storage, verified topology workspace and acquisition work.
     * The selected graph freezes in its exact journal before learning;
     * no personal original, existing Library source or donor is selected. */
    internal fun inspectNeutral(c:Context,refs:List<Uri>,course:NexusNeutralWritingSource.Course,
                                signal:CancellationSignal,maximum:Long):Selection{
        val raw=read(c,refs,signal).map{checkNotNull(it.sample)}
        require(raw.zip(course.texts).all{(bytes,literal)->bytes.contentEquals(NexusCorpusProtocol.utf8(literal))})
        val identities=refs.map(Uri::toString)
        // Validate the complete source and derive its actual untruncated
        // lexical extent before constructing an architecture candidate.
        val source=NexusWritingIntake.inspect(identities,raw,course.boundaries,maximum,NexusWritingGraphProfiles.LEGACY)
        if(NexusWritingGraphProfiles.entries.none{it.storageEstimate<=maximum})throw NexusCreatorSpans.StorageUnavailable()
        val working=NexusResidentBudget.unclaimed(c)
        val work=NexusLearningExperiment.initialSliceWork("E07",maximum)
        val choice=NexusWritingInitialPlanning.choose(maximum,working,work,source.extent,NexusWritingIntake.SLICE){candidate->
            signal.throwIfCanceled();graphs(c,candidate)
        }?:throw NexusResidentBudget.MemoryPressure()
        val signalGraph=choice.graph
        val pin=NexusWritingIntake.inspect(identities,raw,course.boundaries,maximum,signalGraph)
        return Selection(refs,course.boundaries,pin)
    }
    internal fun restore(c:Context,row:JSONObject,signal:CancellationSignal):Selection{
        require(row.get("schema")==CONTINUATION_SCHEMA&&row.get("profile")=="E07")
        val values = row.getJSONArray("references")
        require(values.length() == NexusFirstWriting.Role.entries.size)
        val originals = List(values.length()) { index ->
            signal.throwIfCanceled()
            val raw = values.getString(index)
            Uri.parse(raw).also { require(it.toString() == raw) }
        }
        val maximum=NexusCreatorSpans.range(row.getLong("maximum"))
        val boundaries=row.getString("boundaries")
        val raw=read(c,originals,signal).map{checkNotNull(it.sample)}
        val pin=NexusWritingIntake.inspect(originals.map(Uri::toString),raw,boundaries,maximum,NexusWritingGraphProfiles.frozen(row))
        requireExternalReads(c, originals)
        val proof=row.optJSONObject("libraryTeacher")?.let{value->
            NexusWritingLibraryTeacher.requireLive(c,value,signal)
            val expected=NexusWritingLibraryTeacher.verify(value)
            require(boundaries.endsWith(NexusCorpusProtocol.digest(value))&&raw.zip(expected).all{(bytes,literal)->bytes.contentEquals(NexusCorpusProtocol.utf8(literal))})
            NexusCorpusProtocol.copy(value)
        }
        return Selection(originals,boundaries,pin,proof).also{require(NexusCorpusProtocol.same(it.continuation(),row))}
    }

    private fun graphs(c: Context,graph:NexusWritingGraphProfiles): ByteArray = c.assets.open(graph.fullAsset).use { input ->
        val bytes = ByteArray(graph.fullBytes)
        java.io.DataInputStream(input).readFully(bytes)
        require(input.read() == -1)
        bytes
    }

    /** Explicit confirmation only. Input access, content and native lineage
     * all remain distinct from separate first-file signing authority. */
    fun run(c: Context, selection: Selection, signal: CancellationSignal, backgroundCampaign:String?=null,
            backgroundRequest:String?=null, choice:NexusLearningExperiment.WritingChoice?=null,
            neutralAuthority:(()->Unit)?=null, progress: (String) -> Unit): JSONObject {
        require((backgroundCampaign==null)==(backgroundRequest==null))
        if(neutralAuthority!=null)require(backgroundCampaign==null&&backgroundRequest==null&&choice==null&&
            NexusNeutralWritingSource.boundary(selection.boundaries)&&selection.libraryTeacher==null)
        if(choice!=null)require(backgroundCampaign==null && choice.job==selection.job &&
            choice.binding==selection.binding && choice.maximum==selection.maximumStorageBytes)
        fun checkCampaign(){
            neutralAuthority?.invoke()
            if(backgroundCampaign!=null)NexusImprovementCampaign.checkTrainingWorker(c,selection.continuation(),
                backgroundCampaign,checkNotNull(backgroundRequest),signal)
        }
        return NexusIntegratedExecutables.learningLease(c,"E07") {
            checkCampaign()
            NexusAuthoredWritingCourse.authorize(c,selection,signal)
            NexusIntegratedExecutables.learning(c,"E07",selection.job,"running","Learning from approved Writing originals")
            try {
                val result=NexusPhoneBudget.exclusive(c,signal){advance(c,selection,signal,backgroundRequest,choice,neutralAuthority!=null,::checkCampaign,progress)}
                NexusAuthoredWritingCourse.terminal(c,selection,result,signal)
                NexusIntegratedExecutables.learning(c,"E07",selection.job,
                    if(result.getBoolean("complete"))"learned" else "paused",
                    if(result.getBoolean("complete"))"Learned checkpoint retained" else "Paused at a signed checkpoint",result)
                if(neutralAuthority==null)NexusImprovementCampaign.checkpointProgress(c,"E07",result,signal)
                if(result.getBoolean("complete")&&backgroundCampaign==null)NexusIntegratedLearning.completed(c,"E07",signal)
                result
            } catch(failure:Throwable) {
                val reason=NexusResidentBudget.refusal(failure)
                runCatching { NexusIntegratedExecutables.learning(c,"E07",selection.job,
                    if(signal.isCanceled||reason!=null&&reason!=NexusResidentBudget.Refusal.REVIEW&&
                        reason!=NexusResidentBudget.Refusal.UNAVAILABLE)"interrupted" else "failed",
                    "Writing learning stopped; last usable state preserved") }
                throw failure
            }
        }
    }

    private fun advance(c: Context, selection: Selection, signal: CancellationSignal, backgroundRequest:String?,
                        choice:NexusLearningExperiment.WritingChoice?,independentNeutral:Boolean,checkCampaign:()->Unit,progress: (String) -> Unit): JSONObject {
        signal.throwIfCanceled()
        check(NexusCreatorTraining.fullWritingAvailable())
        val drafts = NexusCreatorDrafts(c, selection.job)
        return drafts.exclusive {
            progress("Reopening all four Writing originals")
            checkCampaign()
            selection.libraryTeacher?.let{NexusWritingLibraryTeacher.requireLive(c,it,signal)}
            if(backgroundRequest!=null)requireExternalReads(c, selection.originals)
            val sources = read(c, selection.originals, signal)
            val request = NexusWritingIntake.request(graphs(c,selection.pin.graph), selection.originals.map { it.toString() },
                sources.map { checkNotNull(it.sample) }, selection.boundaries, selection.pin)
            selection.libraryTeacher?.let{proof->
                val expected=NexusWritingLibraryTeacher.verify(proof)
                require(sources.map{checkNotNull(it.sample)}.zip(expected).all{(bytes,lit)->bytes.contentEquals(NexusCorpusProtocol.utf8(lit))})
                request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").put("libraryDerivedWriting",NexusCorpusProtocol.copy(proof))
            }
            signal.throwIfCanceled()
            val work = if(backgroundRequest==null)drafts.open(selection.binding,signal::throwIfCanceled)
                else drafts.requireOpening(selection.binding,selection.originals.size,signal::throwIfCanceled)
            sources.forEachIndexed { index, source -> drafts.pin(work, index, source.evidence) }
            signal.throwIfCanceled()
            NexusNativeHost.initialize(c)
            NexusCreatorTraining.runFullWriting(c, request, signal, {
                // URI permission alone is insufficient: a retained URI may
                // now point at different bytes. Check each sample source.
                checkCampaign()
                NexusAuthoredWritingCourse.authorize(c,selection,signal)
                selection.libraryTeacher?.let{NexusWritingLibraryTeacher.requireLive(c,it,signal)}
                if(backgroundRequest!=null)requireExternalReads(c, selection.originals)
                val current = read(c, selection.originals, signal).map { checkNotNull(it.sample) }
                NexusWritingIntake.requireSame(selection.pin, current)
                if(backgroundRequest!=null)requireExternalReads(c, selection.originals)
                signal.throwIfCanceled()
            }, backgroundRequest, {approved->
                if(!independentNeutral)NexusImprovementCampaign.retainTrainingSource(c,selection.continuation(),approved,signal)
            }, choice, progress, independentNeutral)
        }
    }
}
