package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.StandaloneRuntime

/** Private app-owned Train worker over the existing Library catalogue.
 * The native E08 analysis invocation learns population feature statistics
 * and retains reviewed concept examples; it cannot rename or move images. */
internal object NexusE08LibraryTraining {
    private const val PREF="nexus-e08-library-training"
    private fun db(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun key(ref:CoreOwnerArtworkAnalysis.Ref,field:String)="${ref.edition}:${ref.authority}:$field"
    private fun name(ref:CoreOwnerArtworkAnalysis.Ref)="nexus-e08-train-${ref.edition}-${ref.authority}"
    data class Status(val message:String,val running:Boolean)
    fun status(c:Context,ref:CoreOwnerArtworkAnalysis.Ref):Status{
        val p=db(c)
        return Status(p.getString(key(ref,"message"),"Ready to learn from the Library.").orEmpty(),p.getBoolean(key(ref,"running"),false))
    }
    fun begin(c:Context,signal:CancellationSignal):CoreOwnerArtworkAnalysis.Ref?{
        val engine=NexusCoreRecognitionNative(c)
        val selected=engine.selection() as? CoreOwnerArtworkAnalysis.Selection.Selected?:return null
        if(!engine.hasAcquiredContinuation(signal))return null
        val ref=selected.ref
        check(db(c).edit().putBoolean(key(ref,"running"),true).putBoolean(key(ref,"paused"),false)
            .putBoolean(key(ref,"automatic"),false).putString(key(ref,"message"),"Learning from the existing Library and retained Review observations…").commit())
        schedule(c,ref,false);return ref
    }
    private fun autoAllowed(c:Context)=com.azrael.pixivdumpsync.AppPower.enabled(c)&&
        com.ailm.android.runtime.NexusAutomationPolicy.enabled(c,com.ailm.android.runtime.NexusAutomationPolicy.Feature.RECOGNITION)&&
        NexusInitiativePower.intensiveReady(c)
    fun isAutomatic(c:Context,ref:CoreOwnerArtworkAnalysis.Ref)=db(c).getBoolean(key(ref,"automatic"),false)
    fun automaticReady(c:Context,ref:CoreOwnerArtworkAnalysis.Ref)=!isAutomatic(c,ref)||autoAllowed(c)
    /** A selected, independently admitted E08 can acquire new ordinary
     * source evidence without the owner having to start another pass. */
    fun automatic(c:Context,signal:CancellationSignal){
        signal.throwIfCanceled()
        if(!autoAllowed(c))return
        val engine=NexusCoreRecognitionNative(c)
        val selected=engine.selection() as? CoreOwnerArtworkAnalysis.Selection.Selected?:return
        val ref=selected.ref
        val prefs=db(c)
        if(prefs.getBoolean(key(ref,"paused"),prefs.getString(key(ref,"message"),"").orEmpty().startsWith("Paused;")))return
        if(!prefs.getBoolean(key(ref,"running"),false)){
            if(!engine.hasAcquiredContinuation(signal))return
            check(prefs.edit().putBoolean(key(ref,"running"),true).putBoolean(key(ref,"automatic"),true)
                .putString(key(ref,"message"),"Continuing incremental exact Library learning.").commit())
        }
        schedule(c,ref,false)
    }
    fun stop(c:Context,ref:CoreOwnerArtworkAnalysis.Ref){
        db(c).edit().putBoolean(key(ref,"running"),false).putBoolean(key(ref,"paused"),true).putString(key(ref,"message"),"Paused; exact learning cursor retained.").commit()
        WorkManager.getInstance(c).cancelUniqueWork(name(ref))
    }
    fun schedule(c:Context,ref:CoreOwnerArtworkAnalysis.Ref,continuation:Boolean,notBefore:Long?=null){
        val job=OneTimeWorkRequestBuilder<NexusE08LibraryTrainingWorker>()
            .setInputData(workDataOf("edition" to ref.edition,"authority" to ref.authority))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiresCharging(isAutomatic(c,ref)).setRequiredNetworkType(NetworkType.CONNECTED).build())
            .apply{if(notBefore!=null)setInitialDelay((notBefore-System.currentTimeMillis()).coerceAtLeast(0L),java.util.concurrent.TimeUnit.MILLISECONDS)}
            .build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(ref),if(continuation)ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,job)
    }
    fun run(c:Context,ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):StandaloneRuntime.E08LearningSlice?{
        val p=db(c);if(!p.getBoolean(key(ref,"running"),false)||!automaticReady(c,ref))return null
        // The current edition and immutable Library source are independently
        // reopened by Core on every slice.
        val next=StandaloneRuntime.trainE08LibrarySlice(ref,p.getLong(key(ref,"order"),-1L),p.getInt(key(ref,"image"),0),
            p.getBoolean(key(ref,"preferDeferred"),true),p.getLong(key(ref,"sourceChange"),0L),signal)
        signal.throwIfCanceled()
        if(!p.getBoolean(key(ref,"running"),false))return null
        check(p.edit().putLong(key(ref,"order"),next.order).putInt(key(ref,"image"),next.imageId)
            .putString(key(ref,"message"),next.message)
            .putBoolean(key(ref,"preferDeferred"),!next.deferredProgress)
            .apply{next.sourceChangeSequence?.let{putLong(key(ref,"sourceChange"),it)}}
            .putBoolean(key(ref,"running"),!next.complete&&(next.retry||next.deferredProgress||next.nextRetryAt!=null||
                next.order!=p.getLong(key(ref,"order"),-1L)||next.imageId!=p.getInt(key(ref,"image"),0))).commit())
        return next
    }
}
class NexusE08LibraryTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val edition=inputData.getString("edition")?:return Result.failure()
        val ref=runCatching{CoreOwnerArtworkAnalysis.Ref(edition,inputData.getLong("authority",0L))}.getOrNull()?:return Result.failure()
        if(!NexusE08LibraryTraining.automaticReady(applicationContext,ref))return Result.success()
        val learning=NexusBackgroundLearningDemand.observe(applicationContext,signal)
        val power=if(NexusE08LibraryTraining.isAutomatic(applicationContext,ref))NexusInitiativePower.watch(applicationContext,signal)else null
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(applicationContext,"E08-${ref.edition}-${ref.authority}","E08"))}
            val next=NexusE08LibraryTraining.run(applicationContext,ref,signal)?:return Result.success()
            if(isStopped)return Result.success()
            if(next.retry)return Result.retry()
            if(!next.complete&&NexusE08LibraryTraining.status(applicationContext,ref).running)
                NexusE08LibraryTraining.schedule(applicationContext,ref,true,next.nextRetryAt)
            Result.success()
        }catch(e:InterruptedException){Thread.currentThread().interrupt();Result.retry()}
        catch(_:OperationCanceledException){if(isStopped)Result.success()else Result.retry()}
        catch(_:Exception){Result.retry()}
        finally{power?.close();learning.close()}
    }
}
