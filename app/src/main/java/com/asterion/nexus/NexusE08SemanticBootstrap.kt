package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONArray
import org.json.JSONObject

/** Existing observed lessons, not a newly inferred semantic corpus. The
 * owner's normal Train action authorizes this private study; a full
 * independently evaluated/signature-authorized edition remains separate. */
internal object NexusE08SemanticBootstrap {
    private val p=NexusCorpusProtocol
    private const val PREF="nexus-e08-semantic-bootstrap-v1"
    private const val WORK="nexus-e08-semantic-bootstrap"
    private val lock=Any()
    private const val CONTEXT="Study exact owner-authored E08 observations paired with the unchanged authorized Library original."
    private fun preferences(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun authority(c:Context)=c.packageName+".e08-semantic-original"
    private fun uri(c:Context,original:StandaloneRuntime.E08SemanticOriginal)=Uri.Builder().scheme("content").authority(authority(c))
        .appendPath(original.imageId.toString()).appendPath(original.sha).appendPath(original.bytes.toString()).build()
    fun ownsOriginal(c:Context,value:Uri)=value.scheme=="content"&&value.encodedAuthority==authority(c)
    private fun original(c:Context,value:Uri):StandaloneRuntime.E08SemanticOriginal{
        require(ownsOriginal(c,value)&&value.pathSegments.size==3&&value.query==null&&value.fragment==null)
        val s=value.pathSegments
        return StandaloneRuntime.E08SemanticOriginal(s[0].toInt(),s[1],s[2].toLong()).also{
            require(it.imageId>0&&p.sha.matches(it.sha)&&it.bytes in 1..NexusRecognitionIntake.IMAGE_LIMIT.toLong()&&uri(c,it)==value)
        }
    }
    fun readOriginal(c:Context,value:Uri,signal:CancellationSignal)=StandaloneRuntime.readE08SemanticOriginal(
        original(c,value),NexusRecognitionIntake.IMAGE_LIMIT.toLong(),signal)
    fun current(c:Context,value:Uri)=StandaloneRuntime.e08SemanticOriginalCurrent(original(c,value))
    private data class Pairing(val image:Uri,val sheet:Uri,val sha:String)
    private fun row(pair:Pairing)=JSONObject().put("image",pair.image.toString()).put("sheet",pair.sheet.toString()).put("sha",pair.sha)
    private fun read(c:Context,value:JSONObject):Pairing{
        val image=Uri.parse(value.getString("image"));val sheet=Uri.parse(value.getString("sheet"))
        val sha=value.getString("sha")
        require(original(c,image).sha==sha&&NexusPrivateRecognitionObservations.owns(c,sheet)&&sheet.pathSegments.getOrNull(1)==sha)
        return Pairing(image,sheet,sha)
    }
    data class Survey(val study:List<JSONObject>,val reserved:JSONObject?,val missing:Int,val conflicting:Int,
                                          val apertures:Long,val completeSheets:Int){
        fun message():String=buildString{
            append("${study.size} eligible complete owner-observed Library lessons.")
            if(reserved!=null)append(" One distinct original reserved before current acquisition for later evaluation. Independence and actual calibration still require verification.")
            else append(" No separate complete original verified as untouched by the current acquisition.")
            if(missing>0)append(" $missing complete lessons have no currently verified Library original within the existing signed acquisition-page grant.")
            if(conflicting>0)append(" $conflicting originals have several saved observation versions; select the intended sheet rather than guessing.")
            if(apertures>0)append(" $apertures reviewed originals supply partial semantic aperture evidence, not complete independently observed masks, boxes, landmarks and decoder observations.")
            if(study.isEmpty())append(" Optional personally observed regional lessons are not available. Ordinary pixel and publisher-positive learning proceeds independently; complete regional accuracy remains to be demonstrated.")
        }
    }
    fun survey(c:Context,signal:CancellationSignal):Survey{
        val ready=ArrayList<Pairing>();var missing=0;var conflicting=0
        val authored=NexusPrivateRecognitionObservations.authored(c,signal)
        for((sha,sheets) in authored){
            signal.throwIfCanceled()
            if(sheets.size!=1){conflicting++;continue}
            val src=StandaloneRuntime.e08SemanticOriginal(sha,NexusRecognitionIntake.IMAGE_LIMIT.toLong())
            if(src==null){missing++;continue}
            try{
                NexusVisualLessonVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
                NexusCreatorPersonalVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();missing++;continue}
            ready.add(Pairing(uri(c,src),sheets.single(),sha))
        }
        // Reserving a distinct original before an initial raw pass supplies
        // an evaluation candidate only. It cannot establish independent
        // identity calibration or prove that another work is not a variant.
        val held=if(ready.size>1&&NexusIntegratedExecutables.acquisition(c,"E08")==null&&NexusE08VisualTraining.canReserveHoldout(c))
            ready.sortedBy{p.digest("e08-held:"+it.sha)}.firstOrNull{
                if(NexusE08VisualTraining.wasStudied(c,it.sha))false else try{
                    NexusVisualLessonVault.enforceBoundaries(c,emptySet(),setOf(it.sha),signal)
                    NexusCreatorPersonalVault.enforceBoundaries(c,emptySet(),setOf(it.sha),signal)
                    true
                }catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();false}
            } else null
        return Survey(ready.filter{it!=held}.sortedBy{it.sha}.map(::row),held?.let(::row),missing,conflicting,
            StandaloneRuntime.e08ReviewedApertureOriginalCount(),authored.size)
    }
    private fun plan(c:Context)=preferences(c).getString("plan",null)?.let(::JSONObject)
    private fun persist(c:Context,plan:JSONObject)=check(preferences(c).edit().putString("plan",plan.toString()).commit())
    fun reserved(c:Context,sha:String):Boolean=plan(c)?.optJSONObject("held")?.optString("sha")==sha
    fun status(c:Context):String?=plan(c)?.optString("message")
    /** An explicit later manually approved study of a reserved original
     * is legal. It invalidates the planned holdout instead of falsely
     * retaining an independence claim or blocking the owner's training. */
    fun invalidateReservationForStudy(c:Context,roots:Set<String>)=synchronized(lock){
        val old=plan(c)?:return@synchronized
        val reserved=old.optJSONObject("held")?.optString("sha")?:return@synchronized
        if(reserved in roots)persist(c,old.put("held",JSONObject.NULL).put("evaluationReservationInvalidated",true))
    }
    fun running(c:Context)=plan(c)?.optBoolean("running")==true
    fun pending(c:Context)=plan(c)?.let{it.getInt("next")<it.getJSONArray("study").length()}==true
    /** Exact owner action freezes the selection before raw acquisition.
     * A retained ongoing plan is resumed, never replaced by a new survey. */
    fun approve(c:Context,survey:Survey,signal:CancellationSignal)=synchronized(lock){
        signal.throwIfCanceled()
        val old=plan(c)
        if(old!=null&&old.getInt("next")<old.getJSONArray("study").length()){
            persist(c,old.put("running",true));return
        }
        if(survey.study.isEmpty())return
        if(NexusIntegratedExecutables.acquisition(c,"E08")!=null){
            // Existing manually acquired checkpoints require their original
            // retained approval; do not silently replace that learning.
            return
        }
        val actual=survey.study.map{read(c,it)}
        require(actual.map{it.sha}.distinct().size==actual.size&&actual.all{current(c,it.image)})
        survey.reserved?.let{held->
            val exact=read(c,held);require(exact.sha !in actual.map{it.sha}&&current(c,exact.image)&&NexusE08VisualTraining.canReserveHoldout(c)&&!NexusE08VisualTraining.wasStudied(c,exact.sha))
        }
        val maximum=NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir)
        persist(c,JSONObject().put("id",java.util.UUID.randomUUID().toString()).put("study",JSONArray(survey.study))
            .put("held",survey.reserved?:JSONObject.NULL).put("next",0).put("maximum",maximum).put("running",true)
            .put("message","Approved ${actual.size} exact owner-authored lessons. After visual acquisition, semantic learning resumes automatically."))
    }
    fun pause(c:Context):Unit=synchronized(lock){
        val old=plan(c)?:return
        persist(c,old.put("running",false).put("message","Semantic study paused; exact sources and checkpoint retained."))
        WorkManager.getInstance(c).cancelUniqueWork(WORK)
        Unit
    }
    fun enqueue(c:Context,again:Boolean=false,waitForAdmission:Boolean=false){
        val old=plan(c)?:return
        if(!old.getBoolean("running"))return
        val admission=WorkManager.getInstance(c).enqueueUniqueWork(WORK,if(again)ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<NexusE08SemanticBootstrapWorker>().setInputData(workDataOf("id" to old.getString("id")))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true)
                    .setRequiresStorageNotLow(true).build()).build())
        if(waitForAdmission)admission.result.get(30,java.util.concurrent.TimeUnit.SECONDS)
    }
    fun run(c:Context,id:String,signal:CancellationSignal):Boolean{
        val old=plan(c)?.takeIf{it.getString("id")==id&&it.getBoolean("running")}?:return false
        val list=old.getJSONArray("study");val start=old.getInt("next")
        require(start in 0 until list.length())
        fun live():JSONObject{
            signal.throwIfCanceled()
            return checkNotNull(plan(c)).also{require(it.getString("id")==id&&it.getBoolean("running")&&it.getInt("next")==start)}
        }
        fun update(change:(JSONObject)->Unit)=synchronized(lock){
            val state=live()
            change(state);persist(c,state)
        }
        // Do not replace an unapproved native candidate with another batch.
        // Preserve the remainder and resume through the same ordinary Train
        // action once that exact app approval boundary has been resolved.
        val state=NexusIntegratedExecutables.firstUse(c,"E08")
        if(state.trial||state.learning=="learned"){
            update{it.put("running",false).put("message","The retained semantic checkpoint needs the existing preparation/review before the remaining approved lessons can continue. No candidate was replaced.")}
            return false
        }
        // Four complete pairs are the existing authenticated request page
        // transport grouping, never an overall Library or curriculum cap.
        val batch=(start until minOf(start+4,list.length())).map{read(c,list.getJSONObject(it))}
        if(!batch.all{current(c,it.image)}){
            update{it.put("running",false).put("message","A previously approved exact Library original is missing or changed. Restore its current verified source before resuming semantic learning.")}
            return false
        }
        val docs=batch.flatMap{listOf(it.image,it.sheet)}
        live()
        val approved=NexusRecognitionForeground.inspectBatch(c,docs,CONTEXT,signal,old.getLong("maximum"))
        require(approved.pin.wide&&approved.pin.sources.map{it.original}==batch.map{it.sha})
        val result=NexusCreatorTraining.runFull(c,NexusRecognitionForeground.approve(approved,signal),signal){progress->
            update{it.put("message","Semantic lessons ${start+1}–${start+batch.size} of ${list.length()}: $progress")}
        }
        live()
        require(result.getString("profile")=="E08"&&result.getString("job")==approved.pin.job&&result.getString("approvalBinding")==approved.pin.binding&&
            !result.getBoolean("packageCreated")&&!result.getBoolean("qualityVerified")&&!result.getBoolean("accepted"))
        val end=if(result.getBoolean("complete"))start+batch.size else start
        val more=end<list.length()
        update{it.put("next",end).put("running",more).put("message",if(more)
            "Retained $end of ${list.length()} complete semantic lessons; continuing exact acquisition." else
            "Semantic acquisition retained for ${list.length()} owner-observed originals. Independent full recognition calibration and signed production acceptance remain required.")}
        return more
    }
}
class NexusE08SemanticBootstrapWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val id=inputData.getString("id")?:return Result.failure()
        val observer=NexusBackgroundLearningDemand.observe(applicationContext,signal)
        return try{
            observer.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(applicationContext,"semantic-$id","E08"))}
            if(NexusE08SemanticBootstrap.run(applicationContext,id,signal)&&!isStopped)NexusE08SemanticBootstrap.enqueue(applicationContext,true)
            Result.success()
        }catch(_:android.os.OperationCanceledException){if(isStopped)Result.success()else Result.retry()}
        catch(_:Exception){if(isStopped)Result.success()else Result.retry()}
        finally{observer.close()}
    }
}
