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
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-writing-training",Context.MODE_PRIVATE)
    private fun source(c:Context,account:String)=NexusLibraryNativeTraining.exactSource(account,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
    fun status(c:Context,account:String):Status?=prefs(c).getString("$account:message",null)?.let{Status(it,prefs(c).getBoolean("$account:pending",false),prefs(c).getBoolean("$account:review",false))}
    @Synchronized fun begin(c:Context,requested:String):String?{
        val actual=source(c,requested)?:return null;val account=actual.account;val epoch=actual.connectionEpoch.toString()
        NexusArtworkTrainingSetup.request(c,account,"E07")
        check(prefs(c).edit().putString("$account:epoch",epoch).putString("$account:message","Checking your Library for written works…").putBoolean("$account:pending",true).putBoolean("$account:review",false).commit())
        queue(c,account,epoch,ExistingWorkPolicy.KEEP)
        return account
    }
    fun queue(c:Context,account:String,epoch:String,policy:ExistingWorkPolicy){
        val work=OneTimeWorkRequestBuilder<NexusWritingTrainingWorker>().setInputData(workDataOf("account" to account,"epoch" to epoch))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e07-training-$account-$epoch",policy,work).result.get(30,TimeUnit.SECONDS)
    }
    fun current(c:Context,account:String,epoch:String)=source(c,account)?.connectionEpoch?.toString()==epoch&&prefs(c).getString("$account:epoch",null)==epoch&&status(c,account)?.pending==true
    @Synchronized fun record(c:Context,account:String,epoch:String,value:Status){if(prefs(c).getString("$account:epoch",null)!=epoch)return
        check(prefs(c).edit().putString("$account:message",value.message).putBoolean("$account:pending",value.pending).putBoolean("$account:review",value.review).commit())}
    fun advance(c:Context,account:String,epoch:String,signal:CancellationSignal):Status{
        val actual=source(c,account)?:return Status("Reconnect your original Library account.",review=true)
        fun live(){signal.throwIfCanceled();require(current(c,account,epoch))}
        live()
        // A review locator alone did not authorize learning. Resume only a
        // genuinely started signed full course, never an inspected selection.
        val retained=try{NexusWritingReviewLocator.load(c,signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){null}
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
        if(available.prepared.size==1&&available.choices.isEmpty()&&running.isEmpty()&&available.saved.isEmpty()){
            live();NexusLibraryPreparedTraining.dispatch(c,available.prepared.single(),signal);return Status("Native Writing acquisition queued.",review=true)}
        if(available.choices.size==1&&available.prepared.isEmpty()&&running.isEmpty()&&available.saved.isEmpty()){
            live();NexusNativeAcquisitionJobs.resumeFromCloudLibrary(c,available.choices.single(),signal);return Status("Resumed the exact retained Writing acquisition.",review=true)}
        if(available.prepared.isNotEmpty()||available.choices.isNotEmpty()||running.isNotEmpty()||available.saved.isNotEmpty())return Status("Open the retained full Writing acquisition and its progress.",review=true)
        available.preparation?.let{NexusLibraryNativeTraining.prepare(c,it);return Status("Preparing the retained Library catalogue…",true)}
        return NexusWritingCloudTraining.advance(c,actual,signal,::live)
    }
}
class NexusWritingTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal();override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val account=inputData.getString("account")?:return Result.failure();val epoch=inputData.getString("epoch")?:return Result.failure()
        if(!NexusWritingTraining.current(c,account,epoch))return Result.success()
        return try{val result=NexusWritingTraining.advance(c,account,epoch,signal);NexusWritingTraining.record(c,account,epoch,result);if(result.pending&&result.progressed){
            if(NexusWritingTraining.current(c,account,epoch))NexusWritingTraining.queue(c,account,epoch,ExistingWorkPolicy.APPEND_OR_REPLACE)
            Result.success()
        }else if(result.pending)Result.retry()else Result.success()}
        catch(e:OperationCanceledException){Result.retry()}catch(e:Exception){val message=e.message?:"Writing learning unavailable";if(message.startsWith("E_PENDING:")||message.startsWith("E_PARTNER_PENDING:")||message.startsWith("E_CONFLICT: metadata store is already owned"))Result.retry()else{NexusWritingTraining.record(c,account,epoch,NexusWritingTraining.Status(message,review=true));Result.success()}}
    }
}
@Composable internal fun NexusWritingTrainAction(host:Activity,requested:String,onClose:()->Unit){
    val app=host.applicationContext;var account by remember{mutableStateOf<String?>(null)};var error by remember{mutableStateOf("")};var choose by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(true)}
    LaunchedEffect(requested){try{account=withContext(Dispatchers.IO){NexusWritingTraining.begin(app,requested)};if(account==null)error="Connect the original Library account."}catch(e:Exception){error=e.message?:"Writing Train unavailable"}finally{busy=false}}
    val status by produceState<NexusWritingTraining.Status?>(null,account){val exact=account?:return@produceState;while(true){value=withContext(Dispatchers.IO){NexusWritingTraining.status(app,exact)};delay(1500)}}
    if(choose)NexusLibraryNativeTrainingChoice(host,account?:requested,"E07",onClose)
    else AlertDialog(onDismissRequest=onClose,title={Text("Train Writing")},text={Text(error.ifBlank{status?.message?:"Checking your written Library originals…"})},confirmButton={TextButton(onClick=onClose){Text(if(busy||status?.pending==true)"Continue in background" else "Close")}},dismissButton={if(!busy&&status?.review==true)TextButton(onClick={choose=true}){Text("View retained training")}})
}
