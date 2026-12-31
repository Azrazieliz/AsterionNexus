package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Transfer committed native parameters into the permanent intelligence.
 * There is no user issuance step. Lowering reads the actual authenticated
 * optimizer spans under both journal leases; the neutral writer signs and
 * verifies the real container before the application's current pointer moves. */
internal object NexusIntegratedLearning {
    private val p = NexusCorpusProtocol
    private val writers=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val nativeStage=Regex("""\.asterion-stage-[a-zA-Z0-9]{6}""")
    private val nativePortable=Regex("""\.tmp[a-zA-Z0-9]{6}""")
    private fun directory(c: Context, profile: String) =
        File(c.noBackupFilesDir.canonicalFile, "nexus-integrated-lowering/$profile").also {
            require(profile in NexusIntegratedExecutables.profiles && it.canonicalFile == it &&
                (it.isDirectory || it.mkdirs() || it.isDirectory))
        }
    private fun checkpoint(c: Context, profile: String) = NexusIntegratedExecutables.acquisition(c, profile)
    /** Bound only inside the current draft leases. The native registry
     * has just walked every stored span; keep its two selector strings,
     * not the manifest, for this same preparation's signed pair scope.
     * Native lowering and post-writer readback reopen independently. */
    private class Selection(val source: NexusGenesisInput, private val model: String, private val selector: String) {
        fun member(): JSONObject = JSONObject().put("job",source.job).put("profile",source.profile)
            .put("requestSha256",source.requestSha).put("checkpointSha256",source.checkpointSha)
            .put("approvalBinding",source.approval).put("modelRevision",model)
            .put("selectorDigest",selector)
    }

    private fun input(c: Context, row: JSONObject, signal: CancellationSignal): Selection {
        val profile = row.getString("profile")
        val source = checkNotNull(NexusCreatorTraining.fullTerminal(c,row.getString("job"),profile,signal))
        require(source.requestSha==row.getString("requestSha256") &&
            source.checkpointSha==row.getString("checkpointSha256")) { "Learned checkpoint changed" }
        signal.throwIfCanceled()
        val registry = source.inspect()
        signal.throwIfCanceled()
        require(registry.getBoolean("productionSourceBound") && registry.getString("job")==source.job &&
            registry.getString("profile")==profile && registry.getString("requestSha256")==source.requestSha &&
            registry.getString("checkpointSha256")==source.checkpointSha)
        return Selection(source,registry.getString("modelRevision"),registry.getString("selectorDigest"))
    }
    private fun committed(file: AtomicFile, digest: String): Boolean {
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return false
        return file.openRead().use {
            require(it.channel.size() in 1..4096)
            JSONObject(it.readBytes().toString(Charsets.UTF_8)).getString("checkpoint")==digest
        }
    }
    private fun mark(file: AtomicFile, digest: String) {
        val out=file.startWrite()
        try { out.write(p.utf8(JSONObject().put("checkpoint",digest).toString()));file.finishWrite(out) }
        catch(failure:Throwable){file.failWrite(out);throw failure}
    }

    /** Do not open a second descriptor for this process's POSIX lease. */
    private inline fun serialized(dir:File,action:()->Unit){
        if(!writers.add(dir.path))return
        try {
            RandomAccessFile(File(dir,"serialization.lock"),"rw").use{handle->
                (handle.channel.tryLock()?:return).use{action()}
            }
        }finally{writers.remove(dir.path)}
    }

    /** Process death can bypass native TempDir cleanup. Only the exact
     * unpublished filenames of the private stage writer are disposable.
     * Never walk a link, remove an unknown entry, or visit the edition store. */
    private fun releaseScratch(dir:File,signal:CancellationSignal){
        fun directory(path:Path)=Files.isDirectory(path,NOFOLLOW_LINKS)&&path.toFile().canonicalFile==path.toFile()
        fun unlink(path:Path){
            if(Files.isRegularFile(path,NOFOLLOW_LINKS)&&path.toFile().canonicalFile==path.toFile())Files.delete(path)
        }
        fun empty(path:Path){
            try{Files.delete(path)}catch(_:java.nio.file.DirectoryNotEmptyException){/* Unknown file: leave in place. */}
        }
        Files.newDirectoryStream(dir.toPath()).use{entries->
            for(stage in entries){
                signal.throwIfCanceled()
                if(!nativeStage.matches(stage.fileName.toString())||!directory(stage))continue
                Files.newDirectoryStream(stage).use{items->
                    for(item in items){
                        signal.throwIfCanceled()
                        val name=item.fileName.toString()
                        if(name=="candidate.asterion"||
                            name.startsWith(".asterion-create-")&&p.uuid.matches(name.removePrefix(".asterion-create-"))){
                            unlink(item)
                        }else if(nativePortable.matches(name)&&directory(item)){
                            unlink(item.resolve("portable.asterion"))
                            empty(item)
                        }
                    }
                }
                empty(stage)
            }
        }
    }

