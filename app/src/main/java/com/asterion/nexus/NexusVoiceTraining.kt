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
        val db=prefs(c)
        return db.getString(key(account,"message"),null)?.let{Status(it,db.getBoolean(key(account,"pending"),false),db.getBoolean(key(account,"review"),false))}
    }
    @Synchronized fun begin(c:Context,requested:String):String?{
        val actual=source(c,requested)?:return null;val account=actual.account;val epoch=actual.connectionEpoch.toString()
        NexusArtworkTrainingSetup.request(c,account,"E06")
        if(!current(c,account,epoch))check(prefs(c).edit().putString(key(account,"epoch"),epoch).putString(key(account,"message"),"Checking your Library for retained Voice training…")
            .putBoolean(key(account,"pending"),true).putBoolean(key(account,"review"),false).commit())
        val work=OneTimeWorkRequestBuilder<NexusVoiceTrainingWorker>().setInputData(workDataOf("account" to account,"epoch" to epoch))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e06-training-$account-$epoch",ExistingWorkPolicy.KEEP,work).result.get(30,TimeUnit.SECONDS)
        return account
    }
    fun current(c:Context,account:String,epoch:String)=source(c,account)?.connectionEpoch?.toString()==epoch&&
        prefs(c).getString(key(account,"epoch"),null)==epoch&&status(c,account)?.pending==true
    @Synchronized fun record(c:Context,account:String,epoch:String,result:Status){
        if(prefs(c).getString(key(account,"epoch"),null)!=epoch)return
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
    internal enum class Action{DISPATCH,REVIEW,PREPARE,NEED_SUPERVISION}
    internal fun decision(prepared:Int,choices:Int,started:Int,saved:Int,needsReview:Boolean,canPrepare:Boolean):Action=when{
        prepared==1&&choices==0&&started==0&&saved==0&&!needsReview->Action.DISPATCH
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
            Action.REVIEW->Status("Reopen the retained Voice training or review its exact supervision.",review=true)
            Action.PREPARE->{NexusLibraryNativeTraining.prepare(c,checkNotNull(available.preparation));Status("Preparing the retained Library catalogue…",pending=true)}
            Action.NEED_SUPERVISION->NexusVoiceCloudAcoustics.advance(c,actual,signal)
        }
    }
}
class NexusVoiceTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val account=inputData.getString("account")?:return Result.failure();val epoch=inputData.getString("epoch")?:return Result.failure()
        if(!NexusVoiceTraining.current(c,account,epoch))return Result.success()
        return try{
            val result=NexusVoiceTraining.advance(c,account,epoch,signal);NexusVoiceTraining.record(c,account,epoch,result)
            if(result.pending)Result.retry()else Result.success()
        }catch(e:OperationCanceledException){Result.retry()}
        catch(e:Exception){val message=e.message?:"Voice training unavailable"
            if(message.startsWith("E_PENDING:")||message.startsWith("E_PARTNER_PENDING:")||message.startsWith("E_CONFLICT: metadata store is already owned"))Result.retry()
            else{NexusVoiceTraining.record(c,account,epoch,NexusVoiceTraining.Status(message,review=true));Result.success()}}
    }
}
class NexusVoiceLocalTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val job=inputData.getString("job")?:return Result.failure();val binding=inputData.getString("binding")?:return Result.failure()
        if(!NexusVoiceTraining.localCurrent(c,binding))return Result.success()
        return try{
            val exact=checkNotNull(NexusVoiceTraining.retainedLocal(c,signal))
            require(exact.job==job&&exact.binding==binding){"The reviewed vocal originals changed."}
            val review=NexusVoiceForeground.reopenReview(c,exact,signal);val intake=review.start(signal)
            val result=NexusCreatorTraining.runFull(c,intake,signal){message->
                signal.throwIfCanceled()
                if(NexusVoiceTraining.localCurrent(c,binding))NexusVoiceTraining.record(c,NexusVoiceTraining.LOCAL,binding,NexusVoiceTraining.Status(message,pending=true))
            }
            require(result.getString("profile")=="E06"&&result.getString("job")==job&&result.getString("approvalBinding")==binding)
            if(result.getBoolean("complete")){
                NexusCreatorDrafts(c,job).exclusive{
                    val checkpoint=checkNotNull(NexusCreatorTraining.fullTerminal(c,job,"E06",signal))
                    require(checkpoint.profile=="E06"&&checkpoint.job==job&&checkpoint.approval==binding&&
                        checkpoint.requestSha==result.getString("requestSha256")&&checkpoint.checkpointSha==result.getString("checkpointSha256"))
                }
                intake.recheck(c,signal)
                NexusVoiceTraining.record(c,NexusVoiceTraining.LOCAL,binding,NexusVoiceTraining.Status("Native Voice learning checkpoint retained; quality still requires evaluation."))
                Result.success()
            }else{
                NexusVoiceTraining.record(c,NexusVoiceTraining.LOCAL,binding,NexusVoiceTraining.Status("Retained learning step ${result.getInt("step")}; continuing the same originals…",pending=true))
                Result.retry()
            }
        }catch(e:OperationCanceledException){Result.retry()}
        catch(e:Exception){
            val message=e.message?:"Reviewed Voice training unavailable."
            if(NexusResidentBudget.refusal(e)?.let{it!=NexusResidentBudget.Refusal.REVIEW&&it!=NexusResidentBudget.Refusal.UNAVAILABLE}==true)Result.retry()
            else{NexusVoiceTraining.record(c,NexusVoiceTraining.LOCAL,binding,NexusVoiceTraining.Status(message,review=true));Result.success()}
        }catch(_:LinkageError){NexusVoiceTraining.record(c,NexusVoiceTraining.LOCAL,binding,NexusVoiceTraining.Status("The matching native Voice runtime is unavailable.",review=true));Result.failure()}
    }
}
class NexusVoiceAcousticTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val address=inputData.getString("approval")?:return Result.failure()
        if(!NexusVoiceTraining.acousticCurrent(c,address))return Result.success()
        return try{
            val approval=NexusLibraryLearningApproval.requireActive(c,address,signal);require(approval.profile=="E06")
            val progress=NexusLibraryLearningExecution.advance(c,address,signal){message->
                signal.throwIfCanceled()
                if(NexusVoiceTraining.acousticCurrent(c,address))NexusVoiceTraining.record(c,NexusVoiceTraining.ACOUSTIC,address,NexusVoiceTraining.Status(message,pending=true))
            }
            val status=if(progress.complete)NexusVoiceTraining.Status("Native acoustic component learned and retained. Speech, singing and identity qualification remain separate.")
                else NexusVoiceTraining.Status("Acoustic checkpoint ${progress.step} of ${progress.steps}; continuing…",pending=true)
            NexusVoiceTraining.record(c,NexusVoiceTraining.ACOUSTIC,address,status)
            if(progress.complete)Result.success()else Result.retry()
        }catch(e:OperationCanceledException){Result.retry()}
        catch(e:Exception){NexusVoiceTraining.record(c,NexusVoiceTraining.ACOUSTIC,address,NexusVoiceTraining.Status(e.message?:"Acoustic study unavailable.",review=true));Result.success()}
    }
}
@Composable internal fun NexusVoiceTrainAction(host:Activity,requested:String,onClose:()->Unit){
    val app=host.applicationContext
    var account by remember{mutableStateOf<String?>(null)};var error by remember{mutableStateOf("")}
    var review by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(true)}
    var local by remember{mutableStateOf(false)};val scope=rememberCoroutineScope()
    LaunchedEffect(requested){try{
        val initial=withContext(Dispatchers.IO){
            (NexusVoiceTraining.begin(app,requested)?:NexusVoiceTraining.beginAcoustic(app,CancellationSignal())) to (NexusVoiceTraining.retainedLocal(app,CancellationSignal())!=null)
        }
        account=initial.first;local=initial.second
        if(account==null)error=if(local)"A previously reviewed vocal training set is available." else "Connect the original Library account, or select actual on-device Library audio for acoustic learning."
    }
        catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Voice Train unavailable."}finally{busy=false}}
    val status by produceState<NexusVoiceTraining.Status?>(null,account){val exact=account?:return@produceState
        while(true){value=withContext(Dispatchers.IO){NexusVoiceTraining.status(app,exact)};delay(1500)}}
    if(review&&account!=NexusVoiceTraining.LOCAL&&account!=NexusVoiceTraining.ACOUSTIC)NexusLibraryNativeTrainingChoice(host,account?:requested,"E06",onClose)
    else AlertDialog(onDismissRequest=onClose,title={Text("Train Voice")},text={Text(error.ifBlank{status?.message?:"Checking the original audio Library…"})},
        confirmButton={TextButton(onClick=onClose){Text(if(busy||status?.pending==true)"Continue in background" else "Close")}},
        dismissButton={if(!busy){
            if(local&&account!=NexusVoiceTraining.LOCAL&&status?.pending!=true)TextButton(onClick={busy=true;error="";scope.launch{
                try{account=withContext(Dispatchers.IO){NexusVoiceTraining.beginLocal(app,CancellationSignal())};if(account==null)error="The reviewed recordings are unavailable."}
                catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Voice training unavailable."}finally{busy=false}
            }}){Text("Train reviewed vocals")}
            else if(status?.review==true&&account!=NexusVoiceTraining.LOCAL&&account!=NexusVoiceTraining.ACOUSTIC)TextButton(onClick={review=true}){Text("View retained training")}
            if(status?.pending!=true)TextButton(onClick={busy=true;scope.launch{
                try{
                    val existing=withContext(Dispatchers.IO){NexusVoiceTraining.beginAcoustic(app,CancellationSignal())}
                    if(existing!=null){account=existing;error=""}
                    else {host.startActivity(NexusExecutableLearningActivity.libraryStudy(host,"E06"));onClose()}
                }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Acoustic learning unavailable."}finally{busy=false}
            }}){Text("Train Library audio")}
        }})
}
