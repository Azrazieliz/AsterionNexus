package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.material3.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import androidx.compose.runtime.*
import androidx.work.*
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit

/** Direct E06 Train uses the retained Library catalogue and exact existing
 * native acquisition scopes. A raw track is not evidence of its words,
 * phone alignment, or vocal identity. Never substitute Sound learning or
 * fabricate E06's signed supervision when the actual source is missing. */
internal object NexusVoiceTraining {
    data class Status(val message:String,val pending:Boolean=false,val review:Boolean=false)
    private const val PREF="nexus-voice-training-continuation"
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun key(account:String,name:String)="$account:$name"
    private fun source(c:Context,account:String)=NexusLibraryNativeTraining.exactSource(account,
        NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
    fun status(c:Context,account:String):Status?{
        if(account==SELECTED_LOCAL)return NexusLocalVoiceCurriculum.latest(c)?.let{NexusLocalVoiceCurriculum.status(c,it)}
        val db=prefs(c)
        return db.getString(key(account,"message"),null)?.let{Status(it,db.getBoolean(key(account,"pending"),false),db.getBoolean(key(account,"review"),false))}
    }
    @Synchronized fun begin(c:Context,requested:String,scheduled:Boolean=false,requiredEpoch:String?=null,captureMarker:String?=null):String?{
        val actual=source(c,requested)?:return null;val account=actual.account;val epoch=actual.connectionEpoch.toString()
        if(requiredEpoch!=null&&epoch!=requiredEpoch)return null
        if(scheduled){
            if(!NexusScheduledSourceTraining.enabled(c,"E06",account)||!NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,"E06"))return null
        }else NexusArtworkTrainingSetup.request(c,account,"E06")
        if(!current(c,account,epoch)){
            val editor=prefs(c).edit().putString(key(account,"epoch"),epoch).putString(key(account,"message"),"Checking your Library for retained Voice training…")
                .putBoolean(key(account,"pending"),true).putBoolean(key(account,"review"),false)
            // Every new explicit Train command rechecks the full retained
            // journal once. The marker only avoids redundant readback after
            // each raw acoustic batch in this same continuation.
            if(!scheduled)prefs(c).all.keys.filter{it.startsWith("reviewed-full:")}.forEach(editor::remove)
            check(editor.commit())
        }
        val constraints=Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
            .setRequiredNetworkType(NetworkType.CONNECTED).setRequiresCharging(scheduled).setRequiresDeviceIdle(scheduled)
        val builder=OneTimeWorkRequestBuilder<NexusVoiceTrainingWorker>().setInputData(workDataOf("account" to account,"epoch" to epoch,"captureMarker" to captureMarker))
            .setConstraints(constraints.build())
        if(!scheduled)builder.setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS)
        val work=builder.build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e06-training-$account-$epoch",ExistingWorkPolicy.KEEP,work).result.get(30,TimeUnit.SECONDS)
        return account
    }
    @Synchronized fun pauseCurrent(c:Context,account:String){
        val epoch=prefs(c).getString(key(account,"epoch"),null)?:return
        check(prefs(c).edit().putBoolean(key(account,"pending"),false).putString(key(account,"message"),"Paused; retained source checkpoints remain.").commit())
        WorkManager.getInstance(c).cancelUniqueWork("nexus-e06-training-$account-$epoch")
    }
    fun current(c:Context,account:String,epoch:String)=source(c,account)?.connectionEpoch?.toString()==epoch&&
        prefs(c).getString(key(account,"epoch"),null)==epoch&&status(c,account)?.pending==true
    @Synchronized fun record(c:Context,account:String,epoch:String,result:Status){
        if(prefs(c).getString(key(account,"epoch"),null)!=epoch||!prefs(c).getBoolean(key(account,"pending"),false))return
        check(prefs(c).edit().putString(key(account,"message"),result.message).putBoolean(key(account,"pending"),result.pending)
            .putBoolean(key(account,"review"),result.review).commit())
    }
    /** The exact previously reviewed local recordings are another real
     * native route. There is no need to reopen each document at every slice. */
    const val LOCAL="local-reviewed-voice"
    fun retainedLocal(c:Context,signal:CancellationSignal)=NexusAudioStudySelection.load(c,"E06",signal)
    @Synchronized fun beginLocal(c:Context,signal:CancellationSignal):String?{
        val retained=retainedLocal(c,signal)?:return null
        val review=NexusVoiceForeground.reopenReview(c,retained,signal)
        require(review.pin.job==retained.job&&review.pin.binding==retained.binding)
        check(prefs(c).edit().putString(key(LOCAL,"epoch"),retained.binding).putString(key(LOCAL,"message"),"Reopening exact reviewed vocal recordings…")
            .putBoolean(key(LOCAL,"pending"),true).putBoolean(key(LOCAL,"review"),false).commit())
        val work=OneTimeWorkRequestBuilder<NexusVoiceLocalTrainingWorker>().setInputData(workDataOf("job" to retained.job,"binding" to retained.binding))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e06-reviewed-"+retained.job,ExistingWorkPolicy.KEEP,work).result.get(30,TimeUnit.SECONDS)
        return LOCAL
    }
    fun localCurrent(c:Context,binding:String)=prefs(c).getString(key(LOCAL,"epoch"),null)==binding&&status(c,LOCAL)?.pending==true
    const val ACOUSTIC="local-acoustic-voice"
    fun acousticCurrent(c:Context,address:String)=prefs(c).getString(key(ACOUSTIC,"epoch"),null)==address&&status(c,ACOUSTIC)?.pending==true
    @Synchronized fun beginAcoustic(c:Context,signal:CancellationSignal):String?{
        if(!NexusLibraryLearningExecution.supports("E06"))return null
        val candidates=NexusLibraryLearningApproval.active(c,"E06",signal).verified.filter{
            NexusLibraryLearningExecution.status(c,it.approvalSha256,signal)?.complete!=true
        }
        val selected=candidates.singleOrNull()?:return null
        val id=selected.approvalSha256
        check(prefs(c).edit().putString(key(ACOUSTIC,"epoch"),id).putString(key(ACOUSTIC,"message"),"Training actual Library acoustic observations…")
            .putBoolean(key(ACOUSTIC,"pending"),true).putBoolean(key(ACOUSTIC,"review"),false).commit())
        val work=OneTimeWorkRequestBuilder<NexusVoiceAcousticTrainingWorker>().setInputData(workDataOf("approval" to id))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e06-acoustic-"+id,ExistingWorkPolicy.KEEP,work).result.get(30,TimeUnit.SECONDS)
        return ACOUSTIC
    }
    const val SELECTED_LOCAL="local-selected-voice-course"
    private fun enqueueSelected(c:Context,id:String){
        val work=OneTimeWorkRequestBuilder<NexusLocalVoiceCurriculumWorker>().setInputData(workDataOf("course" to id))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e06-selected-local-$id",ExistingWorkPolicy.KEEP,work).result.get(30,TimeUnit.SECONDS)
    }
    fun beginSelected(c:Context,uris:List<Uri>,signal:CancellationSignal):String{
        val id=NexusLocalVoiceCurriculum.start(c,uris,signal);enqueueSelected(c,id);return SELECTED_LOCAL
    }
    fun resumeSelected(c:Context):String?{
        val id=NexusLocalVoiceCurriculum.latest(c)?:return null
        if(!NexusLocalVoiceCurriculum.current(c,id))return null
        enqueueSelected(c,id);return SELECTED_LOCAL
    }
    /** The ordinary Train command reuses the already owner-reviewed full
     * course without asking for the same three documents again. Keep its
     * signed identity and optimizer cursor; never replace it with a raw
     * acoustic journal or silently extend the previous source authority. */
    private fun reviewedCompleteKey(saved:NexusAudioStudySelection.Saved)="reviewed-full:${saved.job}:${saved.binding}"
    private fun reviewedComplete(c:Context,saved:NexusAudioStudySelection.Saved)=prefs(c).getBoolean(reviewedCompleteKey(saved),false)
    private fun retainReviewedComplete(c:Context,saved:NexusAudioStudySelection.Saved){
        require(prefs(c).edit().putBoolean(reviewedCompleteKey(saved),true).commit())
    }
    internal fun runReviewed(c:Context,saved:NexusAudioStudySelection.Saved,signal:CancellationSignal,
                             current:()->Unit,progress:(String)->Unit):Status{
        current();val review=NexusVoiceForeground.reopenReview(c,saved,signal)
        require(review.pin.job==saved.job&&review.pin.binding==saved.binding)
        val intake=review.start(signal)
        // A verified terminal lesson is not a new training request. This
        // matters when a previous run already staged its private candidate:
        // do not reopen the optimizer or overwrite that pending comparison.
        if(NexusCreatorTraining.reviewedAudioStep(c,saved,signal)==NexusCreatorTraining.reviewedAudioTerminal(c,saved,signal)){
            val checkpoint=NexusCreatorDrafts(c,saved.job).exclusive{
                checkNotNull(NexusCreatorTraining.fullTerminal(c,saved.job,"E06",signal)).also{
                    require(it.profile=="E06"&&it.job==saved.job&&it.approval==saved.binding)
                }
            }
            val acquired=NexusIntegratedExecutables.acquisition(c,"E06")
            if(acquired?.optString("job")==saved.job&&acquired.getString("checkpointSha256")==checkpoint.checkpointSha&&
                !NexusIntegratedExecutables.isCurrentCheckpoint(c,"E06",checkpoint.checkpointSha)){
                current();NexusIntegratedExecutables.learningLease(c,"E06"){
                    val live=NexusIntegratedExecutables.acquisition(c,"E06")
                    if(live?.optString("job")==saved.job&&live.getString("checkpointSha256")==checkpoint.checkpointSha)
                        NexusIntegratedLearning.completed(c,"E06",signal)
                }
            }
            intake.recheck(c,signal);current();retainReviewedComplete(c,saved)
            return Status("Full native Voice learning checkpoint retained; production quality still requires evaluation.")
        }
        val result=NexusCreatorTraining.runFull(c,intake,signal){message->current();progress(message)}
        require(result.getString("profile")=="E06"&&result.getString("job")==saved.job&&result.getString("approvalBinding")==saved.binding)
        current()
        if(!result.getBoolean("complete"))return Status("Retained full Voice learning step ${result.getInt("step")}; continuing the same originals…",pending=true)
        NexusCreatorDrafts(c,saved.job).exclusive{
            val checkpoint=checkNotNull(NexusCreatorTraining.fullTerminal(c,saved.job,"E06",signal))
            require(checkpoint.profile=="E06"&&checkpoint.job==saved.job&&checkpoint.approval==saved.binding&&
                checkpoint.requestSha==result.getString("requestSha256")&&checkpoint.checkpointSha==result.getString("checkpointSha256"))
        }
        intake.recheck(c,signal);current();retainReviewedComplete(c,saved)
        return Status("Full native Voice learning checkpoint retained; production quality still requires evaluation.")
    }
    private fun automaticReviewed(c:Context,account:String,epoch:String,signal:CancellationSignal):Status?{
        val saved=try{retainedLocal(c,signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){return null}?:return null
        if(reviewedComplete(c,saved))return null
        fun live(){signal.throwIfCanceled();require(current(c,account,epoch));require(retainedLocal(c,signal)?.let{it.job==saved.job&&it.binding==saved.binding}==true){"The reviewed vocal selection changed."}}
        // Invalid/expired prior selection must not prevent the independently
        // authorized raw Library learning path. Never train from it on hope.
        try{live();NexusVoiceForeground.reopenReview(c,saved,signal)}
        catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();return null}
        val full=runReviewed(c,saved,signal,::live){message->record(c,account,epoch,Status(message,pending=true))}
        return if(full.pending)full else Status(full.message+" Checking the Library for new acoustic originals…",pending=true)
    }
    /** New already-authorized lessons are acquired directly from the actual
     * registered Library. This is separate from mining unlabelled audio for
     * its acoustic component, and both use the same ordinary Train action. */
    private fun advanceLibrary(c:Context,actual:NexusCorpusConsent.Scope,epoch:String,signal:CancellationSignal):Status{
        val account=actual.account
        automaticReviewed(c,account,epoch,signal)?.let{return it}
        val retained=try{retainedLocal(c,signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){null}
        fun live(){signal.throwIfCanceled();require(current(c,account,epoch))}
        val discovery=NexusVoiceLibraryLessons.discover(c,account,retained,signal,::live)
        discovery.selected?.let{saved->
            val result=runReviewed(c,saved,signal,::live){message->record(c,account,epoch,Status(message,pending=true))}
            if(result.pending)return result
            NexusVoiceLibraryLessons.completed(c,account,saved)
            return Status(result.message+" Checking the Library for further learning…",pending=true)
        }
        val raw=NexusVoiceCloudAcoustics.advance(c,actual,signal)
        return if(discovery.more&&!raw.pending)Status("Continuing the approved vocal lesson catalogue. ${raw.message}",pending=true)else raw
    }
    internal enum class Action{DISPATCH,RESUME,REVIEW,PREPARE,NEED_SUPERVISION}
    internal fun decision(prepared:Int,choices:Int,started:Int,saved:Int,needsReview:Boolean,canPrepare:Boolean):Action=when{
        prepared==1&&choices==0&&started==0&&saved==0&&!needsReview->Action.DISPATCH
        prepared==0&&choices==1&&started==0&&saved==0&&!needsReview->Action.RESUME
        prepared>0||choices>0||started>0||saved>0||needsReview->Action.REVIEW
        canPrepare->Action.PREPARE
        else->Action.NEED_SUPERVISION
    }
    fun advance(c:Context,account:String,epoch:String,signal:CancellationSignal):Status{
        val actual=source(c,account)?:return Status("Reconnect your original Library account.",review=true)
        require(actual.connectionEpoch.toString()==epoch){"The Library connection changed."}
        signal.throwIfCanceled()
        val available=NexusLibraryNativeTraining.available(c,account,signal,"E06")
        val review=NexusNativePreparation.review(c,actual)
        val capture=review.observation?.let{NexusLibraryPreparedTraining.capture(actual,it).capturePin}
        val active=available.started.filter{run->
            val row=NexusNativeAcquisitionJobs.read(c,run.id)
            row==null||row.optString("state")!="boundary"||row.optJSONObject("receipt")?.optString("phase")!="complete"||
                row.optJSONObject("preparedLibrary")?.optString("capturePin")==capture
        }
        return when(decision(available.prepared.size,available.choices.size,active.size,available.saved.size,
            available.preparedNeedsReview,available.preparation!=null)){
            Action.DISPATCH->{
                signal.throwIfCanceled();require(current(c,account,epoch))
                NexusLibraryPreparedTraining.dispatch(c,available.prepared.single(),signal)
                Status("Exact native Voice training queued.",review=true)
            }
            Action.RESUME->{
                signal.throwIfCanceled();require(current(c,account,epoch))
                NexusNativeAcquisitionJobs.resumeFromCloudLibrary(c,available.choices.single(),signal)
                Status("Retained native Voice training resumed from its exact checkpoint.",review=true)
            }
            Action.REVIEW->Status("Reopen the retained Voice training or review its exact supervision.",review=true)
            Action.PREPARE->{NexusLibraryNativeTraining.prepare(c,checkNotNull(available.preparation));Status("Preparing the retained Library catalogue…",pending=true)}
            Action.NEED_SUPERVISION->advanceLibrary(c,actual,epoch,signal)
        }
    }
}
class NexusVoiceTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val account=inputData.getString("account")?:return Result.failure();val epoch=inputData.getString("epoch")?:return Result.failure()
        if(!NexusVoiceTraining.current(c,account,epoch))return Result.success()
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,"voice-$account","E06"))}

            val result=NexusVoiceTraining.advance(c,account,epoch,signal);NexusVoiceTraining.record(c,account,epoch,result)
            if(result.pending)Result.retry()else{
                if(!result.review)inputData.getString("captureMarker")?.let{NexusScheduledSourceTraining.finish(c,"E06",account,it)}
                Result.success()
            }
        }catch(e:OperationCanceledException){Result.retry()}
        catch(e:Exception){if(signal.isCanceled)return if(isStopped)Result.success()else Result.retry();val message=e.message?:"Voice training unavailable"
            if(message.startsWith("E_PENDING:")||message.startsWith("E_PARTNER_PENDING:")||message.startsWith("E_CONFLICT: metadata store is already owned"))Result.retry()
            else{NexusVoiceTraining.record(c,account,epoch,NexusVoiceTraining.Status(message,review=true));Result.success()}}
        finally{learning.close()}
    }
}
class NexusVoiceLocalTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val job=inputData.getString("job")?:return Result.failure();val binding=inputData.getString("binding")?:return Result.failure()
        if(!NexusVoiceTraining.localCurrent(c,binding))return Result.success()
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,job,"E06"))}
            signal.throwIfCanceled()
            val exact=checkNotNull(NexusVoiceTraining.retainedLocal(c,signal))
            require(exact.job==job&&exact.binding==binding){"The reviewed vocal originals changed."}
            fun live(){signal.throwIfCanceled();require(NexusVoiceTraining.localCurrent(c,binding))}
            val status=NexusVoiceTraining.runReviewed(c,exact,signal,::live){message->
                NexusVoiceTraining.record(c,NexusVoiceTraining.LOCAL,binding,NexusVoiceTraining.Status(message,pending=true))
            }
            NexusVoiceTraining.record(c,NexusVoiceTraining.LOCAL,binding,status)
            if(status.pending)Result.retry()else Result.success()
        }catch(e:OperationCanceledException){learning.reason()?.let{NexusVoiceTraining.record(c,NexusVoiceTraining.LOCAL,binding,NexusVoiceTraining.Status(it,pending=true))};Result.retry()}
        catch(e:Exception){
            if(signal.isCanceled)return Result.retry()
            val message=e.message?:"Reviewed Voice training unavailable."
            if(NexusResidentBudget.refusal(e)?.let{it!=NexusResidentBudget.Refusal.REVIEW&&it!=NexusResidentBudget.Refusal.UNAVAILABLE}==true)Result.retry()
            else{NexusVoiceTraining.record(c,NexusVoiceTraining.LOCAL,binding,NexusVoiceTraining.Status(message,review=true));Result.success()}
        }catch(_:LinkageError){NexusVoiceTraining.record(c,NexusVoiceTraining.LOCAL,binding,NexusVoiceTraining.Status("The matching native Voice runtime is unavailable.",review=true));Result.failure()}
        finally{learning.close()}
    }
}
class NexusVoiceAcousticTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val address=inputData.getString("approval")?:return Result.failure()
        if(!NexusVoiceTraining.acousticCurrent(c,address))return Result.success()
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,address,"E06"))}
            signal.throwIfCanceled()
            val approval=NexusLibraryLearningApproval.requireActive(c,address,signal);require(approval.profile=="E06")
            val progress=NexusLibraryLearningExecution.advance(c,address,signal){message->
                signal.throwIfCanceled()
                if(NexusVoiceTraining.acousticCurrent(c,address))NexusVoiceTraining.record(c,NexusVoiceTraining.ACOUSTIC,address,NexusVoiceTraining.Status(message,pending=true))
            }
            val status=if(progress.complete)NexusVoiceTraining.Status("Native acoustic component learned and retained. Speech, singing and identity qualification remain separate.")
                else NexusVoiceTraining.Status("Acoustic checkpoint ${progress.step} of ${progress.steps}; continuing…",pending=true)
            NexusVoiceTraining.record(c,NexusVoiceTraining.ACOUSTIC,address,status)
            if(progress.complete)Result.success()else Result.retry()
        }catch(e:OperationCanceledException){learning.reason()?.let{NexusVoiceTraining.record(c,NexusVoiceTraining.ACOUSTIC,address,NexusVoiceTraining.Status(it,pending=true))};Result.retry()}
        catch(e:Exception){if(signal.isCanceled)return Result.retry();NexusVoiceTraining.record(c,NexusVoiceTraining.ACOUSTIC,address,NexusVoiceTraining.Status(e.message?:"Acoustic study unavailable.",review=true));Result.success()}
        finally{learning.close()}
    }
}
class NexusLocalVoiceCurriculumWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val id=inputData.getString("course")?:return Result.failure()
        if(!NexusLocalVoiceCurriculum.current(c,id))return Result.success()
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,id,"E06"))}
            val deadline=android.os.SystemClock.elapsedRealtime()+6*60_000L
            var next=NexusLocalVoiceCurriculum.advance(c,id,signal);NexusLocalVoiceCurriculum.progress(c,id,next.message)
            while(next.pending&&!isStopped&&android.os.SystemClock.elapsedRealtime()<deadline){signal.throwIfCanceled();next=NexusLocalVoiceCurriculum.advance(c,id,signal);NexusLocalVoiceCurriculum.progress(c,id,next.message)}
            if(next.pending)Result.retry()else Result.success()
        }catch(e:OperationCanceledException){learning.reason()?.let{NexusLocalVoiceCurriculum.progress(c,id,it)};Result.retry()}
        catch(e:Exception){
            if(signal.isCanceled||e is NexusCreatorSpans.StorageUnavailable||NexusSelfTraining.temporaryFailure(e)){
                NexusLocalVoiceCurriculum.progress(c,id,e.message?:"Waiting for actual acoustic learning resources…");Result.retry()
            }else{NexusLocalVoiceCurriculum.blocked(c,id,e.message?:"The exact local Voice course could not continue.");Result.success()}
        }catch(_:LinkageError){NexusLocalVoiceCurriculum.blocked(c,id,"The matching native acoustic runtime is unavailable; retained checkpoints were preserved.");Result.failure()}
        finally{learning.close()}
    }
}
@Composable internal fun NexusVoiceTrainAction(host:Activity,requested:String,onClose:()->Unit){
    val app=host.applicationContext
    var account by remember{mutableStateOf<String?>(null)};var error by remember{mutableStateOf("")}
    var review by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(true)}
    var local by remember{mutableStateOf(false)};val scope=rememberCoroutineScope()
    val chooseLocal=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty()){busy=true;error="";scope.launch{try{
            account=withContext(Dispatchers.IO){NexusVoiceTraining.beginSelected(app,uris,CancellationSignal())}
        }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Local audio selection unavailable."}finally{busy=false}}}
    }
    LaunchedEffect(requested){try{
        val initial=withContext(Dispatchers.IO){
            val saved=NexusVoiceTraining.retainedLocal(app,CancellationSignal())
            val cloud=NexusVoiceTraining.begin(app,requested)
            val local=if(cloud==null&&saved!=null)try{NexusVoiceTraining.beginLocal(app,CancellationSignal())}
                catch(e:OperationCanceledException){throw e}catch(_:Exception){null}else null
            (cloud?:local?:NexusVoiceTraining.resumeSelected(app)?:NexusVoiceTraining.beginAcoustic(app,CancellationSignal())) to (saved!=null)
        }
        account=initial.first;local=initial.second
        if(account==null)error=if(local)"A previously reviewed vocal training set is available." else "Connect the original Library account, or select actual on-device Library audio for acoustic learning."
    }
        catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Voice Train unavailable."}finally{busy=false}}
    val status by produceState<NexusVoiceTraining.Status?>(null,account){val exact=account?:return@produceState
        while(true){value=withContext(Dispatchers.IO){NexusVoiceTraining.status(app,exact)};delay(1500)}}
    if(review&&account!=NexusVoiceTraining.LOCAL&&account!=NexusVoiceTraining.ACOUSTIC&&account!=NexusVoiceTraining.SELECTED_LOCAL)NexusLibraryNativeTrainingChoice(host,account?:requested,"E06",onClose)
    else AlertDialog(onDismissRequest=onClose,title={Text("Train Voice")},text={Text(error.ifBlank{status?.message?:"Checking the original audio Library…"})},
        confirmButton={TextButton(onClick=onClose){Text(if(busy||status?.pending==true)"Continue in background" else "Close")}},
        dismissButton={if(!busy){
            if(local&&account!=NexusVoiceTraining.LOCAL&&status?.pending!=true)TextButton(onClick={busy=true;error="";scope.launch{
                try{account=withContext(Dispatchers.IO){NexusVoiceTraining.beginLocal(app,CancellationSignal())};if(account==null)error="The reviewed recordings are unavailable."}
                catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Voice training unavailable."}finally{busy=false}
            }}){Text("Train reviewed vocals")}
            else if(status?.review==true&&account!=NexusVoiceTraining.LOCAL&&account!=NexusVoiceTraining.ACOUSTIC&&account!=NexusVoiceTraining.SELECTED_LOCAL)TextButton(onClick={review=true}){Text("View retained training")}
            if(status?.pending!=true)TextButton(onClick={chooseLocal.launch(arrayOf("audio/*"))}){Text("Train selected device audio")}
            if(status?.pending!=true)TextButton(onClick={busy=true;scope.launch{
                try{
                    val existing=withContext(Dispatchers.IO){NexusVoiceTraining.beginAcoustic(app,CancellationSignal())}
                    if(existing!=null){account=existing;error=""}
                    else {host.startActivity(NexusExecutableLearningActivity.libraryStudy(host,"E06"));onClose()}
                }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Acoustic learning unavailable."}finally{busy=false}
            }}){Text("Train Library audio")}
        }})
}