    /** Keep paths, grant material and low-level exception text out of the
     * persistent status. A refusal never authorizes a different execution path. */
    internal fun preparationProblem(failure:Throwable):String =
        when (NexusResidentBudget.refusal(failure)) {
            NexusResidentBudget.Refusal.MEMORY -> "Close other memory-heavy apps and retry preparation."
            NexusResidentBudget.Refusal.HEAT -> "Let the phone cool, then retry preparation."
            NexusResidentBudget.Refusal.POWER -> "Charge the phone, then retry preparation."
            NexusResidentBudget.Refusal.BUSY -> "Wait for the other local operation to finish, then retry."
            NexusResidentBudget.Refusal.CANCELLED -> "Preparation stopped. Reopen to continue."
            NexusResidentBudget.Refusal.UNAVAILABLE -> "Install a compatible Nexus build with its licensed native runtime."
            NexusResidentBudget.Refusal.REVIEW, null ->
                if (failure is NexusCreatorSpans.StorageUnavailable ||
                    failure.message in setOf("Candidate reserve changed", "Could not release the previous source pack"))
                    "Free local storage, then review the retained checkpoint’s preparation limits."
                else "Check the approved originals, access and preparation limits in Learning. Retained results have not been replaced by an unverified edition."
        }

    /** Called only after the training runner has released its draft lease.
     * Replaying this handoff never performs another optimizer step. */
    fun completed(c: Context, profile: String, signal: CancellationSignal) {
        try {
            reconcile(c,profile,signal)
            // Writer completion only wakes an older, genuinely paired
            // retained checkpoint that is still waiting for its interpreter.
            // Independent production/learning lineages are not re-lowered
            // as a side effect of another specialist's numerical progress.
            if(profile=="E07") for(role in NexusIntegratedExecutables.profiles.filter{it!="E07"}) {
                signal.throwIfCanceled()
                runCatching {
                    val waiting=checkpoint(c,role)
                    if(waiting?.optBoolean("complete")==true&&requiresRetainedWriting(c,role)&&
                        !NexusIntegratedExecutables.isCurrentCheckpoint(c,role,waiting.getString("checkpointSha256"))){
                        reconcile(c,role,signal,allowCampaignBudget=false)
                    }
                }.onFailure { signal.throwIfCanceled() }
            }
        } catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(failure:Exception){
            checkpoint(c,profile)?.let { NexusIntegratedExecutables.learning(c,profile,it.getString("job"),"learned",
                "Learning checkpoint retained. "+preparationProblem(failure),it) }
        } catch(_:LinkageError){
            checkpoint(c,profile)?.let { NexusIntegratedExecutables.learning(c,profile,it.getString("job"),"learned",
                "Learned checkpoint retained; the native serialization runtime is unavailable",it) }
        }
    }

    /** Restart at the last durable boundary: neither a completed candidate
     * nor a completed workload report needs to be produced a second time. */
    private fun reviewCandidate(c:Context,profile:String,learned:JSONObject,
                                retained:NexusIntegratedExecutables.Revision,signal:CancellationSignal){
        if(profile=="E07"&&learned.has(NexusWriterControllerRefresh.FIELD)&&retained.candidate&&
            NexusIntegratedExecutables.qualification(c,retained.binding)==null)return
        if(retained.candidate&&!NexusImprovementCampaign.defersComparison(c,profile,learned)){
            val stored=NexusIntegratedExecutables.comparison(c,retained.binding)
            if(stored!=null){
                // A report may outlive its interrupted identity transition.
                // decide revalidates the signed outcome and the live baseline.
                if(stored.getString("state")=="beneficial"){
                    NexusPairedDecision.verify(stored)
                    NexusIntegratedExecutables.decide(c,retained.binding,stored,signal)
                }
                return
            }
            if(profile in setOf("E01","E02")){
                if(NexusIntegratedExecutables.evidence(c,retained.binding).has("imageEvidence"))
                    NexusImageComparison.evaluate(c,retained.binding,signal)
            }else NexusProductionComparison.evaluate(c,retained.binding,signal)
        }
    }

