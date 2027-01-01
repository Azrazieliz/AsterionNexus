package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.work.*
import java.util.concurrent.TimeUnit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** A single Train action uses the actual inherited Library connection.
 * Source preparation is not numerical acquisition; only an independently
 * approved, prepared full E03 run can enter the actual optimizer. */
internal object NexusGeometryTraining {
    data class Status(val account:String?,val message:String,val job:String?=null,val needsChoice:Boolean=false,val pending:Boolean=false,val local:Boolean=false,val settled:Boolean=false)
    private fun localExhausted(c:Context,account:String,reason:String,scheduled:Boolean):Status{
        // This is the same explicit Train operation, not a new Library
        // acquisition grant. Use the existing independently evaluated
        // local exercises and exact verified outputs without requiring an
        // impossible full remote curriculum before any Geometry learning.
        if(!scheduled||NexusSelfTraining.status(c,"E03")==null)NexusSelfTraining.begin(c,"E03",scheduled=scheduled)
        return Status(account,"$reason Continuing independent local Geometry learning.",local=true)
    }
    fun advance(c:Context,selectedAccount:String,signal:CancellationSignal,expectedEpoch:String?=null,scheduled:Boolean=false):Status{
        signal.throwIfCanceled()
        val source=NexusLibraryNativeTraining.exactSource(selectedAccount,
            NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
            ?:return Status(null,"No single readable original-model Library connection is available.",needsChoice=true)
        require(expectedEpoch==null||source.connectionEpoch.toString()==expectedEpoch){"The approved Library connection changed"}
        val available=NexusLibraryNativeTraining.available(c,source.account,signal,"E03")
        val prepared=available.prepared
        val review=NexusNativePreparation.review(c,source)
        val capture=review.observation?.takeIf{it.capture!=null}?.let{NexusLibraryPreparedTraining.capture(source,it).capturePin}
        // Retained terminal work belongs to its frozen inventory. A later
        // inventory must not be blocked by an unrelated completed course.
        val active=available.started.filter{run->
            val row=NexusNativeAcquisitionJobs.read(c,run.id)
            capture==null||row==null||row.optString("state")!="boundary"||
                row.optJSONObject("receipt")?.optString("phase")!="complete"||
                row.optJSONObject("preparedLibrary")?.optString("capturePin")==capture
        }
        if(prepared.size==1&&available.choices.isEmpty()&&active.isEmpty()&&available.saved.isEmpty()){
            val job=NexusLibraryPreparedTraining.dispatch(c,prepared.single(),signal)
            return Status(source.account,"Full Geometry training queued",job)
        }
        if(active.isNotEmpty()){
            val sameComplete=active.all{run->
                NexusNativeAcquisitionJobs.read(c,run.id)?.let{row->capture!=null&&row.optString("state")=="boundary"&&
                    row.optJSONObject("receipt")?.optString("phase")=="complete"&&
                    row.optJSONObject("preparedLibrary")?.optString("capturePin")==capture}==true
            }
            return Status(source.account,"A retained Geometry training run is available.",needsChoice=true,settled=sameComplete)
        }
        if(prepared.isNotEmpty()||available.choices.isNotEmpty()||available.saved.isNotEmpty()){
            return Status(source.account,"Choose the retained full Geometry training run.",needsChoice=true)
        }
        val preparation=available.preparation
        if(preparation!=null){
            NexusLibraryNativeTraining.prepare(c,preparation)
            return Status(source.account,"Preparing the retained Library catalogue",pending=true)
        }
        val prior=NexusNativePreparation.records(c).firstOrNull{row->
            row.optBoolean("geometryOriginalPreparation")&&!row.has("artworkPartitionRole")&&row.optString("collection")==source.id&&
                row.optString("inventoryKey")==review.observation?.key&&row.optString("state") in setOf("queued","running","prepared","paused","blocked")
        }
        if(prior!=null){
            val state=prior.optString("state")
            if(state=="prepared"){
                val seed=NexusIndependentGeometrySeed.open(c,signal)
                val result=try{NexusArtworkPartitions.advanceGeometry(c,prior,seed,signal)}
                catch(insufficient:NexusArtworkPartitions.GeometryInsufficientSources){
                    // Local learning is only a fallback after the exact
                    // remote source census is exhausted, never on a storage,
                    // authentication, or transient retrieval error.
                    return localExhausted(c,source.account,insufficient.message?:"Independent model roles are incomplete.",scheduled)
                }
                val bindings=result.bindings?:return Status(source.account,result.message,pending=true)
                val catalogue=checkNotNull(review.observation)
                return when(NexusArtworkTrainingSetup.prepareGeometry(c,source,catalogue,seed,bindings,signal)){
                    NexusArtworkTrainingSetup.State.PREPARED->Status(source.account,"Geometry learning setup retained. Starting the native optimizer…",pending=true)
                    NexusArtworkTrainingSetup.State.ALREADY_STARTED->Status(source.account,"Geometry training already retained.",needsChoice=true)
                    NexusArtworkTrainingSetup.State.NO_CONSENT->Status(source.account,"Open Train to approve Geometry learning.",needsChoice=true)
                    else->Status(source.account,"Retaining the Geometry curriculum",pending=true)
                }
            }
            return Status(source.account,when(state){
                "blocked"->"Model preparation waiting: "+prior.optString("error")
                "paused"->"Model preparation is paused."
                else->"Preparing genuine Library model originals"
            },needsChoice=state in setOf("paused","blocked"),pending=state in setOf("queued","running"))
        }
        val job=NexusNativePreparation.startGeometry(c,review)
        return if(job!=null)Status(source.account,"Preparing genuine Library model originals",pending=true)
            else if(review.observation?.capture!=null)localExhausted(c,source.account,"No supported original GLB models were found in this verified catalogue.",scheduled)
            else Status(source.account,"Waiting for the verified Library catalogue",pending=true)
    }
}

/** The owner's one Train action survives viewer/Activity disposal.
 * WorkManager retries only while an actual inventory/preparation is underway;
 * it never manufactures a full signed model or switches account authority. */
internal object NexusGeometryTrainingContinuation {
    private const val preference="nexus-geometry-training-continuation"
    private const val work="nexus-e03-training-"
    private fun prefs(c:Context)=c.getSharedPreferences(preference,Context.MODE_PRIVATE)
    private fun key(account:String,name:String)=account+":"+name
    @Synchronized fun begin(c:Context,requested:String,scheduled:Boolean=false,requiredEpoch:String?=null,captureMarker:String?=null):String?{
        val source=NexusLibraryNativeTraining.exactSource(requested,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))?:return null
        val account=source.account;val state=status(c,account)
        val epoch=source.connectionEpoch.toString()
        if(requiredEpoch!=null&&epoch!=requiredEpoch)return null
        if(state?.local==true&&state.pending)return account
        if(scheduled){
            if(!NexusScheduledSourceTraining.enabled(c,"E03",account)||!NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,"E03"))return null
        }else NexusArtworkTrainingSetup.request(c,account,"E03")
        if(state?.pending!=true||prefs(c).getString(key(account,"connection"),null)!=epoch){
            check(prefs(c).edit().putString(key(account,"connection"),source.connectionEpoch.toString())
                .putString(key(account,"message"),"Checking your Library for genuine 3D model originals…")
                .putBoolean(key(account,"pending"),true).putBoolean(key(account,"choice"),false)
                .putBoolean(key(account,"local"),false).remove(key(account,"job")).commit())
        }
        val constraints=Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
            .setRequiredNetworkType(NetworkType.CONNECTED).setRequiresCharging(scheduled).setRequiresDeviceIdle(scheduled)
        val builder=OneTimeWorkRequestBuilder<NexusGeometryTrainingWorker>()
            .setInputData(workDataOf("account" to account,"connection" to epoch,"scheduled" to scheduled,"captureMarker" to captureMarker))
            .setConstraints(constraints.build())
        if(!scheduled)builder.setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS)
        val request=builder.build()
        WorkManager.getInstance(c).enqueueUniqueWork(work+account+"-"+epoch,ExistingWorkPolicy.KEEP,request)
            .result.get(30,TimeUnit.SECONDS)
        return account
    }
    fun status(c:Context,account:String):NexusGeometryTraining.Status?{
        val db=prefs(c);val message=db.getString(key(account,"message"),null)?:return null
        if(db.getBoolean(key(account,"local"),false)){
            val lab=NexusSelfTraining.status(c,"E03")
            return NexusGeometryTraining.Status(account,lab?.optString("message")?.takeIf{it.isNotBlank()}?:message,
                pending=lab?.optString("phase") in setOf("queued","preparing","learning","testing"),local=true)
        }
        return NexusGeometryTraining.Status(account,message,db.getString(key(account,"job"),null),
            db.getBoolean(key(account,"choice"),false),db.getBoolean(key(account,"pending"),false))
    }
    @Synchronized fun pauseCurrent(c:Context,account:String){
        val epoch=prefs(c).getString(key(account,"connection"),null)?:return
        if(status(c,account)?.local==true)NexusSelfTraining.status(c,"E03")?.let{NexusSelfTraining.pauseCourse(c,"E03",NexusSelfTraining.courseRoot(it))}
        check(prefs(c).edit().putBoolean(key(account,"pending"),false).putString(key(account,"message"),"Paused; retained source checkpoints remain.").commit())
        WorkManager.getInstance(c).cancelUniqueWork(work+account+"-"+epoch)
    }
    fun current(c:Context,account:String,epoch:String):Boolean{
        val actual=NexusLibraryNativeTraining.exactSource(account,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
        return actual?.connectionEpoch?.toString()==epoch&&prefs(c).getString(key(account,"connection"),null)==epoch&&
            prefs(c).getBoolean(key(account,"pending"),false)
    }
    @Synchronized fun record(c:Context,account:String,epoch:String,result:NexusGeometryTraining.Status){
        val db=prefs(c);if(db.getString(key(account,"connection"),null)!=epoch||!db.getBoolean(key(account,"pending"),false))return
        val edit=db.edit().putString(key(account,"message"),result.message).putBoolean(key(account,"choice"),result.needsChoice)
            .putBoolean(key(account,"pending"),result.pending&&!result.local).putBoolean(key(account,"local"),result.local)
        if(result.job!=null)edit.putString(key(account,"job"),result.job)else edit.remove(key(account,"job"))
        check(edit.commit())
    }
}
class NexusGeometryTrainingWorker(context:Context,parameters:WorkerParameters):Worker(context,parameters){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext
        val account=inputData.getString("account")?:return Result.failure()
        val epoch=inputData.getString("connection")?:return Result.failure()
        val scheduled=inputData.getBoolean("scheduled",false)
        if(NexusGeometryTrainingContinuation.status(c,account)?.let{it.pending&&!it.local}!=true)return Result.success()
        if(!NexusGeometryTrainingContinuation.current(c,account,epoch)){
            NexusGeometryTrainingContinuation.record(c,account,epoch,NexusGeometryTraining.Status(account,
                "The original Library connection changed. Open Train to resume.",needsChoice=true))
            return Result.success()
        }
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,"geometry-$account","E03"))}
            val deadline=android.os.SystemClock.elapsedRealtime()+7*60_000L
            var actual=NexusGeometryTraining.advance(c,account,signal,epoch,scheduled)
            while(true){
                signal.throwIfCanceled();NexusGeometryTrainingContinuation.record(c,account,epoch,actual)
                if(!actual.pending||android.os.SystemClock.elapsedRealtime()>=deadline)break
                if(!NexusGeometryTrainingContinuation.current(c,account,epoch))break
                // Let external inventory/preparation jobs progress, but keep
                // local curriculum census and source setup moving in one run.
                if(actual.message.startsWith("Preparing retained")||actual.message.startsWith("Preparing genuine"))Thread.sleep(1500)
                actual=NexusGeometryTraining.advance(c,account,signal,epoch,scheduled)
            }
            if(actual.pending)Result.retry()else{
                if(scheduled&&(actual.job!=null||actual.local||actual.settled))inputData.getString("captureMarker")?.let{
                    NexusScheduledSourceTraining.finish(c,"E03",account,it)
                }
                Result.success()
            }
        }catch(e:OperationCanceledException){Result.retry()}
        catch(e:Exception){
            if(signal.isCanceled)return if(isStopped)Result.success()else Result.retry()
            NexusGeometryTrainingContinuation.record(c,account,epoch,NexusGeometryTraining.Status(account,
                e.message?:"Geometry training is waiting for its exact source",needsChoice=true))
            Result.success()
        }
        finally{learning.close()}
    }
}

