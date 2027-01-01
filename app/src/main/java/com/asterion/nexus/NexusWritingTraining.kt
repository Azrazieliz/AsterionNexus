package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.work.*
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit

/** Normal one-action Train, using the existing authorized Library catalogue.
 * Explicit technical study import is retained as a separate advanced route. */
internal object NexusWritingTraining {
    data class Status(val message:String,val pending:Boolean=false,val review:Boolean=false,val progressed:Boolean=false)
    private val advancing=java.util.concurrent.atomic.AtomicBoolean(false)
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-writing-training",Context.MODE_PRIVATE)
    private fun source(c:Context,account:String)=NexusLibraryNativeTraining.exactSource(account,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
    fun status(c:Context,account:String):Status?=prefs(c).getString("$account:message",null)?.let{Status(it,prefs(c).getBoolean("$account:pending",false),prefs(c).getBoolean("$account:review",false))}
    @Synchronized fun begin(c:Context,requested:String,manual:Boolean=true,automatic:Boolean=true):String?{
        val actual=source(c,requested)?:return null;val account=actual.account;val epoch=actual.connectionEpoch.toString()
        NexusArtworkTrainingSetup.request(c,account,"E07")
        check(prefs(c).edit().putString("$account:epoch",epoch).putString("$account:message","Checking your Library for written works…").putBoolean("$account:pending",manual||status(c,account)?.pending==true).putBoolean("$account:review",false).putBoolean("$account:automatic",automatic).commit())
        if(manual)queue(c,account,epoch,ExistingWorkPolicy.KEEP)
        if(automatic)scheduleAutomatic(c,account,epoch)
        else WorkManager.getInstance(c).cancelUniqueWork("nexus-e07-overnight-$account-$epoch")
        return account
    }
    fun queue(c:Context,account:String,epoch:String,policy:ExistingWorkPolicy,background:Boolean=false){
        val builder=OneTimeWorkRequestBuilder<NexusWritingTrainingWorker>().setInputData(workDataOf("account" to account,"epoch" to epoch,"automatic" to background))
            .setConstraints(Constraints.Builder().setRequiresCharging(background).setRequiresDeviceIdle(background)
                .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).setRequiredNetworkType(NetworkType.CONNECTED).build())
        if(!background)builder.setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS)
        val work=builder.build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e07-training-$account-$epoch"+if(background)"-charging" else "",policy,work).result.get(30,TimeUnit.SECONDS)
    }
    private fun scheduleAutomatic(c:Context,account:String,epoch:String){
        val overnight=PeriodicWorkRequestBuilder<NexusWritingTrainingWorker>(15,TimeUnit.MINUTES)
            .setInputData(workDataOf("account" to account,"epoch" to epoch,"automatic" to true))
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true).setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true).setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("nexus-e07-overnight-$account-$epoch",ExistingPeriodicWorkPolicy.UPDATE,overnight).result.get(30,TimeUnit.SECONDS)
    }
    /** The standing grant survives connection interruption, but a new
     * account is never substituted. The old native course remains pinned
     * to its own capture and can be reopened separately. */
    /** Adopt the ordinary charging-and-idle schedule only for a previously
     * signed exact source grant and no retained explicit schedule decision. */
    @Synchronized fun adoptApprovedDefault(c:Context,account:String):Boolean{
        val exact=source(c,account)?:return false;val settings=prefs(c)
        if(exact.account!=account||!NexusSourceScheduleDefault.eligible(settings.contains("$account:automatic")){NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,"E07")})return false
        check(settings.edit().putBoolean("$account:automatic",true).commit());recoverAutomatic(c,account);return true
    }
    @Synchronized fun recoverAutomatic(c:Context,account:String){
        val exact=source(c,account)?:return
        if(!automatic(c,account)||!NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,"E07"))return
        val epoch=exact.connectionEpoch.toString()
        val previous=prefs(c).getString("$account:epoch",null)
        if(previous!=epoch){
            check(prefs(c).edit().putString("$account:epoch",epoch).putBoolean("$account:pending",false)
                .putString("$account:message","Reconnected Library; checking exact retained learning.").commit())
            previous?.let{WorkManager.getInstance(c).cancelUniqueWork("nexus-e07-overnight-$account-$it")}
        }
        scheduleAutomatic(c,account,epoch)
    }
    fun automatic(c:Context,account:String)=prefs(c).getBoolean("$account:automatic",false)
    @Synchronized fun stopFuture(c:Context,account:String){
        val epoch=prefs(c).getString("$account:epoch",null)?:return
        check(prefs(c).edit().putBoolean("$account:automatic",false).commit())
        WorkManager.getInstance(c).cancelUniqueWork("nexus-e07-overnight-$account-$epoch")
        WorkManager.getInstance(c).cancelUniqueWork("nexus-e07-training-$account-$epoch-charging")
    }
    @Synchronized fun pauseCurrent(c:Context,account:String){
        val epoch=prefs(c).getString("$account:epoch",null)?:return
        check(prefs(c).edit().putBoolean("$account:pending",false).putString("$account:message","Paused; retained source checkpoints remain.").commit())
        WorkManager.getInstance(c).cancelUniqueWork("nexus-e07-training-$account-$epoch")
    }
    fun current(c:Context,account:String,epoch:String,background:Boolean=false)=source(c,account)?.connectionEpoch?.toString()==epoch&&
        prefs(c).getString("$account:epoch",null)==epoch&&if(background)automatic(c,account)&&status(c,account)?.pending!=true else status(c,account)?.pending==true
    @Synchronized fun record(c:Context,account:String,epoch:String,value:Status,background:Boolean=false){
        if(prefs(c).getString("$account:epoch",null)!=epoch||!background&&!prefs(c).getBoolean("$account:pending",false)||background&&(!automatic(c,account)||status(c,account)?.pending==true))return
        check(prefs(c).edit().putString("$account:message",value.message).putBoolean("$account:pending",value.pending&&!background).putBoolean("$account:review",value.review).commit())}
    fun advance(c:Context,account:String,epoch:String,signal:CancellationSignal,background:Boolean=false):Status{
        if(!advancing.compareAndSet(false,true))return Status("Preparing retained Writing learning",pending=true)
        try{
        val actual=source(c,account)?:return Status("Reconnect your original Library account.",review=true)
        fun live(){signal.throwIfCanceled();require(current(c,account,epoch,background))}
        live()
        // A review locator alone did not authorize learning. Resume only a
        // genuinely started signed full course, never an inspected selection.
        val retained=if(background)null else try{NexusWritingReviewLocator.load(c,signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){null}
        if(retained!=null){
            val prior=try{NexusCreatorTraining.fullWritingStatus(c,retained.job,signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){null}
            if(prior!=null&&!prior.getBoolean("complete")){
                require(prior.getString("approvalBinding")==retained.binding)
                val selected=try{NexusWritingReviewLocator.restore(c,retained,signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){null}
                if(selected!=null){live();val result=NexusCreatorWriting.run(c,selected,signal){message->record(c,account,epoch,Status(message,true))}
                    return Status(if(result.getBoolean("complete"))"Retained full Writing learning. Continuing Library language acquisition…" else "Resuming exact retained full Writing learning…",true,progressed=true)}
            }
        }
        val available=NexusLibraryNativeTraining.available(c,account,signal,"E07")
        val running=available.started.filterNot{run->NexusNativeAcquisitionJobs.read(c,run.id)?.let{it.optString("state")=="boundary"&&it.optJSONObject("receipt")?.optString("phase")=="complete"}==true}
        if(background&&(available.prepared.isNotEmpty()||available.choices.isNotEmpty()||running.isNotEmpty()||available.saved.isNotEmpty()))
            return Status("Retained Writing training is already available; automatic learning will not replace or resume it.",review=true)
        if(available.prepared.size==1&&available.choices.isEmpty()&&running.isEmpty()&&available.saved.isEmpty()){
            live();NexusLibraryPreparedTraining.dispatch(c,available.prepared.single(),signal);return Status("Native Writing acquisition queued.",review=true)}
        if(available.choices.size==1&&available.prepared.isEmpty()&&running.isEmpty()&&available.saved.isEmpty()){
            live();NexusNativeAcquisitionJobs.resumeFromCloudLibrary(c,available.choices.single(),signal);return Status("Resumed the exact retained Writing acquisition.",review=true)}
        if(available.prepared.isNotEmpty()||available.choices.isNotEmpty()||running.isNotEmpty()||available.saved.isNotEmpty())return Status("Open the retained full Writing acquisition and its progress.",review=true)
        available.preparation?.let{NexusLibraryNativeTraining.prepare(c,it);return Status("Preparing the retained Library catalogue…",true)}
        return NexusWritingCloudTraining.advance(c,actual,signal,::live)
        }finally{advancing.set(false)}
    }
}
class NexusWritingTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal();override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val account=inputData.getString("account")?:return Result.failure();val epoch=inputData.getString("epoch")?:return Result.failure()
        val background=inputData.getBoolean("automatic",false)
        if(!NexusWritingTraining.current(c,account,epoch,background))return Result.success()
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,"writing-$account","E07"))}
            val result=NexusWritingTraining.advance(c,account,epoch,signal,background);NexusWritingTraining.record(c,account,epoch,result,background);if(result.pending&&result.progressed){
            if(NexusWritingTraining.current(c,account,epoch,background))NexusWritingTraining.queue(c,account,epoch,ExistingWorkPolicy.APPEND_OR_REPLACE,background)
            Result.success()
        }else if(result.pending)Result.retry()else Result.success()}
        catch(e:OperationCanceledException){if(isStopped)Result.success()else Result.retry()}catch(e:Exception){if(signal.isCanceled)return if(isStopped)Result.success()else Result.retry();val message=e.message?:"Writing learning unavailable";if(message.startsWith("E_PENDING:")||message.startsWith("E_PARTNER_PENDING:")||message.startsWith("E_CONFLICT: metadata store is already owned"))Result.retry()else{NexusWritingTraining.record(c,account,epoch,NexusWritingTraining.Status(message,review=true),background);Result.success()}}
        finally{learning.close()}
    }
}
@Composable internal fun NexusWritingTrainAction(host:Activity,requested:String,onClose:()->Unit){
    val app=host.applicationContext;var account by remember{mutableStateOf<String?>(null)};var error by remember{mutableStateOf("")};var choose by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(true)};var automatic by remember{mutableStateOf(false)};val scope=rememberCoroutineScope()
    LaunchedEffect(requested){try{account=withContext(Dispatchers.IO){NexusWritingTraining.begin(app,requested)};if(account==null)error="Connect the original Library account." else automatic=NexusWritingTraining.automatic(app,account!!)}catch(e:Exception){error=e.message?:"Writing Train unavailable"}finally{busy=false}}
    val status by produceState<NexusWritingTraining.Status?>(null,account){val exact=account?:return@produceState;while(true){value=withContext(Dispatchers.IO){NexusWritingTraining.status(app,exact)};delay(1500)}}
    if(choose)NexusLibraryNativeTrainingChoice(host,account?:requested,"E07",onClose)
    else AlertDialog(onDismissRequest=onClose,title={Text("Train Writing")},text={Text(error.ifBlank{status?.message?:"Checking your written Library originals…"})},confirmButton={TextButton(onClick=onClose){Text(if(busy||status?.pending==true)"Continue in background" else "Close")}},dismissButton={if(!busy) androidx.compose.foundation.layout.Row{
        if(status?.review==true)TextButton(onClick={choose=true}){Text("View retained training")}
        if(automatic)TextButton(onClick={val selected=account;automatic=false;scope.launch(Dispatchers.IO){selected?.let{NexusWritingTraining.stopFuture(app,it)}}}){Text("Stop future training")}
    }})
}
