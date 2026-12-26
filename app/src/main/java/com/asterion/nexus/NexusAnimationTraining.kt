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

/** A Train action identifies genuine video/GIF originals in the persistent
 * Library, not hand-authored lesson JSON. Its source preparation survives
 * app closure and can dispatch an exact prepared numerical acquisition. */
internal object NexusAnimationTraining {
    data class Status(val message:String,val pending:Boolean=false,val choice:Boolean=false)
    private const val PREF="nexus-animation-training-continuation"
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun key(account:String,name:String)=account+":"+name
    fun status(c:Context,account:String):Status?{val db=prefs(c);return db.getString(key(account,"message"),null)?.let{Status(it,db.getBoolean(key(account,"pending"),false),db.getBoolean(key(account,"choice"),false))}}
    private fun source(c:Context,account:String)=NexusLibraryNativeTraining.exactSource(account,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
    @Synchronized fun begin(c:Context,requested:String):String?{
        val actual=source(c,requested)?:return null;val account=actual.account;val epoch=actual.connectionEpoch.toString()
        NexusArtworkTrainingSetup.request(c,account,"E04")
        check(prefs(c).edit().putString(key(account,"epoch"),epoch).putString(key(account,"message"),"Checking your Library for videos and GIFs…").putBoolean(key(account,"pending"),true).putBoolean(key(account,"choice"),false).commit())
        val work=OneTimeWorkRequestBuilder<NexusAnimationTrainingWorker>().setInputData(workDataOf("account" to account,"epoch" to epoch))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e04-training-$account-$epoch",ExistingWorkPolicy.KEEP,work).result.get(30,TimeUnit.SECONDS)
        return account
    }
    fun current(c:Context,account:String,epoch:String)=source(c,account)?.connectionEpoch?.toString()==epoch&&prefs(c).getString(key(account,"epoch"),null)==epoch&&status(c,account)?.pending==true
    @Synchronized fun record(c:Context,account:String,epoch:String,value:Status){if(prefs(c).getString(key(account,"epoch"),null)!=epoch)return
        check(prefs(c).edit().putString(key(account,"message"),value.message).putBoolean(key(account,"pending"),value.pending).putBoolean(key(account,"choice"),value.choice).commit())}
    fun advance(c:Context,account:String,epoch:String,signal:CancellationSignal):Status{
        val actual=source(c,account)?:return Status("Reconnect your original Library account",choice=true)
        require(actual.connectionEpoch.toString()==epoch){"The approved Library connection changed"};signal.throwIfCanceled()
        val available=NexusLibraryNativeTraining.available(c,account,signal,"E04")
        val review=NexusNativePreparation.review(c,actual)
        val capture=review.observation?.let{NexusLibraryPreparedTraining.capture(actual,it).capturePin}
        // A same-population followup waits for development evidence from
        // the latest candidate, rather than commencing another generic pass
        // before the measured role weakness or incumbent is known.
        if(capture!=null){
            val latest=NexusNativeAcquisitionJobs.records(c).firstOrNull{r->r.optString("targetDerivative")=="E04"&&
                r.optJSONObject("preparedLibrary")?.optString("account")==account&&r.optJSONObject("preparedLibrary")?.optString("capturePin")==capture&&
                r.optString("state")=="boundary"&&r.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optBoolean("signedCandidateReopened")==true}
            if(latest!=null){val job=latest.getString("id");val observation=NexusAnimationHeldoutTrial.status(c,job,"development")?.optString("state")
                if(observation !in setOf("complete","blocked")){NexusAnimationHeldoutTrial.enqueue(c,job);return Status("Comparing the retained Animation on an independent development original",pending=true)}
            }
        }
        val parent=if(capture==null)null else NexusArtworkTrainingSetup.prior(c,account,capture,signal,"E04",includeCurrent=true)
        val canTarget=parent?.let{NexusTrainingEvidencePriority.targetedReplayCount(c,it.job,Long.MAX_VALUE)!=null}==true
        val active=available.started.filter{run->
            val row=NexusNativeAcquisitionJobs.read(c,run.id)
            row==null||row.optString("state")!="boundary"||
                row.optJSONObject("receipt")?.optString("phase")!="complete"||
                row.optJSONObject("preparedLibrary")?.optString("capturePin")==capture&&!canTarget
        }
        if(available.prepared.size==1&&available.choices.isEmpty()&&active.isEmpty()&&available.saved.isEmpty()){
            NexusLibraryPreparedTraining.dispatch(c,available.prepared.single(),signal);return Status("Actual native Animation training queued")
        }
        active.firstNotNullOfOrNull{run->NexusNativeAdvancePolicy.initializationText(NexusNativeAcquisitionJobs.read(c,run.id)?.optJSONObject("receipt"))}
            ?.let{return Status(it,pending=true)}
        if(active.isNotEmpty()||available.prepared.isNotEmpty()||available.choices.isNotEmpty()||available.saved.isNotEmpty())return Status("Reopen the retained Animation training run",choice=true)
        available.preparation?.let{NexusLibraryNativeTraining.prepare(c,it);return Status("Preparing the retained Library catalogue",pending=true)}
        val prior=NexusNativePreparation.records(c).firstOrNull{row->row.optBoolean("animationOriginalPreparation")&&!row.has("artworkPartitionRole")&&
            row.optString("collection")==actual.id&&row.optString("inventoryKey")==review.observation?.key&&row.optString("state") in setOf("queued","running","prepared","paused","blocked")}
        if(prior!=null){return when(prior.getString("state")){
            "prepared"->{val seed=NexusIndependentAnimationSeed.open(c,signal)
                val observed=NexusArtworkPartitions.advanceAnimation(c,prior,seed,signal,parent)
                if(observed.bindings==null)Status(observed.message,pending=true)else {
                    val catalogue=review.observation?:return Status("Waiting for the retained Library catalogue",pending=true)
                    when(NexusArtworkTrainingSetup.prepareAnimation(c,actual,catalogue,seed,observed.bindings,signal,parent)){
                        NexusArtworkTrainingSetup.State.PREPARED->Status("Starting native video and GIF acquisition",pending=true)
                        NexusArtworkTrainingSetup.State.NO_NEW_ORIGINALS->Status("No new videos or GIFs since the retained learning run",choice=true)
                        NexusArtworkTrainingSetup.State.ALREADY_STARTED->Status("Reopen the retained Animation training run",choice=true)
                        else->Status("Waiting for native Animation acquisition",pending=true)
                    }
                }}
            "blocked"->Status(prior.optString("error","Animation source preparation blocked"),choice=true)
            "paused"->Status("Animation source preparation is paused",choice=true)
            else->Status("Verifying original videos and GIFs",pending=true)
        }}
        val id=NexusNativePreparation.startAnimation(c,review)
        return if(id!=null)Status("Verifying original videos and GIFs",pending=true)else Status("No video or animated-image source in the retained catalogue",choice=true)
    }
}
class NexusAnimationTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal();override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val account=inputData.getString("account")?:return Result.failure();val epoch=inputData.getString("epoch")?:return Result.failure()
        if(!NexusAnimationTraining.current(c,account,epoch))return Result.success()
        return try{val result=NexusAnimationTraining.advance(c,account,epoch,signal);NexusAnimationTraining.record(c,account,epoch,result);if(result.pending)Result.retry()else Result.success()}
        catch(e:OperationCanceledException){Result.retry()}catch(e:Exception){val message=e.message?:"Animation preparation unavailable";if(message.startsWith("E_PENDING:")||message.startsWith("E_PARTNER_PENDING:")||message.startsWith("E_CONFLICT: metadata store is already owned"))Result.retry()else{NexusAnimationTraining.record(c,account,epoch,NexusAnimationTraining.Status(message,choice=true));Result.success()}}
    }
}
@Composable internal fun NexusAnimationTrainAction(host:Activity,requested:String,onClose:()->Unit){
    val app=host.applicationContext;val scope=rememberCoroutineScope();var account by remember{mutableStateOf<String?>(null)};var error by remember{mutableStateOf("")};var choose by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(true)}
    LaunchedEffect(requested){try{account=withContext(Dispatchers.IO){NexusAnimationTraining.begin(app,requested)};if(account==null)error="Connect the original Library account"}catch(e:Exception){error=e.message?:"Animation Train unavailable"}finally{busy=false}}
    val status by produceState<NexusAnimationTraining.Status?>(null,account){val exact=account?:return@produceState;while(true){value=withContext(Dispatchers.IO){NexusAnimationTraining.status(app,exact)};delay(1500)}}
    if(choose)NexusLibraryNativeTrainingChoice(host,account?:requested,"E04",onClose)
    else AlertDialog(onDismissRequest=onClose,title={Text("Train Animation")},text={Text(error.ifBlank{status?.message?:"Checking the original video and GIF Library…"})},confirmButton={TextButton(onClick=onClose){Text(if(busy||status?.pending==true)"Continue in background" else "Close")}},dismissButton={if(!busy&&status?.choice==true)TextButton(onClick={choose=true}){Text("View retained training")}})
}
