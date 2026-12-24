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
            Action.NEED_SUPERVISION->Status("Library ready. No prepared E06 training scope with actual vocal, pronunciation and alignment evidence was found. Raw audio alone cannot supply the existing supervised Voice recipe.",review=true)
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
@Composable internal fun NexusVoiceTrainAction(host:Activity,requested:String,onClose:()->Unit){
    val app=host.applicationContext
    var account by remember{mutableStateOf<String?>(null)};var error by remember{mutableStateOf("")}
    var review by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(true)}
    LaunchedEffect(requested){try{account=withContext(Dispatchers.IO){NexusVoiceTraining.begin(app,requested)};if(account==null)error="Connect the original Library account."}
        catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Voice Train unavailable."}finally{busy=false}}
    val status by produceState<NexusVoiceTraining.Status?>(null,account){val exact=account?:return@produceState
        while(true){value=withContext(Dispatchers.IO){NexusVoiceTraining.status(app,exact)};delay(1500)}}
    if(review)NexusLibraryNativeTrainingChoice(host,account?:requested,"E06",onClose)
    else AlertDialog(onDismissRequest=onClose,title={Text("Train Voice")},text={Text(error.ifBlank{status?.message?:"Checking the original audio Library…"})},
        confirmButton={TextButton(onClick=onClose){Text(if(busy||status?.pending==true)"Continue in background" else "Close")}},
        dismissButton={if(!busy&&status?.review==true)TextButton(onClick={review=true}){Text("View retained training")}})
}