    /** Direct Voice owns the acquired pronunciation and timing producer.
     * Other paired Executables retain their existing Writing prerequisite;
     * general Voice interpretation still uses a real E07 if retained. */
    internal fun requiresWriting(profile:String)=profile !in setOf("E06","E07","E08","E09")
    /** A direct E06 lineage stays direct after E07 becomes available. Preserve
     * the existing interpreted route only for an actual paired predecessor. */
    internal fun retainsWriting(profile:String,voice:JSONObject?):Boolean=when(profile){
        "E07"->false
        "E06"->voice?.has("resolverCheckpoint")==true&&!voice.optBoolean("directVoiceOnly")
        "E08"->voice?.has("resolverCheckpoint")==true&&!voice.optBoolean("directRecognitionOnly")
        "E09"->voice?.has("resolverCheckpoint")==true&&!voice.optBoolean("directCreatorOnly")
        else->true
    }
    internal fun requiresRetainedWriting(c:Context,profile:String):Boolean{
        val prior=if(profile in setOf("E06","E08","E09"))NexusIntegratedExecutables.operationalJournal(c,profile)else null
        return retainsWriting(profile,prior)
    }
    internal fun writingFor(c:Context,profile:String):JSONObject?=
        if(requiresRetainedWriting(c,profile))NexusIntegratedExecutables.operationalJournal(c,"E07")else null

