package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/** WorkManager carries only a locator. The operator signature, generation,
 * expiry and remaining native calls are checked in the producer lease. */
internal class NexusReviewWorker(c:Context,params:WorkerParameters):Worker(c,params){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext
        val profile=inputData.getString("profile")?:return Result.failure()
        val sha=inputData.getString("trial")?:return Result.failure()
        val generation=inputData.getString("generation")?:return Result.failure()
        if(profile !in NexusIntegratedExecutables.profiles||!NexusCorpusProtocol.sha.matches(sha)||
            !NexusCorpusProtocol.sha.matches(generation))return Result.failure()
        return try{
            signal.throwIfCanceled()
            val pin=NexusIntegratedExecutables.retainedBinding(c,profile,sha)
            val status=NexusPhoneReview.runWithReferences(c,pin,null,signal,false,emptyList(),0L,false,
                worker=generation){}
            if(status==MORE){
                signal.throwIfCanceled()
                enqueue(c,pin,generation,true)
                Result.success()
            }else{
                signal.throwIfCanceled()
                // Permission to finish the evaluator's sealed session on a
                // charger does not grant unattended campaign comparison or
                // activation. The signed campaign opt-in is independent.
                val campaign=NexusImprovementCampaign.backgroundId(c,profile)
                val message=campaign?.let{NexusImprovementCampaign.delivered(c,pin,signal,it)}
                NexusPhoneBudget.changed(profile)
                Result.success(workDataOf("message" to (message?:status).take(500)))
            }
        }catch(e:Exception){
            if(isStopped||signal.isCanceled)return Result.failure()
            // Resource contention consumes no observation permission. A
            // rejected contract or signature needs inspection, not a retry.
            val reason=e.message.orEmpty()
            if((e is IllegalStateException||e is java.io.IOException||reason.startsWith("Not enough working memory"))&&
                runAttemptCount<8)Result.retry()
            else Result.failure(workDataOf("message" to reason.take(500)))
        }
    }
    companion object{
        const val MORE="nexus.review.checkpoint"
        private fun name(sha:String)="nexus-sealed-review-$sha"
        fun pause(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):String{
            WorkManager.getInstance(c).cancelUniqueWork(name(pin.sha)).result.get()
            val until=android.os.SystemClock.elapsedRealtime()+15000L
            while(true){
                signal.throwIfCanceled()
                try{return NexusPhoneReview.control(c,pin,signal,"pause")}
                catch(e:IllegalStateException){
                    if(e.message!="This intelligence is already learning"||android.os.SystemClock.elapsedRealtime()>=until)throw e
                    Thread.sleep(100)
                }
            }
        }
        fun status(c:Context,sha:String):String{
            val entries=WorkManager.getInstance(c).getWorkInfosForUniqueWork(name(sha)).get()
            val active=entries.firstOrNull{!it.state.isFinished}
            return active?.state?.name?:entries.firstNotNullOfOrNull{it.outputData.getString("message")}
                ?:"Queue stopped. Resume the remaining approved steps."
        }
        fun enqueue(c:Context,pin:NexusPrivateReviewSource.Binding,generation:String,append:Boolean=false){
            val limits=Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiresCharging(true).build()
            val work=OneTimeWorkRequestBuilder<NexusReviewWorker>().setInputData(workDataOf(
                "trial" to pin.sha,"profile" to pin.profile,"generation" to generation))
                .setConstraints(limits).setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
            WorkManager.getInstance(c).enqueueUniqueWork(name(pin.sha),
                if(append)ExistingWorkPolicy.APPEND else ExistingWorkPolicy.REPLACE,work).result.get()
        }
    }
}
