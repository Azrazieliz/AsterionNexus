package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/** This worker owns no teaching originals or evaluator authority. It rejoins
 * the actual signed campaign transactions. A separate construction campaign opt-in
 * may continue an already signed intake with a current construction permit;
 * separately authorized review workers still own evaluator execution. */
internal class NexusImprovementWorker(c:Context,params:WorkerParameters):Worker(c,params){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}

    override fun doWork():Result {
        val c=applicationContext
        val profile=inputData.getString("profile")?:return Result.failure()
        val id=inputData.getString("campaign")?:return Result.failure()
        if(profile !in NexusIntegratedExecutables.profiles||!NexusCorpusProtocol.uuid.matches(id))return Result.failure()
        if(!NexusInitiativePower.intensiveReady(c))return Result.success()
        val power=NexusInitiativePower.watch(c,signal)
        return try{
            signal.throwIfCanceled()
            if(NexusImprovementCampaign.ownsBackground(c,profile,id)){
                NexusPhoneBudget.ready(c,signal)
                NexusImprovementCampaign.resume(c,profile,id,signal,background=true)
                signal.throwIfCanceled()
                NexusImprovementCampaign.backgroundStatus(c,profile,id,null)
            }
            signal.throwIfCanceled()
            if(!NexusImprovementCampaign.ownsBackground(c,profile,id))stop(c,id)
            Result.success()
        }catch(e:Exception){
            stopped(c,profile,id,e)
        }catch(e:LinkageError){
            stopped(c,profile,id,e)
        }finally{power.close()}
    }
    private fun stopped(c:Context,profile:String,id:String,failure:Throwable):Result{
        if(isStopped||signal.isCanceled)return Result.success() // exact signed background work remains pending
        val reason=NexusImprovementCampaign.backgroundStop(failure)?:return Result.success()
        // If an owner transaction wins the lease, leave it alone. Never let
        // a stale failed worker overwrite its signed phase or clear a pause.
        runCatching{
            if(!NexusImprovementCampaign.backgroundStatus(c,profile,id,reason))stop(c,id)
        }
        return Result.success()
    }
    companion object{
        private fun key(id:String):String{
            require(NexusCorpusProtocol.uuid.matches(id))
            return "nexus-improvement-$id"
        }
        /** The signed host state and WorkManager enqueue are not one disk
         * transaction. Restore only still-live opt-ins, without replacing a
         * running worker or resetting its interval on every application boot. */
        fun recover(c:Context):List<String> = NexusIntegratedExecutables.profiles.mapNotNull{profile->
            try{
                NexusImprovementCampaign.backgroundId(c,profile)?.let{schedule(c,profile,it)}
                null
            }catch(_:Exception){profile}
        }
        fun schedule(c:Context,profile:String,id:String){
            require(profile in NexusIntegratedExecutables.profiles)
            val work=PeriodicWorkRequestBuilder<NexusImprovementWorker>(15,TimeUnit.MINUTES)
                .setInputData(workDataOf("profile" to profile,"campaign" to id))
                .setConstraints(Constraints.Builder().setRequiresCharging(true)
                    .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
                .build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork(key(id),ExistingPeriodicWorkPolicy.KEEP,work)
                .result.get()
        }
        fun stop(c:Context,id:String){WorkManager.getInstance(c).cancelUniqueWork(key(id))}
        fun stopAndAwait(c:Context,id:String){
            WorkManager.getInstance(c).cancelUniqueWork(key(id)).result.get(5,TimeUnit.SECONDS)
        }
    }
}
