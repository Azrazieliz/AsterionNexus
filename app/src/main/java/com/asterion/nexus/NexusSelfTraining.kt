package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.work.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Train from independently tested local exercises and actual generated
 * outputs. Work is private, signed, resumable, and its test populations
 * never become an optimizer's teaching bank. No network requirement. */
internal object NexusSelfTraining {
    private val p=NexusCorpusProtocol
    private val profiles=setOf("E01","E02","E03","E04","E05","E06","E07","E09")
    private val active=setOf("queued","preparing","learning","testing")
    private val deficitProfiles=setOf("E03","E04","E06")
    private val futureProfiles=deficitProfiles+setOf("E01","E02","E05","E07")
    private fun automatic(row:JSONObject)=!row.optBoolean("ownerForegroundResume")&&(row.has("creatorAutoEvidenceSha")||row.has("failureStudy")||row.optBoolean("scheduledByOwner")||row.optBoolean("initialPreparation"))
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-self-training").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
    private fun file(c:Context,profile:String)=AtomicFile(File(root(c),"$profile.signed").also{require(profile in profiles&&it.canonicalFile==it)})
    private fun accepted(c:Context,profile:String)=AtomicFile(File(root(c),"$profile-accepted.signed"))
    internal fun geometryIncumbent(c:Context)=NexusPhoneReview.loadLocal(accepted(c,"E03"))
    internal fun animationIncumbent(c:Context)=NexusPhoneReview.loadLocal(accepted(c,"E04"))
    private fun directory(c:Context,id:String)=File(root(c),id).also{require(p.uuid.matches(id)&&it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
    fun status(c:Context,profile:String)=NexusPhoneReview.loadLocal(file(c,profile))
    private fun studySummary(row:JSONObject):JSONObject?{
        val basis=row.optJSONObject("failureStudy")?:return null
        return JSONObject().put("profile",row.getString("profile")).put("root",basis.getString("root"))
            .put("basis",basis.getString("basis")).put("receipt",basis.getString("receipt"))
            .put("currentLab",row.getString("id")).put("phase",row.getString("phase"))
            .put("localMeasured",measuredLocalStudy(row)?:row.optJSONObject("localStudyMeasured")?:JSONObject.NULL)
            .put("ownerAccepted",false).put("productionQualityVerified",false)
    }
    internal fun courseRoot(row:JSONObject):String=row.optString("courseRoot").ifBlank{
        row.optString("voiceCampaign").ifBlank{row.optString("creatorCampaign").ifBlank{row.getString("id")}}
    }
    private fun courseSummary(row:JSONObject)=JSONObject().put("id",row.getString("id"))
        .put("courseRoot",courseRoot(row)).put("profile",row.getString("profile")).put("requestedAt",row.getLong("requestedAt"))
        .put("phase",row.getString("phase")).put("retainedMeasured",measuredLocalStudy(row)?:row.optJSONObject("lastMeasuredCourse")?:JSONObject.NULL)
    internal fun courseStatus(c:Context,profile:String,root:String):JSONObject?{
        require(profile in profiles&&p.uuid.matches(root))
        val current=status(c,profile)?.takeIf{courseRoot(it)==root}?.let(::courseSummary)
        return current?:NexusPhoneReview.load(AtomicFile(File(directory(c,root),"course-result.signed")))?.takeIf{
            it.optString("profile")==profile&&courseRoot(it)==root}
    }
    private fun archiveCourse(c:Context,row:JSONObject){
        if(row.optString("phase") in setOf("complete","paused","blocked"))NexusPhoneReview.save(
            AtomicFile(File(directory(c,courseRoot(row)),"course-result.signed")),courseSummary(row))
    }
    private fun save(c:Context,profile:String,row:JSONObject){
        require(row.getString("profile")==profile)
        row.put("courseRoot",courseRoot(row))
        NexusPhoneReview.saveLocal(file(c,profile),row)
        // Store only a small terminal receipt per actual retained course;
        // every intermediate native checkpoint remains in its source journal.
        archiveCourse(c,row)
        // The small signed summary preserves the actual observed outcome
        // across successive native local rounds and later manual studies.
        studySummary(row)?.let{summary->NexusPhoneReview.save(
            AtomicFile(File(directory(c,summary.getString("root")),"deficit-result.signed")),summary)}
    }
    internal fun retainedDeficitStudy(c:Context,profile:String,root:String,basis:String):JSONObject?{
        require(profile in deficitProfiles&&p.uuid.matches(root)&&p.sha.matches(basis))
        val current=status(c,profile)?.let(::studySummary)?.takeIf{it.optString("root")==root&&it.optString("basis")==basis}
        return (current?:NexusPhoneReview.load(AtomicFile(File(directory(c,root),"deficit-result.signed"))))?.takeIf{
            it.optString("profile")==profile&&it.optString("root")==root&&it.optString("basis")==basis
        }
    }
    private fun name(id:String)="nexus-self-training-$id"
    private fun schedule(c:Context,row:JSONObject,replace:Boolean=false){
        val id=row.getString("id")
        val background=automatic(row)
        val builder=OneTimeWorkRequestBuilder<NexusSelfTrainingWorker>()
            .setInputData(workDataOf("profile" to row.getString("profile"),"lab" to id))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiresCharging(background).setRequiresDeviceIdle(background).build())
        if(!background)builder.setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS)
        val request=builder.build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(id),if(replace)ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,request).result.get(30,TimeUnit.SECONDS)
    }
    @Synchronized fun begin(c:Context,profile:String,future:Boolean=true,scheduled:Boolean=false,initialPreparation:Boolean=false):String{
        require(profile in profiles&&(!initialPreparation||scheduled))
        // Only deliberate owner-facing Train changes a standing choice;
        // ordinary internal scheduling uses the already retained authority.
        if(!scheduled)check(futurePrefs(c).edit().putBoolean(profile,future).commit())
        val prior=status(c,profile)
        if(prior!=null&&prior.optString("phase") in active){
            val foreground=!scheduled&&automatic(prior)
            if(foreground)prior.put("ownerForegroundResume",true)
            if(profile=="E09")prior.put("creatorFutureEnabled",future)
            if(profile in futureProfiles)prior.put("localFutureEnabled",future)
            save(c,profile,prior)
            // User Train can continue an exact idle-scheduled course now;
            // cancel only its own WorkManager activation, never its journal.
            // A child re-enrollment failure leaves its exact retained state
            // for the parent's next activation, not an unscheduled parent.
            try{if(foreground)promoteChildren(c,prior)}finally{schedule(c,prior,replace=foreground)}
            return prior.getString("id")
        }
        if(prior!=null&&prior.optString("phase") in setOf("paused","blocked")){
            // Re-entry after a temporary failure must not create another
            // population or discard a signed numerical cursor.
            if(scheduled)return prior.getString("id") // never revive an owner-paused course on a timer
            prior.put("phase","queued").put("message","Resuming the exact retained laboratory.").put("ownerForegroundResume",true)
            if(profile=="E09")prior.put("creatorFutureEnabled",future)
            if(profile in futureProfiles)prior.put("localFutureEnabled",future)
            save(c,profile,prior)
            // Explicit owner resume may retry one genuinely blocked child
            // on its exact source/checkpoint. Background polls never do.
            try{promoteChildren(c,prior,retryBlocked=true)}finally{schedule(c,prior,replace=true)}
            return prior.getString("id")
        }
        if(prior?.optString("phase")=="complete"&&(profile in setOf("E01","E02")&&prior.has("neutralVisualObservation")||
            profile=="E05"&&prior.has("neutralSoundCandidate"))){
            // This finite public source course cannot become a perpetual
            // replay merely because local Train was pressed again. Preserve
            // the measured observation and its exact acquired candidate.
            prior.put("localFutureEnabled",future)
            save(c,profile,prior)
            return prior.getString("id")
        }
        if(profile=="E09"&&prior?.optString("phase")=="complete")NexusCreatorAutoStudy.noteCompletion(c,prior)
        prior?.let{archiveCourse(c,it)}
        val id=UUID.randomUUID().toString();val at=System.currentTimeMillis()
        val row=JSONObject().put("schema","nexus.self-training/1").put("id",id).put("profile",profile)
            .put("phase","queued").put("message","Preparing independent local exercises and tested outputs").put("requestedAt",at)
        if(initialPreparation)row.put("initialPreparation",true)
            .put("message","Preparing independent local baseline exercises; measured competence is not assumed")
        else if(scheduled)row.put("scheduledByOwner",true)
        if(profile in futureProfiles)row.put("localFutureEnabled",future)
        if(profile in setOf("E03","E04"))row.put("approval",NexusArtworkTrainingSetup.geometryLabApproval(at,id,profile))
        if(profile=="E06")row.put("voiceCampaign",id)
        if(profile=="E09"){
            // New ordinary training goes straight to the complete owned
            // Creator. Historical signed component studies still finish
            // their retained cursors, but are not a mandatory warm-up
            // for new full campaigns or the larger detail topology.
            row.put("creatorCampaign",id).put("structureCompleted",true).put("creatorFutureEnabled",future)
        }
        NexusPhoneReview.loadLocal(accepted(c,profile))?.let{row.put("parent",it)}
        save(c,profile,row);schedule(c,row);return id
    }
    private fun futurePrefs(c:Context)=c.getSharedPreferences("nexus-local-training-schedules",Context.MODE_PRIVATE)
    fun future(c:Context,profile:String):Boolean{
        val key=if(profile=="E09")"creatorFutureEnabled" else "localFutureEnabled"
        return status(c,profile)?.optBoolean(key)?:futurePrefs(c).getBoolean(profile,false)
    }
    /** Turning on automatic mode records a standing local-study instruction,
     * but does not execute a manual course on the UI thread. The first
     * independent study waits for actual charging and device idle. */
    @Synchronized fun setFuture(c:Context,profile:String,on:Boolean){
        require(profile in profiles)
        check(futurePrefs(c).edit().putBoolean(profile,on).commit())
        val row=status(c,profile)
        if(row!=null)save(c,profile,row.put(if(profile=="E09")"creatorFutureEnabled" else "localFutureEnabled",on))
        if(on&&row==null){
            val work=OneTimeWorkRequestBuilder<NexusLocalScheduledTrainingWorker>()
                .setInputData(workDataOf("profile" to profile))
                .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true)
                    .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
            WorkManager.getInstance(c).enqueueUniqueWork("nexus-local-first-$profile",ExistingWorkPolicy.KEEP,work)
        }else if(!on)WorkManager.getInstance(c).cancelUniqueWork("nexus-local-first-$profile")
    }
    /** First-use neutral laboratory, not permission to read an owner's
     * media. This path does not reenroll any prior paused/failed course,
     * supersede an explicit automatic-off decision. The owner has specified
     * autonomous neutral learning by default; its completed initial course
     * can therefore be continued for independent verified deficiencies.
     * This is not a Library/reference-source grant. Actual study outputs
     * are still independently tested. */
    @Synchronized fun prepareInitial(c:Context,profile:String):Boolean{
        require(profile in profiles)
        val prefs=futurePrefs(c)
        if(!NexusLocalLearningPolicy.initialEligible(status(c,profile)!=null,prefs.contains(profile)))return false
        val before=NexusIntegratedExecutables.firstUse(c,profile)
        if(before.edition||before.trial||before.checkpoint||before.learning!=null)return false
        // The initial background initializer owns signed source reopening.
        // Never start a competing neutral course merely because its prior
        // verified package has not been installed into the local identity.
        if(NexusIntegratedExecutables.hasIndexedGeneralSource(c,profile))return false
        // A missing current direct E09 ABI is not a failed laboratory.
        // Leave initial enrollment pending until a compatible artifact is
        // present rather than stranding the default course in blocked state.
        if(profile=="E09"&&!NexusCreatorTraining.fullAvailable(profile))return false
        // An already authorized actual owner Library course must own first
        // enrollment before its delayed WorkManager job starts. Otherwise
        // a competing neutral job can acquire the same profile first.
        if(NexusSourceTrainingRecovery.sourceScheduled(c,profile))return false
        begin(c,profile,future=NexusLocalLearningPolicy.initialContinuation,scheduled=true,initialPreparation=true)
        return true
    }
    /** Add the missing private native production test to an exact completed
     * pre-test visual course. The caller has reopened the numerical proof
     * and live grants; CAS the signed course before changing its frontier.
     * This never starts another source population or re-enrolls a failure. */
    @Synchronized internal fun resumeInitialVisualProduction(c:Context,profile:String,expected:JSONObject,candidate:String,observation:String):Boolean{
        require(profile in setOf("E01","E02")&&p.sha.matches(candidate)&&p.sha.matches(observation))
        val row=status(c,profile)?:return false
        if(!p.same(row,expected)||!NexusFirstVisualProductionProof.legacyPending(row,profile,
                NexusInitialVisualCourse.sourceScheduled(c,profile),future(c,profile)))return false
        val proof=row.getJSONObject("neutralVisualObservation")
        require(proof.getString("candidate")==candidate&&p.digest(proof)==observation)
        row.put("neutralVisualProductionIntent",JSONObject().put("schema",NexusFirstVisualProductionProof.SCHEMA)
            .put("job",row.getString("nativeJob")).put("candidate",candidate).put("numericalObservation",observation))
        // Reopening an old completion is an automatic qualification, not an
        // instruction to consume phone resources immediately in foreground.
        row.remove("ownerForegroundResume")
        row.put("phase","testing").put("message","Retained independent reconstruction qualified; its first private native original remains to be tested.")
        save(c,profile,row)
        schedule(c,row)
        return true
    }
    @Synchronized internal fun recoverInitialVisualProductionSchedule(c:Context,profile:String,expected:JSONObject){
        val row=status(c,profile)?:return
        if(!p.same(row,expected)||!NexusFirstVisualProductionProof.retainedPending(row,profile,
                NexusInitialVisualCourse.sourceScheduled(c,profile),future(c,profile)))return
        // The signed intent was committed before enqueue. KEEP only the
        // same exact active work; blocked/paused/completed is never revived.
        schedule(c,row)
    }
    /** A genuinely expanded exact public corpus may continue a previously
     * enabled completed local course once. Its new signed approval owns the
     * new source scope; an old failed candidate is not a serving parent. */
    @Synchronized fun prepareExpandedSpatial(c:Context,profile:String):Boolean{
        require(profile in setOf("E03","E04"))
        val row=status(c,profile)?:return false
        val (key,digest)=if(profile=="E03")NexusNeutralGeometryDataset.APPROVAL to NexusNeutralGeometryDataset.SHA else NexusNeutralAnimationDataset.APPROVAL to NexusNeutralAnimationDataset.SHA
        if(row.optString("phase")!="complete"||!future(c,profile)||row.has("ownedObjective")||
            row.optJSONObject("approval")?.optJSONObject("body")?.optString(key)==digest||NexusSourceTrainingRecovery.sourceScheduled(c,profile))return false
        begin(c,profile,future=true,scheduled=true,initialPreparation=row.optBoolean("initialPreparation"))
        return true
    }
    @Synchronized fun startScheduled(c:Context,profile:String){
        if(future(c,profile)&&status(c,profile)==null&&!NexusSourceTrainingRecovery.sourceScheduled(c,profile))begin(c,profile,true,true)
    }
    /** The exact owner-confirmed semantic objective opens an ordinary
     * independent local study, not a new Library or external source grant.
     * The deterministic course can be rejoined after host process death.
     * A separate existing owner-paused or running course is never replaced. */
    @Synchronized fun beginRequested(c:Context,profile:String,root:String,objective:String,generation:Long):String?{
        require(profile in profiles&&p.uuid.matches(root)&&p.uuid.matches(objective)&&generation>0)
        if(!NexusPersistentIntent.learningEnrollmentAllowed(c,objective,generation,profile,root))return null
        val prior=status(c,profile)
        if(prior!=null&&courseRoot(prior)==root){
            val owner=prior.optJSONObject("ownedObjective")?:return null
            require(owner.getString("id")==objective&&owner.getLong("generation")==generation)
            if(prior.optString("phase") in active)schedule(c,prior)
            return root
        }
        if(prior!=null&&prior.optString("phase")!="complete")return null
        val at=System.currentTimeMillis()
        val row=JSONObject().put("schema","nexus.self-training/1").put("id",root).put("courseRoot",root).put("profile",profile)
            .put("phase","queued").put("message","Starting the exact requested independent local study")
            .put("requestedAt",at).put("ownedObjective",JSONObject().put("id",objective).put("generation",generation))
        if(profile in futureProfiles)row.put("localFutureEnabled",prior?.optBoolean("localFutureEnabled",true)==true)
        if(profile in setOf("E03","E04"))row.put("approval",NexusArtworkTrainingSetup.geometryLabApproval(at,root,profile))
        if(profile=="E06")row.put("voiceCampaign",root)
        if(profile=="E09")row.put("creatorCampaign",root).put("structureCompleted",true)
            .put("creatorFutureEnabled",prior?.optBoolean("creatorFutureEnabled")==true)
        NexusPhoneReview.loadLocal(accepted(c,profile))?.let{row.put("parent",it)}
        prior?.let{archiveCourse(c,it);NexusPhoneReview.saveLocal(AtomicFile(File(directory(c,it.getString("id")),"round-result.signed")),it)}
        if(!NexusPersistentIntent.learningEnrollmentAllowed(c,objective,generation,profile,root))return null
        save(c,profile,row);schedule(c,row);return root
    }
    /** Native child jobs may be created immediately before their parent
     * records the child ID. The signed course identity, not that callback,
     * owns each activation. This read never acquires the SelfTraining
     * monitor, so a child's worker may recheck while Pause holds it. */
    internal fun localChildAllowed(c:Context,profile:String,lab:String):Boolean{
        if(profile !in profiles||!p.uuid.matches(lab))return false
        val opening=workerOpening(c,profile,lab)?:return false
        return opening.owner?.permits(c)?:true
    }
    private fun preparationChildren(row:JSONObject)=listOf("preparation","neutralVisualPreparation","neutralSoundPreparation").mapNotNull{row.optString(it).takeIf(p.uuid::matches)}.toSet()
    private fun acquisitionChildren(c:Context,row:JSONObject):Set<String>{
        val profile=row.getString("profile");val lab=row.getString("id")
        return NexusNativeAcquisitionJobs.records(c).filter{it.optString("localLab")==lab&&it.optString("targetDerivative")==profile}.map{it.getString("id")}.toSet()+
            listOfNotNull(row.optString("nativeJob").takeIf{it.isNotBlank()})
    }
    private fun pauseChildren(c:Context,row:JSONObject){
        NexusNativePreparation.pauseLocalCourse(c,row.getString("profile"),row.getString("id"),preparationChildren(row))
        for(id in acquisitionChildren(c,row)){
            val job=NexusNativeAcquisitionJobs.read(c,id)?:continue
            if(job.optString("mode")!="cancel")NexusNativeAcquisitionJobs.pause(c,id)
            if(job.optString("state")=="boundary")when(row.getString("profile")){
                "E01","E02"->NexusArtworkPackedHeldoutTrial.pauseLocal(c,id,row.getString("id"))
                "E03"->NexusGeometryHeldoutTrial.pauseLocal(c,id,row.getString("id"))
            }
        }
    }
    private fun promoteChildren(c:Context,row:JSONObject,retryBlocked:Boolean=false){
        // The signed row already records foreground authority. Re-enroll
        // only its existing workers under a new activation generation and
        // the same retained source/checkpoint, never another study.
        NexusNativePreparation.promoteLocalCourse(c,row.getString("profile"),row.getString("id"),preparationChildren(row),retryBlocked)
        for(id in acquisitionChildren(c,row)){
            val job=NexusNativeAcquisitionJobs.read(c,id)?:continue
            if(job.optString("mode")!="cancel"&&job.optString("state") in setOf("queued","running","waiting")){
                NexusNativeAcquisitionJobs.pause(c,id)
                if(NexusNativeAcquisitionJobs.read(c,id)?.optString("state")=="paused")NexusNativeAcquisitionJobs.resume(c,id)
            }else if(retryBlocked&&job.optString("mode")!="cancel"&&job.optString("state") in setOf("paused","blocked"))NexusNativeAcquisitionJobs.resume(c,id)
            // Numerical boundary may have committed between our read and
            // pause. Recheck instead of resuming a terminal acquisition.
            if(NexusNativeAcquisitionJobs.read(c,id)?.optString("state")=="boundary")when(row.getString("profile")){
                "E01","E02"->NexusArtworkPackedHeldoutTrial.enqueue(c,id,retryBlocked=retryBlocked,foreground=true)
                "E03"->NexusGeometryHeldoutTrial.enqueue(c,id,retryBlocked=retryBlocked,foreground=true)
            }
        }
    }
    /** Scoped controls do not manufacture a standing future Train consent.
     * The signed current numerical checkpoint and future preference survive. */
    @Synchronized fun pauseCourse(c:Context,profile:String,root:String):Boolean{
        val row=status(c,profile)?.takeIf{courseRoot(it)==root}?:return false
        if(row.optString("phase") !in active&&row.optString("phase")!="blocked")return true
        row.put("phase","paused").put("message","Exact retained course paused")
        save(c,profile,row);WorkManager.getInstance(c).cancelUniqueWork(name(row.getString("id")))
        pauseChildren(c,row)
        return true
    }
    @Synchronized fun resumeCourse(c:Context,profile:String,root:String,manual:Boolean=false):Boolean{
        val row=status(c,profile)?.takeIf{courseRoot(it)==root}?:return false
        if(row.optString("phase")=="complete")return true
        if(manual&&row.optString("phase") in active&&automatic(row)){
            row.put("ownerForegroundResume",true);save(c,profile,row)
            try{promoteChildren(c,row)}finally{schedule(c,row,replace=true)};return true
        }
        if(row.optString("phase") in setOf("paused","blocked")){
            row.put("phase","queued").put("message","Resuming exact retained study")
            if(manual)row.put("ownerForegroundResume",true)
            save(c,profile,row)
            if(manual){try{promoteChildren(c,row,retryBlocked=true)}finally{schedule(c,row,replace=true)};return true}
        }
        if(row.optString("phase") in active){schedule(c,row);return true}
        return false
    }
    @Synchronized fun pauseOwnedObjective(c:Context,profile:String,root:String,objective:String,generation:Long){
        val row=status(c,profile)?.takeIf{courseRoot(it)==root}?:return
        val owner=row.optJSONObject("ownedObjective")?:error("Local course no longer belongs to this objective")
        require(owner.getString("id")==objective&&owner.getLong("generation")==generation)
        pauseCourse(c,profile,root)
    }
    data class ObjectiveFence(val objective:String,val generation:Long,val profile:String,val courseRoot:String){
        init{require(p.uuid.matches(objective)&&generation>0&&profile in profiles&&p.uuid.matches(courseRoot))}
        /** The already verified course opening is immutable. A poll reads
         * only the current durable objective, never the large signed course
         * or its potentially multi-megabyte learning observations. */
        fun permits(c:Context)=NexusPersistentIntent.learningMayExecute(c,objective,generation,profile,courseRoot)
    }
    data class WorkerOpening(val automatic:Boolean,val owner:ObjectiveFence?)
    private fun objectiveFence(row:JSONObject):ObjectiveFence?{
        val owner=row.optJSONObject("ownedObjective")?:return null
        return ObjectiveFence(owner.getString("id"),owner.getLong("generation"),row.getString("profile"),courseRoot(row))
    }
    fun objectiveAllowsWork(c:Context,row:JSONObject)=objectiveFence(row)?.permits(c)?:true
    fun workerOpening(c:Context,profile:String,id:String):WorkerOpening?{
        val row=status(c,profile)?.takeIf{it.getString("id")==id&&it.getString("profile")==profile&&it.getString("phase") in active}?:return null
        return WorkerOpening(automatic(row),objectiveFence(row))
    }
    /** A genuine observed output defect can request another independent
     * local lab only inside an existing retained Train authority. Failed
     * production evidence is a reason to investigate, not teaching truth.
     * The laboratory's existing separate development/sealed tests still
     * decide whether to retain a numerical parent. */
    @Synchronized fun beginFromDeficit(c:Context,profile:String,basis:String,receipt:String):String?{
        require(profile in deficitProfiles&&p.sha.matches(basis)&&p.sha.matches(receipt))
        if(!NexusInitiativePower.intensiveReady(c))return null
        val prior=status(c,profile)?:return null
        val study=prior.optJSONObject("failureStudy")
        if(study?.optString("basis")==basis){
            if(prior.optString("phase") in active)schedule(c,prior)
            return study.getString("root")
        }
        // Do not infer a new owner authorization or revive an explicit
        // hold. A prior completed signed local Train can be reused unless
        // the owner disabled future continuation in its actual journal.
        if(prior.optString("phase")!="complete"||!prior.optBoolean("localFutureEnabled",true))return null
        val at=prior.getLong("requestedAt")
        val id=UUID.nameUUIDFromBytes(p.utf8("local-deficit-study:"+profile+":"+basis)).toString()
        val row=JSONObject().put("schema","nexus.self-training/1").put("id",id).put("profile",profile)
            .put("phase","queued").put("message","Investigating a genuine output deficiency with independently tested local exercises")
            .put("requestedAt",at).put("previousLab",prior.getString("id")).put("localFutureEnabled",true)
            .put("failureStudy",JSONObject().put("basis",basis).put("receipt",receipt).put("root",id)
                .put("ownerConfirmedNewStudy",false).put("teachingFromFailure",false))
        if(profile in setOf("E03","E04"))row.put("approval",NexusArtworkTrainingSetup.geometryLabApproval(at,id,profile,basis))
        if(profile=="E06")row.put("voiceCampaign",id)
        NexusPhoneReview.loadLocal(accepted(c,profile))?.let{row.put("parent",it)}
        archiveCourse(c,prior)
        NexusPhoneReview.saveLocal(AtomicFile(File(directory(c,prior.getString("id")),"round-result.signed")),prior)
        save(c,profile,row)
        // The signed new row is already committed. Recovery can reenroll
        // this exact root after a crash between save and WorkManager.
        schedule(c,row)
        return id
    }
    internal fun localStudyAvailable(c:Context,profile:String):Boolean{
        if(profile !in deficitProfiles)return false
        val row=status(c,profile)?:return false
        return row.optString("phase")=="complete"&&row.optBoolean("localFutureEnabled",true)
    }
    private fun inheritLocalPolicy(previous:JSONObject,next:JSONObject){
        if(previous.optBoolean("initialPreparation"))next.put("initialPreparation",true)
        next.put("courseRoot",courseRoot(previous))
        previous.optJSONObject("ownedObjective")?.let{next.put("ownedObjective",it)}
        (measuredLocalStudy(previous)?:previous.optJSONObject("lastMeasuredCourse"))?.let{next.put("lastMeasuredCourse",it)}
        previous.opt("localFutureEnabled")?.let{next.put("localFutureEnabled",it)}
        previous.optJSONObject("failureStudy")?.let{study->
            next.put("failureStudy",study)
            previous.optJSONObject("localStudyMeasured")?.let{next.put("localStudyMeasured",it)}
            measuredLocalStudy(previous)?.let{next.put("localStudyMeasured",it)}
        }
    }
    internal fun measuredLocalStudy(row:JSONObject):JSONObject?{
        val gain=row.optBoolean("candidateRetainedAsNumericalParent")||row.optBoolean("componentImproved")||row.optBoolean("fullCreatorImproved")
        if(!gain)return null
        val comparison=row.optJSONObject("developmentComparison")?:row.optJSONObject("comparison")?:row.optJSONObject("fullCreatorComparison")?:return null
        return JSONObject().put("lab",row.getString("id")).put("comparison",p.digest(comparison))
            .put("localIndependentNumericalGain",true).put("professionalQualityVerified",false)
    }
    /** A previous explicit Creator Train enables future source-triggered
     * local studies. Legacy rows without the owner's ongoing learning
     * preference do not silently acquire it. */
    @Synchronized fun creatorFutureAllowed(c:Context):Boolean=status(c,"E09")?.optBoolean("creatorFutureEnabled")==true
    @Synchronized fun creatorAlreadyStudied(c:Context,sha:String):Boolean{
        val roots=NexusPhoneReview.loadLocal(accepted(c,"E09"))?.optJSONArray("fullPairLearned")
        // Actual library/Knowledge roots are deliberately stored in the
        // indexed accepted-coverage ledger, not the growing signed summary.
        return (roots!=null&&(0 until roots.length()).any{roots.optString(it)==sha})||
            NexusSelfTrainingCoverage(c,"E09").use{it.accepted(sha)}
    }
    @Synchronized fun recoverCreatorAutomatic(c:Context){
        status(c,"E09")?.takeIf{it.optBoolean("creatorFutureEnabled")&&it.optString("phase") in active&&it.has("creatorAutoEvidenceSha")}
            ?.let{schedule(c,it)}
    }
    /** A failed first study is neither a numerical parent nor an instruction
     * to wait forever for manual Train. Only an untouched serving identity
     * with no current/pending candidate may begin a new exact source course. */
    internal fun creatorFreshSourceStillUnacquired(c:Context):Boolean{
        if(NexusIntegratedExecutables.acquisition(c,"E09")!=null)return false
        val state=NexusIntegratedExecutables.firstUse(c,"E09")
        return !state.edition&&!state.trial&&!state.checkpoint&&!state.pending
    }
    internal fun creatorFreshSourceAllowed(c:Context):Boolean=creatorFreshSourceStillUnacquired(c)&&
        NexusIntegratedExecutables.firstUse(c,"E09").learning in setOf(null,"failed")
    @Synchronized fun startCreatorFromEvidence(c:Context,pin:NexusPrivateReviewSource.Binding,source:String=pin.sha,
                                                 taxonomyFamily:String?=null,taxonomyTerm:String?=null,signal:CancellationSignal=CancellationSignal()):Boolean{
        require(p.sha.matches(pin.sha)&&p.sha.matches(source)&&
            (pin.kind=="knowledge"&&pin.profile in setOf("K01","K02","K03","K04","K05","K06")&&source==pin.sha&&taxonomyFamily==null&&taxonomyTerm==null||
                pin.kind=="first"&&pin.profile=="K07"&&!taxonomyFamily.isNullOrBlank()&&!taxonomyTerm.isNullOrBlank()))
        val prior=status(c,"E09")?:return false
        if(!prior.optBoolean("creatorFutureEnabled")||prior.optString("phase")!="complete"||creatorAlreadyStudied(c,source))return false
        NexusCreatorAutoStudy.noteCompletion(c,prior)
        signal.throwIfCanceled()
        // A source-triggered semantic course must not train seven unrelated
        // marker/tone teachers. Bind it to the exact authenticated acquisition
        // parent whose constructor has an independent parameter incidence.
        val retained=NexusIntegratedExecutables.acquisition(c,"E09")
        fun deferred(reason:String,condition:String):Boolean{
            prior.put("creatorDeferredEvidence",JSONObject().put("sourceSha256",source).put("reason",reason)
                .put("condition",condition).put("parentRequest",retained?.optString("requestSha256").orEmpty()))
                .put("message","New verified Knowledge remains queued: "+reason)
            save(c,"E09",prior)
            return false
        }
        val fresh=retained==null&&creatorFreshSourceAllowed(c)
        if(retained==null&&!fresh)return deferred("the exact acquired or pending Creator must be recovered first.","parent-unavailable")
        if(NexusIntegratedExecutables.focus(c,"E09")!=null||NexusIntegratedExecutables.expansion(c,"E09")!=null)
            return deferred("the selected architecture work must finish first.","architecture-work")
        val parentRequest=retained?.getString("requestSha256")
        val parentJob=retained?.getString("job")
        val scope=NexusCreatorAutoStudy.experimentScope(parentRequest,fresh)?:return false
        val priorScope=NexusCreatorAutoStudy.experimentScope(prior.optJSONObject("creatorAutoCourseFocus")?.optString("parentRequest"),prior.optBoolean("creatorFreshSourceCourse"))
        if(prior.optString("creatorAutoEvidenceSha")==source&&priorScope==scope&&
            prior.has("fullCreatorComparison")&&!prior.optBoolean("fullCreatorImproved"))return false
        if(retained!=null){
            val authority=NexusCreatorTraining.creatorRequest(c,checkNotNull(parentJob),checkNotNull(parentRequest),signal)
            val roles=checkNotNull(NexusFullAcquisition.route("E09")).roles
            if(!NexusCreatorLearningPriority.independent(authority,roles,"native-construction"))
                return deferred("the retained Creator has no independent constructor parameters; ordinary Train can develop them.","constructor-incidence")
        }
        val id=UUID.randomUUID().toString()
        val row=JSONObject().put("schema","nexus.self-training/1").put("id",id).put("profile","E09")
            .put("requestedAt",prior.getLong("requestedAt")).put("creatorCampaign",id).put("structureCompleted",true)
            .put("phase","queued").put("message","Studying newly and independently verified Knowledge")
            .put("creatorFutureEnabled",true).put("creatorAutoEvidenceSha",source)
            .put("creatorAutoEvidenceNamespace",pin.namespace).put("creatorAutoEvidenceRevision",pin.revision)
        if(fresh)row.put("creatorFreshSourceCourse",true).put("initialPreparation",true)
        else row.put("creatorAutoCourseFocus",JSONObject().put("schema","nexus.creator-exact-source-course/1")
            .put("role","native-construction").put("sourceSha256",source).put("parentJob",checkNotNull(parentJob)).put("parentRequest",checkNotNull(parentRequest)))
        if(taxonomyFamily!=null)row.put("creatorAutoTaxonomyFamily",taxonomyFamily).put("creatorAutoTaxonomyTerm",taxonomyTerm)
        NexusPhoneReview.loadLocal(accepted(c,"E09"))?.let{row.put("parent",it)}
        archiveCourse(c,prior)
        NexusPhoneReview.saveLocal(AtomicFile(File(directory(c,prior.getString("id")),"round-result.signed")),prior)
        save(c,"E09",row)
        try{schedule(c,row)}catch(error:Exception){
            if(status(c,"E09")?.optString("id")==id)save(c,"E09",prior)
            throw error
        }
        return true
    }
    @Synchronized fun recover(c:Context){
        for(profile in profiles){
            val row=status(c,profile)
            if(row?.optString("phase") in active)row?.let{schedule(c,it)}
            else if(row==null&&future(c,profile)){
                // Recovery may follow a process death between committing
                // the owner's future toggle and WorkManager enrollment.
                val work=OneTimeWorkRequestBuilder<NexusLocalScheduledTrainingWorker>()
                    .setInputData(workDataOf("profile" to profile))
                    .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true)
                        .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
                WorkManager.getInstance(c).enqueueUniqueWork("nexus-local-first-$profile",ExistingWorkPolicy.KEEP,work)
            }
        }
    }
    @Synchronized fun pause(c:Context,profile:String){
        require(profile in profiles)
        // Persist an explicit pause even when no course has been enrolled.
        // Future first-use preparation must not mistake it for default autonomy.
        check(futurePrefs(c).edit().putBoolean(profile,false).commit())
        WorkManager.getInstance(c).cancelUniqueWork("nexus-local-first-$profile")
        val row=status(c,profile)?:return
        if(profile=="E09")row.put("creatorFutureEnabled",false)
        if(profile in futureProfiles)row.put("localFutureEnabled",false)
        if(row.optString("phase") !in active){
            if(row.optString("phase") in setOf("paused","blocked"))pauseChildren(c,row)
            if(profile in futureProfiles)save(c,profile,row)
            if(profile=="E09"){
                if(row.optString("phase")=="complete")row.put("message","Future Creator learning paused. The retained edition remains available.")
                save(c,profile,row)
            }
            return
        }
        row.put("phase","paused").put("message","Paused. Exact source population and checkpoints retained.")
        save(c,profile,row);WorkManager.getInstance(c).cancelUniqueWork(name(row.getString("id")))
        pauseChildren(c,row)
    }
    private fun current(c:Context,row:JSONObject,s:CancellationSignal):JSONObject{
        s.throwIfCanceled();val live=status(c,row.getString("profile"))
        require(live!=null&&live.getString("id")==row.getString("id")&&live.getString("phase") in active&&
            courseRoot(live)==courseRoot(row)&&objectiveFence(live)==objectiveFence(row)){"Laboratory paused or superseded."}
        if(!objectiveAllowsWork(c,live))throw OperationCanceledException()
        s.throwIfCanceled()
        return live
    }
    @Synchronized private fun publishAccepted(c:Context,row:JSONObject,s:CancellationSignal,value:JSONObject){
        // Reopen the real current signed course at the actual numerical
        // parent publication boundary. A direct local pause/correction wins
        // the same monitor; a changed owner objective fails the live fence.
        current(c,row,s)
        NexusPhoneReview.saveLocal(accepted(c,row.getString("profile")),value)
    }
    @Synchronized private fun record(c:Context,row:JSONObject,phase:String,message:String,s:CancellationSignal){
        val live=current(c,row,s)
        if(row.getString("profile")=="E09")live.opt("creatorFutureEnabled")?.let{row.put("creatorFutureEnabled",it)}
        if(row.getString("profile") in futureProfiles)live.opt("localFutureEnabled")?.let{row.put("localFutureEnabled",it)}
        row.put("phase",phase).put("message",message)
        save(c,row.getString("profile"),row)
        if(row.getString("profile")=="E09"&&phase=="complete")runCatching{NexusCreatorAutoStudy.noteCompletion(c,row)}
    }
    @Synchronized fun failure(c:Context,profile:String,id:String,message:String){
        val row=status(c,profile)?:return
        if(row.getString("id")!=id||row.getString("phase") !in active)return
        row.put("phase","blocked").put("message",message);save(c,profile,row)
    }
    @Synchronized fun retrying(c:Context,profile:String,id:String,message:String){
        val row=status(c,profile)?:return
        if(row.getString("id")!=id||row.getString("phase") !in active)return
        row.put("message",message+" Retained training will retry automatically.")
        save(c,profile,row)
    }
    internal fun temporaryFailure(e:Throwable)=NexusResidentBudget.retryablePressure(e)
    fun advance(c:Context,profile:String,id:String,s:CancellationSignal):Boolean{
        val row=status(c,profile)?:return false
        if(row.getString("id")!=id||row.getString("phase") !in active)return false
        current(c,row,s)
        return when(profile){
            "E01","E02"->NexusInitialVisualCourse.step(c,row,s,{current(c,row,s)},{phase,message->record(c,row,phase,message,s)})
            "E03"->geometry(c,row,s)
            "E04"->animation(c,row,s)
            "E05"->NexusInitialSoundCourse.step(c,row,s,{current(c,row,s)},{phase,message->record(c,row,phase,message,s)})
            "E06"->voice(c,row,s)
            "E07"->writer(c,row,s)
            "E09"->creator(c,row,s)
            else->error("Unknown local training profile")
        }
    }
    /** First-use neutral writing is a complete native seven-role course,
     * not a synthetic signed shell. It is intentionally not repeated
     * after the finite independently authored source population is used. */
    private fun writer(c:Context,row:JSONObject,s:CancellationSignal):Boolean{
        val existing=row.optJSONObject("neutralWriter")
        if(existing==null){
            val before=NexusIntegratedExecutables.firstUse(c,"E07")
            if(before.edition||before.trial||before.checkpoint||before.learning!=null||NexusInitialWritingCourse.sourceScheduled(c)){
                record(c,row,"complete","Existing acquired or approved Library Writing takes precedence. No neutral source was replayed.",s)
                return false
            }
        }
        val frozen=existing?:NexusInitialWritingCourse.freeze(c,s).also{
            row.put("neutralWriter",it);record(c,row,"preparing","Exact public-domain source course retained; independent originals reserved for testing.",s)
        }
        if(!NexusInitialWritingCourse.authority(c,frozen,s)){
            record(c,row,"complete","Another approved Writer source superseded this neutral first-use course; no replacement performed.",s)
            return false
        }
        val learned=row.optJSONObject("neutralWriterLearned")?:NexusInitialWritingCourse.learn(c,frozen,s,
            {current(c,row,s)},{message->record(c,row,"learning",message,s)}).also{
                if(it.getBoolean("complete")){row.put("neutralWriterLearned",it);record(c,row,"testing","Native Writer acquired. Reopening its exact learned edition for independent observation.",s)}
            }
        if(!learned.getBoolean("complete"))return true
        // A completed native checkpoint may survive temporary failure or
        // process death during lowering. Reconcile only the exact retained
        // acquisition and never repeat an optimizer step.
        val acquisition=NexusIntegratedExecutables.acquisition(c,"E07")
        if(acquisition?.optString("checkpointSha256")!=learned.getString("checkpointSha256")){
            record(c,row,"complete","The exact neutral checkpoint was superseded; no unrelated edition was scored.",s)
            return false
        }
        if(!NexusIntegratedExecutables.isCurrentCheckpoint(c,"E07",learned.getString("checkpointSha256"))){
            NexusIntegratedExecutables.learningLease(c,"E07"){
                current(c,row,s);NexusIntegratedExecutables.reconcile(c,"E07",s,allowCampaignBudget=false)
            }
        }
        val observed=NexusInitialWritingCourse.observe(c,frozen,learned,s){current(c,row,s)}
        if(observed==null){
            record(c,row,"testing","Acquired checkpoint retained; exact signed Writer preparation remains pending.",s)
            return true
        }
        row.put("neutralWriterObservation",observed)
        record(c,row,"complete","Learned initial Writer reopened. Independent literal entailment: "+
            observed.getInt("correct")+"/"+observed.getInt("total")+" correct, "+
            observed.getInt("ambiguous")+" ambiguous. General comprehension and literary competence remain unqualified.",s)
        return false
    }
    private fun animation(c:Context,row:JSONObject,s:CancellationSignal):Boolean{
        val profile="E04";val id=row.getString("id")
        // Ordinary Library and the local lab may not mutate the same
        // independently retained producer concurrently.
        if(NexusNativeAcquisitionJobs.records(c).any{it.optString("targetDerivative")==profile&&it.optString("localLab")!=id&&
                it.optString("state") in setOf("queued","running","waiting","paused","blocked")}){
            record(c,row,"preparing","Retaining local exercises while the previous Animation acquisition finishes or resumes",s);return true
        }
        val population=row.optJSONObject("population")?:NexusAnimationLabDataset.prepare(c,row.getJSONObject("approval").getJSONObject("body"),s).also{
            row.put("population",it);record(c,row,"preparing","Independent native animated originals and rest-only tests retained",s)
        }
        val originals=population.getJSONArray("items")
        val populationIdentity=p.digest(p.canonical(JSONArray((0 until originals.length()).map{originals.getJSONObject(it).getString("sha256")}.sorted())))
        val incumbent=row.optJSONObject("parent")
        val parentId=row.optString("comparisonJob").takeIf{it.isNotBlank()}?:run{
            val activeHead=NexusIntegratedExecutables.acceptedCorpusHead(c,profile)
            val candidates=NexusNativeAcquisitionJobs.records(c).filter{
                it.optString("targetDerivative")==profile&&it.optString("state")=="boundary"&&
                    it.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optBoolean("signedCandidateReopened")==true
            }
            val activeParent=activeHead?.let{head->candidates.firstOrNull{
                it.getJSONObject("receipt").getJSONObject("privateCandidate").getString("sha256")==head.sha
            }}
            val localBest=incumbent?.optString("nativeJob")?.takeIf{it.isNotBlank()}
            if(localBest==null&&activeHead!=null&&activeParent==null)
                error("The accepted Animation numerical journal is unavailable; recover it before continuing the local laboratory.")
            val selected=localBest?:activeParent?.getString("id")
                ?:candidates.firstOrNull{it.optJSONObject("preparedLibrary")!=null}
                    ?.let{NexusAnimationReplayFocus.retainedParent(c,it,s).getString("id")}
            selected?.also{row.put("comparisonJob",it);record(c,row,"preparing","Preserving the actual prior Animation numerical bank",s)}
        }
        val prior=parentId?.let{NexusArtworkTrainingSetup.animationPriorForJob(c,it,s)}
        if(row.optString("nativeJob").isBlank()&&NexusNativeAcquisitionJobs.records(c).none{it.optString("localLab")==id}&&
            (incumbent?.optString("nativeJob")==parentId&&incumbent?.optString("populationIdentity")==populationIdentity&&!NexusIndependentAnimationSeed.spatialCoursePending(c,prior?.revision)||
                incumbent?.optString("attemptedParentJob").orEmpty()==parentId.orEmpty()&&incumbent?.optString("attemptedPopulationIdentity")==populationIdentity&&
                    incumbent?.optString("attemptedSourceRevision")==NexusIndependentAnimationSeed.currentSourceRevision(c))){
            record(c,row,"complete","No new independent Animation original or source curriculum; retained the previously tested Animation bank.",s);return false
        }
        val preparation=row.optString("preparation").takeIf{it.isNotBlank()}?:NexusNativePreparation.startAnimationLab(c,population,id).also{
            row.put("preparation",it);record(c,row,"preparing","Admitting independent local animation work groups",s)
        }
        val job=checkNotNull(NexusNativePreparation.read(c,preparation))
        if(job.optString("state")=="blocked")error(job.optString("error","Local animation preparation blocked"))
        if(job.optString("state")=="paused"){NexusNativePreparation.resume(c,preparation);return true}
        if(job.optString("state")!="prepared")return true
        val existing=NexusNativeAcquisitionJobs.records(c).firstOrNull{it.optString("localLab")==id}
        if(existing==null){
            val seed=NexusIndependentAnimationSeed.open(c,s)
            require(seed.profile.getJSONObject("animationProfile").optString("nativeSpatialMotion")=="actual-authored-local-quaternion-motion/2"){
                "The retained legacy Animation source has no native authored spatial curriculum. The learned bank remains retained; use its exact source successor."}
            val bound=NexusArtworkPartitions.advanceAnimation(c,job,seed,s,prior)
            if(bound.bindings==null){record(c,row,"preparing",bound.message,s);return true}
            val scope=NexusNativePreparation.requireLiveConnection(c,job,true)
            val state=NexusArtworkTrainingSetup.prepareAnimation(c,scope,null,seed,bound.bindings,s,prior,lab=population,labApproval=row.getJSONObject("approval"))
            record(c,row,"learning","Native local Animation acquisition: "+state.name.lowercase().replace('_',' '),s);return true
        }
        val nativeId=existing.getString("id");row.put("nativeJob",nativeId)
        if(existing.optString("state")=="paused"){NexusNativeAcquisitionJobs.resume(c,nativeId);return true}
        if(existing.optString("state") in setOf("blocked","cancelled","failed"))error(existing.optString("error","Local Animation acquisition interrupted"))
        if(existing.optString("state")!="boundary"||existing.optJSONObject("receipt")?.optString("phase")!="complete"){
            record(c,row,"learning",NexusNativeAdvancePolicy.initializationText(existing.optJSONObject("receipt"))?:
                "Learning actual authored motion, appearances and editable local channels",s);return true
        }
        val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,existing,s)
        record(c,row,"testing","Animating independent rest-only development and sealed exercises",s)
        val development=NexusAnimationLabTrial.evaluate(c,nativeId,g,population,"development",s).proof
        val sealed=NexusAnimationLabTrial.evaluate(c,nativeId,g,population,"sealed",s).proof
        val comparison=JSONObject();var improves=true
        for((role,current)in listOf("development" to development,"sealed" to sealed)){
            if(parentId!=null){
                val old=NexusAnimationLabTrial.evaluate(c,parentId,g,population,role,s).proof
                val noRegression=!old.optBoolean("qualifiedLocalMotionImprovement")||current.optBoolean("qualifiedLocalMotionImprovement")&&
                    current.getJSONObject("metrics").getDouble("motionError")<=old.getJSONObject("metrics").getDouble("motionError")
                comparison.put(role,JSONObject().put("previous",old).put("noObservedRegression",noRegression));improves=improves&&noRegression
            }
        }
        val acceptedCandidate=development.optBoolean("qualifiedLocalMotionImprovement")&&sealed.optBoolean("qualifiedLocalMotionImprovement")&&improves
        row.put("development",development).put("sealed",sealed).put("comparison",comparison).put("candidateRetainedAsNumericalParent",acceptedCandidate)
        if(acceptedCandidate){
            val receipt=existing.getJSONObject("receipt").getJSONObject("privateCandidate").getJSONObject("binding")
            val next=JSONObject().put("lab",id).put("nativeJob",nativeId).put("populationIdentity",populationIdentity)
                .put("acquisition",JSONObject().put("job",g.job).put("requestDigest",receipt.getString("requestDigest")).put("sourceRevision",g.revision))
                .put("development",development).put("sealed",sealed)
            publishAccepted(c,row,s,next)
            val construction=NexusAnimationLabTrial.evaluate(c,nativeId,g,population,"construction",s)
            current(c,row,s)
            row.put("verifiedOwnOutputRetained",NexusAnimationLabDataset.retainOwnOutput(c,construction,population,row.getJSONObject("approval").getJSONObject("body"),s))
            // A genuinely new independently checked construction work may
            // teach the next ordinary local course. A marginally improved
            // rendering of the same already studied work never triggers an
            // endless self-training loop. The exact saved witness survives
            // an interruption before scheduling the next course.
            if(NexusAnimationLabDataset.freshVerifiedOwnWork(c,construction,population)){
                nextSpatialRound(c,row,"E04","Continuing with newly verified independent local animation evidence",s)
                return false
            }
        }else{
            val retained=incumbent?.let(p::copy)?:JSONObject()
            retained.put("attemptedPopulationIdentity",populationIdentity).put("attemptedSourceRevision",g.revision).put("attemptedParentJob",parentId.orEmpty()).put("lastUnqualifiedCandidate",nativeId)
            publishAccepted(c,row,s,retained)
        }
        record(c,row,"complete",if(acceptedCandidate)"Actual editable spatial motion improved on independent local exercises; candidate retained for local learning. Artistic quality not established."
            else "Independent local motion tests did not establish improvement. Retained the previous numerical bank and private candidate.",s)
        return false
    }
    @Synchronized private fun nextSpatialRound(c:Context,row:JSONObject,profile:String,message:String,s:CancellationSignal,parentOverride:JSONObject?=null){
        current(c,row,s);require(profile in setOf("E03","E04")&&row.getString("profile")==profile)
        val id=UUID.randomUUID().toString();val at=row.getLong("requestedAt")
        val successor=JSONObject().put("schema","nexus.self-training/1").put("id",id).put("profile",profile)
            .put("requestedAt",at).put("previousLab",row.getString("id")).put("phase","queued")
            .put("message",message).put("approval",NexusArtworkTrainingSetup.geometryLabApproval(at,id,profile,
                row.optJSONObject("failureStudy")?.optString("basis")))
        inheritLocalPolicy(row,successor)
        (parentOverride?:NexusPhoneReview.loadLocal(accepted(c,profile)))?.let{successor.put("parent",it)}
        NexusPhoneReview.saveLocal(AtomicFile(File(directory(c,row.getString("id")),"round-result.signed")),row)
        save(c,profile,successor)
        try{schedule(c,successor)}catch(error:Exception){
            if(status(c,profile)?.optString("id")==id)save(c,profile,row)
            throw error
        }
    }
    private fun geometry(c:Context,row:JSONObject,s:CancellationSignal):Boolean{
        val profile="E03";val id=row.getString("id")
        // A local fallback and a Library acquisition share the same exact
        // E03 numerical authority. Retain the local course while an earlier
        // E03 optimizer owns it; unrelated Executables are unaffected.
        if(NexusNativeAcquisitionJobs.records(c).any{it.optString("targetDerivative")==profile&&it.optString("localLab")!=id&&
                it.optString("state") in setOf("queued","running","waiting","paused","blocked")}){
            record(c,row,"preparing","Retaining local Geometry exercises while the earlier acquisition finishes or resumes",s)
            return true
        }
        val previousPopulation=row.optJSONObject("population")
        if(previousPopulation!=null&&previousPopulation.optInt("curriculumVersion")<NexusGeometryLabDataset.populationVersion(row.getJSONObject("approval").getJSONObject("body"))&&
            row.optString("nativeJob").isBlank()&&NexusNativeAcquisitionJobs.records(c).none{it.optString("localLab")==id}){
            // Earlier populations lacked complete multi-part shared-bind
            // articulated examples. The old preparation remains
            // immutable; only supersede it before any numerical job exists.
            val prior=row.optString("preparation");if(prior.isNotBlank())row.put("supersededPreparation",prior)
            row.remove("preparation");row.remove("population")
            record(c,row,"preparing","Adding independently authored articulated, static and rigged exercises before training.",s)
        }
        val population=row.optJSONObject("population")?:NexusGeometryLabDataset.prepare(c,row.getJSONObject("approval").getJSONObject("body"),s).also{
            row.put("population",it);record(c,row,"preparing","Verified local model exercises and own outputs retained",s)
        }
        val parent=row.optJSONObject("parent")
        val populationIdentity=NexusGeometryLabDiagnosis.populationIdentity(population)
        val unchanged=parent?.optString("populationIdentity")==populationIdentity
        val previous=parent?.optJSONObject("acquisition")
        val previousRevision=previous?.optString("sourceRevision")?.takeIf{it.isNotBlank()}?:parent?.optString("nativeJob")?.takeIf{it.isNotBlank()}?.let{id->
            NexusNativeAcquisitionJobs.records(c).firstOrNull{it.optString("id")==id}?.let{
                NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,it,s).revision
            }
        }
        val migration=NexusIndependentGeometrySeed.hierarchyCoursePending(c,previousRevision)
        val expandedCurriculum=parent!=null&&parent.optInt("curriculumVersion",2)<population.getInt("curriculumVersion")
        // A previous narrow defect correction must not hide newly admitted
        // independent complete articulated originals from the normal course.
        val focus=parent?.optJSONObject("geometryLabFocus")?.takeUnless{migration||expandedCurriculum}
        val courseIdentity=if(migration||expandedCurriculum)"geometry-articulated-hierarchy-v9"else focus?.let(p::digest)?:"no-focus"
        val focusAlreadyAttempted=parent?.optString("attemptedGeometryFocus")==courseIdentity&&
            parent?.optString("attemptedGeometryPopulationIdentity")==populationIdentity&&
            (parent?.has("attemptedGeometrySourceRevision")!=true||parent?.optString("attemptedGeometrySourceRevision")==NexusIndependentGeometrySeed.currentSourceRevision(c))
        if((previous!=null&&unchanged&&focus==null&&!migration&&!expandedCurriculum||focusAlreadyAttempted)&&row.optString("nativeJob").isBlank()&&
            NexusNativeAcquisitionJobs.records(c).none{it.optString("localLab")==id}){
            record(c,row,"complete",if(focusAlreadyAttempted)"The same local correction did not improve the incumbent and no new original is available; retained previous usable Geometry."
                else "No new source geometry or independently observed local defect; retained previous usable Geometry without retraining.",s)
            return false
        }
        val preparation=row.optString("preparation").takeIf{it.isNotBlank()}?:NexusNativePreparation.startGeometryLab(c,population,id).also{
            row.put("preparation",it);record(c,row,"preparing","Preparing the actual full native Geometry curriculum",s)
        }
        val job=checkNotNull(NexusNativePreparation.read(c,preparation))
        if(job.optString("state")=="blocked")error(job.optString("error","Local model preparation blocked"))
        if(job.optString("state")=="paused"){NexusNativePreparation.resume(c,preparation);return true}
        if(job.optString("state")!="prepared")return true
        // Full initial courses use all eight roles. A measured local
        // correction uses only the actual supported teachers plus the
        // independent reference-correspondence production comparison.
        val existing=NexusNativeAcquisitionJobs.records(c).firstOrNull{it.optString("localLab")==id}
        if(existing==null){
            val seed=NexusIndependentGeometrySeed.open(c,s)
            fun verifyFocus(chosen:JSONObject){
                val incumbent=checkNotNull(parent);val dev=incumbent.getJSONObject("development")
                val retained=NexusGeometryPrivateTrial.reopen(c,incumbent.getString("nativeJob"),dev.getString("trial"),s)
                val actual=NexusGeometryLabDiagnosis.development(retained)
                require(p.same(actual,dev)&&p.same(checkNotNull(NexusGeometryLabDiagnosis.focus(actual,incumbent)),chosen))
            }
            val verifiedFocus=focus?.also{chosen->
                // The exact signed campaign can reuse its prior source
                // verification while grouping/observing other models.
                // Reopen again immediately before actual optimizer grant,
                // so no stale admission replaces the prior evidence.
                val pin=p.digest(JSONObject().put("focus",chosen).put("parent",parent).put("sourceRevision",seed.revision))
                if(row.optString("geometryFocusPreparationPin")!=pin){
                    verifyFocus(chosen);row.put("geometryFocusPreparationPin",pin)
                    record(c,row,"preparing","Verified exact Geometry correction before selecting its study sources",s)
                }
            }
            val bound=NexusArtworkPartitions.advanceGeometry(c,job,seed,s,verifiedFocus)
            if(bound.bindings==null){record(c,row,"preparing",bound.message,s);return true}
            verifiedFocus?.let(::verifyFocus)
            val scope=NexusNativePreparation.requireLiveConnection(c,job,true)
            val state=NexusArtworkTrainingSetup.prepareGeometry(c,scope,null,seed,bound.bindings,s,population,row.getJSONObject("approval"),previous,verifiedFocus)
            record(c,row,"learning","Native Geometry acquisition: "+state.name.lowercase().replace('_',' '),s)
            return true
        }
        val nativeId=existing.getString("id")
        row.put("nativeJob",nativeId)
        if(existing.optString("state")=="paused"){NexusNativeAcquisitionJobs.resume(c,nativeId);record(c,row,"learning","Resuming exact native candidate",s);return true}
        if(existing.optString("state") in setOf("blocked","cancelled","failed"))error(existing.optString("error","Geometry acquisition interrupted"))
        if(existing.optString("state")!="boundary"||existing.optJSONObject("receipt")?.optString("phase")!="complete"){
            record(c,row,"learning",NexusNativeAdvancePolicy.initializationText(existing.optJSONObject("receipt"))?:
                ("Native Geometry optimizer: "+existing.optJSONObject("receipt")?.optString("phase").orEmpty().ifBlank{existing.optString("state")}),s);return true
        }
        NexusGeometryHeldoutTrial.enqueue(c,nativeId)
        val test=NexusGeometryHeldoutTrial.status(c,nativeId)
        if(test?.optString("state")=="blocked")error(test.optString("message","Independent model test unavailable"))
        if(test?.optString("state")!="complete"){record(c,row,"testing","Testing candidate on an independently held-out GLB",s);return true}
        val trial=checkNotNull(NexusGeometryHeldoutTrial.result(c,nativeId,s))
        val proof=trial.receipt.getJSONObject("observation")
        val valid=NexusGeometryLabDataset.structurallySound(proof)
        row.put("observation",proof).put("trial",trial.id).put("structuralTestPassed",valid)
        // Sealed qualification remains isolated. The development trial
        // may choose a new local mechanism but never teaches its target.
        val developmentTrial=NexusGeometryHeldoutTrial.development(c,nativeId,parent,s){message->record(c,row,"testing",message,s)}
        val development=NexusGeometryLabDiagnosis.development(developmentTrial)
        val compared=NexusGeometryLabDiagnosis.compare(parent?.optJSONObject("development"),development,focus)
        row.put("development",development).put("developmentComparison",compared)
        val acceptedCandidate=valid&&compared.getBoolean("noObservedRegression")&&compared.getBoolean("focusedImprovement")
        row.put("candidateRetainedAsNumericalParent",acceptedCandidate)
        val receipt=existing.getJSONObject("receipt")
        val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,existing,s)
        val lineage=JSONObject().put("job",g.job).put("requestDigest",receipt.getJSONObject("privateCandidate").getJSONObject("binding").getString("requestDigest")).put("sourceRevision",g.revision)
        require(p.sha.matches(lineage.getString("requestDigest")))
        val next=JSONObject().put("lab",id).put("nativeJob",nativeId).put("acquisition",lineage).put("evidence",p.digest(proof))
            .put("populationIdentity",populationIdentity).put("curriculumVersion",population.getInt("curriculumVersion")).put("development",development)
        val correction=NexusGeometryLabDiagnosis.focus(development,next)
        correction?.let{next.put("geometryLabFocus",it)}
        if(acceptedCandidate){
            // Numerical parent only; this does not promote artistic quality.
            publishAccepted(c,row,s,next)
            if(correction!=null){
                nextSpatialRound(c,row,"E03","Correcting the actual locally measured geometry deficiency on independent originals",s)
                return false
            }
        }else if(previous==null&&correction!=null){
            // No usable numerical incumbent yet. An independently diagnosed
            // defect is a justified private corrective experiment, not an
            // accepted result. A failed corrective course is never promoted.
            next.put("researchOnly",true)
            nextSpatialRound(c,row,"E03","Testing one source-grounded correction of the unqualified Geometry candidate",s,next)
            return false
        }else{
            val incumbent=parent?.takeUnless{it.optBoolean("researchOnly")}
            val retained=incumbent?.let(p::copy)?:JSONObject().put("curriculumVersion",population.getInt("curriculumVersion"))
            val failedCourse=if(incumbent==null)"no-focus"else courseIdentity
            publishAccepted(c,row,s,retained.put("attemptedGeometryFocus",failedCourse)
                .put("attemptedGeometryPopulationIdentity",populationIdentity).put("attemptedGeometrySourceRevision",g.revision))
        }
        record(c,row,"complete",if(acceptedCandidate)"Native candidate retained as numerical parent after independent sealed structure test. Matched local development evidence retained; artistic quality remains unverified."
            else "Candidate retained privately. The independent or matched local geometry tests did not improve; previous usable state kept.",s)
        return false
    }
    private fun creator(c:Context,row:JSONObject,s:CancellationSignal):Boolean{
        val profile="E09";val id=row.getString("id")
        if(row.optBoolean("structureCompleted")){
            val campaign=row.optString("creatorCampaign",id)
            val fullSeen=row.optJSONObject("parent")?.optJSONArray("fullPairLearned")?.let{a->
                (0 until a.length()).map(a::getString).toSet()}.orEmpty()
            val frozen=row.optJSONObject("fullCreatorPopulation")?:run{
                val sourceCourse=row.optJSONObject("creatorAutoCourseFocus")
                if(row.optBoolean("creatorFreshSourceCourse")&&!creatorFreshSourceAllowed(c)){
                    // A real acquired/pending parent arrived before the new
                    // exact source was frozen. Leave its source queued for a
                    // separate parent-bound course, never substitute state.
                    row.put("creatorAutoCourseDeferred",true)
                    record(c,row,"complete","Verified Knowledge remains queued; the unacquired Creator identity changed before enrollment.",s)
                    return false
                }
                val replay=row.optJSONObject("creatorDiagnostic")?.takeIf{it.optBoolean("afterCurriculumExhaustion")}
                if(replay!=null){
                    val current=NexusIntegratedExecutables.acquisition(c,profile)
                    if(sourceCourse!=null||current?.optString("requestSha256")!=replay.getString("parentRequest")||
                        NexusIntegratedExecutables.focus(c,profile)!=null||NexusIntegratedExecutables.expansion(c,profile)!=null){
                        record(c,row,"complete","The isolated Creator correction no longer matches the retained numerical parent. No source was repeated.",s)
                        NexusSelfTrainingCoverage(c,"E09").use{it.finish(campaign)}
                        return false
                    }
                }
                sourceCourse?.let{focus->
                    val current=NexusIntegratedExecutables.acquisition(c,"E09")
                    if(current?.optString("requestSha256")!=focus.getString("parentRequest")||
                        current?.optString("job")!=focus.getString("parentJob")||
                        NexusIntegratedExecutables.focus(c,"E09")!=null||NexusIntegratedExecutables.expansion(c,"E09")!=null){
                        // No frozen population or optimizer request exists.
                        // Keep its exact semantic queue entry pending for a
                        // currently admissible parent, never rebind a signed run.
                        row.put("creatorAutoCourseDeferred",true)
                        record(c,row,"complete","New verified Knowledge remains queued; the isolated Creator parent changed before acquisition.",s)
                        return false
                    }
                }
                val graph=NexusCreatorTraining.localCreatorGraph(c,s,row.optBoolean("initialPreparation"))
                // The old 128 MiB structure lesson envelope is not a full
                // Creator storage limit. Retain the actual available training
                // grant after the phone's recovery reserve; never preallocate
                // it or change a frozen/signed run's scope.
                val fullMaximum=NexusCreatorTraining.creatorSuccessorMaximum(c,id,s)
                NexusCreatorSpans.range(fullMaximum)
                val at=System.currentTimeMillis()
                val pair=NexusSelfTrainingCoverage(c,"E09").use{coverage->
                    coverage.mark(campaign,fullSeen,true)
                    fun fits(candidate:JSONObject):Boolean{
                        val measured=NexusLocalCreatorGenesis.freeze(id,at,fullMaximum,s,fullPair=candidate,graph=graph,measureEnvelope=true)
                            .getInt("envelopeBytes")
                        if(measured>NexusLocalCreatorGenesis.envelopeCapacity())return false
                        val frozenCandidate=NexusLocalCreatorGenesis.freeze(id,at,fullMaximum,s,fullPair=candidate,graph=graph)
                        sourceCourse?.let{frozenCandidate.put("exactSourceCourse",it)}
                        replay?.let{frozenCandidate.put("correctiveFocus",it)}
                        val actual=NexusLocalCreatorGenesis.restore(frozenCandidate,s).prepare(c,s)
                        return p.utf8(actual.toString()).size<=NexusJournalWire.request
                    }
                    if(replay!=null){
                        // Purposefully revisit independent authored evidence
                        // only for the diagnosed, changed numerical role.
                        // Never put the diagnostic holdout into the teaching population.
                        NexusCreatorFullPair.correctiveReplay(c,id,s,fullSeen,::fits).also{
                            row.put("creatorActualRoots",JSONArray()).put("creatorRemaining",false)
                        }
                    }else if(row.has("creatorAutoEvidenceSha")){
                        val source=row.getString("creatorAutoEvidenceSha")
                        val exact=if(row.has("creatorAutoTaxonomyFamily")){
                            val catalog=NexusK07Transfer.catalogs(c,s).singleOrNull{it.optString("namespace")==row.getString("creatorAutoEvidenceNamespace")}
                            val pair=if(catalog==null||source in fullSeen||coverage.excluded(campaign,source))null else
                                NexusCreatorTaxonomyLessons.exact(c,NexusFirstFiles.binding(catalog),
                                    row.getString("creatorAutoTaxonomyFamily"),row.getString("creatorAutoTaxonomyTerm"),s)
                            pair?.takeIf{it.getString("sourceSha256")==source}?.also{
                                if(!fits(it))throw NexusResidentBudget.MemoryPressure()
                            }
                        }else NexusCreatorFullPair.selectExact(c,row.getString("creatorAutoEvidenceNamespace"),
                            row.getString("creatorAutoEvidenceRevision"),source,s,
                            fullSeen,{sha->coverage.excluded(campaign,sha)},::fits)
                        if(exact!=null)row.put("creatorActualRoots",JSONArray(listOf(exact.getString("sourceSha256"))))
                            .put("creatorRemaining",false)
                        exact
                    }else NexusCreatorFullPair.selectCurriculum(c,id,false,s,fullSeen,
                        excluded={sha->coverage.excluded(campaign,sha)},selection={actual,remaining->
                            row.put("creatorActualRoots",JSONArray(actual.toList())).put("creatorRemaining",remaining)
                        },fits=::fits)
                }
                if(pair==null){
                    NexusSelfTrainingCoverage(c,"E09").use{it.finish(campaign)}
                    record(c,row,"complete","The newly offered Knowledge revision is no longer independently eligible or was already studied. No unrelated lesson was repeated.",s)
                    return false
                }
                // An ordinary newly opened Train campaign must not repeat
                // the first complete source pass merely because its round
                // number reset to zero. This check is before any frozen or
                // signed numerical work, preserving all historic resumptions.
                val selectedRoots=NexusCreatorFullPair.learnedSources(pair)
                if(row.optJSONObject("creatorDiagnostic")==null&&selectedRoots.isNotEmpty()&&
                    NexusSelfTrainingCoverage(c,"E09").use{coverage->selectedRoots.all{coverage.excluded(campaign,it)}}){
                    NexusSelfTrainingCoverage(c,"E09").use{it.finish(campaign)}
                    record(c,row,"complete","No new independent Creator source fits the current study. The best existing edition is retained without repeating accepted sources.",s)
                    return false
                }
                NexusLocalCreatorGenesis.freeze(id,at,fullMaximum,s,fullPair=pair,graph=graph).also{
                    sourceCourse?.let{focus->it.put("exactSourceCourse",focus)}
                    row.optJSONObject("creatorDiagnostic")?.takeIf{sourceCourse==null}?.let{diagnostic->
                        if(NexusIntegratedExecutables.acquisition(c,profile)?.optString("requestSha256")==diagnostic.getString("parentRequest")&&
                            NexusIntegratedExecutables.focus(c,profile)==null&&NexusIntegratedExecutables.expansion(c,profile)==null){
                            it.put("correctiveFocus",diagnostic)
                        }
                    }
                    if(row.optBoolean("creatorFreshSourceCourse"))it.put("freshVerifiedSourceCourse",true)
                    row.put("fullCreatorPopulation",it);record(c,row,"preparing","Preparing Creator roles against fresh construction evidence.",s)
                }
            }
            val actualRoots=row.optJSONArray("creatorActualRoots")?.let{a->(0 until a.length()).map(a::getString).toSet()}.orEmpty()
            val allRoots=frozen.optJSONObject("fullPair")?.let(NexusCreatorFullPair::learnedSources).orEmpty()
            val exhausted=NexusSelfTrainingCoverage(c,"E09").use{coverage->allRoots.all{coverage.excluded(campaign,it)}}
            val exhaustedReplay=frozen.optJSONObject("correctiveFocus")?.optBoolean("afterCurriculumExhaustion")==true
            if(row.optInt("creatorRound",0)>0&&exhausted&&!exhaustedReplay){
                NexusSelfTrainingCoverage(c,"E09").use{it.finish(campaign)}
                record(c,row,"complete","All currently usable independent Creator pairs have been processed. The tested learned state is retained.",s)
                return false
            }
            // Freeze an independent work before the optimizer sees the new
            // construction exercises. Holdout bytes never enter prepare().
            val held=row.optJSONObject("fullCreatorHoldout")?:run{
                // A sealed test is an enrollment prerequisite, never a new
                // test chosen after seeing any numerical checkpoint. Retain
                // an older or interrupted enrollment with missing custody.
                if(row.has("fullCreatorLearning")||NexusCreatorTraining.localCreatorEnrollmentPresent(c,id)){
                    record(c,row,"blocked","The exact independent Creator holdout must be recovered before continuing the existing signed acquisition. No new test was selected.",s)
                    return false
                }
                val holdId=UUID.nameUUIDFromBytes(p.utf8("$id/full-creator-holdout")).toString()
                val trainingPair=frozen.optJSONObject("fullPair")
                val diagnostic=frozen.optJSONObject("correctiveFocus")
                fun ordinaryHoldout()=if(trainingPair?.has("pairs")==true)NexusCreatorFullPair.selectCurriculum(c,id,true,s)
                    else trainingPair?.let{NexusCreatorFullPair.selectSingleHeldout(c,id,it,s)}?:NexusCreatorFullPair.select(c,id,true,s)
                val evaluation=try{if(diagnostic!=null&&trainingPair!=null)try{
                    NexusCreatorFullPair.correctiveHeldout(c,holdId,trainingPair,diagnostic,s)
                }catch(_:NexusCreatorFullPair.IndependentExerciseUnavailable){
                    // No optimizer request exists yet. Resume the ordinary
                    // novel course rather than spending a targeted run on
                    // an already exposed comparison or stopping the campaign.
                    s.throwIfCanceled()
                    if(exhaustedReplay){
                        // An already consumed corpus cannot justify an
                        // ordinary repeated lesson just because a new test
                        // for the isolated experiment is unavailable.
                        row.put("deferredCorrectiveFocus",diagnostic)
                        NexusSelfTrainingCoverage(c,"E09").use{it.finish(campaign)}
                        record(c,row,"complete","The remaining Creator correction needs an independent construction exercise. The best existing edition is retained.",s)
                        return false
                    }
                    frozen.remove("correctiveFocus");row.remove("creatorDiagnostic")
                    row.put("deferredCorrectiveFocus",diagnostic)
                    ordinaryHoldout()
                }else ordinaryHoldout()}catch(_:NexusCreatorFullPair.IndependentExerciseUnavailable){
                    // The owner may remove/evolve an exact original or the
                    // independent target may no longer be admissible. No
                    // optimizer request exists. Archive the frozen work and
                    // defer this source; never manufacture a test or count
                    // this as learning. Other independent sources continue.
                    s.throwIfCanceled()
                    row.put("creatorHoldoutUnavailable",JSONObject().put("sources",JSONArray(allRoots.sorted()))
                        .put("optimizerStarted",false).put("accepted",false))
                    if(NexusCreatorHoldoutPolicy.continueOtherSources(row.has("creatorAutoEvidenceSha"),exhaustedReplay,
                            row.optBoolean("creatorRemaining"),allRoots.isNotEmpty())){
                        NexusSelfTrainingCoverage(c,"E09").use{it.mark(campaign,allRoots,false)}
                        record(c,row,"preparing","The independently held source is unavailable. Preserving this exact untrained course and continuing other sources.",s)
                        nextCreatorRound(c,row,campaign,s)
                    }else{
                        if(row.has("creatorAutoEvidenceSha"))row.put("creatorAutoCourseDeferred",true)
                        NexusSelfTrainingCoverage(c,"E09").use{it.finish(campaign)}
                        record(c,row,"complete","This Creator study is deferred until an independent source is available. No numerical work was performed or accepted.",s)
                    }
                    return false
                }
                NexusLocalCreatorGenesis.freeze(holdId,System.currentTimeMillis(),frozen.getJSONObject("recipe").getLong("maximum"),s,
                    heldOut=true,fullPair=evaluation,graph=NexusCreatorIntake.Graph.frozen(frozen))
            }.also{
                    row.put("fullCreatorHoldout",it)
                    NexusIntegratedExecutables.acquisition(c,profile)?.let{prior->row.put("fullCreatorParent",prior)}
                    record(c,row,"preparing","Independent full Creator holdout retained.",s)
                }
            require(NexusCreatorIntake.Graph.frozen(frozen)==NexusCreatorIntake.Graph.frozen(held))
            val intake=NexusLocalCreatorGenesis.restore(frozen,s)
            val previous=row.optJSONObject("fullCreatorParent")
            val result=row.optJSONObject("fullCreatorLearning")?.takeIf{it.optBoolean("complete")}?:NexusCreatorTraining.runFull(c,intake,s){message->
                record(c,row,"learning","Full Creator: "+message,s)
            }
            row.put("fullCreatorLearning",result)
            if(!result.getBoolean("complete")){
                record(c,row,"learning","Retained full Creator checkpoint "+result.getInt("step")+"/"+result.getInt("steps"),s)
                return true
            }
            record(c,row,"testing","Testing all eight Creator roles against separate measured exercises.",s)
            val actualGraph=NexusCreatorTraining.creatorGraphForIntake(c,intake.job,s)
            val observation=NexusLocalCreatorGenesis.restore(held,s).heldout(c,s,actualGraph)
            if(previous!=null&&previous.optString("job")!=intake.job)observation.put("comparisonMode","retained-model-only/1")
            val tested=NexusPhoneBudget.exclusive(c,s){NexusCreatorDrafts(c,intake.job).exclusive{
                NexusCreatorTraining.evaluateFullCreatorLaboratory(c,intake.job,observation,s)
            }}
            val before=previous?.takeIf{it.optString("job")!=intake.job}?.let{old->
                NexusPhoneBudget.exclusive(c,s){NexusCreatorDrafts(c,old.getString("job")).exclusive{
                    NexusCreatorTraining.evaluateFullCreatorLaboratory(c,old.getString("job"),observation,s)
                }}.getJSONArray("after")
            }?:tested.getJSONArray("before")
            val after=tested.getJSONArray("after")
            val sourceCourse=frozen.optJSONObject("exactSourceCourse")
            val freshSource=row.optBoolean("creatorFreshSourceCourse")
            val exactRoleImprovement=if(sourceCourse==null&&!freshSource)true else{
                // Match actual sealed native-construction observations, not
                // incidental improvement in a different synthetic role.
                val roles=checkNotNull(NexusFullAcquisition.route(profile)).roles
                val samples=observation.getJSONArray("samples")
                require(samples.length()==before.length()&&before.length()==after.length())
                val indices=(0 until samples.length()).filter{i->
                    samples.getJSONObject(i).optString("stage").removePrefix("stage-").toIntOrNull()
                        ?.let{roles.getOrNull(it)}=="native-construction"
                }
                beneficial(JSONArray(indices.map{before.getDouble(it)}),JSONArray(indices.map{after.getDouble(it)}))
            }
            val improved=beneficial(before,after)&&exactRoleImprovement
            val actualRequest=NexusCreatorTraining.creatorRequest(c,intake.job,tested.getString("requestSha256"),s)
            val actualAuthority=actualRequest.getJSONObject("authority")
            val componentFocus=actualAuthority.optString("refinementFocus").takeIf{it.isNotBlank()}
            if(freshSource){
                require(creatorFreshSourceStillUnacquired(c)&&previous==null&&componentFocus==null&&!actualAuthority.has("adapterFocus")){
                    "A fresh exact source must not silently acquire a different parent or isolated adapter."
                }
                row.put("exactSourceConstructorHoldoutImproved",exactRoleImprovement)
            }
            if(sourceCourse!=null){
                require(componentFocus=="native-construction"&&!actualAuthority.has("adapterFocus")&&
                    previous?.getString("requestSha256")==sourceCourse.getString("parentRequest")){
                    "Exact targeted source course did not retain its constructor-only acquisition parent."
                }
                row.put("exactSourceConstructorHoldoutImproved",exactRoleImprovement)
            }
            val expandedFocus=actualAuthority.optString("adapterFocus").takeIf{it.isNotBlank()}?.let{
                actualRequest.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                    .getJSONObject("nativeEvolution").getJSONObject("plan").getJSONArray("components").let{rows->
                        (0 until rows.length()).map{rows.getJSONObject(it).getString("graph")}.toSet()
                    }
            }.orEmpty()
            val anyFocus=componentFocus!=null||expandedFocus.isNotEmpty()
            val constructorObserved=if(componentFocus!=null)componentFocus=="native-construction"
                else if(expandedFocus.isNotEmpty())"native-construction" in expandedFocus else true
            val automaticCorrection=frozen.optJSONObject("correctiveFocus")!=null
            // The held-out scalar comparisons suggest an isolated experiment,
            // not a new training target or an artistic quality judgment.
            val novelRemaining=row.optBoolean("creatorRemaining")
            // A final failed broad lesson can still reveal a concrete role
            // defect. Test it once with a changed isolated structure and a
            // disjoint sealed exercise, even when no novel source is pending.
            // The final replay itself cannot trigger an endless replay chain.
            val finalDiagnosticCandidate=!novelRemaining&&!automaticCorrection&&sourceCourse==null&&!freshSource&&!anyFocus
            if(!improved&&(!anyFocus||automaticCorrection)&&previous!=null&&!exhaustedReplay&&
                (novelRemaining||finalDiagnosticCandidate)&&NexusIntegratedExecutables.expansion(c,profile)==null){
                val roles=checkNotNull(NexusFullAcquisition.route(profile)).roles
                val role=NexusCreatorLearningPriority.choose(roles,observation.getJSONArray("samples"),before,tested.getJSONArray("after"))
                val heldPair=held.optJSONObject("fullPair")
                if(role!=null&&heldPair!=null){
                    val parent=NexusCreatorTraining.creatorRequest(c,previous.getString("job"),previous.getString("requestSha256"),s)
                    val isolated=NexusCreatorLearningPriority.independent(parent,roles,role)
                    val comparison=p.digest(tested)
                    val priorExperiment=frozen.optJSONObject("correctiveFocus")
                    val sameRoleFailed=priorExperiment?.optString("role")==role
                    // Use the already acquired independent capability first.
                    // A new compact residual is justified when the exact role
                    // has no independent parameters, or an actual previously
                    // isolated correction failed. A failed expanded trial
                    // does not trigger another identical numerical accumulation.
                    val needsGrowth=!isolated||sameRoleFailed&&priorExperiment?.optJSONObject("plan")==null
                    val growth=if(needsGrowth)runCatching{
                        val actual=NexusNativeHost.observedProcessMemory()
                        val available=(actual.getLong("maximumBytes")-actual.getLong("liveBytes"))/2
                        val storage=NexusPhoneBudget.spendable(c.noBackupFilesDir)
                        val defaultWork=minOf(NexusCreatorSpans.STORAGE_LIMIT,16_000_000_000L+64L*minOf(storage,NexusCreatorSpans.STORAGE_LIMIT/64L))
                        val work=parent.getJSONObject("authority").optLong("maximumSliceWork",defaultWork)
                        val grant=NexusCapacityGrowthPlanner.Grant(storage,available,work)
                        NexusCreatorLearningPriority.neutralPlan(parent,role,comparison,grant)
                    }.onFailure{s.throwIfCanceled()}.getOrNull()else null
                    val admission=growth?.let{plan->runCatching{NexusCreatorTraining.inspectCreatorGrowth(parent,plan,role,s)}
                        .onFailure{s.throwIfCanceled()}.getOrNull()}
                    if(!isolated)row.put("sharedRoleWeakness",JSONObject().put("role",role)
                        .put("comparisonSha256",comparison).put("reason","no independently trainable parameter incidence"))
                    val actualGrowth=growth?.takeIf{admission!=null}
                    // A distinct source round may still strengthen the
                    // shared model. Do not retry an identical failed isolated
                    // intervention merely under a different branch ID.
                    val repeated=sameRoleFailed&&(actualGrowth==null||NexusCreatorLearningPriority.sameStructuralExperiment(
                        priorExperiment?.optJSONObject("plan"),actualGrowth))
                    if(repeated)row.put("stagnatedRole",JSONObject().put("role",role).put("comparisonSha256",comparison)
                        .put("reason","same measured corrective structure did not improve; return to the independent construction curriculum"))
                    if(!repeated&&(isolated||actualGrowth!=null)){
                        val next=JSONObject().put("role",role).put("parentRequest",previous.getString("requestSha256"))
                            .put("comparisonSha256",comparison)
                            .put("sealedSources",JSONArray(NexusCreatorFullPair.rows(heldPair).map{it.getString("sourceSha256")}))
                            .put("sealedWorks",JSONArray(NexusCreatorFullPair.rows(heldPair).map{it.getString("workSha256")}))
                        if(growth!=null&&admission!=null)next.put("plan",growth).put("growthAdmission",admission)
                            .put("parametersAdded",admission.getLong("parametersAdded"))
                        if(finalDiagnosticCandidate)next.put("afterCurriculumExhaustion",true)
                        row.put("nextCorrectiveFocus",next)
                    }
                }
            }
            row.put("fullCreatorComparison",tested).put("fullCreatorImproved",improved)
                .put("constructorActuallyStudied",constructorObserved)
            current(c,row,s)
            if(improved){
                NexusIntegratedExecutables.learning(c,profile,intake.job,"learned","Full Creator analytic holdout improved.",result)
                current(c,row,s)
                NexusIntegratedLearning.completed(c,profile,s)
                // Relative learning trajectories may guide future diagnosis,
                // but improvement in every independently held observation is
                // not a reason to allocate another specialist. Continue the
                // already authorized novel construction pairs with the best
                // existing acquired graph. Actual regressions are handled
                // above by exact role correction before optional growth.
                val progress=if(!anyFocus&&!automaticCorrection){
                    val roles=checkNotNull(NexusFullAcquisition.route(profile)).roles
                    val heldPair=held.optJSONObject("fullPair")
                    NexusCreatorLearningPriority.weakestProgress(roles,observation.getJSONArray("samples"),before,tested.getJSONArray("after"))
                        ?.takeIf{heldPair!=null}?.let{role->
                            val exact=NexusCreatorFullPair.rows(checkNotNull(heldPair))
                            JSONObject().put("role",role).put("comparisonSha256",p.digest(tested))
                                .put("sealedSources",JSONArray(exact.map{it.getString("sourceSha256")}.distinct().sorted()))
                                .put("sealedWorks",JSONArray(exact.map{it.getString("workSha256")}.distinct().sorted()))
                                .put("newParametersAllocated",false)
                                .put("scope","independent analytic progress; not a production-quality judgement")
                        }
                }else null
                progress?.let{row.put("relativeProgressObservation",it)}
                // Advance the full-pair curriculum only when the independently
                // tested candidate actually replaces the prior learned state.
                val pair=frozen.optJSONObject("fullPair")
                if(pair!=null&&constructorObserved){
                    val state=NexusPhoneReview.loadLocal(accepted(c,profile))?:JSONObject().put("lab",id)
                    // A single outlying weak exercise never redirects a
                    // successful curriculum. Two disjoint accepted comparisons
                    // with the same relative weakness may focus an existing
                    // independent role on a new course, without allocating
                    // parameters or repeating either sealed source.
                    val priorProgress=state.optJSONObject("relativeProgressObservation")
                    if(progress!=null&&row.optBoolean("creatorRemaining")&&
                        NexusCreatorLearningPriority.repeatedDisjointWeakness(priorProgress,progress)){
                        val role=progress.getString("role")
                        val roles=checkNotNull(NexusFullAcquisition.route(profile)).roles
                        if(role!="native-construction"&&NexusCreatorLearningPriority.independent(actualRequest,roles,role)){
                            fun union(key:String)=JSONArray(listOf(checkNotNull(priorProgress),progress).flatMap{value->
                                val a=value.getJSONArray(key);(0 until a.length()).map(a::getString)
                            }.distinct().sorted())
                            row.put("nextCorrectiveFocus",JSONObject().put("role",role)
                                .put("parentRequest",tested.getString("requestSha256"))
                                .put("comparisonSha256",progress.getString("comparisonSha256"))
                                .put("sealedSources",union("sealedSources")).put("sealedWorks",union("sealedWorks"))
                                .put("basis","repeated-disjoint-relative-weakness").put("parametersAdded",0))
                            state.remove("relativeProgressObservation")
                        }else state.put("relativeProgressObservation",progress)
                    }else if(progress!=null)state.put("relativeProgressObservation",progress)
                    else state.remove("relativeProgressObservation")
                    val old=state.optJSONArray("fullPairLearned")?.let{a->(0 until a.length()).map(a::getString).toSet()}.orEmpty()
                    state.put("fullPairLearned",JSONArray((old+fullSeen+NexusCreatorFullPair.learnedSources(pair)-actualRoots).sorted()))
                        .put("fullPairComparison",p.digest(tested)).put("fullPairJob",intake.job)
                    publishAccepted(c,row,s,state)
                }
            }else{
                NexusIntegratedExecutables.learning(c,profile,intake.job,"failed","Independent Creator comparison did not improve; previous usable edition retained.",result)
            }
            val finalReplayPending=row.optJSONObject("nextCorrectiveFocus")?.optBoolean("afterCurriculumExhaustion")==true
            val continueStudy=!exhaustedReplay&&(finalReplayPending||
                constructorObserved&&row.optBoolean("creatorRemaining")||automaticCorrection&&!constructorObserved)&&allRoots.isNotEmpty()
            NexusSelfTrainingCoverage(c,"E09").use{coverage->
                // An isolated non-constructor update did not study these
                // Knowledge pairs. Do not mark untouched evidence consumed.
                if(constructorObserved)coverage.mark(campaign,allRoots,improved)
                if(!continueStudy)coverage.finish(campaign)
            }
            if(continueStudy){
                nextCreatorRound(c,row,campaign,s)
                return false
            }
            record(c,row,"complete",if(improved)"Native full Creator improved on separate measured exercises. Actual Knowledge quality still needs qualification."
                else "Full Creator candidate retained; independent exercises did not improve, so no replacement was selected.",s)
            return false
        }
        val learned=row.optJSONObject("parent")?.optJSONArray("learned")?.let{a->(0 until a.length()).map(a::getString).toSet()}.orEmpty()
        val population=row.optJSONObject("population")?:NexusCreatorStructureLab.population(c,s,learned).also{
            row.put("population",it);record(c,row,"preparing","Retained independent syntax exercises and verified full Knowledge proposals when available.",s)
        }
        val training=population.getJSONArray("construction");val evaluation=population.getJSONArray("sealed")
        fun roots(bank:JSONArray,key:String)=(0 until bank.length()).map{bank.getJSONObject(it).getString(key)}
        val train=roots(training,"sha256");val hold=roots(evaluation,"sha256")
        require(train.toSet().intersect(hold.toSet()).isEmpty()&&roots(training,"work").toSet().intersect(roots(evaluation,"work").toSet()).isEmpty())
        val binding=p.digest(population)
        val inherited=NexusCreatorTraining.componentParentCapacityForJob(c,id,"E09",row.optJSONObject("parent")?.optJSONObject("parentPin"),s)
        val maximum=row.optLong("maximum").takeIf{it>0}?:NexusCreatorSpans.successorMaximum(c.noBackupFilesDir.canonicalFile,id,
            NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir),inherited,s).also{
            row.put("maximum",it);record(c,row,"learning","Prepared exact structural study.",s)
        }
        fun live(){current(c,row,s)}
        val completed=NexusIntegratedExecutables.learningLease(c,profile){
            NexusPhoneBudget.exclusive(c,s){NexusCreatorDrafts(c,id).exclusive draft@{
                fun enrollment(q:JSONObject)=NexusLibraryLearningExecution.checkEnrollment(q,id,profile,binding,maximum,train)
                val stored=NexusCreatorTraining.committedLibraryComponent(c,id,s,::enrollment)
                if(stored?.progress?.optBoolean("complete")==true)return@draft true
                val request=if(stored==null)NexusCreatorStructureLab.course(training,id,binding,s).also{
                    it.getJSONObject("authority").put("maximumStorageBytes",maximum)
                    row.optJSONObject("parent")?.optJSONObject("parentPin")?.let{old->
                        it.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                            .put("componentCreatorParent",JSONObject().put("job",old.getString("job"))
                                .put("requestSha256",old.getString("requestSha256")).put("checkpointSha256",old.getString("checkpointSha256")))
                    }
                }else null
                NexusLessonCustody.enroll(c,s){
                    live()
                    NexusVisualLessonVault.enforceBoundaries(c,train.toSet(),hold.toSet(),s)
                    NexusCreatorPersonalVault.enforceBoundaries(c,train.toSet(),hold.toSet(),s)
                    NexusNativeHost.initialize(c)
                    fun reserve()=NexusPhoneBudget.beforeSlice(c,s,id,maximum,inherited)
                    if(stored==null)NexusCreatorTraining.advanceLibraryComponent(c,checkNotNull(request),s,::live,::reserve){}
                    else NexusCreatorTraining.continueLibraryComponent(c,stored.cursor,s,::live,::reserve,::enrollment){}
                }
                val next=checkNotNull(NexusCreatorTraining.committedLibraryComponent(c,id,s,::enrollment)?.progress)
                record(c,row,"learning","Native structure updates: "+next.getInt("step")+"/"+next.getInt("steps"),s)
                next.getBoolean("complete")
            }}
        }
        if(!completed)return true
        record(c,row,"testing","Testing independently authored structural records.",s)
        val q=NexusCreatorStructureLab.course(evaluation,UUID.nameUUIDFromBytes(p.utf8("$id/holdout")).toString(),binding,s)
        val sealed=JSONObject().put("schema","asterion.local-laboratory-holdout/1").put("profile",profile)
            .put("authority",JSONObject().put("partition","sealed").put("learningAllowed",false).put("sealedTruth",true).put("originals",JSONArray(hold)))
            .put("samples",q.getJSONArray("samples"))
        val tested=NexusPhoneBudget.exclusive(c,s){NexusCreatorDrafts(c,id).exclusive{NexusCreatorTraining.evaluateLaboratory(c,id,sealed,s)}}
        val previous=row.optJSONObject("parent")?.optString("job")?.takeIf{it.isNotBlank()}
        val parentTest=previous?.let{old->NexusPhoneBudget.exclusive(c,s){NexusCreatorDrafts(c,old).exclusive{
            NexusCreatorTraining.evaluateLaboratory(c,old,sealed,s)
        }}}
        val improved=beneficial(parentTest?.getJSONArray("after")?:tested.getJSONArray("before"),tested.getJSONArray("after"))
        row.put("comparison",tested).put("componentImproved",improved)
        if(improved){
            val terminal=NexusCreatorDrafts(c,id).exclusive{NexusCreatorTraining.creatorStructureTerminal(c,id,s)}
            publishAccepted(c,row,s,JSONObject().put("lab",id).put("job",id)
                .put("comparison",p.digest(tested)).put("population",binding).put("parentPin",terminal)
                .put("learned",JSONArray((learned+(0 until training.length()).mapNotNull{training.getJSONObject(it).optString("fileSha256").takeIf(p.sha::matches)}).sorted()))
                .apply{row.optJSONObject("parent")?.optJSONArray("fullPairLearned")?.let{put("fullPairLearned",it)}})
        }
        row.put("structureCompleted",true)
        record(c,row,"learning",if(improved)"Structural continuation improved independently. Starting full Creator acquisition."
            else "Previous tested structure component retained. Starting full Creator acquisition.",s)
        return true
    }
    @Synchronized private fun nextCreatorRound(c:Context,row:JSONObject,campaign:String,s:CancellationSignal){
        current(c,row,s)
        val successor=JSONObject().put("schema","nexus.self-training/1").put("id",UUID.randomUUID().toString()).put("profile","E09")
            .put("requestedAt",row.getLong("requestedAt")).put("creatorCampaign",campaign).put("creatorRound",Math.addExact(row.optInt("creatorRound",0),1))
            .put("previousLab",row.getString("id")).put("structureCompleted",true).put("phase","queued")
            .put("message","Continuing the full constructor with more independently verified Knowledge outputs.")
            .put("creatorFutureEnabled",status(c,"E09")?.optBoolean("creatorFutureEnabled")==true)
        inheritLocalPolicy(row,successor)
        for(field in listOf("creatorAutoEvidenceSha","creatorAutoEvidenceNamespace","creatorAutoEvidenceRevision","creatorAutoTaxonomyFamily","creatorAutoTaxonomyTerm","creatorFreshSourceCourse"))row.opt(field)?.let{successor.put(field,it)}
        NexusPhoneReview.loadLocal(accepted(c,"E09"))?.let{successor.put("parent",it)}
        row.optJSONObject("nextCorrectiveFocus")?.let{successor.put("creatorDiagnostic",it)}
        NexusPhoneReview.saveLocal(AtomicFile(File(directory(c,row.getString("id")),"round-result.signed")),row)
        save(c,"E09",successor)
        try{schedule(c,successor)}catch(error:Exception){
            if(status(c,"E09")?.optString("id")==successor.getString("id"))save(c,"E09",row)
            throw error
        }
    }
    private fun voice(c:Context,row:JSONObject,s:CancellationSignal):Boolean{
        val profile="E06";val id=row.getString("id");val dir=directory(c,id)
        val prior=row.optJSONObject("parent")
        val studio=row.optString("capacityEdition")=="nexus.voice.studio48k.v3"||
            prior?.optString("capacityEdition")=="nexus.voice.studio48k.v3"||
            (prior==null&&!row.has("population"))
        val spectral=studio&&(row.optString("acousticEdition")=="spectral/1"||prior?.optString("acousticEdition")=="spectral/1"||
            (prior==null&&!row.has("population")&&!row.has("capacityEdition")))
        if(studio&&!row.has("capacityEdition")){
            row.put("capacityEdition","nexus.voice.studio48k.v3")
            if(spectral)row.put("acousticEdition","spectral/1")
            record(c,row,"preparing",if(spectral)"Direct studio spectral and articulation construction selected" else "Direct studio acoustic construction selected",s)
        }
        val studioTemplate=if(studio)c.assets.open(if(spectral)"asterion/voice-studio-spectral-lab.json" else "asterion/voice-studio-acoustic-lab.json").use{stream->
            val bytes=stream.readBytes()
            val expected=if(spectral)"698d63239a176a6ed7a1afb7c2133659ac3d3664471d16161e83dd9c4616c36f" else "282a28ae45caff9b99938d1d0cd1b04a81a717dca5f272005b4eed8179d07ee7"
            require(bytes.size==(if(spectral)474967 else 221258)&&p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))==expected)
            JSONObject(bytes.toString(Charsets.UTF_8))
        }else null
        val seen=prior?.optJSONArray("learned")?.let{a->(0 until a.length()).map(a::getString).toSet()}.orEmpty()
        val campaign=row.optString("voiceCampaign",id)
        val population=row.optJSONObject("population")?:NexusSelfTrainingCoverage(c).use{coverage->
            coverage.mark(campaign,seen,true) // preserve exact older accepted receipts
            NexusVoiceLabDataset.population(c,dir,id,{sha->coverage.excluded(campaign,sha)},s)
        }.also{
            row.put("population",it);record(c,row,"preparing",if(!it.isNull("correctiveFocus")&&it.has("correctiveFocus"))
                "Independent corrective acoustic exercises selected from delivered deficiencies." else "Verified acoustic exercises and own outputs retained",s)
        }
        val corrective=population.optString("correctiveFocus").takeUnless{population.isNull("correctiveFocus")||it.isBlank()}
        val witnesses=population.optJSONArray("correctiveWitnesses")
        val witnessRoots=if(witnesses==null)emptyList()else (0 until witnesses.length()).map{witnesses.getJSONObject(it)}
            .filter{NexusVoiceLabFeedback.knownFailure(it.getJSONObject("delivery"))}.map{it.getString("sha256")}
        require(witnessRoots.all(p.sha::matches))
        if(row.optInt("voiceRound",0)>0&&population.optInt("ownOutputCount")==0&&population.optInt("publicSpeechFit")==0&&corrective==null){
            NexusSelfTrainingCoverage(c).use{it.finish(campaign)}
            val phonetic=population.optJSONObject("correctiveRoles")?.optInt("phonology/acoustic-alignment",0)?:0
            record(c,row,"complete",if(phonetic>0)"The last tested acoustic component is retained. Remaining articulation discrepancies need separately observed phonetic evidence, not generated audio as truth."
                else "All available verified Voice outputs have been processed. The last independently improved component is retained.",s)
            return false
        }
        val training=population.getJSONArray("construction");val evaluation=population.getJSONArray("sealed")
        val roots=(0 until training.length()).map{training.getJSONObject(it).getString("sha256")}
        val holdout=(0 until evaluation.length()).map{evaluation.getJSONObject(it).getString("sha256")}
        require(roots.toSet().intersect(holdout.toSet()).isEmpty()&&seen.intersect(holdout.toSet()).isEmpty())
        NexusSelfTrainingCoverage(c).use{coverage->require(holdout.none{coverage.excluded(campaign,it)})}
        fun workGroups(a:JSONArray)= (0 until a.length()).map{a.getJSONObject(it).getString("work")}.toSet()
        require(workGroups(training).intersect(workGroups(evaluation)).isEmpty())
        val binding=p.digest(population)
        val inherited=NexusCreatorTraining.componentParentCapacityForJob(c,id,"E06",prior?.optJSONObject("parent"),s)
        val maximum=row.optLong("maximum").takeIf{it>0}?:NexusCreatorSpans.successorMaximum(c.noBackupFilesDir.canonicalFile,id,
            NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir),inherited,s).also{
            if(studioTemplate!=null&&it<NexusVoiceLibraryFoundation.minimumStorage(studioTemplate))throw NexusCreatorSpans.StorageUnavailable()
            row.put("maximum",it);record(c,row,"learning","Exact acoustic training scope retained",s)
        }
        fun live(){current(c,row,s)}
        fun course(bank:JSONArray,bankId:String):JSONObject{
            val course=NexusCreatorCurriculum(bankId,"E06",binding,bank.length(),studioTemplate)
            for(i in 0 until bank.length()){
                live();val sample=bank.getJSONObject(i);val file=NexusVoiceLabDataset.open(c,dir,sample,s)
                val sha=sample.getString("sha256")
                course.add(sha){count,emit->NexusVoiceAcousticInput.captureFile(c,file,sha,sample.getLong("bytes"),course,count,s,::live,emit,observeIdentity=false)}
            }
            return course.request()
        }
        val completed=NexusIntegratedExecutables.learningLease(c,profile){
            NexusPhoneBudget.exclusive(c,s){NexusCreatorDrafts(c,id).exclusive draft@{
                fun enrollment(q:JSONObject)=NexusLibraryLearningExecution.checkEnrollment(q,id,profile,binding,maximum,roots)
                val stored=NexusCreatorTraining.committedLibraryComponent(c,id,s,::enrollment)
                if(stored?.progress?.optBoolean("complete")==true)return@draft true
                val request=if(stored==null){
                    course(training,id).also{q->
                        q.getJSONObject("authority").put("maximumStorageBytes",maximum)
                        NexusCreatorTraining.acousticTopology(q)
                        prior?.optJSONObject("parent")?.let{old->
                            val source=q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                            source.put("componentAcousticParent",old)
                            if(spectral&&corrective!=null&&witnesses!=null)source.put("voiceAcousticCorrection",JSONObject()
                                .put("policy","asterion.voice-acoustic-continuation-correction/1").put("focus",corrective)
                                .put("evidenceDigest",p.digest(JSONObject().put("witnesses",witnesses).put("focus",corrective))))
                        }
                    }
                }else null
                NexusLessonCustody.enroll(c,s){
                    live()
                    NexusVisualLessonVault.enforceBoundaries(c,roots.toSet(),holdout.toSet(),s)
                    NexusCreatorPersonalVault.enforceBoundaries(c,roots.toSet(),holdout.toSet(),s)
                    NexusNativeHost.initialize(c)
                    fun reserve()=NexusPhoneBudget.beforeSlice(c,s,id,maximum,inherited)
                    if(stored==null)NexusCreatorTraining.advanceLibraryComponent(c,checkNotNull(request),s,::live,::reserve){}
                    else NexusCreatorTraining.continueLibraryComponent(c,stored.cursor,s,::live,::reserve,::enrollment){}
                }
                val next=checkNotNull(NexusCreatorTraining.committedLibraryComponent(c,id,s,::enrollment)?.progress)
                record(c,row,"learning","Native acoustic parameter updates: "+next.getInt("step")+"/"+next.getInt("steps"),s)
                next.getBoolean("complete")
            }}
        }
        if(!completed)return true
        record(c,row,"testing","Comparing the acquired acoustic component with independent sealed exercises",s)
        val hold=NexusPhoneBudget.exclusive(c,s){course(evaluation,UUID.nameUUIDFromBytes(p.utf8("$id/holdout")).toString())}
        val sealedBank=JSONObject().put("schema","asterion.local-laboratory-holdout/1").put("profile","E06")
            .put("authority",JSONObject().put("partition","sealed").put("learningAllowed",false).put("sealedTruth",true).put("originals",JSONArray(holdout)))
            .put("samples",hold.getJSONArray("samples"))
        val tested=NexusPhoneBudget.exclusive(c,s){NexusCreatorDrafts(c,id).exclusive{NexusCreatorTraining.evaluateLaboratory(c,id,sealedBank,s)}}
        val parentTest=prior?.optJSONObject("parent")?.let{previous->
            NexusPhoneBudget.exclusive(c,s){NexusCreatorDrafts(c,previous.getString("job")).exclusive{
                NexusCreatorTraining.evaluateLaboratory(c,previous.getString("job"),sealedBank,s)
            }}
        }
        // A weighted overall loss must not hide a regression in the
        // independently observed quiet spectral bands, dynamics or local
        // articulation. Compare each actual objective across the same sealed
        // examples, in addition to the existing per-example test.
        val expressiveImprovement=if(spectral){
            val current=tested.getJSONObject("objectiveReadback")
            val previous=parentTest?.getJSONObject("objectiveReadback")
            fun objectives(row:JSONObject,port:String):JSONObject{
                require(row.getString("policy")=="asterion.independent-studio-spectral-readback/1"&&
                    row.getBoolean("targetsIndependentlyMeasured")&&!row.getBoolean("claimsCanonicalIdentity")&&
                    !row.getBoolean("claimsPronunciation")&&!row.getBoolean("claimsProfessionalVocalQuality"))
                return row.getJSONObject(port)
            }
            val before=if(previous==null)objectives(current,"before")else objectives(previous,"after")
            val after=objectives(current,"after");val keys=after.keys().asSequence().sorted().toList()
            require(keys.size==13&&before.keys().asSequence().toSet()==keys.toSet())
            fun totals(row:JSONObject):JSONArray=JSONArray(keys.map{key->
                val values=row.getJSONArray(key)
                require(values.length()==tested.getJSONArray("after").length())
                val numbers=(0 until values.length()).map(values::getDouble)
                require(numbers.all{it.isFinite()&&it>=0.0})
                numbers.sum()
            })
            beneficial(totals(before),totals(after))
        }else true
        val publicSpeech=NexusNeutralVoiceDataset.qualification(evaluation,parentTest?.getJSONArray("after")?:tested.getJSONArray("before"),tested.getJSONArray("after"))
        if(publicSpeech!=null)row.put("publicSpeechComparison",publicSpeech)
        val approved=beneficial(parentTest?.getJSONArray("after")?:tested.getJSONArray("before"),tested.getJSONArray("after"))&&expressiveImprovement&&
            (publicSpeech==null||publicSpeech.getBoolean("improved"))
        row.put("comparison",tested).put("componentImproved",approved)
        if(spectral)row.put("independentSpectralObjectivesImproved",expressiveImprovement)
        if(approved){
            val terminal=NexusCreatorDrafts(c,id).exclusive{NexusCreatorTraining.acousticTerminal(c,id,s)}
            val acceptedRow=JSONObject().put("lab",id).put("parent",NexusVoiceIntake.Parent.read(terminal).wire())
                .put("learned",JSONArray(roots)).put("comparison",p.digest(tested))
                .apply{if(studio)put("capacityEdition","nexus.voice.studio48k.v3");if(spectral)put("acousticEdition","spectral/1")}
            publishAccepted(c,row,s,acceptedRow)
        }
        NexusSelfTrainingCoverage(c).use{
            it.mark(campaign,roots,approved)
            // Failed outputs only selected independent corrective evidence.
            // Mark attempted for this campaign, never accepted as learning.
            it.mark(campaign,witnessRoots,false)
        }
        if(population.optBoolean("remainingOwnOutputs")){
            nextVoiceRound(c,row,campaign,s)
            return false // successor owns its own signed journal and worker
        }
        NexusSelfTrainingCoverage(c).use{it.finish(campaign)}
        record(c,row,"complete",if(approved)"Acoustic component improved on independent tested sources. Ready for compatible full Voice learning; identity and pronunciation are not certified."
            else "Candidate did not improve the independent acoustic tests. Kept the previous component.",s)
        return false
    }
    @Synchronized private fun nextVoiceRound(c:Context,row:JSONObject,campaign:String,s:CancellationSignal){
        current(c,row,s)
        val successor=JSONObject().put("schema","nexus.self-training/1").put("id",UUID.randomUUID().toString()).put("profile","E06")
            .put("requestedAt",row.getLong("requestedAt")).put("voiceCampaign",campaign).put("voiceRound",Math.addExact(row.optInt("voiceRound",0),1))
            .put("previousLab",row.getString("id")).put("phase","queued").put("message","Continuing with the next verified Voice outputs using the independently tested parent.")
        inheritLocalPolicy(row,successor)
        NexusPhoneReview.loadLocal(accepted(c,"E06"))?.let{successor.put("parent",it)}
        // Preserve the full actual test/comparison before replacing the
        // small live status. The native journal and signed bank also remain.
        NexusPhoneReview.saveLocal(AtomicFile(File(directory(c,row.getString("id")),"round-result.signed")),row)
        save(c,"E06",successor)
        try{schedule(c,successor)}catch(error:Exception){
            if(status(c,"E06")?.optString("id")==successor.getString("id"))save(c,"E06",row)
            throw error
        }
    }
    internal fun beneficial(before:JSONArray,after:JSONArray)=NexusLabTestDecision.beneficial(before,after)
    /** Full Voice acquisition can inherit only a genuinely tested component,
     * not a raw generated recording or an arbitrary model checkpoint. */
    fun acousticFoundation(c:Context,s:CancellationSignal,studio:Boolean=false):NexusVoiceIntake.Parent?{
        val row=NexusPhoneReview.loadLocal(accepted(c,"E06"))?:return null
        if((row.optString("capacityEdition")=="nexus.voice.studio48k.v3")!=studio)return null
        val parent=NexusVoiceIntake.Parent.read(row.getJSONObject("parent"))
        NexusCreatorDrafts(c,parent.job).exclusive{
            val actual=NexusCreatorTraining.acousticTerminal(c,parent.job,s)
            require(actual.getString("requestSha256")==parent.request&&actual.getString("checkpointSha256")==parent.checkpoint)
        }
        return parent
    }
}

class NexusSelfTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val profile=inputData.getString("profile")?:return Result.failure()
        val id=inputData.getString("lab")?:return Result.failure()
        val opening=NexusSelfTraining.workerOpening(c,profile,id)?:return Result.success()
        if(opening.automatic&&!NexusInitiativePower.intensiveReady(c))return Result.retry()
        val owner=opening.owner
        if(owner!=null&&!owner.permits(c))return Result.retry()
        val power=if(opening.automatic)NexusInitiativePower.watch(c,signal)else null
        val authorityWatch=if(owner!=null)Thread({
            try{while(!signal.isCanceled&&!Thread.currentThread().isInterrupted){
                if(!owner.permits(c)){signal.cancel();break}
                Thread.sleep(250L)
            }}catch(_:InterruptedException){ }
            catch(_:Exception){signal.cancel()}
        },"nexus-learning-objective").apply{isDaemon=true;start()}else null
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,id,profile))}
            signal.throwIfCanceled()
            val deadline=android.os.SystemClock.elapsedRealtime()+6*60_000
            var pending=NexusSelfTraining.advance(c,profile,id,signal)
            while(pending&&!isStopped&&android.os.SystemClock.elapsedRealtime()<deadline){
                Thread.sleep(800);pending=NexusSelfTraining.advance(c,profile,id,signal)
            }
            if(!pending&&!isStopped&&profile=="E09")NexusCreatorAutoStudy.wake(c,signal)
            if(pending&&!isStopped)Result.retry()else Result.success()
        }catch(_:OperationCanceledException){learning.reason()?.let{NexusSelfTraining.retrying(c,profile,id,it)};Result.retry()}
        catch(e:Exception){
            if(isStopped||signal.isCanceled){learning.reason()?.let{NexusSelfTraining.retrying(c,profile,id,it)};Result.retry()}
            else if(NexusSelfTraining.temporaryFailure(e)){
                NexusSelfTraining.retrying(c,profile,id,e.message?: "Temporary learning interruption.")
                Result.retry()
            }else{
                NexusSelfTraining.failure(c,profile,id,e.message?: "Local laboratory unavailable")
                Result.success()
            }
        }
        catch(_:LinkageError){NexusSelfTraining.failure(c,profile,id,"Install the matching native runtime to resume this laboratory.");Result.success()}
        finally{learning.close();power?.close();authorityWatch?.interrupt()}
    }
}
class NexusLocalScheduledTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    override fun doWork():Result{
        val profile=inputData.getString("profile")?:return Result.failure()
        return try{NexusSelfTraining.startScheduled(applicationContext,profile);Result.success()}
        catch(_:Exception){Result.retry()}
    }
}
@Composable internal fun NexusSelfTrainingAction(host:Activity,profile:String,account:String,onClose:()->Unit){
    var status by remember{mutableStateOf<JSONObject?>(null)}
    var error by remember{mutableStateOf("")}
    var library by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(profile){
        try{
            withContext(Dispatchers.IO){NexusSelfTraining.begin(host.applicationContext,profile)}
            while(true){status=withContext(Dispatchers.IO){NexusSelfTraining.status(host.applicationContext,profile)};if(status?.optString("phase") in setOf("complete","blocked","paused"))break;delay(1000)}
        }catch(cancel:CancellationException){throw cancel}
        catch(e:Exception){error=e.message?:"Laboratory could not start"}
    }
    if(library){when(profile){"E03"->NexusGeometryTrainAction(host,account,onClose);"E04"->NexusAnimationTrainAction(host,account,onClose)
        "E07"->NexusWritingTrainAction(host,account,onClose)
        "E05"->NexusSoundTrainAction(host,account,onClose)
        else->NexusVoiceTrainAction(host,account,onClose)}
    }else AlertDialog(onDismissRequest=onClose,title={Text(when(profile){"E03"->"Train Geometry";"E04"->"Train Animation locally";"E09"->"Train File Creator";"E07"->"Train Writing locally";"E05"->"Train Music locally";else->"Train Voice"})},
        text={Text(error.ifBlank{status?.optString("message")?:"Starting local independent laboratory…"})},
        confirmButton={TextButton(onClick=onClose){Text(if(status?.optString("phase") in setOf("complete","blocked","paused"))"Close" else "Continue in background")}},
        dismissButton={
            if(profile=="E09")TextButton(onClick={scope.launch{withContext(Dispatchers.IO){NexusSelfTraining.pause(host.applicationContext,profile)};onClose()}}){Text("Pause")}
            else TextButton(onClick={scope.launch{withContext(Dispatchers.IO){NexusSelfTraining.pause(host.applicationContext,profile)};library=true}}){Text("Use Library instead")}
        })
}
