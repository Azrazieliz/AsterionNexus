package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.UUID

/** Application identities outlive learned revisions. Only an authenticated native
 * closure can become current; interrupted learning never replaces the last usable
 * revision. The index is a locator, not evidence that an intelligence is ready. */
internal object NexusIntegratedExecutables {
    val profiles get() = NexusExecutableStream.roles
    enum class Phase { INITIALIZING, NEEDS_LEARNING, PREPARING, PENDING_COMPARISON, READY, LEARNING, INTERRUPTED, UNAVAILABLE }
    data class Status(val profile: String, val identity: String, val phase: Phase,
                      val revision: String? = null, val detail: String = "")
    data class Revision(val binding: NexusPrivateReviewSource.Binding,
                        val admission: NexusNativeTaskOptions.Admission, val manifest: String, val candidate:Boolean=false,
                        val creatorArtworkAdmission:JSONObject?=null)
    private val p = NexusCorpusProtocol
    private fun signedControl(file:File)=file.name.endsWith(".comparison.json")||file.name.endsWith(".competence.json")||
        file.name.endsWith(".diagnosis.json")||file.name.endsWith(".outcome.json")
    private val monitors=profiles.associateWith{Any()}
    private val trainingLocks=profiles.associateWith{java.util.concurrent.locks.ReentrantLock()}
    // This is only a tiny process-local exact verification cache, not a
    // model cache or a limit on accepted/active editions. A fresh process,
    // key change, writable inode or any identity/clock change verifies anew.
    private val inspected=android.util.LruCache<String,InspectionStamp>(64)
    private data class InspectionStamp(val device:Long,val inode:Long,val bytes:Long,val mode:Int,
        val modifiedSec:Long,val modifiedNanos:Long,val changedSec:Long,val changedNanos:Long,val links:Long)
    private fun immutableStamp(file:File):InspectionStamp?=runCatching{
        val stat=android.system.Os.lstat(file.path)
        if(!android.system.OsConstants.S_ISREG(stat.st_mode)||(stat.st_mode and 146)!=0||stat.st_size<=0L)
            return@runCatching null // 0222: do not trust a writable inode
        InspectionStamp(stat.st_dev,stat.st_ino,stat.st_size,stat.st_mode,
            stat.st_mtim.tv_sec,stat.st_mtim.tv_nsec,stat.st_ctim.tv_sec,stat.st_ctim.tv_nsec,stat.st_nlink.toLong())
    }.getOrNull()

    private fun root(c: Context) = File(c.noBackupFilesDir.canonicalFile, "nexus-integrated-executables").also {
        check(it.canonicalFile == it && (it.isDirectory || it.mkdirs() || it.isDirectory))
    }
    private fun slot(c: Context, profile: String): File {
        require(profile in profiles)
        return File(root(c), profile).also {
            check(it.canonicalFile == it && (it.isDirectory || it.mkdirs() || it.isDirectory))
        }
    }
    private fun <T> locked(c: Context, profile: String, action: (File) -> T): T {
        val directory = slot(c, profile)
        return synchronized(monitors.getValue(profile)) {
            RandomAccessFile(File(directory, "state.lock"), "rw").use { handle ->
                (handle.channel.tryLock() ?: error("This intelligence is updating its state")).use { action(directory) }
            }
        }
    }
    private fun read(file: File): JSONObject {
        require(file.canonicalFile == file)
        return AtomicFile(file).openRead().use {
            NexusIntegratedControl.read(it,signedControl(file))
        }
    }
    private fun write(file: File, value: JSONObject,requireScopedContinuity:Boolean=false) {
        if(file.name=="identity.json"){
            val profile=value.getString("profile")
            val field=routeField(profile)
            value.optJSONObject(field)?.let{route->
                val heads=value.getJSONArray("revisions")
                val current=heads.optString(heads.length()-1)
                val kept=if(heads.length()==0)false else try{
                    route.getString("baseline")==current||compatibleScope(checkNotNull(file.parentFile),value,profile,route)
                }catch(failure:Exception){
                    // A revocation or damaged parent may retire this pointer
                    // during recovery; a promotion may never discard it.
                    NexusResidentBudget.preserveJournal(failure)
                    if(requireScopedContinuity)throw failure
                    false
                }
                if(!kept){
                    require(!requireScopedContinuity){"The independent operation would lose its reviewed predecessor."}
                    value.put(previousField(profile),route.put("stop","producer, authority or approved dependencies changed"))
                    value.remove(field)
                }
            }
        }
        require(file.canonicalFile == file)
        val signedSpace=if(signedControl(file))NexusPhoneBudget.spendable(checkNotNull(file.parentFile))else null
        val target = AtomicFile(file)
        val out = target.startWrite()
        try {
            NexusIntegratedControl.write(out,value,signedSpace)
            target.finishWrite(out)
        }
        catch (failure: Throwable) { target.failWrite(out); throw failure }
        val fd=android.system.Os.open(checkNotNull(file.parentFile).path,android.system.OsConstants.O_RDONLY,0)
        try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
    }
    private fun state(directory: File, profile: String): JSONObject {
        val file = File(directory, "identity.json")
        if (!file.exists() && !File(file.path + ".bak").exists()) {
            write(file, JSONObject().put("schema", "nexus.integrated-executable/1")
                .put("profile", profile).put("identity", UUID.randomUUID().toString())
                .put("revisions", JSONArray()).put("learning", JSONObject.NULL))
        }
        return read(file).also {
            require(it.getString("schema") == "nexus.integrated-executable/1" &&
                it.getString("profile") == profile && p.uuid.matches(it.getString("identity")))
            it.getJSONArray("revisions")
        }
    }
    fun initialize(c: Context) {
        for (profile in profiles) locked(c, profile) { directory -> state(directory, profile) }
    }
    fun <T> learningLease(c:Context,profile:String,action:()->T):T {
        require(profile in profiles)
        val guard=trainingLocks.getValue(profile)
        check(guard.tryLock()){ "This intelligence is already learning" }
        try{
            return RandomAccessFile(File(slot(c,profile),"learning.lock"),"rw").use{handle->
                (handle.channel.tryLock()?:error("This intelligence is already learning")).use{action()}
            }
        }finally{guard.unlock()}
    }
    internal fun <T> tryExistingLearningLease(c:Context,profile:String,inspect:()->T):T? {
        require(profile in profiles)
        val file=File(c.noBackupFilesDir.canonicalFile,"nexus-integrated-executables/$profile/learning.lock")
        return NexusExistingLearningLease.tryIdle(file,trainingLocks.getValue(profile),inspect)
    }
    fun identity(c: Context, profile: String): String = locked(c, profile) { state(it, profile).getString("identity") }
    // AtomicFile snapshots are also readable inside an existing state lease.
    // These keys are never copied into producer package admission roots.
    fun evaluatorTrust(c:Context,profile:String):JSONObject?=
        state(slot(c,profile),profile).optJSONObject("competenceAuthorities")?.let(p::copy)

    fun evaluator(c:Context,profile:String,issuer:String,publicKey:String,revoke:Boolean=false)=locked(c,profile){dir->
        require(p.uuid.matches(issuer)&&p.sha.matches(publicKey)&&publicKey.any{it!='0'})
        val s=state(dir,profile);require(issuer!=s.getString("identity")){"The producer cannot be its own evaluator"}
        val revisions=s.getJSONArray("revisions")
        for(i in 0 until revisions.length()){
            val producer=revision(dir,revisions.getString(i),profile)
            require(producer.binding.namespace!=issuer)
            val owner=producer.admission.trust.getJSONObject("trustedKeys").optJSONArray(producer.binding.namespace)
            require(owner==null||(0 until owner.length()).none{owner.getString(it).equals(publicKey,true)}){
                "A producer signing key cannot certify its own competence"
            }
        }
        val trust=s.optJSONObject("competenceAuthorities")?:JSONObject().put("trustedKeys",JSONObject()).put("revokedKeys",JSONArray())
        val keys=trust.getJSONObject("trustedKeys");val revoked=trust.getJSONArray("revokedKeys")
        val blocked=(0 until revoked.length()).map{revoked.getString(it)}.toMutableSet()
        val existing=keys.optJSONArray(issuer)?:JSONArray()
        val accepted=(0 until existing.length()).map{existing.getString(it)}.toMutableSet()
        if(revoke){blocked.add(publicKey);accepted.remove(publicKey)}else{
            require(publicKey !in blocked){"This evaluator key was revoked. Enroll a new key."};accepted.add(publicKey)
        }
        if(accepted.isEmpty())keys.remove(issuer)else keys.put(issuer,JSONArray(accepted.sorted()))
        trust.put("revokedKeys",JSONArray(blocked.sorted()))
        s.put("competenceAuthorities",trust)
        if(revoke)s.optJSONObject(routeField(profile))?.let{route->
            // Revocation must not depend on the current learning head
            // moving. Retire only the affected isolated authority.
            try{
                val sha=route.getString("candidate")
                require(p.sha.matches(sha))
                val proof=checkNotNull(outcome(dir,sha)).getJSONObject("qualification").getJSONObject("certificate")
                NexusJointActivation.requireAuthority(proof,trust)
            }catch(_:Exception){
                s.put(previousField(profile),route.put("stop","independent authority withdrawn or unavailable"))
                s.remove(routeField(profile))
            }
        }
        write(File(dir,"identity.json"),s)
    }
    fun acquisition(c: Context, profile: String): JSONObject? = locked(c, profile) {
        state(it, profile).optJSONObject("acquisition")?.let(p::copy)
    }
    /** A phone-authored foreground lesson cannot be attached to a different
     * producer or silently become a conditional improvement trial. */
    internal fun creatorPersonalOrigin(c:Context):String=locked(c,"E09"){dir->
        val row=state(dir,"E09")
        if((row.optJSONArray("candidates")?.length() ?: 0)>0)
            throw NexusCreatorLessonSet.Problem("Finish the pending Creator comparison before teaching a new personal lesson.")
        if(row.optJSONObject("learning")?.optString("state")=="learned")
            throw NexusCreatorLessonSet.Problem("Finish preparing the saved Creator study before starting another one.")
        val editions=row.getJSONArray("revisions")
        val previous=if(editions.length()==0)"" else editions.getString(editions.length()-1)
        p.digest(JSONObject().put("identity",row.getString("identity")).put("profile","E09")
            .put("producer",previous).put("source",row.optJSONObject("acquisition")?.let{p.digest(it)}.orEmpty()))
    }
    internal fun creatorSelection(c: Context, running: Boolean): NexusCreatorResume.Address? =
        locked(c, "E09") { NexusCreatorResume.address(state(it, "E09"), running) }

    /** Caller holds the learning lease: any remaining running marker belongs
     * to a previous, no longer active execution of this exact identity. */
    internal fun creatorRecoverySelection(c:Context):NexusCreatorResume.Address? =
        locked(c,"E09"){NexusCreatorResume.recoveryAddress(state(it,"E09"),ownsIdleLease=true)}

    /** A navigation hint only. Unlike current(), this cannot select a revision,
     * repair its journal, or open a measured route for general production. */
    internal fun firstUse(c: Context, profile: String): NexusFirstUse.State {
        val saved = locked(c, profile) { dir ->
            val row = state(dir, profile)
            NexusFirstUse.State(
                edition = row.getJSONArray("revisions").length() > 0,
                trial = (row.optJSONArray("candidates")?.length() ?: 0) > 0,
                learning = row.optJSONObject("learning")?.optString("state"),
                checkpoint = row.optJSONObject("acquisition")?.optBoolean("complete") == true
            )
        }
        // Never hold two identity locks while checking the shared interpreter.
        if (!saved.checkpoint || !saved.pending || !NexusIntegratedLearning.requiresRetainedWriting(c,profile)) return saved
        return saved.copy(needsWriting = operationalJournal(c, "E07") == null)
    }
    fun isCurrentCheckpoint(c:Context,profile:String,sha:String):Boolean=locked(c,profile){dir->
        val list=state(dir,profile).getJSONArray("revisions")
        list.length()>0&&read(File(dir,list.getString(list.length()-1)+".json")).optJSONObject("journal")?.optString("checkpointSha256")==sha
    }
    // Size only the exact latest declared parent. Unlike current(), a
    // sizing request cannot trigger fallback, activation or repair.
    internal fun preparationHead(c:Context,profile:String):NexusPrivateReviewSource.Binding?=locked(c,profile){dir->
        val list=state(dir,profile).getJSONArray("revisions")
        if(list.length()==0)return@locked null
        val selected=revision(dir,list.getString(list.length()-1),profile).binding
        val file=File(dir,selected.sha+".asterion")
        require(file.canonicalFile==file&&file.isFile&&file.length()==selected.bytes){"Retained parent needs integrity review"}
        selected
    }
    /** Only the accepted exact corpus publication identity is needed to
     * choose a continuation. Do not restore a large cold serving package
     * merely to compare its digest. The retained native numerical journal
     * is independently reopened before incremental training and actual
     * production still verifies/restores the complete serving package. */
    internal fun acceptedCorpusHead(c:Context,profile:String):NexusPrivateReviewSource.Binding?=locked(c,profile){dir->
        val list=state(dir,profile).getJSONArray("revisions")
        if(list.length()==0)return@locked null
        val selected=revision(dir,list.getString(list.length()-1),profile)
        if(selected.candidate||selected.creatorArtworkAdmission==null)return@locked null
        selected.binding
    }
    internal data class ArchitectureOrigin(val baselineSha256:String,val journal:JSONObject)
    private fun architectureOrigin(dir:File,s:JSONObject):ArchitectureOrigin?{
        val list=s.getJSONArray("revisions")
        if(list.length()==0)return null
        val head=list.getString(list.length()-1)
        require(p.sha.matches(head))
        val row=read(File(dir,"$head.json"))
        return row.optJSONObject("journal")?.let{ArchitectureOrigin(head,it)}
    }
    internal fun architectureOrigin(c:Context,profile:String):ArchitectureOrigin?=locked(c,profile){dir->
        architectureOrigin(dir,state(dir,profile))
    }
    fun operationalJournal(c:Context,profile:String):JSONObject?=architectureOrigin(c,profile)?.journal

    /** Numerical transfer may originate only from the accepted general-use
     * donor, not a newly learned pending trial or limited specialization.
     * The donor's authenticated terminal journal is separately reopened. */
    internal fun generalFoundationJournal(c:Context,profile:String):JSONObject?=locked(c,profile){dir->
        require(profile in setOf("E07","E09"))
        val snapshot=state(dir,profile)
        val general=routing(dir,snapshot,profile)?.general?:return@locked null
        require(!general.candidate)
        val file=File(dir,"${general.binding.sha}.asterion")
        if(file.canonicalFile!=file||!file.isFile||file.length()!=general.binding.bytes)return@locked null
        read(File(dir,"${general.binding.sha}.json")).optJSONObject("journal")?.let(p::copy)
    }


    /** Export the exact accepted comparison predecessor without changing
     * the head or its production routes. The caller holds the learning lease. */
    internal fun rollbackCheckpoint(c:Context,profile:String,signal:CancellationSignal):Pair<Revision,JSONObject> =
        locked(c,profile){dir->
            val snapshot=state(dir,profile)
            val list=snapshot.getJSONArray("revisions")
            require(list.length()>1){"No accepted comparison predecessor"}
            val head=revision(dir,list.getString(list.length()-1),profile,snapshot)
            val link=snapshot.getJSONObject("activation")
            require(link.optBoolean("rollbackAuthorized"))
            val report=activation(dir,snapshot,head.binding.sha)
            val target=report.getString("baseline")
            val headRow=read(File(dir,"${head.binding.sha}.json"))
            require(target==link.getString("baseline")&&target==headRow.getString("baselineSha256")&&
                NexusCompetenceQualification.covers(report)&&report.getString("profile")==profile&&
                report.getString("afterRevision")==head.binding.revision&&
                (0 until list.length()-1).count{list.getString(it)==target}==1)
            val previous=revision(dir,target,profile,snapshot)
            val qualification=report.getJSONObject("qualification")
            val contract=qualification.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract")
            require(!previous.candidate&&previous.binding.namespace==head.binding.namespace&&
                contract.getString("baselineSha256")==target&&
                qualification.getJSONObject("verification").getString("baseline")==previous.binding.revision)
            approvedKnowledge(snapshot,report)?.let{NexusJointActivation.validate(c,profile,it,signal)}
            inspect(c,File(dir,"$target.asterion"),previous,signal)
            signal.throwIfCanceled()
            val journal=checkNotNull(read(File(dir,"$target.json")).optJSONObject("journal")){
                "The accepted predecessor has no complete retained learning journal"
            }
            previous to journal
        }

    data class Edition(val sha:String,val revision:String,val attached:Boolean)
    fun editions(c:Context,profile:String):List<Edition> = locked(c,profile){dir->
        val s=state(dir,profile)
        val list=s.getJSONArray("revisions")
        (list.length()-1 downTo 0).map{i->
            val sha=list.getString(i)
            require(p.sha.matches(sha))
            val row=runCatching{read(File(dir,"$sha.json"))}.getOrNull()
            val checkpoint=row?.optJSONObject("journal")?.optString("checkpointSha256")
            Edition(sha,row?.optString("revision").orEmpty(),checkpoint!=null&&
                (i!=list.length()-1||s.optJSONObject("acquisition")?.optString("checkpointSha256")==checkpoint))
        }
    }