    /** Explicit review path; ordinary Create never starts this expensive
     * re-lowering. Both learned weights and the accepted old producer survive. */
    fun refreshVoiceController(c:Context,suite:JSONObject,signal:CancellationSignal){
        NexusIntegratedExecutables.learningLease(c,"E06"){
            val selected=checkNotNull(NexusIntegratedExecutables.current(c,"E06",signal)).binding
            val prior=checkNotNull(NexusIntegratedExecutables.operationalJournal(c,"E06"))
            val pending=NexusIntegratedExecutables.acquisition(c,"E06")
            if(pending!=null&&NexusVoiceControllerRefresh.matches(pending,selected.sha,selected.revision,prior,suite)){
                reconcile(c,"E06",signal,allowCampaignBudget=false)
                return@learningLease
            }
            val origin=NexusCreatorTraining.architectureSelectionSource(c,"E06")
            require(origin.baselineSha256==selected.sha)
            val source=origin.request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            val info=NexusVisualKnowledge.read(c,selected,signal){native->
                JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect")
                    .put("expected",selected.revision).toString()))
            }
            require(info.getString("revision")==selected.revision&&
                (info.optString("pronunciationChoicePolicy")!=NexusVoicePronunciationChoice.POLICY||
                    source.optString("voiceSpectralEnvelope")=="asterion.voice-observed-spectral-envelope/1"&&
                    info.optString("spectralRealizationPolicy")!=NexusVoiceSpectralRealization.POLICY||
                    source.optString("voicePitchContour")=="asterion.voice-observed-relative-pitch-contour/1"&&
                    (info.optString("pitchRealizationPolicy")!=NexusVoicePitchRealization.POLICY||
                        info.optString("scorePitchRealizationPolicy")!=NexusVoicePitchRealization.SCORE_POLICY))){
                "The accepted Voice controller already exposes its current acquired production capabilities."
            }
            val terminal=NexusCreatorDrafts(c,prior.getString("job")).exclusive{checkNotNull(NexusCreatorTraining.fullTerminal(c,prior.getString("job"),"E06",signal))}
            require(terminal.requestSha==prior.getString("requestSha256")&&terminal.checkpointSha==prior.getString("checkpointSha256")&&
                terminal.approval==prior.getString("approvalBinding"))
            NexusIntegratedExecutables.stageVoiceControllerRefresh(c,NexusIntegratedExecutables.BindingRefresh(selected.sha,selected.revision),suite)
            reconcile(c,"E06",signal,allowCampaignBudget=false)
        }
    }

    fun refreshWriterController(c:Context,suite:JSONObject,signal:CancellationSignal){
        NexusIntegratedExecutables.learningLease(c,"E07"){
            val selected=checkNotNull(NexusIntegratedExecutables.current(c,"E07",signal)).binding
            val prior=checkNotNull(NexusIntegratedExecutables.operationalJournal(c,"E07"))
            val pending=NexusIntegratedExecutables.acquisition(c,"E07")
            if(pending!=null&&NexusWriterControllerRefresh.matches(pending,selected.sha,selected.revision,prior,suite)){
                reconcile(c,"E07",signal,allowCampaignBudget=false);return@learningLease
            }
            require(NexusCreatorTraining.architectureSelectionSource(c,"E07").baselineSha256==selected.sha)
            require(NexusWriterControllerRefresh.controller(c,selected,signal)!=NexusWriterControllerRefresh.CONTROLLER){
                "The accepted Writer already exposes the current source-bridge controller."
            }
            val terminal=NexusCreatorDrafts(c,prior.getString("job")).exclusive{
                checkNotNull(NexusCreatorTraining.fullTerminal(c,prior.getString("job"),"E07",signal))
            }
            require(terminal.requestSha==prior.getString("requestSha256")&&terminal.checkpointSha==prior.getString("checkpointSha256")&&
                terminal.approval==prior.getString("approvalBinding"))
            NexusIntegratedExecutables.stageWriterControllerRefresh(c,NexusIntegratedExecutables.BindingRefresh(selected.sha,selected.revision),suite)
            reconcile(c,"E07",signal,allowCampaignBudget=false)
        }
    }

    /** Prepare a real private composite Voice candidate without claiming a
     * new full optimizer journal or changing the installed incumbent.
     * Its explicit lineage is required for subsequent independent trials. */
    internal fun prepareVoiceAcousticSuccessor(c:Context,component:JSONObject,incumbent:JSONObject,comparison:String?,signal:CancellationSignal):NexusIntegratedExecutables.Revision?=
        NexusIntegratedExecutables.learningLease(c,"E06"){
            val profile="E06"
            val baseline=checkNotNull(NexusIntegratedExecutables.current(c,profile,signal))
            val prior=checkNotNull(NexusIntegratedExecutables.operationalJournal(c,profile))
            require(listOf("job","requestSha256","checkpointSha256").all{prior.getString(it)==incumbent.getString(it)})
            // The direct native compiler preserves direct Voice. A paired
            // interpreted edition requires its actual resolver too; don't
            // silently strip it in an acoustic update.
            if(requiresRetainedWriting(c,profile))return@learningLease null
            val estimate=NexusEditionEstimate.inspect(c,profile,prior.getString("checkpointSha256"),signal)
            val limits=NexusEditionEstimate.automaticCreationLimits(estimate.limits,estimate.available)
            val dir=directory(c,profile);var result:NexusIntegratedExecutables.Revision?=null
            serialized(dir){
                releaseScratch(dir,signal)
                val candidate=File(dir,"candidate.pending.asterion")
                NexusIntegratedExecutables.releaseStage(c,profile,candidate,signal)
                val source=File(dir,"chunks.pending")
                val index=File(dir,"chunks.pending.runs")
                for(file in listOf(source,index))require(file.canonicalFile==file&&(!file.exists()||file.delete()))
                val epoch=System.currentTimeMillis();val namespace=baseline.binding.namespace
                try{NexusPhoneBudget.exclusive(c,signal){
                    val derived=NexusCreatorTraining.prepareVoiceSuccessorPack(c,component,incumbent,source,namespace,epoch,limits,signal)
                    val packed=derived.pack
                    val literal=Json.parseToJsonElement(NexusJournalWire.planText(packed.plan)).jsonObject
                    require(literal["schema"]==JsonPrimitive("nexus.first-file-plan/1")&&literal["profile"]==JsonPrimitive(profile)&&
                        literal["namespace"]==JsonPrimitive(namespace)&&literal.getValue("dependencies").jsonArray.isEmpty())
                    val chunks=literal.getValue("chunks").jsonArray
                    NexusEditionPack.Reader(source,packed).use{stream->NexusGenesisJobs.verifyStream(stream,packed.logical,chunks.size,true,signal::throwIfCanceled){i->JSONObject(chunks[i].jsonObject.toString())}}
                    require(NexusIntegratedExecutables.current(c,profile,signal)?.binding==baseline.binding)
                    val public=NexusExecutableKeys.publicKey(c)
                    val opening=p.copy(baseline.admission.trust)
                    val trusted=opening.optJSONObject("trustedKeys")?:JSONObject()
                    trusted.put(namespace,JSONArray().put(public))
                    val epochs=opening.optJSONObject("minimumEpochs")?:JSONObject()
                    epochs.put(namespace,epochs.optLong(namespace,epoch))
                    opening.put("trustedKeys",trusted).put("minimumEpochs",epochs).put("resources",limits.resources())
                        .put("maximumStoreBytes",limits.candidate).put("maximumScratchStorageBytes",limits.scratch).put("maximumScratchWriteBytes",limits.scratch)
                    val admission=NexusNativeTaskOptions.parse(opening.toString())
                    val prepared=NexusExecutableKeys.withSigner(c){signer->
                        val memory=NexusResidentBudget.preparationWindow(limits.memory,NexusResidentBudget.unclaimed(c))
                        val envelope=p.copy(admission.trust).put("construct",true).put("edit",true).put("namespace",namespace)
                            .put("profile",profile).put("authorityEpoch",epoch).put("maximumCandidateBytes",limits.candidate)
                            .put("budget",limits.stagingBudget(admission,memory)).put("path",File(dir,"internal-state.asterion").path)
                            .put("stagingPath",candidate.path).put("signingKeyFile",signer.path).put("sourcePack",packed.locator)
                            .put("baseFile",NexusIntegratedExecutables.file(c,baseline.binding).path).put("expectedRevision",baseline.binding.revision)
                        val fields=Json.parseToJsonElement(envelope.toString()).jsonObject.toMutableMap()
                        for(name in listOf("chunks","records","exports","ownedRoots","evidenceRoots","dependencies","discovery"))fields[name]=literal.getValue(name)
                        NexusResidentBudget.requireOpening(c,envelope)
                        NexusFirstFiles.constructIntegrated(JsonObject(fields).toString(),signal)
                    }
                    require(source.delete())
                    val lineage=derived.registry.getJSONObject("voiceAcousticSuccessor")
                    val history=p.copy(prior).put("voiceAcousticSuccessor",lineage).put("voiceSuccessorVerification",derived.verification)
                        .put("voiceSuccessorModel",derived.registry.getString("modelRevision"))
                        .put("parentCheckpoint",prior.getString("checkpointSha256")).put("lineageComplete",true)
                        .put("acquiredRoots",derived.registry.getJSONObject("manifest").getJSONArray("evidence_roots"))
                    // Existing single-parent comparisons may not become an
                    // approval for this distinct two-journal candidate.
                    history.remove("comparison");comparison?.let{history.put("comparison",it)}
                    history.remove(NexusVoiceSupervisedCorrection.FIELD)
                    result=NexusIntegratedExecutables.install(c,profile,candidate,admission,signal,baseline.binding.sha,null,history,prepared)
                    require(checkNotNull(result).candidate)
                    candidate.delete();NexusPhoneBudget.changed(profile)
                }}finally{
                    source.delete();if(candidate.exists())NexusIntegratedExecutables.releaseStage(c,profile,candidate,signal)
                }
            }
            result?.let{retained->
                val suite=NexusIntegratedExecutables.probeReview(c,profile)
                if(comparison!=null&&suite!=null&&suite.optBoolean("automatic")&&p.digest(suite)==comparison&&
                    suite.optString("baseline")==baseline.binding.sha){
                    try{NexusProductionComparison.evaluate(c,retained.binding,signal)}
                    catch(e:android.os.OperationCanceledException){throw e}
                    catch(_:Exception){signal.throwIfCanceled() /* candidate remains independently reviewable */}
                }
            }
            result
        }

    fun reconcile(c: Context, profile: String, signal: CancellationSignal,
                  allowance:NexusPhoneBudget.Edition?=null,
                  expectedCheckpoint:String?=null,
                  measured:NexusEditionEstimate.Basis?=null,allowCampaignBudget:Boolean=true) {
        val learned=checkpoint(c,profile)?:return
        require(learned.getBoolean("complete")&&learned.getString("profile")==profile)
        val digest=learned.getString("checkpointSha256")
        require(p.sha.matches(digest)&& (expectedCheckpoint==null||expectedCheckpoint==digest))
        val dir=directory(c,profile)
        val marker=AtomicFile(File(dir,"committed.json"))
        serialized(dir){
                releaseScratch(dir,signal)
                val candidate=File(dir,"candidate.pending.asterion")
                NexusIntegratedExecutables.releaseStage(c,profile,candidate,signal)
                val source=File(dir,"chunks.pending")
                val sourceIndex=File(dir,"chunks.pending.runs")
                for(temp in listOf(source,sourceIndex))require(temp.canonicalFile==temp&&(!temp.exists()||
                    Files.isRegularFile(temp.toPath(),NOFOLLOW_LINKS)&&temp.delete())){"Could not release the previous source pack"}
                val refresh=NexusControllerRefresh.marker(learned)?.let{field->learned.getJSONObject(field).optString("baseline")==
                    NexusIntegratedExecutables.preparationHead(c,profile)?.sha}==true
                if(!refresh&&(committed(marker,digest)||NexusIntegratedExecutables.isCurrentCheckpoint(c,profile,digest)))return
                NexusIntegratedExecutables.preparedTrial(c,profile,learned,signal)?.let{retained->
                    NexusCreatorDrafts(c,learned.getString("job")).exclusive{
                        NexusPhoneBudget.exclusive(c,signal){
                            reviewCandidate(c,profile,learned,retained,signal)
                            mark(marker,digest)
                        }
                    }
                    return
                }
                val resolver=writingFor(c,profile)
                if(requiresRetainedWriting(c,profile)&&resolver==null){
                    NexusIntegratedExecutables.learning(c,profile,learned.getString("job"),"learned",
                        "Checkpoint retained. Waiting for the integrated Writing interpreter’s learned state.",learned)
                    return
                }
                val proposed=if(allowance==null){
                    NexusImprovementCampaign.preparation(c,profile,learned,signal,allowCampaignBudget)
                        ?:NexusEditionEstimate.inspect(c,profile,digest,signal).let{estimate->
                            estimate.copy(limits=NexusEditionEstimate.automaticCreationLimits(estimate.limits,estimate.available))
                        }
                }else null
                val limits=allowance?:checkNotNull(proposed).limits
                val basis=measured?:proposed?.basis
                basis?.checkSource(profile,digest,resolver?.getString("checkpointSha256"))
                if(basis!=null)basis.checkParent(NexusIntegratedExecutables.preparationHead(c,profile)?.sha)
                val jobs=listOfNotNull(learned.getString("job"),resolver?.getString("job")).distinct().sorted()
                fun leased(index:Int,operation:()->Unit){
                    if(index==jobs.size)operation()
                    else NexusCreatorDrafts(c,jobs[index]).exclusive{leased(index+1,operation)}
                }
                leased(0){ NexusPhoneBudget.exclusive(c,signal){
                    val selected=input(c,learned,signal)
                    val interpreter=resolver?.let{input(c,it,signal)}
                    val target=selected.source
                    val writing=interpreter?.source
                    val namespace=NexusIntegratedExecutables.identity(c,profile)
                    val operator=NexusExecutableKeys.operator()
                    val epoch=System.currentTimeMillis()
                    val unusedTarget=File(dir,"internal-state.asterion")
                    try {
                        NexusPhoneBudget.ready(c,signal)
                        val packingMemory=NexusResidentBudget.preparationWindow(limits.memory,NexusResidentBudget.unclaimed(c))
                        val sourceRoom=limits.sourceRoom(dir)
                        val scope=if(interpreter==null)null else JSONObject()
                            .put("schema",if(profile=="E09")"asterion.integrated-creator-initialization/1" else "asterion.initial-native-genesis-pair-lowering/1")
                            .put("target",selected.member()).put("resolver",interpreter.member())
                            .put("hostSpkiPin",target.signer).put("operatorSpkiPin",NexusGenesisInput.sha(operator.encoded))
                            .put("namespace",namespace).put("authorityEpoch",epoch)
                            .put("maximumSourceBytes",limits.source).put("heldOutSha256",JSONArray())
                            .put("notBeforeUtcMs",epoch).put("expiresAtUtcMs",epoch+600000L)
                        val rawScope=scope?.let{p.utf8(p.canonical(it).replace("\\/","/"))}
                        val signature=rawScope?.let(NexusExecutableKeys::sign)
                        var nextResourceCheck=0L
                        val packed=NexusEditionPack.write(source,limits.source,sourceRoom,packingMemory,{
                            signal.throwIfCanceled()
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(now>=nextResourceCheck){
                                NexusPhoneBudget.ready(c,signal)
                                require(NexusPhoneBudget.spendable(dir)>=limits.candidate){"Candidate reserve changed"}
                                nextResourceCheck=now+2000
                            }
                        }){bounded->
                            if(writing==null)target.lower(namespace,epoch,limits.source,null,bounded)
                                else if(profile=="E09")target.lowerOperationalCreator(writing,checkNotNull(rawScope),checkNotNull(signature),operator,bounded)
                                else target.lowerPair(writing,checkNotNull(rawScope),checkNotNull(signature),operator,bounded)
                        }
                        signal.throwIfCanceled()
                        val literal=Json.parseToJsonElement(NexusJournalWire.planText(packed.plan)).jsonObject
                        require(literal["schema"]==JsonPrimitive("nexus.first-file-plan/1")&&
                            literal["profile"]==JsonPrimitive(profile)&&literal["namespace"]==JsonPrimitive(namespace)&&
                            literal["authorityEpoch"]==JsonPrimitive(epoch)&&literal.getValue("dependencies").jsonArray.isEmpty())
                        val chunks=literal.getValue("chunks").jsonArray
                        NexusEditionPack.Reader(source,packed).use { stream ->
                            NexusGenesisJobs.verifyStream(stream,packed.logical,chunks.size,true,signal::throwIfCanceled){i->
                                JSONObject(chunks[i].jsonObject.toString())
                            }
                        }
                        val public=NexusExecutableKeys.publicKey(c)
                        val baseline=NexusIntegratedExecutables.current(c,profile,signal)
                        basis?.checkParent(baseline?.binding?.sha)
                        val old=baseline?.takeIf{it.binding.namespace==namespace}
                        val inheritedTrust=old?.admission?.trust?.let(p::copy)?:JSONObject()
                        val trusted=inheritedTrust.optJSONObject("trustedKeys")?:JSONObject()
                        trusted.put(namespace,JSONArray().put(public))
                        val epochs=inheritedTrust.optJSONObject("minimumEpochs")?:JSONObject()
                        epochs.put(namespace,epochs.optLong(namespace,epoch))
                        val opening=inheritedTrust.put("trustedKeys",trusted).put("minimumEpochs",epochs)
                            .put("resources",limits.resources()).put("maximumStoreBytes",limits.candidate)
                            .put("maximumScratchStorageBytes",limits.scratch)
                            .put("maximumScratchWriteBytes",limits.scratch)
                        val admission=NexusNativeTaskOptions.parse(opening.toString())
                        NexusPhoneBudget.ready(c,signal)
                        require(limits.candidate<=NexusPhoneBudget.spendable(dir)){"Insufficient private space after source preparation"}
                        val prepared=NexusExecutableKeys.withSigner(c){signer->
                            val stagingMemory=NexusResidentBudget.preparationWindow(limits.memory,NexusResidentBudget.unclaimed(c))
                            val envelope=p.copy(admission.trust).put("construct",true).put("edit",true)
                                .put("namespace",namespace).put("profile",profile).put("authorityEpoch",epoch)
                                .put("maximumCandidateBytes",limits.candidate).put("budget",limits.stagingBudget(admission,stagingMemory))
                                .put("path",unusedTarget.path).put("stagingPath",candidate.path).put("signingKeyFile",signer.path)
                                .put("sourcePack",packed.locator)
                            if(old!=null)envelope.put("baseFile",NexusIntegratedExecutables.file(c,old.binding).path)
                                .put("expectedRevision",old.binding.revision)
                            val fields=Json.parseToJsonElement(envelope.toString()).jsonObject.toMutableMap()
                            for(name in listOf("chunks","records","exports","ownedRoots","evidenceRoots","dependencies","discovery"))
                                fields[name]=literal.getValue(name)
                            NexusResidentBudget.requireOpening(c,envelope)
                            val receipt=NexusFirstFiles.constructIntegrated(JsonObject(fields).toString(),signal)
                            require(receipt.getString("profile")==profile&&receipt.getString("namespace")==namespace&&
                                receipt.getString("candidateFile")==candidate.path&&receipt.getBoolean("nativeProfileValid")&&
                                receipt.getBoolean("closureVerified")&&!receipt.getBoolean("published"))
                            receipt
                        }
                        // The native writer closed its source before returning.
                        // Retain only the authenticated checkpoint and candidate.
                        check(source.delete()){"Could not release the private source pack"}
                        signal.throwIfCanceled()
                        val image=if(profile in setOf("E01","E02"))target.imageEvidence(learned,checkNotNull(writing))else null
                        val history=p.copy(learned)
                        if(refresh){
                            val bound=checkNotNull(baseline).binding
                            val prior=checkNotNull(NexusIntegratedExecutables.operationalJournal(c,profile))
                            require(NexusControllerRefresh.matches(history,bound.sha,bound.revision,prior,
                                checkNotNull(NexusIntegratedExecutables.probeReview(c,profile))))
                        }else if(profile !in setOf("E01","E02")){
                            val known=linkedSetOf<String>()
                            val prior=baseline?.let{NexusIntegratedExecutables.learningEvidence(NexusIntegratedExecutables.evidence(c,it.binding))}
                            val transition=baseline?.let{NexusVoiceTopologyTransition.matchesJournal(learned,it.binding,prior)}==true
                            if(!transition)prior?.optJSONArray("acquiredRoots")?.let{for(i in 0 until it.length())known.add(it.getString(i))}
                            val recovery=learned.optJSONObject("recoveryBase")
                            recovery?.let(NexusLearningRecovery::requireBase)
                            val restored=recovery!=null&&baseline!=null&&recovery.getString("sourceRevision")==baseline.binding.revision&&
                                recovery.getString("sourceNamespace")==baseline.binding.namespace
                            history.put("lineageComplete",baseline==null||restored||transition||prior!=null&&
                                prior.optBoolean("lineageComplete",!prior.has("parentCheckpoint")&&!prior.has("recoveredEdition"))&&
                                prior.has("acquiredRoots")&&prior.getString("checkpointSha256")==learned.optString("parentCheckpoint"))
                            recovery?.getJSONArray("sourceEvidence")?.let{for(i in 0 until it.length())known.add(it.getString(i))}
                            for(input in listOfNotNull(target,writing)){
                                known.addAll(input.originals)
                                known.addAll(input.observedText())
                                val roots=input.inspect().getJSONObject("manifest").getJSONArray("evidence_roots")
                                for(i in 0 until roots.length())known.add(roots.getString(i))
                            }
                            history.put("acquiredRoots",JSONArray(known.toList()))
                        }
                        if(writing!=null)history.put("resolverCheckpoint",writing.checkpointSha)
                        else if(profile=="E06"){
                            require(literal["discovery"]?.jsonObject?.get("directVoiceOnly")==JsonPrimitive(true))
                            history.put("directVoiceOnly",true)
                        }else if(profile=="E08"){
                            require(literal["discovery"]?.jsonObject?.get("directRecognitionOnly")==JsonPrimitive(true))
                            history.put("directRecognitionOnly",true)
                        }else if(profile=="E09"){
                            require(literal["discovery"]?.jsonObject?.get("directCreatorOnly")==JsonPrimitive(true))
                            history.put("directCreatorOnly",true)
                        }
                        if(basis!=null&&writing!=null)basis.checkSource(profile,digest,
                            writingFor(c,profile)?.getString("checkpointSha256"))
                        val retained=NexusIntegratedExecutables.install(c,profile,candidate,admission,signal,baseline?.binding?.sha,image,history,prepared)
                        // The durable identity now owns the exact verified inode.
                        candidate.delete()
                        NexusPhoneBudget.changed(profile)
                        reviewCandidate(c,profile,learned,retained,signal)
                        mark(marker,digest)
                    } finally {
                        source.delete()
                        if(candidate.exists())NexusIntegratedExecutables.releaseStage(c,profile,candidate,signal)
                    }
                }}
        }
    }
}
