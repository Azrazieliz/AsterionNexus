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
    data class Status(val message:String,val pending:Boolean=false,val choice:Boolean=false,val local:Boolean=false)
    private val advancing=java.util.concurrent.atomic.AtomicBoolean(false)
    private const val PREF="nexus-animation-training-continuation"
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun key(account:String,name:String)=account+":"+name
    fun status(c:Context,account:String):Status?{
        val db=prefs(c);val message=db.getString(key(account,"message"),null)?:return null
        if(db.getBoolean(key(account,"local"),false)){
            val lab=NexusSelfTraining.status(c,"E04")
            return Status(lab?.optString("message")?.takeIf{it.isNotBlank()}?:message,
                lab?.optString("phase") in setOf("queued","preparing","learning","testing"),
                choice=false,local=true)
        }
        return Status(message,db.getBoolean(key(account,"pending"),false),db.getBoolean(key(account,"choice"),false))
    }
    private fun source(c:Context,account:String)=NexusLibraryNativeTraining.exactSource(account,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
    @Synchronized fun begin(c:Context,requested:String,manual:Boolean=true,automatic:Boolean=true):String?{
        val actual=source(c,requested)?:return null;val account=actual.account;val epoch=actual.connectionEpoch.toString()
        NexusArtworkTrainingSetup.request(c,account,"E04")
        check(prefs(c).edit().putString(key(account,"epoch"),epoch).putString(key(account,"message"),"Checking your Library for animated originals…").putBoolean(key(account,"pending"),manual||status(c,account)?.pending==true).putBoolean(key(account,"choice"),false).putBoolean(key(account,"local"),false).putBoolean(key(account,"automatic"),automatic).commit())
        if(manual){
        val work=OneTimeWorkRequestBuilder<NexusAnimationTrainingWorker>().setInputData(workDataOf("account" to account,"epoch" to epoch))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e04-training-$account-$epoch",ExistingWorkPolicy.KEEP,work).result.get(30,TimeUnit.SECONDS)
        }
        if(automatic)scheduleAutomatic(c,account,epoch)
        else WorkManager.getInstance(c).cancelUniqueWork("nexus-e04-overnight-$account-$epoch")
        return account
    }
    private fun scheduleAutomatic(c:Context,account:String,epoch:String){
        val overnight=PeriodicWorkRequestBuilder<NexusAnimationTrainingWorker>(15,TimeUnit.MINUTES)
            .setInputData(workDataOf("account" to account,"epoch" to epoch,"automatic" to true))
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true).setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true).setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("nexus-e04-overnight-$account-$epoch",ExistingPeriodicWorkPolicy.UPDATE,overnight).result.get(30,TimeUnit.SECONDS)
    }
    /** The standing grant survives connection interruption, but a new
     * account is never substituted. The old native course remains pinned
     * to its own capture and can be reopened separately. */
    /** Adopt the ordinary charging-and-idle schedule only for a previously
     * signed exact source grant and no retained explicit schedule decision. */
    @Synchronized fun adoptApprovedDefault(c:Context,account:String):Boolean{
        val exact=source(c,account)?:return false;val settings=prefs(c)
        if(exact.account!=account||!NexusSourceScheduleDefault.eligible(settings.contains(key(account,"automatic"))){NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,"E04")})return false
        check(settings.edit().putBoolean(key(account,"automatic"),true).commit());recoverAutomatic(c,account);return true
    }
    @Synchronized fun recoverAutomatic(c:Context,account:String){
        val exact=source(c,account)?:return
        if(!automatic(c,account)||!NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,"E04"))return
        val epoch=exact.connectionEpoch.toString()
        val previous=prefs(c).getString(key(account,"epoch"),null)
        if(previous!=epoch){
            check(prefs(c).edit().putString(key(account,"epoch"),epoch).putBoolean(key(account,"pending"),false)
                .putString(key(account,"message"),"Reconnected Library; checking exact retained learning.").commit())
            previous?.let{WorkManager.getInstance(c).cancelUniqueWork("nexus-e04-overnight-$account-$it")}
        }
        scheduleAutomatic(c,account,epoch)
    }
    fun automatic(c:Context,account:String)=prefs(c).getBoolean(key(account,"automatic"),false)
    @Synchronized fun stopFuture(c:Context,account:String){
        val epoch=prefs(c).getString(key(account,"epoch"),null)?:return
        check(prefs(c).edit().putBoolean(key(account,"automatic"),false).commit())
        WorkManager.getInstance(c).cancelUniqueWork("nexus-e04-overnight-$account-$epoch")
    }
    @Synchronized fun pauseCurrent(c:Context,account:String){
        val epoch=prefs(c).getString(key(account,"epoch"),null)?:return
        check(prefs(c).edit().putBoolean(key(account,"pending"),false).putString(key(account,"message"),"Paused; retained source checkpoints remain.").commit())
        WorkManager.getInstance(c).cancelUniqueWork("nexus-e04-training-$account-$epoch")
    }
    fun current(c:Context,account:String,epoch:String,background:Boolean=false)=source(c,account)?.connectionEpoch?.toString()==epoch&&
        prefs(c).getString(key(account,"epoch"),null)==epoch&&if(background)automatic(c,account)&&!prefs(c).getBoolean(key(account,"pending"),false) else prefs(c).getBoolean(key(account,"pending"),false)
    @Synchronized fun record(c:Context,account:String,epoch:String,value:Status,background:Boolean=false){if(prefs(c).getString(key(account,"epoch"),null)!=epoch||!background&&!prefs(c).getBoolean(key(account,"pending"),false)||background&&(!automatic(c,account)||prefs(c).getBoolean(key(account,"pending"),false)))return
        check(prefs(c).edit().putString(key(account,"message"),value.message).putBoolean(key(account,"pending"),value.pending&&!background).putBoolean(key(account,"choice"),value.choice).putBoolean(key(account,"local"),value.local).commit())}
    private fun localExhausted(c:Context,background:Boolean,reason:String):Status{
        val lab=NexusSelfTraining.status(c,"E04")
        // Explicit Train may resume a selected local laboratory. An
        // overnight catalogue check must never revive an owner-paused job,
        // spin a completed unchanged course, or discard a blocked journal.
        if(!background||lab==null)NexusSelfTraining.begin(c,"E04",scheduled=background)
        return Status("$reason Independent local animation learning is available from the same Train action.",
            local=true)
    }
    fun advance(c:Context,account:String,epoch:String,signal:CancellationSignal,background:Boolean=false):Status{
        if(!advancing.compareAndSet(false,true))return Status("Preparing retained training",pending=true)
        try{
        val actual=source(c,account)?:return Status("Reconnect your original Library account",choice=true)
        require(actual.connectionEpoch.toString()==epoch){"The approved Library connection changed"};signal.throwIfCanceled()
        val lab=NexusSelfTraining.status(c,"E04")
        if(lab?.optString("phase") in setOf("queued","preparing","learning","testing"))
            return Status("Independent local animation learning is running",local=true)
        if(background){
            if(!current(c,account,epoch,true))return Status("Automatic learning paused")
            // No competing optimization and never undo an explicit stop.
            val records=NexusNativeAcquisitionJobs.records(c).filter{it.optString("targetDerivative")=="E04"}
            if(records.any{it.optString("state") in setOf("queued","running","waiting")})return Status("Learning from the Library")
            val latest=records.firstOrNull{it.optJSONObject("preparedLibrary")?.optString("account")==account}
            if(latest?.optString("state") in setOf("paused","cancelled","blocked"))
                return Status("Saved training awaits your choice",choice=true)
        }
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
        if(background&&parent!=null&&!NexusArtworkTrainingSetup.automaticCorpusParent(c,"E04",parent))
            return Status("Review the latest Animation candidate before further automatic learning",choice=true)
        val pendingSpatial=NexusIndependentAnimationSeed.spatialCoursePending(c,parent?.revision)
        val canTarget=pendingSpatial||parent?.let{if(background)it.capturePin==capture&&
            NexusTrainingEvidencePriority.automaticReplayCount(c,it.job,it.count,!it.targetedCourse)!=null
            else NexusTrainingEvidencePriority.targetedReplayCount(c,it.job,Long.MAX_VALUE)!=null}==true
        if(background&&parent!=null&&parent.capturePin==capture&&!canTarget)
            return localExhausted(c,true,"Library learning is current; no useful targeted Library course remains.")
        val active=available.started.filter{run->
            val row=NexusNativeAcquisitionJobs.read(c,run.id)
            row==null||row.optString("state")!="boundary"||
                row.optJSONObject("receipt")?.optString("phase")!="complete"||
                row.optJSONObject("preparedLibrary")?.optString("capturePin")==capture&&!canTarget
        }
        if(available.prepared.size==1&&available.choices.isEmpty()&&active.isEmpty()&&available.saved.isEmpty()){
            val ready=available.prepared.single()
            if(background&&(!current(c,account,epoch,true)||!NexusArtworkTrainingSetup.exactPreparedParent(c,ready,parent,signal)))
                return Status("Saved training requires an exact parent review",choice=true)
            NexusLibraryPreparedTraining.dispatch(c,ready,signal);return Status("Actual native Animation training queued")
        }
        active.firstNotNullOfOrNull{run->NexusNativeAdvancePolicy.initializationText(NexusNativeAcquisitionJobs.read(c,run.id)?.optJSONObject("receipt"))}
            ?.let{return Status(it,pending=true)}
        if(active.isNotEmpty()||available.prepared.isNotEmpty()||available.choices.isNotEmpty()||available.saved.isNotEmpty())return Status("Reopen the retained Animation training run",choice=true)
        available.preparation?.let{NexusLibraryNativeTraining.prepare(c,it);return Status("Preparing the retained Library catalogue",pending=true)}
        val prior=NexusNativePreparation.records(c).firstOrNull{row->row.optBoolean("animationOriginalPreparation")&&!row.has("artworkPartitionRole")&&
            row.optString("collection")==actual.id&&row.optJSONArray("mimes")?.toString()==org.json.JSONArray(NexusNativePreparation.animationMimes(c)).toString()&&row.optString("inventoryKey")==review.observation?.key&&row.optString("state") in setOf("queued","running","prepared","paused","blocked")}
        if(prior!=null){return when(prior.getString("state")){
            "prepared"->{val seed=NexusIndependentAnimationSeed.open(c,signal)
                val observed=try{NexusArtworkPartitions.advanceAnimation(c,prior,seed,signal,parent)}
                catch(insufficient:NexusArtworkPartitions.AnimationInsufficientSources){
                    return localExhausted(c,background,"The Library has ${insufficient.independentWorks} independently eligible animation works.")
                }
                if(observed.bindings==null)Status(observed.message,pending=true)else {
                    val catalogue=review.observation?:return Status("Waiting for the retained Library catalogue",pending=true)
                    when(NexusArtworkTrainingSetup.prepareAnimation(c,actual,catalogue,seed,observed.bindings,signal,parent,background)){
                        NexusArtworkTrainingSetup.State.PREPARED->Status("Starting native animation acquisition",pending=true)
                        NexusArtworkTrainingSetup.State.NO_NEW_ORIGINALS->Status("No new animation originals since the retained learning run",choice=true)
                        NexusArtworkTrainingSetup.State.ALREADY_STARTED->Status("Reopen the retained Animation training run",choice=true)
                        else->Status("Waiting for native Animation acquisition",pending=true)
                    }
                }}
            "blocked"->Status(prior.optString("error","Animation source preparation blocked"),choice=true)
            "paused"->Status("Animation source preparation is paused",choice=true)
            else->Status("Verifying original animation sources",pending=true)
        }}
        val id=NexusNativePreparation.startAnimation(c,review)
        return if(id!=null)Status("Verifying original animation sources",pending=true)
            else if(review.observation?.capture!=null)localExhausted(c,background,"No moving-image or supported animated-model original is available in this verified catalogue.")
            else Status("Waiting for the verified Library catalogue",pending=true)
        }finally{advancing.set(false)}
    }
}
class NexusAnimationTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal();override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val account=inputData.getString("account")?:return Result.failure();val epoch=inputData.getString("epoch")?:return Result.failure()
        val background=inputData.getBoolean("automatic",false)
        if(!NexusAnimationTraining.current(c,account,epoch,background))return Result.success()
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,"animation-$account","E04"))}
            val result=NexusAnimationTraining.advance(c,account,epoch,signal,background);NexusAnimationTraining.record(c,account,epoch,result,background);if(result.pending)Result.retry()else Result.success()}
        catch(e:OperationCanceledException){if(isStopped)Result.success()else Result.retry()}catch(e:Exception){if(signal.isCanceled)return if(isStopped)Result.success()else Result.retry();val message=e.message?:"Animation preparation unavailable";if(message.startsWith("E_PENDING:")||message.startsWith("E_PARTNER_PENDING:")||message.startsWith("E_CONFLICT: metadata store is already owned"))Result.retry()else{NexusAnimationTraining.record(c,account,epoch,NexusAnimationTraining.Status(message,choice=true),background);Result.success()}}
        finally{learning.close()}
    }
}
@Composable internal fun NexusAnimationTrainAction(host:Activity,requested:String,onClose:()->Unit){
    val app=host.applicationContext;val scope=rememberCoroutineScope();var account by remember{mutableStateOf<String?>(null)};var error by remember{mutableStateOf("")};var choose by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(true)};var automatic by remember{mutableStateOf(false)};var local by remember{mutableStateOf(false)}
    LaunchedEffect(requested){try{account=withContext(Dispatchers.IO){NexusAnimationTraining.begin(app,requested)};if(account==null)local=true else automatic=NexusAnimationTraining.automatic(app,account!!)}catch(e:Exception){error=e.message?:"Animation Train unavailable"}finally{busy=false}}
    val status by produceState<NexusAnimationTraining.Status?>(null,account){val exact=account?:return@produceState;while(true){value=withContext(Dispatchers.IO){NexusAnimationTraining.status(app,exact)};delay(1500)}}
    if(local)NexusSelfTrainingAction(host,"E04",account?:requested,onClose)
    else if(choose)NexusLibraryNativeTrainingChoice(host,account?:requested,"E04",onClose)
    else AlertDialog(onDismissRequest=onClose,title={Text("Train Animation")},text={Text(error.ifBlank{status?.message?:"Checking the original video and GIF Library…"})},confirmButton={TextButton(onClick=onClose){Text(if(busy||status?.pending==true)"Continue in background" else "Close")}},dismissButton={if(!busy) androidx.compose.foundation.layout.Row{
        if(status?.local==true&&status?.pending==true)TextButton(onClick={scope.launch{withContext(Dispatchers.IO){NexusSelfTraining.pause(app,"E04")}}}){Text("Pause local learning")}
        else if(status?.local!=true)TextButton(onClick={val selected=account;scope.launch{withContext(Dispatchers.IO){selected?.let{NexusAnimationTraining.stopFuture(app,it)}};local=true}}){Text("Train locally")}
        if(status?.choice==true)TextButton(onClick={choose=true}){Text("View retained training")}
        if(automatic)TextButton(onClick={val selected=account;automatic=false;scope.launch(Dispatchers.IO){selected?.let{NexusAnimationTraining.stopFuture(app,it)}}}){Text("Stop future training")}
    }})
}