    private fun stable(s:JSONObject,expected:String):JSONArray{
        val list=s.getJSONArray("revisions")
        require(list.length()>0&&list.getString(list.length()-1)==expected){"The selected revision changed. Reopen results."}
        require((s.optJSONArray("candidates")?.length()?:0)==0&&s.optJSONObject("learning")?.optString("state") !in setOf("running","learned")){
            "Finish learning and resolve pending candidates first."
        }
        return list
    }

    /** Reorder only earlier active editions. Revocation and epoch floors are
     * those in force today. Pending or archived trials are never eligible. */
    fun restore(c:Context,profile:String,expected:String,target:String,signal:CancellationSignal)=learningLease(c,profile){
        locked(c,profile){dir->
            val s=state(dir,profile)
            val list=stable(s,expected)
            val index=(0 until list.length()-1).single{list.getString(it)==target}
            val selected=revision(dir,target,profile)
            require(!selected.candidate)
            inspect(c,File(dir,"$target.asterion"),selected,signal)
            val row=read(File(dir,"$target.json"))
            // Keep the cases and require a new prospective decision for this baseline.
            for(key in listOf("probeReview","imageReview"))s.optJSONObject(key)?.apply{
                put("baseline",target).put("automatic",false)
            }
            restoreActivation(c,dir,s,selected.binding,row,signal)
            s.remove("monitorSuite")
            s.remove("monitorResult")
            s.remove("retryBasis")
            s.remove("suggestedFocus")
            s.remove("refinementFocus")
            s.remove("architectureExpansion")
            s.put("learning",JSONObject.NULL).put("acquisition",row.optJSONObject("journal")?:JSONObject.NULL)
            list.remove(index)
            list.put(target)
            signal.throwIfCanceled()
            write(File(dir,"identity.json"),s)
        }
    }