@Composable
internal fun NexusGeometryTrainAction(activity:Activity,account:String,onClose:()->Unit){
    val app=activity.applicationContext
    var status by remember(account){mutableStateOf<NexusGeometryTraining.Status?>(null)}
    var follow by remember(account){mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(account){
        try{
            val selected=withContext(Dispatchers.IO){NexusGeometryTrainingContinuation.begin(app,account)}
            if(selected==null){status=NexusGeometryTraining.Status(null,"No single readable original-model Library connection is available.",needsChoice=true);return@LaunchedEffect}
            while(true){
                status=withContext(Dispatchers.IO){NexusGeometryTrainingContinuation.status(app,selected)}
                if(status?.pending==false)break
                delay(800)
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(e:Exception){status=NexusGeometryTraining.Status(account.takeIf{it.isNotBlank()},e.message?:"Geometry training unavailable",needsChoice=true)}
    }
    if(follow){
        NexusLibraryNativeTrainingChoice(activity,status?.account?:account,"E03",onClose)
    }else AlertDialog(onDismissRequest=onClose,title={Text("Train Geometry")},
        text={Text(status?.message?:"Checking your Library for genuine 3D model originals…")},
        confirmButton={
            if(status?.needsChoice==true)TextButton(onClick={follow=true}){Text("Open training")}
            else TextButton(onClick=onClose){Text(if(status?.pending!=false)"Continue in background" else "Done")}
        },dismissButton={if(status?.local==true&&status?.pending==true)TextButton(onClick={
            scope.launch{withContext(Dispatchers.IO){NexusSelfTraining.pause(app,"E03")};onClose()}
        }){Text("Pause local learning")}})
}