    fun reconnect(c:Context,profile:String,expected:String,signal:CancellationSignal)=learningLease(c,profile){
        val pin=checkNotNull(current(c,profile,signal)).binding
        require(pin.sha==expected)
        val origin=NexusVisualKnowledge.read(c,pin,signal){native->
            JSONObject(native.request(JSONObject().put("method","nativeLearningOrigin").put("expected",pin.revision).toString()))
        }
        val claim=origin.getJSONArray("lineage").getJSONObject(0)
        val id=claim.getString("job")
        require(p.uuid.matches(id))
        NexusCreatorDrafts(c,id).exclusive{
            var weightsOnly=false
            var registry:JSONObject?=null
            val source=try{checkNotNull(NexusCreatorTraining.fullTerminal(c,id,profile,signal)).also{registry=it.inspect()}}
            catch(e:android.os.OperationCanceledException){throw e}
            catch(e:NexusResidentBudget.MemoryPressure){throw e}
            catch(e:Exception){
                NexusResidentBudget.preserveJournal(e)
                val recovered=NexusCreatorTraining.weightParent(c,id,profile,origin,signal)
                weightsOnly=true
                recovered
            }
            require(source.job==id&&source.profile==profile&&source.requestSha==claim.getString("requestSha256")&&
                source.checkpointSha==claim.getString("checkpointSha256")&&source.approval==claim.getString("approvalBinding")&&
                source.signer==claim.getString("signerSha256")){"The signed acquisition does not match this edition"}
            if(!weightsOnly){
                val reg=checkNotNull(registry)
                val model=reg.getJSONObject("manifest")
                require(reg.getBoolean("productionSourceBound")&&reg.getString("modelRevision")==origin.getString("modelRevision")&&
                    listOf("parameters","parameter_acquisition","lineage","evidence_roots").all{
                        p.canonical(model.get(it))==p.canonical(origin.get(it))
                    }){"Signed acquisition, graph weights or evidence differ from this edition"}
            }
            val journal=JSONObject().put("job",id).put("profile",profile).put("approvalBinding",source.approval)
                .put("requestSha256",source.requestSha).put("checkpointSha256",source.checkpointSha)
                .put("complete",true).put("step",source.step).put("steps",source.step)
                .put("recoveredEdition",expected).put("acquiredRoots",origin.getJSONArray("evidence_roots"))
                .put("weightsOnly",weightsOnly)
                .put("lineageComplete",profile=="E07"&&origin.getJSONArray("evidence_roots").length()>0)
            val roots=journal.getJSONArray("acquiredRoots")
            source.observedText().forEach{roots.put(it)}
            locked(c,profile){dir->
                val s=state(dir,profile)
                stable(s,expected)
                val selected=revision(dir,expected,profile)
                require(selected.binding==pin&&!selected.candidate)
                inspect(c,File(dir,"$expected.asterion"),selected,signal)
                val file=File(dir,"$expected.json")
                val row=read(file)
                val old=row.optJSONObject("journal")
                require(old==null||old.getString("checkpointSha256")==source.checkpointSha)
                signal.throwIfCanceled()
                val restored=(old?:journal).put("weightsOnly",weightsOnly)
                if(weightsOnly){
                    restored.put("optimizerOrigin","Only incomplete optimizer pairs restart. Complete signed pairs retain their clocks.")
                    s.remove("refinementFocus");s.remove("retryBasis")
                }else restored.remove("optimizerOrigin")
                write(file,row.put("journal",restored))
                s.put("acquisition",restored)
                write(File(dir,"identity.json"),s)
            }
        }
    }
    fun writingExtent(c:Context)=locked(c,"E07"){dir->state(dir,"E07").optInt("requestExtent",0)}
    fun writingWindow(c:Context):Pair<Int,Int> = locked(c,"E07"){dir->
        val s=state(dir,"E07");val custom=s.optJSONArray("requestWindow")
        if(custom==null)NexusWritingWindows.choices[s.optInt("requestExtent",0)]
        else (custom.getInt(0) to custom.getInt(1)).also{require(NexusWritingWindows.valid(it))}
    }
    fun selectWritingWindow(c:Context,context:Int,decoder:Int)=locked(c,"E07"){dir->
        val s=state(dir,"E07");val next=context to decoder
        require(NexusWritingWindows.valid(next)&&s.optJSONObject("learning")?.optString("state")!="running")
        val custom=s.optJSONArray("requestWindow")
        val previous=if(custom==null)NexusWritingWindows.choices[s.optInt("requestExtent",0)] else custom.getInt(0) to custom.getInt(1)
        if(previous!=next){
            if(s.optJSONObject("retryBasis")?.optString("schema")=="nexus.independent-intervention-selection/1")s.remove("retryBasis")
        }
        val preset=NexusWritingWindows.choices.indexOf(next)
        if(preset>=0){s.put("requestExtent",preset);s.remove("requestWindow")}
        else s.put("requestWindow",JSONArray().put(context).put(decoder))
        write(File(dir,"identity.json"),s)
    }
    fun selectWritingExtent(c:Context,index:Int)=locked(c,"E07"){dir->
        val s=state(dir,"E07")
        require(index in NexusWritingWindows.choices.indices&&s.optJSONObject("learning")?.optString("state")!="running")
        if((index!=s.optInt("requestExtent",0)||s.has("requestWindow"))&&
            s.optJSONObject("retryBasis")?.optString("schema")=="nexus.independent-intervention-selection/1")s.remove("retryBasis")
        s.put("requestExtent",index);s.remove("requestWindow")
        write(File(dir,"identity.json"),s)
    }
    fun retryBasis(c:Context,profile:String):JSONObject?=locked(c,profile){dir->
        val s=state(dir,profile)
        val basis=s.optJSONObject("retryBasis")?:return@locked null
        val list=s.getJSONArray("revisions")
        val trial=basis.getString("trial")
        require(p.sha.matches(trial)&&basis.getString("baseline")==list.getString(list.length()-1))
        if(basis.optString("schema")=="nexus.independent-intervention-selection/1"){
            val retained=checkNotNull(diagnosisRecord(dir,trial)).getJSONObject("verification")
            require(retained.getString("diagnosisDigest")==basis.getString("diagnosisDigest")&&
                retained.getString("baselineSha256")==basis.getString("baseline"))
            val action=NexusLearningDiagnosis.actions(retained).single{it.getString("id")==basis.getString("action")}
            require(action.getString("kind")==basis.getString("kind"))
            if(action.getString("kind")=="selective-refinement")require(basis.getString("component")==s.getString("refinementFocus"))
            else require(action.getString("kind")=="component-expansion"&&
                p.digest(s.getJSONObject("architectureExpansion").getJSONObject("plan"))==basis.getString("architecturePlanDigest"))
        }else require(basis.getString("component")==s.getString("refinementFocus")&&
            basis.getString("report")==p.digest(read(File(dir,"$trial.comparison.json"))))
        basis
    }
    fun interventionSelection(c:Context,profile:String):JSONObject?=retryBasis(c,profile)
        ?.takeIf{it.optString("schema")=="nexus.independent-intervention-selection/1"}?.let(p::copy)
    /** Local owner selection only; exclude candidates/trials and never activate
     * a revision just because it was selected for portable review. */
    internal fun portableRevisions(c:Context,profile:String,offset:Int,limit:Int):Pair<List<NexusPrivateReviewSource.Binding>,Boolean> = locked(c,profile){dir->
        require(offset>=0&&limit in 1..128);val snapshot=state(dir,profile);val accepted=snapshot.getJSONArray("revisions")
        val first=(accepted.length()-offset-1);if(first<0)return@locked emptyList<NexusPrivateReviewSource.Binding>() to false
        (first downTo maxOf(0,first-limit+1)).mapNotNull{index->runCatching{revision(dir,accepted.getString(index),profile,snapshot).takeUnless{it.candidate}?.binding}.getOrNull()} to (first>=limit)
    }
    fun retainedBinding(c:Context,profile:String,sha:String):NexusPrivateReviewSource.Binding=locked(c,profile){dir->
        require(p.sha.matches(sha));val s=state(dir,profile)
        require(listOf("revisions","candidates","retainedTrials").any{key->s.optJSONArray(key)?.let{rows->
            (0 until rows.length()).any{rows.getString(it)==sha}}==true})
        revision(dir,sha,profile).binding
    }
    fun suggestedFocus(c:Context,profile:String)=locked(c,profile){dir->state(dir,profile).optString("suggestedFocus")}
    fun focus(c:Context,profile:String):String?=locked(c,profile){dir->
        state(dir,profile).optString("refinementFocus").takeIf{it.isNotBlank()}
    }
    // A selected plan is a locator for this one predecessor, not a grant or
    // portable preference. Older selections have only the request digest.
    internal fun expansionMatches(selection:JSONObject,baseline:String,request:String):Boolean=
        p.sha.matches(baseline)&&p.sha.matches(request)&&selection.optString("parentRequest")==request&&
            (!selection.has("baselineSha256")||selection.optString("baselineSha256")==baseline)
    fun expansion(c:Context,profile:String):JSONObject?=locked(c,profile){dir->
        val s=state(dir,profile)
        val selected=s.optJSONObject("architectureExpansion")?:return@locked null
        val origin=architectureOrigin(dir,s)?:return@locked null
        selected.takeIf{expansionMatches(it,origin.baselineSha256,origin.journal.optString("requestSha256"))}?.let(p::copy)
    }
    fun selectExpansion(c:Context,profile:String,selection:JSONObject?)=locked(c,profile){dir->
        val s=state(dir,profile);val revisions=s.getJSONArray("revisions")
        require(revisions.length()>0)
        stable(s,revisions.getString(revisions.length()-1))
        if(selection==null){
            s.remove("architectureExpansion")
            if(s.optJSONObject("retryBasis")?.optString("kind")=="component-expansion")s.remove("retryBasis")
        }else{
            val origin=checkNotNull(architectureOrigin(dir,s)){"Recover the acquired learning origin first"}
            require(selection.has("baselineSha256")&&
                expansionMatches(selection,origin.baselineSha256,origin.journal.getString("requestSha256"))&&
                selection.getLong("parametersAdded")>0){
                "The learned predecessor changed. Reopen this screen before selecting an expansion."
            }
            s.put("architectureExpansion",p.copy(selection));s.remove("refinementFocus");s.remove("retryBasis")
        }
        write(File(dir,"identity.json"),s)
    }
    fun selectFocus(c:Context,profile:String,component:String?)=locked(c,profile){dir->
        val state=state(dir,profile)
        require(state.getJSONArray("revisions").length()>0&&state.optJSONObject("learning")?.optString("state")!="running")
        require(component==null||component in (if(profile=="E07")NexusGenesisWriting.focuses else checkNotNull(NexusFullAcquisition.route(profile)).roles))
        if(component==null){
            state.remove("refinementFocus")
            if(state.optJSONObject("retryBasis")?.optString("kind")!="component-expansion")state.remove("retryBasis")
        }else{
            state.remove("retryBasis");state.remove("architectureExpansion")
            state.put("refinementFocus",component)
        }
        write(File(dir,"identity.json"),state)
    }
    fun hasRetainedState(c:Context,profile:String):Boolean=locked(c,profile){state(it,profile).getJSONArray("revisions").length()>0}
    fun candidates(c:Context,profile:String):List<Revision> = locked(c,profile){directory->
        val rows=state(directory,profile).optJSONArray("candidates")?:JSONArray()
        (0 until rows.length()).mapNotNull{runCatching{revision(directory,rows.getString(it),profile)}.getOrNull()}.filter{it.candidate}.asReversed()
    }
    private fun binding(row: JSONObject) = NexusPrivateReviewSource.Binding("integrated",
        row.getString("sha256"), row.getString("namespace"), row.getString("profile"),
        row.getString("revision"), row.getString("sha256"), row.getLong("bytes"))
    private fun attenuate(admission:NexusNativeTaskOptions.Admission,identity:JSONObject):NexusNativeTaskOptions.Admission {
        val policy=identity.optJSONObject("security")?:return admission
        val raw=opening(admission)
        val revoked=linkedSetOf<String>()
        for(source in listOf(raw.optJSONArray("revokedKeys"),policy.optJSONArray("revokedKeys")))
            if(source!=null)for(i in 0 until source.length())revoked.add(source.getString(i).lowercase())
        val epochs=raw.optJSONObject("minimumEpochs")?:JSONObject()
        policy.optJSONObject("minimumEpochs")?.let{retained->for(owner in retained.keys())
            epochs.put(owner,maxOf(epochs.optLong(owner,0),retained.getLong(owner)))}
        raw.put("revokedKeys",JSONArray(revoked.toList())).put("minimumEpochs",epochs)
        return NexusNativeTaskOptions.parse(raw.toString())
    }
    private fun revision(directory: File, sha: String, profile: String,
                         snapshot:JSONObject=state(directory,profile)): Revision {
        require(p.sha.matches(sha)&&snapshot.getString("profile")==profile)
        val row = read(File(directory, "$sha.json"))
        require(row.getString("schema") == "nexus.integrated-revision/1" &&
            row.getString("profile") == profile && row.getString("sha256") == sha &&
            row.getString("identity")==snapshot.getString("identity")&&
            p.sha.matches(row.getString("manifestChunk")))
        val pin = binding(row)
        NexusPrivateReviewSource.validate(pin)
        val publication=row.optString("creatorArtworkAdmission").takeIf{it.isNotBlank()}?.let{expected->
            val proof=checkNotNull(NexusPhoneReview.load(AtomicFile(File(directory,"$sha.creator-artwork.signed"))))
            require(p.digest(proof)==expected);NexusE09ArtworkAdmission.requirePublication(proof,pin);proof
        }
        return Revision(pin, attenuate(NexusNativeTaskOptions.parse(row.getJSONObject("opening").toString()),snapshot),
            row.getString("manifestChunk"),row.optString("evaluationState")=="pending-independent-comparison"&&
                snapshot.getJSONArray("revisions").let{list->(0 until list.length()).none{list.getString(it)==sha}},publication)
    }
    internal fun catalogDescriptor(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject{
        val revision=retained(c,pin);require(!revision.candidate)
        val file=File(slot(c,pin.profile),pin.sha+".asterion")
        require(file.canonicalFile==file)
        return JSONObject().put("namespace",pin.namespace).put("revision",pin.revision).put("profile",pin.profile)
            .put("path",file.path).put("preservedSha256",pin.sha).put("manifestChunk",revision.manifest)
    }
    fun file(c: Context, pin: NexusPrivateReviewSource.Binding,signal:CancellationSignal=CancellationSignal()): File {
        require(pin.kind == "integrated" && pin.key == pin.sha && pin.profile in profiles)
        val directory = slot(c, pin.profile)
        require(revision(directory, pin.sha, pin.profile).binding == pin)
        return File(directory, pin.sha + ".asterion").also {
            if(!Files.exists(it.toPath(),LinkOption.NOFOLLOW_LINKS))NexusLearningCloudArchive.restore(c,pin,it,signal)
            require(it.canonicalFile == it && it.isFile && it.length() == pin.bytes)
        }
    }
    fun retained(c: Context, pin: NexusPrivateReviewSource.Binding): Revision {
        val result = revision(slot(c, pin.profile), pin.sha, pin.profile)
        require(result.binding == pin)
        return result
    }
    /** Authenticated embedded provenance is retained separately from a private
     * optimizer journal. This does not invent a completed historical job. */
    fun recoveredOrigin(c:Context,pin:NexusPrivateReviewSource.Binding,receipt:JSONObject,signal:CancellationSignal)=locked(c,pin.profile){dir->
        val portable=NexusLearningRecovery.requireReceipt(receipt)
        require(receipt.getString("sourceNamespace")==pin.namespace&&receipt.getString("sourceRevision")==pin.revision)
        val identity=state(dir,pin.profile);val active=identity.getJSONArray("revisions")
        require(active.length()>0&&active.getString(active.length()-1)==pin.sha&&revision(dir,pin.sha,pin.profile).binding==pin)
        val lineage=receipt.getJSONArray("sourceLineage");val first=lineage.getJSONObject(0)
        val roots=receipt.getJSONArray("sourceEvidence")
        require(roots.length()>0&&p.sha.matches(first.getString("checkpointSha256")))
        val origin=JSONObject().put("schema","nexus.embedded-learning-origin/2")
            .put("sourceRevision",pin.revision).put("sourceSha256",pin.sha).put("namespace",pin.namespace)
            .put("modelRevision",receipt.getString("modelRevision")).put("lineage",lineage)
            .put("checkpointSha256",first.getString("checkpointSha256")).put("checkpoint",first.getString("checkpointSha256"))
            .put("acquiredRoots",roots).put("roots",roots).put("lineageComplete",true)
            .put("privateJournalAvailable",false).put("embeddedOptimizerHistoryAvailable",false)
        val file=File(dir,pin.sha+".json");val row=read(file)
        row.optJSONObject("embeddedLearningOrigin")?.let{old->
            for(key in listOf("sourceRevision","sourceSha256","namespace","modelRevision","lineage","checkpointSha256","acquiredRoots"))
                require(p.canonical(old.get(key))==p.canonical(origin.get(key))){"Embedded origin changed for a fixed edition"}
        }
        row.put("embeddedLearningOrigin",origin)
        // The signed file's embedded provenance is immutable. Availability of
        // separately imported optimizer history belongs to this new recovery,
        // not to a fabricated completed private journal for the old edition.
        row.put("learningRecoveryAvailability",JSONObject().put("schema","nexus.learning-recovery-availability/1")
            .put("job",receipt.getString("job")).put("recoveryClass",receipt.getString("recoveryClass"))
            .put("optimizerHistoryPreserved",portable).put("qualificationRequired",true)
            .put("reenrollment",receipt.opt("reenrollment")?:JSONObject.NULL))
        signal.throwIfCanceled();write(file,row)
    }

    fun learningEvidence(row:JSONObject):JSONObject?{
        val journal=row.optJSONObject("journal")
        val origin=row.optJSONObject("embeddedLearningOrigin")?:return journal
        if(journal==null)return origin
        require(journal.getString("checkpointSha256")==origin.getString("checkpointSha256")){
            "Retained acquisition provenance differs from the embedded edition"
        }
        return p.copy(journal).apply{
            val roots=linkedSetOf<String>()
            for(source in listOf(optJSONArray("acquiredRoots"),origin.getJSONArray("acquiredRoots")))
                if(source!=null)for(i in 0 until source.length())roots.add(source.getString(i))
            put("acquiredRoots",JSONArray(roots.toList())).put("lineageComplete",true)
            put("embeddedSourceRevision",origin.getString("sourceRevision"))
        }
    }
    private fun digest(file: File, signal: CancellationSignal): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val block = ByteArray(128 * 1024)
            while (true) {
                signal.throwIfCanceled()
                val count = input.read(block)
                if (count < 0) break
                hash.update(block, 0, count)
            }
        }
        return p.hex(hash.digest())
    }
    private fun observe(native:NativePackage,file:File,profile:String,namespace:String,revision:String,
                        maximum:Long):String {
        val request=JSONObject().put("method","verifyClosure").put("namespace",namespace).put("revision",revision)
            .put("semanticTables",true).put("history",false).put("includeOptional",false)
            .put("maximumClosureBytes",maximum)
        val observed=JSONObject(native.request(request.toString()))
        val report=observed.getJSONObject("report")
        val closure=observed.getJSONObject("closure")
        val tables=observed.getJSONObject("semanticTables")
        require(observed.getBoolean("complete")&&report.getString("profile")==profile&&
            report.getString("namespace")==namespace&&report.getString("revision")==revision&&
            report.getString("authority")=="authorized-for-observation"&&
            report.getLong("committedBytes")==file.length()&&report.getLong("physicalBytes")==file.length()&&
            report.getLong("ignoredTailBytes")==0L&&!report.getBoolean("retainedLogicalRevision")&&
            !report.getBoolean("mechanismsExecuted")&&closure.getBoolean("complete")&&
            listOf("objects","mechanisms").all{tables.getJSONObject(it).getBoolean("complete")&&
                tables.getJSONObject(it).getLong("entries")>0}) {"Learned revision closure is incomplete"}
        return report.getString("signedManifestChunk").also{require(p.sha.matches(it))}
    }
    private fun inspect(c: Context, file: File, selected: Revision, signal: CancellationSignal) {
        val pin = selected.binding
        val restored=if(file==File(slot(c,pin.profile),pin.sha+".asterion")&&!Files.exists(file.toPath(),LinkOption.NOFOLLOW_LINKS))
            NexusLearningCloudArchive.restore(c,pin,file,signal)else false
        require(file.canonicalFile == file && Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS) &&
            file.length() == pin.bytes) { "The retained learned state changed" }
        val owned=file==File(slot(c,pin.profile),pin.sha+".asterion")
        // Only seal an exact app-owned package with no other linked
        // authority. External inputs and staging files keep full validation.
        if(owned&&immutableStamp(file)==null)runCatching{
            if(android.system.Os.lstat(file.path).st_nlink.toLong()==1L)file.setReadOnly()
        }
        val before=if(owned)immutableStamp(file)else null
        NexusNativeHost.initialize(c)
        val options = p.copy(selected.admission.trust).put("revision", pin.revision)
            .put("preservedBaselineSha256", pin.sha).put("compute", false).put("edit", false)
        NexusNativeTaskOptions.applyOpeningGrant(options, selected.admission)
        val proofKey=p.digest(JSONObject().put("file",file.path).put("sha256",pin.sha).put("namespace",pin.namespace)
            .put("revision",pin.revision).put("profile",pin.profile).put("manifest",selected.manifest)
            .put("options",options).put("publication",selected.creatorArtworkAdmission?:JSONObject.NULL))
        val reused=before!=null&&inspected.get(proofKey)==before
        // Avoid a redundant full byte scan and closure walk only after
        // validating this immutable inode and this exact authority/opening
        // in this process. Native authorization and operational routes
        // still reopen on every invocation.
        require(restored||reused||digest(file,signal)==pin.sha){"The retained learned state changed"}
        signal.throwIfCanceled()
        NexusResidentBudget.requireInspection(c,options)
        NativePackage.openEmbedded(file, options.toString(), NexusNativeHost.workspaceLibrary(c)).use { native ->
            signal.setOnCancelListener(native::cancel)
            try {
                val capabilities = JSONObject(native.request("{\"method\":\"capabilities\"}"))
                require(capabilities.getString("authority") == "Authorized" &&
                    capabilities.getString("profile") == pin.profile &&
                    capabilities.getString("namespace") == pin.namespace &&
                    capabilities.getString("revision") == pin.revision)
                if(!reused)require(observe(native,file,pin.profile,pin.namespace,pin.revision,
                    selected.admission.maximumStoreBytes)==selected.manifest)
                require(JSONObject(native.request("{\"method\":\"derivativeValidate\"}"))
                    .getString("state") == "structurally-admissible")
                val creatorArtwork=selected.creatorArtworkAdmission
                if(creatorArtwork!=null){
                    NexusE09ArtworkAdmission.requirePublication(creatorArtwork,pin)
                    require(NexusE09ArtworkAdmission.inspect(native,pin,selected.manifest)==creatorArtwork.getString("routeDigest"))
                }else NexusInitialRoutes.read(JSONObject().put("profile", pin.profile).put("namespace", pin.namespace)
                    .put("revision", pin.revision).put("manifestChunk", selected.manifest), native::request)
                val metadata=JSONObject(native.request(JSONObject().put("method","nativeQuery")
                    .put("operation","manifestMetadata").put("namespace",pin.namespace).put("revision",pin.revision)
                    .put("manifestChunk",selected.manifest).toString()))
                val root=metadata.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                val rows=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","get")
                    .put("kind","objects").put("id",root).put("namespace",pin.namespace).put("revision",pin.revision)
                    .put("limit",1).toString())).getJSONArray("records")
                require(rows.length()==1)
                val payload=rows.getJSONObject(0).getJSONObject("payload")
                val operation=NexusJointActivation.operation(pin.profile)
                // Full E03 uses its exact per-resource production export,
                // already checked by the independent publication admission.
                // The old fixed produce/geometry route is not required.
                require((creatorArtwork!=null&&pin.profile=="E03"||payload.getJSONObject("operations").has(operation))&&
                    (creatorArtwork!=null||payload.getJSONObject("content").getJSONArray("executable.production").length()==1)){
                    "The learned state has no operational production workspace"
                }
                signal.throwIfCanceled()
            } finally { signal.setOnCancelListener(null) }
        }
        signal.throwIfCanceled()
        if(before!=null){
            require(immutableStamp(file)==before){"The verified learned file changed during inspection"}
            inspected.put(proofKey,before)
        }
        coalescePublication(c,file,selected,signal)
    }
    /** Existing pre-dedup accepted local publications can be compacted on
     * their next exact reopen. No log, candidate, optimizer or predecessor
     * is removed; unchanged hardlinks avoid repeat readback entirely. */
    private fun coalescePublication(c:Context,file:File,selected:Revision,signal:CancellationSignal){
        val pin=selected.binding
        if(selected.creatorArtworkAdmission==null||file!=File(slot(c,pin.profile),pin.sha+".asterion"))return
        try{
            val root=File(c.noBackupFilesDir.canonicalFile,"nexus-native-creator")
            val namespace=p.digest(pin.namespace)
            val source=NexusPublishedRevisionStore.readback(root,namespace,pin.sha,pin.bytes)
            if(!NexusPublishedRevisionStore.archiveSource(root,namespace,pin.sha,source,pin.bytes)||Files.isSameFile(source.toPath(),file.toPath()))return
            if(digest(source,signal)!=pin.sha||!source.setReadOnly())return
            signal.throwIfCanceled()
            NexusPublishedRevisionStore.coalesceVerified(source,file){directory->
                val fd=android.system.Os.open(directory.path,android.system.OsConstants.O_RDONLY,0)
                try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
            }
        }catch(_:Exception){signal.throwIfCanceled() /* Optional physical consolidation cannot invalidate an inspected edition. */}
    }
    // Only the signed report digest lives in the transaction. Preserve
    // support for earlier identities embedding their complete report.
    private fun activation(dir:File,identity:JSONObject,sha:String):JSONObject{
        val link=identity.getJSONObject("activation")
        require(link.getString("candidate")==sha&&p.sha.matches(sha))
        val report=read(File(dir,sha+".comparison.json"))
        require(report.getString("candidate")==sha&&report.getString("state")=="beneficial")
        if(link.has("reportDigest"))require(NexusComparisonRecord.digest(report)==link.getString("reportDigest"))
        else require(p.same(link,report))
        NexusPairedDecision.verify(report)
        return report
    }
    // The operator signs the whole report, including both independent
    // dependency vectors and the original prospective choice. Only the
    // pointer to that immutable record changes at commit/rollback.
    private fun activationLink(report:JSONObject,competence:JSONObject,pins:JSONObject?)=JSONObject()
        .put("candidate",report.getString("candidate")).put("baseline",report.getString("baseline"))
        .put("reportDigest",NexusComparisonRecord.digest(report)).put("competenceProfile",competence.getString("certificateDigest"))
        .put("rollbackAuthorized",true).apply{if(pins!=null)put("jointKnowledgeDigest",p.digest(pins))}

    private fun approvedKnowledge(s:JSONObject,report:JSONObject):JSONObject?{
        val link=s.getJSONObject("activation")
        val pins=NexusJointActivation.active(report,s.optJSONObject("competenceAuthorities"))
        if(pins==null)require(!link.has("jointKnowledgeDigest"))
        else require(p.digest(pins)==link.getString("jointKnowledgeDigest"))
        return pins
    }

    /** Exact accepted current combination and its comparison predecessor.
     * Candidate or chronological unvalidated files never become cloud
     * archive obligations; independently needed specialty routes survive. */
    internal fun archiveTargets(c:Context,profile:String):List<NexusPrivateReviewSource.Binding> =
        locked(c,profile){dir->archiveTargetsLocked(dir,state(dir,profile),profile)}
    private fun archiveTargetsLocked(dir:File,snapshot:JSONObject,profile:String):List<NexusPrivateReviewSource.Binding>{
            val list=snapshot.getJSONArray("revisions")
            if(list.length()==0)return emptyList()
            val head=list.getString(list.length()-1)
            val actual=routing(dir,snapshot,profile)?:return emptyList()
            val required=linkedSetOf(head,actual.general.binding.sha)
            NexusMeasuredProduction.retainedCombination(actual.allMeasured).forEach{required.add(it.pin.sha)}
            snapshot.optJSONObject("activation")?.takeIf{it.optString("candidate")==head}?.let{
                val report=activation(dir,snapshot,head)
                required.add(report.getString("baseline"))
            }
            val accepted=(0 until list.length()).map(list::getString).toSet()
            require(required.all{it in accepted})
            // An independently qualified scoped component can stay active
            // from a retained trial without promoting an entire edition.
            // Preserve that actual accepted competence, not every trial.
            val scope=snapshot.optJSONObject(routeField(profile))
            val scoped=scope?.let{route->
                val owner=route.getString("candidate")
                val base=route.getString("baseline")
                val held=snapshot.getJSONArray("retainedTrials")
                require(base in accepted&&(0 until held.length()).any{held.getString(it)==owner})
                require(base==head||compatibleScope(dir,snapshot,profile,route))
                val qualification=checkNotNull(outcome(dir,owner)).getJSONObject("qualification")
                val certificate=qualification.getJSONObject("certificate")
                val verified=qualification.getJSONObject("verification")
                NexusJointActivation.requireAuthority(certificate,snapshot.optJSONObject("competenceAuthorities"))
                require(NexusScopedCoexistence.fixed(profile,checkNotNull(scopedCapability(profile)),base,route,certificate,verified))
                required.add(base);required.add(owner);owner
            }
            return required.map{sha->revision(dir,sha,profile,snapshot).also{require(!it.candidate||sha==scoped)}.binding}
    }

    /** Only superseded accepted immutable packages, never a pending trial,
     * the current general/learned head, live scoped specialist, retained
     * independently useful measured route or the immediate predecessor.
     * The archive worker must independently verify the exact remote bytes
     * and their signed reconstruction manifest before asking to reclaim. */
    internal fun supersededArchiveTargets(c:Context,profile:String):List<NexusPrivateReviewSource.Binding> =
        locked(c,profile){dir->
            val snapshot=state(dir,profile)
            if(snapshot.optJSONObject("learning")!=null||(snapshot.optJSONArray("candidates")?.length()?:0)>0)
                return@locked emptyList()
            val protected=archiveTargetsLocked(dir,snapshot,profile).map{it.sha}.toSet()
            val accepted=snapshot.getJSONArray("revisions")
            (0 until accepted.length()).map(accepted::getString).filter{sha->
                sha !in protected&&File(dir,"$sha.asterion").let{file->
                    file.canonicalFile==file&&Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)
                }
            }.map{revision(dir,it,profile,snapshot).also{r->require(!r.candidate)}.binding}
        }
    /** The local archive cache is recoverable from exact cloud data. Recheck
     * every live production pointer under the state lock; only unlink a
     * single-link, read-only, unchanged app-owned inode whose bytes equal
     * the previously accepted pin. Signed history and remote data remain. */
    internal fun reclaimSupersededArchive(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                                          stillBound:()->Boolean):Long=locked(c,pin.profile){dir->
        signal.throwIfCanceled()
        val snapshot=state(dir,pin.profile)
        if(snapshot.optJSONObject("learning")!=null||(snapshot.optJSONArray("candidates")?.length()?:0)>0||
            archiveTargetsLocked(dir,snapshot,pin.profile).any{it.sha==pin.sha})return@locked 0L
        val accepted=snapshot.getJSONArray("revisions")
        if((0 until accepted.length()).none{accepted.getString(it)==pin.sha})return@locked 0L
        require(revision(dir,pin.sha,pin.profile,snapshot).binding==pin)
        val file=File(dir,"${pin.sha}.asterion")
        if(file.canonicalFile!=file||!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)||file.length()!=pin.bytes)
            return@locked 0L
        val before=immutableStamp(file)?:return@locked 0L
        if(before.links!=1L||!stillBound())return@locked 0L
        require(digest(file,signal)==pin.sha&&immutableStamp(file)==before){"Superseded learned archive changed"}
        val allocated=android.system.Os.lstat(file.path).st_blocks
        signal.throwIfCanceled()
        if(!stillBound()||immutableStamp(file)!=before)return@locked 0L
        Files.delete(file.toPath())
        val fd=android.system.Os.open(dir.path,android.system.OsConstants.O_RDONLY,0)
        try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
        Math.multiplyExact(allocated,512L)
    }

    private data class Routing(val general:Revision,val approved:JSONObject?,val limited:NexusMeasuredProduction.Route?,
                               val unchangedExternalOperators:Boolean=true,val allMeasured:List<NexusMeasuredProduction.Route> = emptyList())

    // Walk authenticated predecessor links, not the chronological list (which
    // can include restored or withdrawn revisions). An unavailable ancestor
    // never makes the limited head the fallback for unrelated operations.
    private fun routing(dir:File,s:JSONObject,profile:String):Routing?{
        val list=s.getJSONArray("revisions")
        if(list.length()==0)return null
        val accepted=List(list.length()){list.getString(it)}.toSet()
        val seen=mutableSetOf<String>()
        val head=revision(dir,list.getString(list.length()-1),profile)
        var selected=head
        val link=s.optJSONObject("activation")
        if(link==null||link.optString("candidate")!=head.binding.sha){
            require(!read(File(dir,head.binding.sha+".json")).has("baselineSha256")){
                "The active revision is missing its signed comparison. Restore the prior edition."
            }
            return Routing(head,null,null)
        }
        var report=activation(dir,s,head.binding.sha)
        val pins=approvedKnowledge(s,report)
        var previousPins=pins
        val measured=mutableListOf<NexusMeasuredProduction.Route>()
        var isolated=true
        while(true){
            val pin=selected.binding
            require(seen.add(pin.sha)&&pin.sha in accepted&&pin.namespace==head.binding.namespace)
            val row=read(File(dir,pin.sha+".json"))
            val qualification=report.optJSONObject("qualification")?:break
            val check=qualification.getJSONObject("verification")
            val contract=qualification.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract")
            require(NexusCompetenceQualification.covers(report)&&report.getString("profile")==profile&&
                report.getString("candidate")==pin.sha&&report.getString("afterRevision")==pin.revision&&
                contract.getString("candidateSha256")==pin.sha&&check.getString("candidate")==pin.revision)
            if(!NexusMeasuredProduction.restricted(profile,contract))break
            if(s.has(routeField(profile)))isolated=isolated&&NexusScopedCoexistence.measured(profile,contract)
            val previous=report.getString("baseline")
            require(previous==row.getString("baselineSha256")&&contract.getString("baselineSha256")==previous&&
                previous in accepted&&previous !in seen)
            val token=check.getString("certificateDigest")
            require(p.sha.matches(token)&&(measured.isNotEmpty()||token==link.getString("competenceProfile")))
            measured.add(NexusMeasuredProduction.Route(pin,token,previous,previousPins,
                NexusMeasuredProduction.carriedWriting(contract),NexusMeasuredProduction.drawnInterval(contract),
                NexusMeasuredProduction.openSetRoster(contract),NexusMeasuredProduction.approvedEarlierWriting(contract),
                profile=="E05"&&NexusSoundReview.fullArrangement(contract),NexusMeasuredProduction.spatialIdentification(contract),
                profile=="E06"&&NexusVoiceReview.phraseSequence(contract),NexusMeasuredProduction.coverage(contract),previous))
            selected=revision(dir,previous,profile)
            require(selected.binding.namespace==head.binding.namespace&&selected.binding.revision==check.getString("baseline"))
            previousPins=null
            if(!read(File(dir,previous+".json")).has("baselineSha256"))break
            report=read(File(dir,previous+".comparison.json"))
            NexusPairedDecision.verify(report)
            require(report.getString("state")=="beneficial"&&report.getString("candidate")==previous&&
                report.has("qualification"))
            previousPins=NexusJointActivation.active(report,s.optJSONObject("competenceAuthorities"))
        }
        val routes=measured.map{it.copy(general=selected.binding.sha)}
        return Routing(selected,previousPins,routes.firstOrNull(),isolated,routes)
    }

    fun measuredRoute(c:Context,profile:String):NexusMeasuredProduction.Route?{
        if(NexusMeasuredProduction.domain(profile)==null)return null
        return locked(c,profile){dir->routing(dir,state(dir,profile),profile)?.limited}
    }
    /** Keep distinct independently qualified scopes from accepted ancestors;
     * a pending or archived trial can never enter this combination. */
    fun measuredRoutes(c:Context,profile:String,includeSuperseded:Boolean=false):List<NexusMeasuredProduction.Route>{
        if(NexusMeasuredProduction.domain(profile)==null)return emptyList()
        return locked(c,profile){dir->
            val all=routing(dir,state(dir,profile),profile)?.allMeasured.orEmpty()
            if(includeSuperseded)all else NexusMeasuredProduction.retainedCombination(all)
        }
    }
    internal class OrdinaryEditionChanged:IllegalStateException("The active edition changed. Reopen the tool and choose Knowledge for that edition.")

    internal fun requireOrdinaryProducer(current:NexusPrivateReviewSource.Binding?,candidate:Boolean,
                                         expected:NexusPrivateReviewSource.Binding){
        if(current==null||candidate||current!=expected)throw OrdinaryEditionChanged()
    }

    /** Resolve an ordinary signed task against one state snapshot. Neither a
     * retained trial nor a measured-only head can replace its general producer. */
    private fun ordinaryOpening(directory:File,pin:NexusPrivateReviewSource.Binding):String{
        val selected=routing(directory,state(directory,pin.profile),pin.profile)?.general
        requireOrdinaryProducer(selected?.binding,selected?.candidate!=false,pin)
        val file=File(directory,pin.sha+".asterion")
        require(file.canonicalFile==file&&file.isFile&&file.length()==pin.bytes){"The current edition must be reopened."}
        return p.digest(opening(checkNotNull(selected).admission))
    }

    internal fun ordinaryOpening(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):String=
        locked(c,pin.profile){dir->
            signal.throwIfCanceled()
            ordinaryOpening(dir,pin).also{signal.throwIfCanceled()}
        }

    /** Serialize the receipt commit with promotion, revocation and rollback.
     * Only the final durable write belongs here; never call back into the
     * producer store or run native work while holding its identity lock. */
    internal fun commitOrdinary(c:Context,pin:NexusPrivateReviewSource.Binding,expectedOpening:String,
                                signal:CancellationSignal,commit:()->Unit)=locked(c,pin.profile){dir->
        signal.throwIfCanceled()
        if(ordinaryOpening(dir,pin)!=expectedOpening)throw OrdinaryEditionChanged()
        signal.throwIfCanceled()
        commit()
    }

    /** Metadata only: a general Creator study must keep its exact producer
     * through the chooser, original selection and Knowledge publication. A
     * measured K03 edition is never its fallback. Native admission still
     * runs separately when the owner starts work. */
    internal fun creatorStudyPin(c:Context,expected:NexusPrivateReviewSource.Binding?):NexusPrivateReviewSource.Binding? =
        locked(c,"E09"){dir->
            val general=routing(dir,state(dir,"E09"),"E09")?.general
            val pin=general?.binding
            require(general?.candidate!=true && (expected==null || expected==pin)){
                "The selected Creator edition changed. Return to File Creator and choose again."
            }
            pin
        }
    internal fun generalUse(c:Context,head:Revision,signal:CancellationSignal):Revision{
        val profile=head.binding.profile
        if(NexusMeasuredProduction.domain(profile)==null)return head
        return locked(c,profile){dir->
            val route=checkNotNull(routing(dir,state(dir,profile),profile))
            require((route.limited?.pin?:route.general.binding)==head.binding){"The active edition changed. Reopen the workspace."}
            if(route.limited!=null){
                route.approved?.let{NexusJointActivation.validate(c,profile,it,signal)}
                inspect(c,File(dir,route.general.binding.sha+".asterion"),route.general,signal)
            }
            route.general
        }
    }

    /** A trial or explicitly reopened historical file is never silently
     * paired with today's Knowledge. Active workspaces get exact pins only. */
    fun productionKnowledge(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject?=locked(c,pin.profile){dir->
        require(pin.kind=="integrated"&&revision(dir,pin.sha,pin.profile).binding==pin)
        val s=state(dir,pin.profile)
        val list=s.getJSONArray("revisions")
        if(list.length()==0)return@locked null
        if(list.getString(list.length()-1)!=pin.sha){
            if(NexusMeasuredProduction.domain(pin.profile)==null)return@locked null
            val split=routing(dir,s,pin.profile)?:return@locked null
            return@locked if(split.general.binding==pin)split.approved else null
        }
        val link=s.optJSONObject("activation")?:return@locked null
        if(link.optString("candidate")!=pin.sha)return@locked null
        approvedKnowledge(s,activation(dir,s,pin.sha))
    }

    /** Reconstitute the actual earlier acceptance, not just its producer.
     * Called only for a formerly current revision, never a pending trial.
     * Nothing below publishes until the caller commits this same identity. */
    private fun restoreActivation(c:Context,dir:File,s:JSONObject,pin:NexusPrivateReviewSource.Binding,
                                  row:JSONObject,signal:CancellationSignal){
        var pins:JSONObject?=null
        var link:JSONObject?=null
        if(row.has("baselineSha256")){
            val previous=row.getString("baselineSha256")
            require(p.sha.matches(previous)&&previous!=pin.sha)
            val report=read(File(dir,pin.sha+".comparison.json"))
            NexusPairedDecision.verify(report)
            require(report.getString("state")=="beneficial"&&report.getString("baseline")==previous&&
                report.getString("candidate")==pin.sha&&report.getString("profile")==pin.profile&&
                report.getString("afterRevision")==pin.revision&&NexusCompetenceQualification.covers(report))
            val old=read(File(dir,"$previous.json"))
            val qualification=report.getJSONObject("qualification")
            val certificate=qualification.getJSONObject("certificate")
            val prior=if(certificate.getJSONObject("body").getJSONObject("contract").isNull("predecessorProfile"))null
                else checkNotNull(qualificationRecord(dir,previous)).getJSONObject("certificate")
            val checked=NexusCompetenceQualification.verify(c,pin,certificate,signal,prior)
            require(p.same(checked,qualification.getJSONObject("verification"))&&
                checked.getString("baseline")==old.getString("revision"))
            pins=NexusJointActivation.active(report,s.optJSONObject("competenceAuthorities"))
            if(pins!=null||report.getJSONObject("frozenCases").has("jointKnowledge")||report.getJSONObject("frozenCases").has(NexusCreatorReview.FIELD))
                NexusJointActivation.requirePair(c,pin.profile,report,old,row,checked,signal)
            link=activationLink(report,checked,pins)
        }
        signal.throwIfCanceled()
        if(link==null)s.remove("activation") else s.put("activation",link)
        for(field in listOf("probeReview","imageReview"))s.optJSONObject(field)?.let{review->
            NexusJointActivation.preserveForNext(review,pins)
        }
    }

    private class NoIntactEdition:IllegalStateException("No retained learned revision passed integrity checks")

    // Copy only the containers altered by restoreActivation or this recovery.
    // Retained signed evidence can be much larger than a working JSON string.
    private fun recoveryView(index:JSONObject):JSONObject {
        fun shell(input:JSONObject)=JSONObject().also{copy->
            input.keys().forEach{key->copy.put(key,input.get(key))}
        }
        return shell(index).also{out->
            for(key in listOf("probeReview","imageReview"))index.optJSONObject(key)?.let{out.put(key,shell(it))}
            val list=index.getJSONArray("revisions")
            out.put("revisions",JSONArray().apply{for(i in 0 until list.length())put(list.get(i))})
        }
    }

    /** Learning, evaluation and monitoring head, not a general production
     * grant. Ordinary use must go through reconcile(), which retains the
     * previous producer for every unmeasured route. */
    fun current(c: Context, profile: String, signal: CancellationSignal): Revision? = locked(c, profile) { directory ->
        val index=state(directory,profile)
        val stored = index.getJSONArray("revisions")
        var damaged = false
        for (i in stored.length() - 1 downTo 0) {
            signal.throwIfCanceled()
            var recovery:JSONObject?=null
            val selected=try {
                val candidate = revision(directory, stored.getString(i), profile, index)
                index.optJSONObject("activation")?.takeIf{(it.has("proof")||it.has("reportDigest"))&&it.optString("candidate")==candidate.binding.sha}?.let{
                    val report=activation(directory,index,candidate.binding.sha)
                    approvedKnowledge(index,report)?.let{pins->NexusJointActivation.validate(c,profile,pins,signal)}
                }
                inspect(c, File(directory, candidate.binding.sha + ".asterion"), candidate, signal)
                signal.throwIfCanceled()
                if(damaged){
                    // A failed comparison against an older edition must not
                    // leak its partially restored route into the next attempt.
                    val next=recoveryView(index)
                    val displaced=stored.getString(stored.length()-1)
                    val row=read(File(directory,candidate.binding.sha+".json"))
                    restoreActivation(c,directory,next,candidate.binding,row,signal)
                    next.put("integrityRecovery",JSONObject().put("source",displaced).put("target",candidate.binding.sha)
                        .put("time",System.currentTimeMillis()).put("reason","A later retained edition failed reopening checks"))
                    next.remove("monitorSuite");next.remove("monitorResult")
                    next.remove("refinementFocus");next.remove("architectureExpansion");next.remove("retryBasis")
                    next.put("acquisition",row.optJSONObject("journal")?:JSONObject.NULL)
                    for(key in listOf("probeReview","imageReview"))next.optJSONObject(key)?.apply{
                        put("baseline",candidate.binding.sha).put("automatic",false)
                    }
                    next.getJSONArray("revisions").apply{remove(i);put(candidate.binding.sha)}
                    recovery=next
                }
                candidate
            } catch (failure: Exception) {
                signal.throwIfCanceled()
                NexusResidentBudget.preserveJournal(failure)
                damaged = true
                continue
            }
            // Failure to persist a repair is not evidence against the
            // replacement. Never advance to a third revision on a write error.
            signal.throwIfCanceled()
            recovery?.let{write(File(directory,"identity.json"),it)}
            return@locked selected
        }
        if(damaged)throw NoIntactEdition()
        null
    }
    fun status(c: Context, profile: String, signal: CancellationSignal): Status {
        val identity = locked(c, profile) { directory -> state(directory, profile) }
        return try {
            NexusNativeHost.initialize(c)
            val selected = current(c, profile, signal)
            val learning = identity.optJSONObject("learning")
            val phase = when {
                learning?.optString("state") == "running" -> Phase.LEARNING
                learning?.optString("state") == "learned"&&selected!=null&&
                    (identity.optJSONArray("candidates")?.length()?:0)>0 -> Phase.PENDING_COMPARISON
                learning?.optString("state") == "learned" -> Phase.PREPARING
                learning?.optString("state") in setOf("interrupted", "paused", "failed") -> Phase.INTERRUPTED
                selected != null -> Phase.READY
                else -> Phase.NEEDS_LEARNING
            }
            Status(profile, identity.getString("identity"), phase, selected?.binding?.revision,
                learning?.optString("detail").orEmpty())
        } catch (cancel: android.os.OperationCanceledException) { throw cancel }
        catch (_: LinkageError) { Status(profile, identity.getString("identity"), Phase.UNAVAILABLE, detail = "Native runtime unavailable") }
        catch (failure: Exception) { Status(profile, identity.getString("identity"), Phase.UNAVAILABLE, detail = failure.message.orEmpty()) }
    }
    /** A process can die between the durable identity update and the lowering
     * marker. Never sign a second candidate for an already retained trial. */
    fun preparedTrial(c:Context,profile:String,learned:JSONObject,signal:CancellationSignal):Revision?=locked(c,profile){dir->
        val identity=state(dir,profile)
        val pending=identity.optJSONArray("candidates")?:return@locked null
        val revisions=identity.getJSONArray("revisions")
        for(i in 0 until pending.length()){
            signal.throwIfCanceled()
            val sha=pending.getString(i)
            require(p.sha.matches(sha))
            val row=read(File(dir,"$sha.json"))
            val prior=row.optJSONObject("journal")?:continue
            if(prior.optString("checkpointSha256")!=learned.getString("checkpointSha256"))continue
            require(listOf("job","profile","requestSha256").all{prior.getString(it)==learned.getString(it)}&&
                row.getString("baselineSha256")==revisions.getString(revisions.length()-1))
            val selected=revision(dir,sha,profile)
            require(selected.candidate)
            inspect(c,File(dir,"$sha.asterion"),selected,signal)
            return@locked selected
        }
        null
    }

    /** Explicitly stage a refresh rather than modifying the already signed
     * optimizer journal. No new training, no automatic activation. */
    internal fun stageVoiceControllerRefresh(c:Context,baseline:BindingRefresh,suite:JSONObject):JSONObject=locked(c,"E06"){dir->
        val identity=state(dir,"E06")
        val revisions=identity.getJSONArray("revisions")
        require(revisions.length()>0&&revisions.getString(revisions.length()-1)==baseline.sha&&
            (identity.optJSONArray("candidates")?.length()?:0)==0&&identity.optJSONObject("learning")==null)
        val prior=read(File(dir,baseline.sha+".json")).getJSONObject("journal")
        require(p.same(suite,identity.getJSONObject("probeReview")))
        val marker=NexusVoiceControllerRefresh.record(baseline.sha,baseline.revision,prior,suite)
        val acquisition=identity.getJSONObject("acquisition")
        require(acquisition.getString("checkpointSha256")==prior.getString("checkpointSha256")&&
            acquisition.getString("requestSha256")==prior.getString("requestSha256"))
        val next=p.copy(prior).put(NexusVoiceControllerRefresh.FIELD,marker)
        identity.put("acquisition",next).put("learning",JSONObject().put("job",next.getString("job"))
            .put("state","learned").put("detail","Preparing a new signed Voice controller from the same learned checkpoint."))
        write(File(dir,"identity.json"),identity)
        next
    }
    internal fun stageWriterControllerRefresh(c:Context,baseline:BindingRefresh,suite:JSONObject):JSONObject=locked(c,"E07"){dir->
        val identity=state(dir,"E07")
        val revisions=identity.getJSONArray("revisions")
        require(revisions.length()>0&&revisions.getString(revisions.length()-1)==baseline.sha&&
            (identity.optJSONArray("candidates")?.length()?:0)==0&&identity.optJSONObject("learning")==null)
        val prior=read(File(dir,baseline.sha+".json")).getJSONObject("journal")
        require(p.same(suite,identity.getJSONObject("probeReview")))
        val marker=NexusWriterControllerRefresh.record(baseline.sha,baseline.revision,prior,suite)
        val acquisition=identity.getJSONObject("acquisition")
        require(acquisition.getString("checkpointSha256")==prior.getString("checkpointSha256")&&
            acquisition.getString("requestSha256")==prior.getString("requestSha256"))
        val next=p.copy(prior).put(NexusWriterControllerRefresh.FIELD,marker)
        identity.put("acquisition",next).put("learning",JSONObject().put("job",next.getString("job"))
            .put("state","learned").put("detail","Preparing a new signed Writer controller from the same learned checkpoint."))
        write(File(dir,"identity.json"),identity)
        next
    }
    internal data class BindingRefresh(val sha:String,val revision:String)
    private fun loweringFile(c:Context,profile:String)=
        File(c.noBackupFilesDir.canonicalFile,"nexus-integrated-lowering/$profile/candidate.pending.asterion")
    // Called only under the lowering lease. A crash can leave two links to
    // the same private inode. Remove an uncommitted install link only when
    // its source is still present, identical and not retained by any index.
    fun releaseStage(c:Context,profile:String,stage:File,signal:CancellationSignal){
        require(profile in profiles&&stage==loweringFile(c,profile)&&stage.canonicalFile==stage)
        if(!stage.exists())return
        require(Files.isRegularFile(stage.toPath(),LinkOption.NOFOLLOW_LINKS))
        if(android.system.Os.lstat(stage.path).st_nlink>1L){
            val sha=digest(stage,signal)
            locked(c,profile){dir->
                val target=File(dir,"$sha.asterion")
                require(File(dir,"identity.json").isFile||File(dir,"identity.json.bak").isFile)
                val s=state(dir,profile)
                val retained=listOf("revisions","candidates","retainedTrials").any{key->
                    s.optJSONArray(key)?.let{rows->(0 until rows.length()).any{rows.getString(it)==sha}}==true
                }
                if(!retained&&target.canonicalFile==target&&Files.isRegularFile(target.toPath(),LinkOption.NOFOLLOW_LINKS)&&
                    Files.isSameFile(stage.toPath(),target.toPath()))Files.delete(target.toPath())
            }
        }
        Files.delete(stage.toPath())
    }

    /** Publication is an atomic index change after native verification. Files
     * from an incomplete transaction are never selected by directory ordering. */
    fun install(c: Context, profile: String, source: File, granted: NexusNativeTaskOptions.Admission,
                signal: CancellationSignal, candidateBaseline:String? = null, evidence:JSONObject?=null, journal:JSONObject?=null,
                prepared:JSONObject?=null,creatorArtwork:JSONObject?=null,requireEmptyInitialIdentity:Boolean=false): Revision = locked(c, profile) { directory ->
        val identity = state(directory, profile)
        if(requireEmptyInitialIdentity)require(initialSourceRecoveryAllowed(identity)){
            "A retained edition or learning identity appeared during automatic source recovery."
        }
        val opening=attenuate(granted,identity)
        if(creatorArtwork!=null){
            require(profile in NexusE09ArtworkAdmission.publishedProfiles&&candidateBaseline==null&&evidence==null&&journal==null&&prepared==null)
            // Adoption of a newly supported independently published phone
            // edition must never displace an existing validated production
            // head without the ordinary comparison/rollback admission.
            if(profile in setOf("E06","E07","E08","E09")){
                val existing=identity.getJSONArray("revisions")
                if(existing.length()>0)require((0 until existing.length()).any{existing.getString(it)==creatorArtwork.getString("candidateSha256")}){
                    "A working edition is retained. The published file remains available; independent matched production comparison is required before replacement."
                }
            }
        }
        require(source.isFile && source.length() in 1..opening.maximumStoreBytes)
        if(prepared!=null){
            // External imports must retain the independent copy below. Only
            // this profile's exact app-owned private staging path is eligible.
            require(journal!=null&&source==loweringFile(c,profile)&&source.canonicalFile==source&&
                Files.isRegularFile(source.toPath(),LinkOption.NOFOLLOW_LINKS)&&
                android.system.Os.lstat(source.path).st_nlink.toLong()==1L&&source.setReadOnly())
            val bound=identity.getJSONObject("acquisition")
            require(bound.getBoolean("complete")&&listOf("job","profile","requestSha256","checkpointSha256").all{
                journal.getString(it)==bound.getString(it)
            }){"Learning changed during edition preparation"}
            require(prepared.getString("candidateFile")==source.path&&prepared.getString("profile")==profile&&
                prepared.getString("namespace")==identity.getString("identity")&&
                prepared.getString("state")=="private_unpublished_candidate"&&prepared.get("published")==false&&
                prepared.get("empiricalReleaseVerified")==false&&prepared.get("nativeProfileValid")==true&&
                prepared.get("closureVerified")==true&&prepared.getLong("candidateBytes")==source.length())
        }
        val sha = digest(source, signal)
        if(prepared!=null)require(prepared.getString("candidateSha256")==sha){"Signed candidate changed before installation"}
        val target = File(directory, "$sha.asterion")
        require(target.canonicalFile==target)
        val adopt=prepared!=null&&!target.exists()
        if (prepared==null&&!target.exists()) {
            // The independently approved native publication is already an
            // exact archive of the complete signed package. Sharing the
            // sealed inode avoids a second massive allocation, without
            // changing its identity, precision or any recovery dependency.
            // External imports must still receive an independent copy.
            val publication=creatorArtwork?.takeIf{proof->
                proof.getString("candidateSha256")==sha&&proof.getLong("bytes")==source.length()&&
                    NexusPublishedRevisionStore.archiveSource(File(c.noBackupFilesDir.canonicalFile,"nexus-native-creator"),
                        p.digest(proof.getString("namespace")),sha,source,source.length())
            }
            if(publication!=null&&source.setReadOnly()&&NexusPublishedRevisionStore.linkArchive(source,target)){
                val fd=android.system.Os.open(directory.path,android.system.OsConstants.O_RDONLY,0)
                try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
            }
        }
        if (prepared==null&&!target.exists()) {
            val staged = File(directory, "$sha.pending")
            try {
                source.inputStream().use { input -> staged.outputStream().use { out ->
                    val buffer = ByteArray(128 * 1024)
                    var total = 0L
                    while (true) {
                        signal.throwIfCanceled()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= opening.maximumStoreBytes)
                        out.write(buffer, 0, count)
                    }
                    out.fd.sync()
                } }
                require(digest(staged, signal) == sha && staged.renameTo(target))
            } finally { staged.delete() }
        }
        NexusNativeHost.initialize(c)
        // Discover the signed revision with read-only trust. inspect() below
        // then requires both the exact discovered revision and the file SHA.
        val options = p.copy(opening.trust).put("compute", false).put("edit", false)
        NexusNativeTaskOptions.applyOpeningGrant(options, opening)
        NexusResidentBudget.requireInspection(c,options)
        val checkedFile=if(adopt)source else target
        val observed = NativePackage.openEmbedded(checkedFile, options.toString(), NexusNativeHost.workspaceLibrary(c)).use { native ->
            signal.setOnCancelListener(native::cancel)
            try {
                val actual=JSONObject(native.request("{\"method\":\"inspect\"}"))
                actual.put("manifestChunk",observe(native,checkedFile,profile,actual.getString("namespace"),
                    actual.getString("revision"),opening.maximumStoreBytes))
            }
            finally { signal.setOnCancelListener(null) }
        }
        require(observed.getString("profile") == profile)
        if(prepared!=null)require(listOf("namespace","revision","manifestChunk").all{
            observed.getString(it)==prepared.getString(it)
        }){"Reopened edition differs from the native writer receipt"}
        val row = JSONObject().put("schema", "nexus.integrated-revision/1").put("profile", profile)
            .put("identity", identity.getString("identity")).put("namespace", observed.getString("namespace"))
            .put("revision", observed.getString("revision")).put("manifestChunk", observed.getString("manifestChunk"))
            .put("sha256", sha).put("bytes", checkedFile.length()).put("opening", opening(opening))
        if(evidence!=null){
            val prior=candidateBaseline?.let{read(File(directory,"$it.json")).optJSONObject("imageEvidence")}
            val history=JSONArray()
            val previous=linkedSetOf<String>()
            if(prior!=null&&prior.getString("checkpoint")==evidence.getString("parent")){
                val old=prior.getJSONArray("previousBriefs")
                for(i in 0 until old.length())history.put(old.getString(i))
                history.put(prior.getString("brief"))
                val sources=prior.getJSONArray("previousSources")
                for(i in 0 until sources.length())previous.add(sources.getString(i))
                val selected=JSONObject(prior.getString("scope")).getJSONArray("selection")
                for(i in 0 until selected.length()){
                    val source=selected.getJSONObject(i)
                    for(k in listOf("sha256","source","identity","work"))previous.add(source.getString(k))
                    val chain=source.getJSONArray("lineage")
                    for(j in 0 until chain.length())previous.add(chain.getString(j))
                }
            }
            evidence.put("previousBriefs",history).put("previousSources",JSONArray(previous.toList()))
                .put("knownHistory",if(prior==null)candidateBaseline==null&&evidence.optString("parent").isBlank()
                    else prior.optBoolean("knownHistory")&&prior.getString("checkpoint")==evidence.getString("parent"))
            row.put("imageEvidence",evidence)
        }
        if(journal!=null)row.put("journal",p.copy(journal).apply{remove("visualScope")})
        creatorArtwork?.let{proof->NexusE09ArtworkAdmission.requirePublication(proof,binding(row));row.put("creatorArtworkAdmission",p.digest(proof))}
        val selected = Revision(binding(row), opening, row.getString("manifestChunk"),creatorArtworkAdmission=creatorArtwork)
        inspect(c, checkedFile, selected, signal)
        val revisions = identity.getJSONArray("revisions")
        if(prepared!=null&&candidateBaseline==null)require(revisions.length()==0){"Initial baseline changed during preparation"}
        fun commitIdentity(){
            signal.throwIfCanceled()
            if(adopt){
                // Create-only and same-volume. Never fall back to another
                // candidate-sized allocation or move a provider-owned inode.
                Files.createLink(target.toPath(),source.toPath())
                require(Files.isSameFile(source.toPath(),target.toPath())&&target.length()==selected.binding.bytes)
                val fd=android.system.Os.open(directory.path,android.system.OsConstants.O_RDONLY,0)
                try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
            }
            write(File(directory,"identity.json"),identity)
        }
        if(candidateBaseline!=null){
            require(p.sha.matches(candidateBaseline)&&candidateBaseline!=sha&&revisions.length()>0&&
                revisions.getString(revisions.length()-1)==candidateBaseline){"Operational baseline changed during refinement"}
            row.put("baselineSha256",candidateBaseline).put("evaluationState","pending-independent-comparison")
                .put("qualityAccepted",false)
            write(File(directory,"$sha.json"),row)
            val candidates=identity.optJSONArray("candidates")?:JSONArray()
            if((0 until candidates.length()).none{candidates.getString(it)==sha}){
                require(candidates.length()<256){"Pending learned revisions require evaluation before further retention"}
                candidates.put(sha)
            }
            identity.put("candidates",candidates)
            identity.optJSONObject("learning")?.put("detail",
                "Cumulative candidate retained. Independent comparison is pending; the operational revision remains available.")
            commitIdentity()
            return@locked selected.copy(candidate=true)
        }
        val index=(0 until revisions.length()).firstOrNull{revisions.getString(it)==sha}
        // reconcile() also reaches this branch when no complete combination
        // reopened. A signed producer alone must not bypass a revoked or
        // missing dependency, or promote a pending or archived experiment.
        for(key in listOf("candidates","retainedTrials"))identity.optJSONArray(key)?.let{trials->
            require((0 until trials.length()).none{trials.getString(it)==sha}){"A trial is not a recovery baseline"}
        }
        if(identity.has("activation"))require(index!=null){"Restore a previously accepted edition first"}
        creatorArtwork?.let{proof->
            val witness=AtomicFile(File(directory,"$sha.creator-artwork.signed"))
            val prior=NexusPhoneReview.load(witness)
            if(prior==null)NexusPhoneReview.save(witness,proof)else require(p.same(prior,proof))
        }
        if(index!=null){
            val old=read(File(directory,"$sha.json"))
            for(key in listOf("journal","imageEvidence","baselineSha256","embeddedLearningOrigin","learningRecoveryAvailability"))
                if(!row.has(key)&&old.has(key))row.put(key,old.get(key))
            if(identity.optJSONObject("activation")?.optString("candidate")==sha)require(row.has("baselineSha256"))
            restoreActivation(c,directory,identity,selected.binding,row,signal)
            identity.remove("monitorSuite");identity.remove("monitorResult")
            if(revisions.getString(revisions.length()-1)!=sha){
                identity.remove("architectureExpansion");identity.remove("refinementFocus");identity.remove("suggestedFocus")
            }
            for(key in listOf("probeReview","imageReview"))identity.optJSONObject(key)?.apply{
                put("baseline",sha).put("automatic",false)
            }
            revisions.remove(index)
        }
        write(File(directory, "$sha.json"), row)
        revisions.put(sha)
        identity.put("acquisition",row.optJSONObject("journal")?:JSONObject.NULL)
        identity.remove("retryBasis")
        identity.put("learning", JSONObject.NULL)
        identity.put("security",JSONObject().put("revokedKeys",opening.trust.optJSONArray("revokedKeys")?:JSONArray())
            .put("minimumEpochs",opening.trust.optJSONObject("minimumEpochs")?:JSONObject()))
        commitIdentity()
        NexusLearningCloudArchive.schedule(c,profile)
        selected
    }
    internal fun expireCreatorReservation(c:Context,campaign:JSONObject,signal:CancellationSignal)=locked(c,"E09"){dir->
        val voucher=checkNotNull(NexusCreatorAdvance.expiredUnclaimed(campaign))
        val s=state(dir,"E09")
        if(NexusCreatorAdvance.releaseExpiredState(s,voucher)){
            signal.throwIfCanceled()
            write(File(dir,"identity.json"),s,requireScopedContinuity=true)
            require(p.same(state(dir,"E09"),s)){"The exact Creator reservation retirement could not be reopened."}
        }
    }

    fun updateProbeReview(c:Context,profile:String,baseline:String,change:(JSONObject)->Unit)=locked(c,profile){dir->
        require(profile in profiles&&profile !in setOf("E01","E02"))
        val identity=state(dir,profile)
        val list=identity.getJSONArray("revisions")
        require(list.length()>0&&list.getString(list.length()-1)==baseline){"Operational revision changed"}
        require(identity.optJSONObject("learning")?.optString("state")!="running"&&
            (identity.optJSONArray("candidates")?.length()?:0)==0){"Reserve cases before learning a candidate"}
        val review=identity.optJSONObject("probeReview")?.takeIf{it.optString("baseline")==baseline}
            ?:JSONObject().put("schema","nexus.production-cases/1").put("baseline",baseline).put("cases",JSONArray())
        change(review)
        identity.put("probeReview",review)
        write(File(dir,"identity.json"),identity)
        review
    }
    /** The receipt shares the identity write with replay (including rollback).
     * Recover it before looking up the current head: rollback changed that head. */
    fun campaignReplay(c:Context,profile:String,token:String):String?=locked(c,profile){dir->
        require(p.sha.matches(token))
        val receipt=state(dir,profile).optJSONObject("campaignReplay")?:return@locked null
        if(receipt.getString("token")!=token)return@locked null
        val body=receipt.getJSONObject("body")
        NexusPairedDecision.verify(body)
        require(body.getString("schema")=="nexus.campaign-replay/1"&&body.getString("token")==token&&body.getString("profile")==profile)
        body.getString("summary")
    }
    /** Reopening a successful monitor does not re-execute any observations.
     * Its signed receipt, live identity and current trust must still agree. */
    internal fun creatorCampaignReplay(c:Context,token:String,candidate:String,certificate:String):JSONObject?=
        locked(c,"E09"){dir->
            require(listOf(token,candidate,certificate).all{p.sha.matches(it)})
            val identity=state(dir,"E09")
            val receipt=identity.optJSONObject("campaignReplay")?:return@locked null
            val body=receipt.getJSONObject("body")
            NexusPairedDecision.verify(body)
            val seal=body.optJSONObject(NexusCreatorSuccession.FIELD)?:return@locked null
            val active=identity.optJSONObject("activation")?:return@locked null
            val list=identity.getJSONArray("revisions")
            if(receipt.getString("token")!=token||body.getString("token")!=token||
                body.getString("schema")!="nexus.campaign-replay/1"||body.getString("profile")!="E09"||
                body.getString("candidate")!=candidate||list.optString(list.length()-1)!=candidate||
                active.getString("candidate")!=candidate||active.optString("competenceProfile")!=certificate||
                active.optString("reportDigest")!=body.getString("report")||
                seal.getString("schema")!=NexusCreatorSuccession.POLICY||seal.getString("certificate")!=certificate||
                identity.optJSONObject("monitorResult")?.let{p.digest(it)}!=body.getString("observation")||
                identity.optJSONObject("competenceAuthorities")?.let{p.digest(it)}!=seal.getString("authorities"))
                return@locked null
            body
        }
    fun monitor(c:Context,profile:String,signal:CancellationSignal,expected:String?=null,campaign:String?=null,campaignState:JSONObject?=null):String{
        // Campaign entry already owns the phone reservation. Manual replay
        // must also reserve it before touching the historical evaluator.
        require((campaign==null)==(campaignState==null))
        return if(campaign==null)NexusPhoneBudget.exclusive(c,signal){monitorReserved(c,profile,signal,expected,null,null)}
            else monitorReserved(c,profile,signal,expected,campaign,campaignState)
    }
    private fun monitorReserved(c:Context,profile:String,signal:CancellationSignal,expected:String?,
                                campaign:String?,campaignState:JSONObject?):String=learningLease(c,profile){
        require((campaign==null)==(campaignState==null))
        if(campaign!=null)campaignReplay(c,profile,campaign)?.let{return@learningLease it}
        if(expected!=null)require(current(c,profile,signal)?.binding?.sha==expected){"The edition changed before monitoring"}
        val active=checkNotNull(current(c,profile,signal)).binding
        val (suite,report,priorReplay)=locked(c,profile){dir->
            val state=state(dir,profile)
            stable(state,active.sha)
            val accepted=activation(dir,state,active.sha)
            Triple(accepted.optJSONObject("frozenCases")?:state.getJSONObject("monitorSuite"),accepted,
                state.optJSONObject("monitorResult")?.optJSONObject(NexusProductionHistory.FIELD))
        }
        NexusPairedDecision.verify(report)
        require(report.getString("candidate")==active.sha&&report.getString("specification")==p.digest(suite))
        // The signed activation report has already been committed. Never
        // substitute measurements from the comparison that authorized it.
        // Manual checks remain fresh and do not access the campaign slots.
        val progress=campaignState?.let{grant->
            val verified=report.getJSONObject("qualification").getJSONObject("verification")
            NexusCampaignMeasures(c,active,verified,grant,signal,checkNotNull(campaign),report)
        }
        val result=if(profile in setOf("E01","E02"))NexusImageComparison.monitor(c,active,suite,report,signal,progress)
            else NexusProductionComparison.monitor(c,active,suite,report,signal,progress)
        val decline=if(profile in setOf("E01","E02"))result.optString("regression").isNotEmpty()
            else (result.optJSONArray("regressions")?.length()?:0)>0
        // An unavailable optional check must never obstruct timely rollback
        // of a regression already observed in the ordinary workload.
        val regression=decline||NexusProductionHistory.record(result,
            NexusPhoneReview.productionHistory(c,active,report,priorReplay,signal))
        locked(c,profile){dir->
            val state=state(dir,profile)
            stable(state,active.sha)
            require(p.same(activation(dir,state,active.sha),report))
            state.put("monitorResult",result)
            if(regression&&state.getJSONObject("activation").optBoolean("rollbackAuthorized")){
                val target=report.getString("baseline")
                val revisions=state.getJSONArray("revisions")
                val at=(0 until revisions.length()-1).single{revisions.getString(it)==target}
                val previous=revision(dir,target,profile)
                require(!previous.candidate&&previous.binding.namespace==active.namespace)
                inspect(c,File(dir,"$target.asterion"),previous,signal)
                val baseline=read(File(dir,"$target.json"))
                result.put("restored",target).put("retainedRegression",active.sha)
                    .put("summary","Measured regression restored the previously accepted edition. The regressed edition and its evidence remain retained.")
                state.put("rollback",JSONObject().put("source",active.sha).put("target",target)
                    .put("activationReport",NexusComparisonRecord.digest(report)).put("observation",result).put("time",System.currentTimeMillis()))
                restoreActivation(c,dir,state,previous.binding,baseline,signal)
                state.remove("monitorSuite");state.remove("retryBasis")
                state.remove("suggestedFocus");state.remove("refinementFocus");state.remove("architectureExpansion")
                for(key in listOf("probeReview","imageReview"))state.optJSONObject(key)?.apply{
                    put("baseline",target).put("automatic",false)
                }
                state.put("learning",JSONObject.NULL).put("acquisition",baseline.optJSONObject("journal")?:JSONObject.NULL)
                revisions.remove(at);revisions.put(target)
            }
            if(campaign!=null){
                require(p.sha.matches(campaign)&&expected==active.sha)
                val body=JSONObject().put("schema","nexus.campaign-replay/1").put("profile",profile)
                    .put("token",campaign).put("candidate",active.sha).put("report",NexusComparisonRecord.digest(report))
                    .put("observation",p.digest(result)).put("summary",result.getString("summary"))
                if(profile=="E09"&&!regression&&campaignState?.has(NexusCreatorSuccession.FIELD)==true){
                    NexusCreatorSuccession.attest(campaignState,report,result,state.getJSONObject("competenceAuthorities"))
                        ?.let{body.put(NexusCreatorSuccession.FIELD,it)}
                }
                NexusPairedDecision.seal(body)
                state.put("campaignReplay",JSONObject().put("token",campaign).put("body",body))
            }
            signal.throwIfCanceled()
            write(File(dir,"identity.json"),state)
        }
        result.getString("summary")
    }
    fun hasMonitor(c:Context,profile:String)=locked(c,profile){dir->
        val s=state(dir,profile)
        s.has("activation")&&(s.has("monitorSuite")||s.getJSONObject("activation").has("reportDigest"))
    }
    fun probeReview(c:Context,profile:String):JSONObject?=locked(c,profile){dir->state(dir,profile).optJSONObject("probeReview")}
    fun updateImageReview(c:Context,profile:String,baseline:String,change:(JSONObject)->Unit)=locked(c,profile){dir->
        require(profile=="E01"||profile=="E02")
        val identity=state(dir,profile)
        val list=identity.getJSONArray("revisions")
        require(list.length()>0&&list.getString(list.length()-1)==baseline){"Operational revision changed"}
        require(identity.optJSONObject("learning")?.optString("state")!="running"&&
            (identity.optJSONArray("candidates")?.length()?:0)==0){"Reserve cases before learning a candidate"}
        val review=identity.optJSONObject("imageReview")?.takeIf{it.optString("baseline")==baseline}
            ?:JSONObject().put("schema","nexus.image-comparison/1").put("baseline",baseline).put("cases",JSONArray())
        change(review)
        identity.put("imageReview",review)
        write(File(dir,"identity.json"),identity)
        review
    }
    fun imageReview(c:Context,profile:String):JSONObject?=locked(c,profile){dir->state(dir,profile).optJSONObject("imageReview")}
    fun evidence(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject=locked(c,pin.profile){dir->
        require(revision(dir,pin.sha,pin.profile).binding==pin)
        read(File(dir,pin.sha+".json"))
    }
    fun comparison(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject?=locked(c,pin.profile){dir->
        require(p.sha.matches(pin.sha))
        val f=File(dir,pin.sha+".comparison.json")
        if(f.exists()||File(f.path+".bak").exists())read(f) else null
    }
    private fun outcome(dir:File,sha:String):JSONObject?{
        val f=File(dir,sha+".outcome.json")
        return if(f.exists()||File(f.path+".bak").exists())read(f)else null
    }
    internal fun retainedCreatorOutcome(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject?=locked(c,"E09"){dir->
        require(pin.profile=="E09"&&pin.kind=="integrated"&&revision(dir,pin.sha,"E09").binding==pin)
        outcome(dir,pin.sha)
    }
    fun attachOutcome(c:Context,pin:NexusPrivateReviewSource.Binding,envelope:JSONObject,diagnosis:JSONObject,
                      certificate:JSONObject?,qualification:JSONObject?,signal:CancellationSignal)=locked(c,pin.profile){dir->
        val s=state(dir,pin.profile)
        val trial=revision(dir,pin.sha,pin.profile)
        val active=s.getJSONArray("revisions")
        val baseline=active.getString(active.length()-1)
        require(trial.binding==pin&&trial.candidate&&read(File(dir,pin.sha+".json")).getString("baselineSha256")==baseline)
        require(diagnosis.getString("baselineSha256")==baseline&&diagnosis.getString("candidateSha256")==pin.sha)
        require((certificate==null)==(qualification==null))
        // Revocation can race a lengthy native verification. Check both
        // statement keys against the current enrollment under the write lock.
        NexusJointActivation.requireAuthority(envelope,s.optJSONObject("competenceAuthorities"))
        if(certificate!=null)NexusJointActivation.requireAuthority(certificate,s.optJSONObject("competenceAuthorities"))
        val next=JSONObject().put("diagnosis",JSONObject().put("envelope",envelope).put("verification",diagnosis))
        if(qualification!=null){
            require(qualification.getString("reviewDigest")==diagnosis.getString("reviewDigest"))
            next.put("qualification",JSONObject().put("certificate",certificate).put("verification",qualification))
        }
        signal.throwIfCanceled()
        val existing=outcome(dir,pin.sha)
        if(existing!=null){
            require(NexusReviewStatements.same(existing,next)){"A different verified outcome is already retained for this trial"}
            return@locked
        }
        if(diagnosis.optString("activation")=="scoped_components"||
            envelope.getJSONObject("body").getJSONObject("contract").optString("activation")=="scoped_components"){
            require(listOf(".competence.json",".diagnosis.json").none{suffix->
                val old=File(dir,pin.sha+suffix)
                old.exists()||File(old.path+".bak").exists()
            }){"Keep the earlier independent review for this candidate"}
        }
        write(File(dir,pin.sha+".outcome.json"),next)
        require(NexusReviewStatements.same(next,checkNotNull(outcome(dir,pin.sha))))
    }
    private fun diagnosisRecord(dir:File,sha:String):JSONObject?{
        outcome(dir,sha)?.let{return it.getJSONObject("diagnosis")}
        val f=File(dir,sha+".diagnosis.json")
        return if(f.exists()||File(f.path+".bak").exists())read(f)else null
    }
    private fun qualificationRecord(dir:File,sha:String):JSONObject?{
        require(p.sha.matches(sha))
        outcome(dir,sha)?.let{return it.optJSONObject("qualification")}
        val f=File(dir,sha+".competence.json")
        return if(f.exists()||File(f.path+".bak").exists())read(f)else null
    }
    fun qualification(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject?=locked(c,pin.profile){dir->
        require(revision(dir,pin.sha,pin.profile).binding==pin)
        qualificationRecord(dir,pin.sha)
    }
    fun diagnosis(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject?=locked(c,pin.profile){dir->
        require(revision(dir,pin.sha,pin.profile).binding==pin)
        diagnosisRecord(dir,pin.sha)
    }
    /** Bounded historical receipt inventory. The original signed outcome
     * was verified during attachment. This read does not re-open old giant
     * model packages or authorize any new acquisition/promotion; a live
     * intervention must independently replay the exact retained diagnosis. */
    data class DiagnosisPage(val nextRetired:Int,val observations:List<JSONObject>,val live:List<NexusPrivateReviewSource.Binding>)
    internal fun diagnosisPage(c:Context,profile:String,afterRetired:Int,limit:Int):DiagnosisPage=locked(c,profile){dir->
        require(afterRetired>=0&&limit in 1..32)
        val s=state(dir,profile);val held=s.optJSONArray("retainedTrials")?:JSONArray()
        val pending=s.optJSONArray("candidates")?:JSONArray()
        val start=afterRetired.coerceAtMost(held.length())
        val end=(start.toLong()+limit).coerceAtMost(held.length().toLong()).toInt()
        val active=(0 until pending.length()).map(pending::getString)
        val ids=((start until end).map(held::getString)+active).distinct()
        val observations=mutableListOf<JSONObject>();val live=mutableListOf<NexusPrivateReviewSource.Binding>()
        for(sha in ids){
            if(!p.sha.matches(sha))continue
            // A corrupted historical receipt is not a diagnosis and cannot
            // block later independently retained evidence in this page.
            try{
                val record=diagnosisRecord(dir,sha)?:continue
                val checked=record.getJSONObject("verification")
                require(checked.getString("schema")=="asterion.verified-learning-diagnosis/1"&&
                    checked.getString("candidateSha256")==sha&&checked.getString("profile")==profile)
                if(runCatching{NexusJointActivation.requireAuthority(record.getJSONObject("envelope"),s.optJSONObject("competenceAuthorities"))}.isFailure)continue
                require(p.sha.matches(checked.getString("diagnosisDigest"))&&p.sha.matches(checked.getString("reviewDigest")))
                observations+=checked
                if(sha in active)live+=revision(dir,sha,profile,s).binding
            }catch(_:Exception){observations+=JSONObject().put("schema","nexus.unreadable-diagnosis-receipt/1")
                .put("profile",profile).put("candidateSha256",sha)}
        }
        DiagnosisPage(end,observations,live)
    }
    /** Reopen one known historical receipt under the current retained roster
     * and evaluator enrollment. Never return a live binding from this route. */
    internal fun retryRetiredDiagnosis(c:Context,profile:String,sha:String):NexusRetiredDiagnosisRetry.Result=locked(c,profile){dir->
        require(p.sha.matches(sha))
        val s=state(dir,profile)
        fun has(key:String)=s.optJSONArray(key)?.let{rows->(0 until rows.length()).any{rows.getString(it)==sha}}==true
        NexusRetiredDiagnosisRetry.inspect(profile,sha,has("retainedTrials"),has("candidates"),
            {diagnosisRecord(dir,sha)},NexusReviewStatements::same){envelope->NexusJointActivation.requireAuthority(envelope,s.optJSONObject("competenceAuthorities"))}
    }
    fun attachDiagnosis(c:Context,pin:NexusPrivateReviewSource.Binding,envelope:JSONObject,verified:JSONObject,
                        signal:CancellationSignal)=locked(c,pin.profile){dir->
        val trial=revision(dir,pin.sha,pin.profile);val row=read(File(dir,pin.sha+".json"))
        require(trial.binding==pin&&trial.candidate&&row.getString("baselineSha256")==verified.getString("baselineSha256")&&
            verified.getString("candidateSha256")==pin.sha)
        val s=state(dir,pin.profile);val active=s.getJSONArray("revisions")
        require(active.length()>0&&active.getString(active.length()-1)==verified.getString("baselineSha256")){
            "The diagnosed predecessor is no longer operational"
        }
        signal.throwIfCanceled()
        require(outcome(dir,pin.sha)==null){"This trial has a paired outcome. Replace it with a complete evaluator outcome."}
        NexusJointActivation.requireAuthority(envelope,s.optJSONObject("competenceAuthorities"))
        write(File(dir,pin.sha+".diagnosis.json"),JSONObject().put("envelope",envelope).put("verification",verified))
    }
    /** A single identity write archives the failed trial and selects only a
     * concrete next experiment. Learning still requires its own new approval. */
    fun selectDiagnosedIntervention(c:Context,pin:NexusPrivateReviewSource.Binding,verified:JSONObject,action:JSONObject,
                                   expansion:JSONObject?,signal:CancellationSignal)=locked(c,pin.profile){dir->
        val s=state(dir,pin.profile);val list=s.getJSONArray("revisions");val baseline=list.getString(list.length()-1)
        require(p.same(verified,checkNotNull(diagnosisRecord(dir,pin.sha)).getJSONObject("verification")))
        require(verified.getString("baselineSha256")==baseline&&verified.getString("candidateSha256")==pin.sha&&
            action.getString("baselineSha256")==baseline&&action.getString("baseline")==verified.getString("baseline")&&
            NexusLearningDiagnosis.actions(verified).any{p.same(it,action)}&&NexusLearningDiagnosis.executable(pin.profile,action))
        require(action.getBoolean("candidateOnly")&&action.getBoolean("requiresFreshEvidence")&&
            action.getBoolean("qualificationRequired")&&!action.getBoolean("causalClaim"))
        val candidates=s.getJSONArray("candidates")
        require(candidates.length()==1&&candidates.getString(0)==pin.sha&&s.optJSONObject("learning")?.optString("state")!="running")
        val old=revision(dir,baseline,pin.profile)
        require(old.binding.revision==verified.getString("baseline"))
        inspect(c,File(dir,"$baseline.asterion"),old,signal)
        val journal=read(File(dir,"$baseline.json")).getJSONObject("journal")
        val selected=JSONObject().put("schema","nexus.independent-intervention-selection/1")
            .put("baseline",baseline).put("trial",pin.sha).put("diagnosisDigest",verified.getString("diagnosisDigest"))
            .put("action",action.getString("id")).put("kind",action.getString("kind"))
            .put("qualificationRequired",true).put("requiresFreshEvidence",true).put("causalClaim",false)
        when(action.getString("kind")){
            "selective-refinement"->{
                require(expansion==null)
                val role=action.getJSONArray("components").getString(0)
                selected.put("component",role);s.put("refinementFocus",role);s.remove("architectureExpansion")
            }
            "component-expansion"->{
                val built=checkNotNull(expansion)
                require(built.has("baselineSha256")&&expansionMatches(built,baseline,journal.getString("requestSha256"))&&
                    built.getLong("parametersAdded")>0&&
                    p.same(built.getJSONObject("plan"),action.getJSONObject("architecturePlan")))
                selected.put("architecturePlanDigest",p.digest(built.getJSONObject("plan")))
                s.put("architectureExpansion",built);s.remove("refinementFocus")
            }
            else->error("This diagnosed strategy has no admitted automatic construction path")
        }
        signal.throwIfCanceled();s.put("retryBasis",selected)
        retire(dir,s,pin)
    }
    fun attachQualification(c:Context,pin:NexusPrivateReviewSource.Binding,certificate:JSONObject,verified:JSONObject,
                            signal:CancellationSignal)=locked(c,pin.profile){dir->
        val trial=revision(dir,pin.sha,pin.profile)
        require(trial.binding==pin&&trial.candidate)
        val row=read(File(dir,pin.sha+".json"))
        require(row.getString("baselineSha256")==verified.getString("baselineSha256")&&verified.getString("candidateSha256")==pin.sha)
        val s=state(dir,pin.profile);val active=s.getJSONArray("revisions")
        require(active.getString(active.length()-1)==verified.getString("baselineSha256")){"The qualified predecessor is no longer operational"}
        signal.throwIfCanceled()
        require(outcome(dir,pin.sha)==null){"This trial has a paired outcome. Replace it with a complete evaluator outcome."}
        NexusJointActivation.requireAuthority(certificate,s.optJSONObject("competenceAuthorities"))
        write(File(dir,pin.sha+".competence.json"),JSONObject().put("certificate",certificate).put("verification",verified))
        // The signed report and candidate identity remain unchanged. An
        // independent gain can be divided only by measurements of the exact
        // journal that produced this candidate, never by declared capacity.
        row.optJSONObject("journal")?.takeIf{it.optBoolean("complete")&&NexusControllerRefresh.marker(it)==null}?.let{journal->
            runCatching{NexusTrainingTelemetry.efficiency(c,pin.profile,journal.getString("job"),certificate,verified)
                ?.let{write(File(dir,pin.sha+".learning-efficiency.json"),it)}}
        }
    }
    /** One durable identity write commits the evaluation, the active revision
     * and its continued-learning source. A report alone never selects a file. */
    /** A composite candidate's portable numerical qualification is not a
     * replacement for the existing learning/comparison state. Only when
     * that actual state still permits the ordinary decision may evaluation
     * submit a beneficial verdict; otherwise retain the qualified trial. */
    internal fun compositeVoiceDecisionReady(c:Context,pin:NexusPrivateReviewSource.Binding,journal:JSONObject,suite:JSONObject):Boolean=
        locked(c,"E06"){dir->
            val identity=state(dir,"E06");val candidates=identity.getJSONArray("candidates");val revisions=identity.getJSONArray("revisions")
            val learning=identity.optJSONObject("learning");val acquisition=identity.optJSONObject("acquisition")
            val next=identity.optJSONObject("probeReview")
            candidates.length()==1&&candidates.getString(0)==pin.sha&&revisions.length()>0&&
                next!=null&&next.optBoolean("automatic")&&p.same(next,suite)&&next.optString("baseline")==revisions.getString(revisions.length()-1)&&
                learning!=null&&learning.optString("state")=="learned"&&learning.optString("job")==journal.getString("job")&&
                acquisition?.optString("checkpointSha256")==journal.getString("checkpointSha256")&&journal.optBoolean("complete")
        }

    fun decide(c:Context,pin:NexusPrivateReviewSource.Binding,report:JSONObject,signal:CancellationSignal)=locked(c,pin.profile){dir->
        val identity=state(dir,pin.profile)
        val candidates=identity.getJSONArray("candidates")
        val revisions=identity.getJSONArray("revisions")
        val index=(0 until candidates.length()).single{candidates.getString(it)==pin.sha}
        val trial=revision(dir,pin.sha,pin.profile)
        require(trial.binding==pin&&trial.candidate&&report.getString("candidate")==pin.sha)
        val row=read(File(dir,pin.sha+".json"))
        val baseline=row.getString("baselineSha256")
        require(report.getString("baseline")==baseline)
        val decision=report.getString("state")
        if(decision=="beneficial"){
            if(row.optJSONObject("journal")?.has("voiceAcousticSuccessor")==true){
                require(report.getBoolean("dualParentComparisonBeneficial"))
                NexusPortableLearning.requireQualifiedVoiceCandidate(c,trial,row.getJSONObject("journal"),report.getJSONObject("voicePortableRecovery"),signal)
            }
            val visual=pin.profile in setOf("E01","E02")
            val key=if(visual)"imageReview" else "probeReview"
            val next=identity.getJSONObject(key)
            val journal=row.getJSONObject("journal")
            val current=revision(dir,baseline,pin.profile)
            val learning=identity.getJSONObject("learning")
            require(revisions.getString(revisions.length()-1)==baseline&&report.getString("specification")==p.digest(next)&&
                next.getBoolean("automatic")&&next.getString("baseline")==baseline&&pin.namespace==current.binding.namespace&&
                journal.getString("checkpointSha256")==identity.getJSONObject("acquisition").getString("checkpointSha256")&&
                learning.getString("state")=="learned"&&learning.getString("job")==journal.getString("job")&&candidates.length()==1)
            require(NexusControllerRefresh.comparison(journal)==p.digest(next)&&journal.getBoolean("complete"))
            val predecessor=read(File(dir,"$baseline.json"))
            val prior=checkNotNull(learningEvidence(predecessor)){"The predecessor's acquired provenance is unavailable"}
            val priorReport=File(dir,baseline+".comparison.json")
            val installed=identity.optJSONObject("activation")?.takeIf{it.optString("candidate")==baseline}
            val previous=when{
                installed?.has("competenceProfile")==true->activation(dir,identity,baseline).getJSONObject("qualification").also{
                    require(it.getJSONObject("verification").getString("certificateDigest")==installed.getString("competenceProfile"))
                }
                priorReport.exists()||File(priorReport.path+".bak").exists()->read(priorReport).takeIf{
                    it.optString("state")=="beneficial"&&it.has("qualification")
                }?.let{NexusPairedDecision.verify(it);it.getJSONObject("qualification")}
                else->null
            }
            val competence=NexusCompetenceQualification.requireActivation(c,pin,report,predecessor,row,signal,previous?.getJSONObject("certificate"))
            identity.optJSONObject(routeField(pin.profile))?.let{route->
                val target=report.getJSONObject("qualification").getJSONObject("certificate").getJSONObject("body").getJSONObject("contract")
                require(NexusScopedCoexistence.measured(pin.profile,target)){
                    "This change affects the general producer or dependencies. Restore the independent operation before replacing them."
                }
                requirePreservedScope(c,dir,identity,pin.profile,route,signal)
            }
            val refresh=NexusControllerRefresh.matches(journal,baseline,current.binding.revision,prior,next)
            val refreshField=NexusControllerRefresh.marker(journal)
            require(refreshField==null||refresh&&report.optJSONObject(refreshField)?.let{p.same(it,journal.getJSONObject(refreshField))}==true)
            val transition=NexusVoiceTopologyTransition.matchesJournal(journal,current.binding,prior)
            if(transition)require(report.has("voiceTopologyTransition")&&p.same(report.getJSONObject("voiceTopologyTransition"),journal.getJSONObject("voiceTopologyTransition")))
            else if(!refresh)require(journal.getString("parentCheckpoint")==prior.getString("checkpointSha256"))
            val recovered=journal.optJSONObject("recoveryBase")
            if(recovered!=null&&!refresh){NexusLearningRecovery.requireBase(recovered)
                require(recovered.getString("sourceRevision")==current.binding.revision&&
                    recovered.getString("sourceNamespace")==current.binding.namespace)}
            else if(!transition&&!refresh)require(journal.has("optimizerRestart")==prior.optBoolean("weightsOnly"))
            NexusPairedDecision.verify(report)
            require(p.same(next,report.getJSONObject("frozenCases")))
            if(visual){
                require(report.getString("profile")==pin.profile&&report.getString("afterRevision")==pin.revision)
                val audit=NexusImageComparison.assess(next,NexusComparisonRecord.measurements(report))
                require(p.same(audit,report.getJSONObject("assessment"))&&audit.getString("regression").isEmpty()&&
                    !audit.getBoolean("uncertain")&&audit.getJSONObject("wins").length()>=2)
                require(report.getString("schema")=="nexus.image-fidelity-decision/1"&&
                    (row.getJSONObject("imageEvidence").getBoolean("knownHistory")||recovered!=null&&NexusCompetenceQualification.covers(report)))
            }else{
                require(report.getString("schema")=="nexus.production-comparison/2"&&report.getString("policy")==NexusPairedDecision.policy&&
                    report.getString("profile")==pin.profile&&report.getString("afterRevision")==pin.revision&&
                    report.getString("beforeRevision")==current.binding.revision&&journal.getBoolean("lineageComplete")&&
                    report.getString("checkpoint")==journal.getString("checkpointSha256")&&
                    report.getString("parentCheckpoint")==prior.getString("checkpointSha256"))
                if(pin.profile=="E06"&&!refresh){
                    val marker=journal.optJSONObject(NexusVoiceSupervisedCorrection.FIELD)
                    val observed=report.optJSONObject(NexusVoiceSupervisedCorrection.FIELD)
                    require(if(marker==null)observed==null else observed!=null&&p.same(marker,observed))
                }
                val audit=NexusPairedDecision.adjudicate(pin.profile,next,report)
                require(audit.getString("decision")=="beneficial"&&p.same(audit,report.getJSONObject("assessment")))
            }
            inspect(c,File(dir,"$baseline.asterion"),current,signal)
            inspect(c,File(dir,pin.sha+".asterion"),trial,signal)
            signal.throwIfCanceled()
            revisions.put(pin.sha)
            candidates.remove(index)
            val pins=NexusJointActivation.active(report,identity.optJSONObject("competenceAuthorities"))
            // Classify before the single atomic write. Deliberately never
            // persist a second pointer that can drift across rollbacks.
            NexusMeasuredProduction.restricted(pin.profile,report.getJSONObject("qualification")
                .getJSONObject("certificate").getJSONObject("body").getJSONObject("contract"))
            identity.put("learning",JSONObject.NULL).put("activation",activationLink(report,competence,pins))
            NexusJointActivation.preserveForNext(next,pins)
            // Preserve all prior probes as regression cases on the next round.
            identity.put("acquisition",journal)
            identity.remove("refinementFocus")
            identity.remove("architectureExpansion")
            identity.remove("monitorSuite")
            identity.remove("monitorResult")
            next.put("baseline",pin.sha).put("automatic",false)
            val cases=next.getJSONArray("cases")
            for(i in 0 until cases.length())if(cases.getJSONObject(i).getString("purpose")!="diagnostic")
                cases.getJSONObject(i).put("purpose","preserve")
            identity.remove("suggestedFocus")
            identity.remove("retryBasis")
            if(!visual)NexusProductionComparison.preserve(next)
            else NexusImageComparison.preserve(next)
            next.put("protectedCases",cases.length())
        }else{
            require(decision in setOf("incomplete","inconclusive","failed","regression"))
            if(identity.optJSONObject("learning")?.optString("state")=="learned"){
                identity.getJSONObject("learning").put("detail",report.optString("reason").take(400))
            }
        }
        if(report.has("intervention")||report.has("interventionUnavailable")){
            require(pin.profile in setOf("E01","E02")&&decision in setOf("regression","inconclusive"))
            val review=identity.getJSONObject("imageReview")
            require(report.getString("specification")==p.digest(review))
            identity.remove("suggestedFocus")
            report.optJSONObject("intervention")?.optString("selectiveRetry")?.takeIf{it.isNotBlank()}?.let{
                require(it in checkNotNull(NexusFullAcquisition.route(pin.profile)).roles)
                report.put("suggestedFocus",it)
                identity.put("suggestedFocus",it)
            }
        }else if(decision=="regression"){
            val role=when{
                pin.profile !in setOf("E01","E02")->report.getString("suggestedFocus").also{
                    require(it in (if(pin.profile=="E07")NexusGenesisWriting.focuses else checkNotNull(NexusFullAcquisition.route(pin.profile)).roles))
                }
                report.optString("reason").contains("Edges")->"codec"
                pin.profile=="E02"->"realistic-image-flow"
                else->"image-flow"
            }
            report.put("suggestedFocus",role)
            identity.put("suggestedFocus",role)
        }
        signal.throwIfCanceled()
        write(File(dir,pin.sha+".comparison.json"),report)
        write(File(dir,"identity.json"),identity,requireScopedContinuity=decision=="beneficial")
        if(decision=="beneficial")NexusLearningCloudArchive.schedule(c,pin.profile)
    }
    fun retryFocus(c:Context,pin:NexusPrivateReviewSource.Binding,report:JSONObject,signal:CancellationSignal)=
        learningLease(c,pin.profile){
            locked(c,pin.profile){dir->
                val visual=pin.profile in setOf("E01","E02")
                val s=state(dir,pin.profile)
                val list=s.getJSONArray("revisions")
                val baseline=list.getString(list.length()-1)
                require(report.getString("baseline")==baseline&&report.getString("candidate")==pin.sha&&
                    report.getString("state") in setOf("regression","inconclusive")&&
                    p.same(report,read(File(dir,pin.sha+".comparison.json"))))
                val review=s.getJSONObject(if(visual)"imageReview" else "probeReview")
                require(p.digest(review)==report.getString("specification")&&review.getBoolean("automatic"))
                val role=if(visual)report.getJSONObject("intervention").getString("selectiveRetry")else report.getString("retryComponent")
                val roles=if(pin.profile=="E07")NexusGenesisWriting.focuses else checkNotNull(NexusFullAcquisition.route(pin.profile)).roles
                require(role==report.getString("suggestedFocus")&&role in roles)
                require(s.getJSONArray("candidates").length()==1)
                val old=revision(dir,baseline,pin.profile)
                inspect(c,File(dir,"$baseline.asterion"),old,signal)
                require(read(File(dir,"$baseline.json")).has("journal"))
                signal.throwIfCanceled()
                s.put("refinementFocus",role).put("retryBasis",JSONObject().put("baseline",baseline)
                    .put("trial",pin.sha).put("report",NexusComparisonRecord.digest(report)).put("component",role))
                retire(dir,s,pin)
            }
        }

    // These are exact callable operations, not claims about a whole file.
    // The corresponding native evaluator executes the same operation as
    // the scoped workspace. Shared changes must use whole-revision review.
    fun scopedCapability(profile:String):String?=when(profile){
        "E01"->"illustration-fidelity"
        "E02"->"render-fidelity"
        "E03"->"geometry-proportions"
        "E04"->"screen-displacement"
        "E05"->"acoustic-reference"
        "E06"->"vocal-reference"
        "E07"->"semantic-entailment"
        "E08"->"foreground-localization"
        "E09"->"proposal-facts"
        else->null
    }
    private fun routeField(profile:String)=if(profile=="E07")"entailmentRoute" else "operationRoute"
    private fun previousField(profile:String)=if(profile=="E07")"previousEntailmentRoute" else "previousOperationRoute"
    /** Re-derive the unchanged, unrestricted predecessor by following
     * every measured edge. This is not a second permission or pointer. */
    private fun compatibleScope(dir:File,s:JSONObject,profile:String,route:JSONObject):Boolean{
        val split=routing(dir,s,profile)?:return false
        val limited=split.limited?:return false
        val general=split.general.binding
        if(!split.unchangedExternalOperators||limited.general!=general.sha||route.getString("baseline")!=general.sha)return false
        val owner=route.getString("candidate")
        require(p.sha.matches(owner))
        val held=s.getJSONArray("retainedTrials")
        if((0 until held.length()).none{held.getString(it)==owner})return false
        val result=checkNotNull(outcome(dir,owner)).getJSONObject("qualification")
        val proof=result.getJSONObject("certificate")
        NexusJointActivation.requireAuthority(proof,s.optJSONObject("competenceAuthorities"))
        return NexusScopedCoexistence.fixed(profile,checkNotNull(scopedCapability(profile)),general.sha,route,proof,
            result.getJSONObject("verification"))
    }

    /** Called with the same exclusive identity lease as the atomic swap.
     * Reopen the original qualification, never relabel it against the new
     * measured producer, and keep the old replay cursor in its own grant. */
    private fun requirePreservedScope(c:Context,dir:File,s:JSONObject,profile:String,route:JSONObject,signal:CancellationSignal){
        val current=checkNotNull(routing(dir,s,profile))
        val base=current.general.binding
        val owner=route.getString("candidate")
        val retained=s.getJSONArray("retainedTrials")
        require(p.sha.matches(owner)&&current.unchangedExternalOperators&&
            (0 until retained.length()).any{retained.getString(it)==owner}&&base.sha==route.getString("baseline"))
        val pin=revision(dir,owner,profile).binding
        val record=checkNotNull(outcome(dir,owner)).getJSONObject("qualification")
        val proof=record.getJSONObject("certificate")
        val prior=qualificationRecord(dir,base.sha)?.getJSONObject("certificate")
        NexusJointActivation.requireAuthority(proof,s.optJSONObject("competenceAuthorities"))
        val verified=NexusCompetenceQualification.verify(c,pin,proof,signal,prior)
        require(pin.namespace==base.namespace&&verified.getString("baseline")==base.revision&&
            p.same(verified,record.getJSONObject("verification"))&&
            NexusScopedCoexistence.fixed(profile,checkNotNull(scopedCapability(profile)),base.sha,route,proof,verified))
        if(current.limited!=null)inspect(c,File(dir,base.sha+".asterion"),current.general,signal)
        signal.throwIfCanceled()
    }
    fun scopedRoute(c:Context,profile:String,capability:String):JSONObject?=locked(c,profile){dir->
        require(scopedCapability(profile)==capability)
        val s=state(dir,profile)
        val route=s.optJSONObject(routeField(profile))?:return@locked null
        val list=s.getJSONArray("revisions")
        require((route.getString("baseline")==list.getString(list.length()-1)||compatibleScope(dir,s,profile,route))&&
            (profile=="E07"&&!route.has("capability")||route.getString("capability")==capability))
        val retired=s.getJSONArray("retainedTrials")
        require((0 until retired.length()).any{retired.getString(it)==route.getString("candidate")})
        route
    }
    // Called under the producer learning lease. retire commits the route,
    // preserved trial and unchanged whole producer in one identity write.
    fun installScoped(c:Context,pin:NexusPrivateReviewSource.Binding,capability:String,verified:JSONObject,
                      allocation:String,signal:CancellationSignal)=locked(c,pin.profile){dir->
        val profile=pin.profile
        val s=state(dir,profile)
        val list=s.getJSONArray("revisions")
        val baseline=list.getString(list.length()-1)
        val current=revision(dir,baseline,profile).binding
        require(checkNotNull(routing(dir,s,profile)).general.binding==current){
            "The reviewed fixed operation does not use this measured producer as its unrestricted baseline."
        }
        val trial=revision(dir,pin.sha,profile)
        val scope=verified.getJSONArray("scope")
        require(scopedCapability(profile)==capability&&scope.length()==1&&scope.getString(0)==capability&&
            pin.kind=="integrated"&&trial.binding==pin&&trial.candidate&&current.namespace==pin.namespace&&
            verified.getString("namespace")==pin.namespace&&verified.getString("profile")==profile&&
            verified.getString("candidateSha256")==pin.sha&&verified.getString("candidate")==pin.revision&&
            verified.getString("baselineSha256")==baseline&&verified.getString("baseline")==current.revision&&
            verified.getString("activation")=="scoped_components"&&
            verified.getJSONObject("dependenciesBefore").length()==0&&verified.getJSONObject("dependenciesAfter").length()==0&&
            read(File(dir,pin.sha+".json")).getString("baselineSha256")==baseline)
        val retained=checkNotNull(outcome(dir,pin.sha)).getJSONObject("qualification")
        val certificate=retained.getJSONObject("certificate")
        require(p.same(retained.getJSONObject("verification"),verified)&&
            certificate.getJSONObject("body").getString("allocation")==allocation)
        // Recheck the signing authority while the identity lease prevents
        // revocation or a concurrent producer change between proof and swap.
        val prior=qualificationRecord(dir,baseline)?.getJSONObject("certificate")
        require(p.same(NexusCompetenceQualification.verify(c,pin,certificate,signal,prior),verified))
        val route=JSONObject().put("candidate",pin.sha).put("baseline",baseline).put("allocation",allocation)
            .put("certificate",verified.getString("certificateDigest")).put("review",verified.getString("reviewDigest"))
        if(profile!="E07")route.put("capability",capability)
        val field=routeField(profile)
        val active=s.optJSONObject(field)
        if(active!=null){require(p.same(active,route)){"Restore the previous scoped operation first"};return@locked}
        require(s.getJSONArray("candidates").length()==1)
        signal.throwIfCanceled()
        s.put(field,route)
        retire(dir,s,pin)
        NexusLearningCloudArchive.schedule(c,profile)
    }
    fun stopScoped(c:Context,profile:String,capability:String,route:JSONObject,reason:String)=locked(c,profile){dir->
        val s=state(dir,profile)
        val field=routeField(profile)
        require(scopedCapability(profile)==capability&&p.same(s.getJSONObject(field),route))
        s.put(previousField(profile),s.getJSONObject(field).put("stop",reason.take(512)))
        s.remove(field)
        write(File(dir,"identity.json"),s)
    }

    // Existing Writing installs keep their exact on-disk pointer and replay ledger.
    fun entailmentRoute(c:Context)=scopedRoute(c,"E07","semantic-entailment")
    fun installEntailment(c:Context,pin:NexusPrivateReviewSource.Binding,verified:JSONObject,allocation:String,
                          signal:CancellationSignal)=installScoped(c,pin,"semantic-entailment",verified,allocation,signal)
    fun stopEntailment(c:Context,route:JSONObject,reason:String)=stopScoped(c,"E07","semantic-entailment",route,reason)

    fun retainWithoutActivation(c:Context,pin:NexusPrivateReviewSource.Binding)=locked(c,pin.profile){dir->
        retire(dir,state(dir,pin.profile),pin)
    }
    private fun retire(dir:File,identity:JSONObject,pin:NexusPrivateReviewSource.Binding){
        require(identity.optJSONObject("learning")?.optString("state")!="running")
        val candidates=identity.getJSONArray("candidates")
        val index=(0 until candidates.length()).single{candidates.getString(it)==pin.sha}
        require(revision(dir,pin.sha,pin.profile).binding==pin)
        candidates.remove(index)
        val previous=identity.optJSONArray("retainedTrials")?:JSONArray()
        identity.put("retainedTrials",previous.put(pin.sha))
        if(candidates.length()==0){
            val list=identity.getJSONArray("revisions")
            val current=read(File(dir,list.getString(list.length()-1)+".json"))
            identity.put("learning",JSONObject.NULL)
            identity.put("acquisition",current.optJSONObject("journal")?:JSONObject.NULL)
            identity.optJSONObject("probeReview")?.let{NexusProductionComparison.preserve(it)}
            identity.optJSONObject("imageReview")?.takeIf{it.optBoolean("automatic")}?.let{NexusImageComparison.preserve(it)}
        }
        write(File(dir,"identity.json"),identity)
    }
    private fun opening(admission: NexusNativeTaskOptions.Admission) = p.copy(admission.trust)
        .put("resources", p.copy(admission.resources)).put("maximumStoreBytes", admission.maximumStoreBytes)
        .put("maximumScratchStorageBytes", admission.maximumScratchStorageBytes)
        .put("maximumScratchWriteBytes", admission.maximumScratchWriteBytes)
        .apply{admission.accelerationQualifications?.let{put("accelerationQualifications",p.copy(it))}}

    /** Reconcile existing trusted editions without requiring a user to import
     * them a second time. No ordinary Library file is adopted automatically. */
    fun reconcile(c: Context, profile: String, signal: CancellationSignal, allowCampaignBudget:Boolean=true): Revision? {
        var pending:Exception?=null
        try{NexusIntegratedLearning.reconcile(c,profile,signal,allowCampaignBudget=allowCampaignBudget)}
        catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(failure:Exception){
            signal.throwIfCanceled()
            // A candidate may be too expensive to prepare right now while
            // the existing signed producer is still perfectly usable. Do
            // not rewrite the interrupted acquisition or adopt a new pack.
            when(NexusResidentBudget.journalRefusal(failure)){
                NexusResidentBudget.Refusal.CANCELLED->throw failure
                null->acquisition(c,profile)?.let{learning(c,profile,it.getString("job"),"learned",
                    NexusIntegratedLearning.preparationProblem(failure),it)}
                else->pending=failure
            }
        }
        catch(_:LinkageError){/* A current revision still must pass native admission below. */}
        currentGeneralEdition(c,profile,signal)?.let{return it}
        pending?.let{throw it}
        return recoverSignedEdition(c,profile,signal)
    }

    /** Explicitly reopen an already saved image edition, never prepare pending
     * learning or a candidate. Current routing wins; fallback uses the same
     * signed recovery admission as ordinary reconciliation. */
    internal fun reopenSavedImageEdition(c:Context,profile:String,signal:CancellationSignal):Revision? {
        require(profile=="E01" || profile=="E02")
        return reopenSavedGeneralEdition(c,profile,signal)
    }

    /** Ordinary Create may recover an already signed source previously
     * approved on this phone, not lower pending learning into a new edition. */
    /** Metadata-only current general edition for Core's background engine.
     * It never installs a candidate or promotes a measured-only trial. */
    internal fun coreRecognitionPin(c:Context):NexusPrivateReviewSource.Binding?=locked(c,"E08"){dir->
        val current=routing(dir,state(dir,"E08"),"E08")?.general?.takeUnless{it.candidate}?.binding
        if(current!=null)return@locked current
        indexedGeneralSourcePin(c,"E08")
    }

    /** Multiple locators for the same exact signed bytes are one candidate.
     * Different authorized revisions remain a real selection ambiguity. */
    private fun indexedGeneralSourcePin(c:Context,profile:String):NexusPrivateReviewSource.Binding? {
        val available=NexusExecutablePack.installed(c).flatMap{edition->edition.files.filter{it.profile==profile}.map{entry->
            NexusPrivateReviewSource.Binding("integrated",entry.sha256,entry.namespace,profile,entry.revision,entry.sha256,entry.bytes)
        }}+NexusFirstFiles.entries(c).filter{!it.optBoolean("incomplete")&&it.optString("profile")==profile}.map{row->
            val source=NexusFirstFiles.binding(row)
            NexusPrivateReviewSource.Binding("integrated",source.sha,source.namespace,profile,source.revision,source.sha,source.bytes)
        }
        return available.distinct().singleOrNull()
    }

    internal fun reopenSavedGeneralEdition(c:Context,profile:String,signal:CancellationSignal):Revision? {
        require(profile in profiles)
        signal.throwIfCanceled()
        return currentGeneralEdition(c,profile,signal) ?: recoverSignedEdition(c,profile,signal)
    }

    /** Metadata only. Running the tool reopens and verifies the exact source
     * and current general route; the hint cannot supply authority. */
    internal fun hasIndexedGeneralSource(c:Context,profile:String):Boolean {
        require(profile in profiles)
        return NexusExecutablePack.installed(c).any{pack->pack.files.any{it.profile==profile}}||
            NexusFirstFiles.entries(c).any{row->!row.optBoolean("incomplete")&&row.optString("profile")==profile}
    }

    private fun currentGeneralEdition(c:Context,profile:String,signal:CancellationSignal):Revision? {
        val head=try{current(c,profile,signal)}
        catch(_:NoIntactEdition){null /* Recover through existing authenticated originals below. */}
        return head?.let { generalUse(c,it,signal) }
    }

    private fun initialSourceRecoveryAllowed(row:JSONObject)=NexusLocalLearningPolicy.retainedSourceRecoveryAllowed(
        row.getJSONArray("revisions").length()>0,(row.optJSONArray("candidates")?.length()?:0)>0,
        (row.optJSONArray("retainedTrials")?.length()?:0)>0,row.optJSONObject("acquisition")!=null,
        row.optJSONObject("learning")!=null,row.has("activation"))

    /** Unattended recovery is existing exact signed source admission, not
     * automatic candidate selection. Both the learning lease and commit-time
     * empty identity guard preserve concurrent learning and existing heads. */
    internal fun recoverInitialIndexedSource(c:Context,profile:String,signal:CancellationSignal):Revision? =
        learningLease(c,profile){
            if(!locked(c,profile){initialSourceRecoveryAllowed(state(it,profile))})return@learningLease null
            recoverSignedEdition(c,profile,signal,requireEmptyInitialIdentity=true)
        }

    private fun recoverSignedEdition(c:Context,profile:String,signal:CancellationSignal,requireEmptyInitialIdentity:Boolean=false):Revision? {
        // Ordinary E08 is one identity. With no selected route, several
        // unrelated authorized retained packages are not an implicit choice.
        // A unique indexed exact candidate can be reopened automatically.
        val exact=when{
            requireEmptyInitialIdentity->indexedGeneralSourcePin(c,profile)?:return null
            profile=="E08"->coreRecognitionPin(c)?:return null
            else->null
        }
        fun matches(pin:NexusPrivateReviewSource.Binding)=exact==null||
            (pin.profile==exact.profile&&pin.namespace==exact.namespace&&pin.revision==exact.revision&&pin.sha==exact.sha&&pin.bytes==exact.bytes)
        for (edition in NexusExecutablePack.installed(c)) {
            signal.throwIfCanceled()
            val entry = edition.files.singleOrNull { it.profile == profile } ?: continue
            val pin = NexusPrivateReviewSource.Binding("pack", edition.id, entry.namespace, profile,
                entry.revision, entry.sha256, entry.bytes)
            if(!matches(pin))continue
            try { return generalUse(c,install(c,profile,NexusPrivateReviewSource.file(c,pin),NexusExecutablePack.admission(c,pin),signal,requireEmptyInitialIdentity=requireEmptyInitialIdentity),signal) }
            catch (failure: Exception) {
                signal.throwIfCanceled()
                NexusResidentBudget.preserveJournal(failure)
            }
        }
        for (row in NexusFirstFiles.entries(c)) {
            signal.throwIfCanceled()
            if (row.optBoolean("incomplete") || row.optString("profile") != profile) continue
            val pin = NexusFirstFiles.binding(row)
            if(!matches(pin))continue
            val grant = row.optJSONObject("opening") ?: p.copy(row.getJSONObject("trust"))
                .put("resources", NexusNativeTaskOptions.defaultResources())
                .put("maximumStoreBytes", maxOf(pin.bytes, 256L shl 20))
            try { return generalUse(c,install(c,profile,NexusPrivateReviewSource.file(c,pin),NexusNativeTaskOptions.parse(grant.toString()),signal,requireEmptyInitialIdentity=requireEmptyInitialIdentity),signal) }
            catch (failure: Exception) {
                signal.throwIfCanceled()
                NexusResidentBudget.preserveJournal(failure)
            }
        }
        return null
    }
    fun learning(c: Context, profile: String, job: String, phase: String, detail: String, checkpoint: JSONObject? = null) {
        require(p.uuid.matches(job) && phase in setOf("running", "paused", "interrupted", "failed", "learned"))
        locked(c, profile) { directory ->
            val identity = state(directory, profile)
            // A private dual-parent Voice is deliberately not activatable
            // until its compositional recovery and independent evaluation
            // are established. Do not let that intermediate experimental
            // candidate indefinitely block a new authorized full lesson.
            if(profile=="E06"&&phase=="running"){
                val waiting=identity.optJSONArray("candidates")?:JSONArray()
                val composite=(0 until waiting.length()).map{waiting.getString(it)}.filter{sha->
                    read(File(directory,"$sha.json")).optJSONObject("journal")?.has("voiceAcousticSuccessor")==true
                }
                for(sha in composite)retire(directory,identity,revision(directory,sha,profile).binding)
            }
            val prior = identity.optJSONObject("learning")
            if(phase=="running")require((identity.optJSONArray("candidates")?.length()?:0)==0&&prior?.optString("state")!="learned"){
                "Finish preparing and reviewing the retained candidate before starting another refinement."
            }
            require(prior == null || prior.optString("state") != "running" || prior.optString("job") == job)
            val run = JSONObject().put("job", job).put("state", phase).put("detail", detail)
            if (checkpoint != null) run.put("checkpoint", p.copy(checkpoint))
            else prior?.takeIf { it.optString("job") == job }?.optJSONObject("checkpoint")?.let { run.put("checkpoint", it) }
            identity.put("learning", run)
            if (phase=="learned" && checkpoint!=null) {
                require(checkpoint.getBoolean("complete") && checkpoint.getString("job")==job &&
                    checkpoint.getString("profile")==profile)
                identity.put("acquisition",p.copy(checkpoint))
            }
            write(File(directory, "identity.json"), identity)
        }
        if(phase=="learned"&&checkpoint!=null)NexusPhoneBudget.changed(profile)
    }
    fun recover(c: Context) {
        initialize(c)
        for (profile in profiles) tryExistingLearningLease(c,profile) {
            // Foreground and charging runs can hold this lease while boot
            // checks execute. An active owner must keep its running marker.
            locked(c, profile) { directory ->
                val identity = state(directory, profile)
                identity.optJSONObject("learning")?.takeIf { it.optString("state") == "running" }?.let {
                    it.put("state", "interrupted").put("detail", "Learning interrupted. Resume the approved originals from the last checkpoint.")
                    write(File(directory, "identity.json"), identity)
                }
            }
        }
    }
}
