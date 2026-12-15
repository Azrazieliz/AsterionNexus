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
            // If Android replays a predecessor after a kill, it may repair
            // the signed successor enqueue but must never enter another arm.
            if(!NexusPhoneReview.rejoinQueue(c,pin,generation))return Result.success()
            val status=NexusPhoneReview.runWithReferences(c,pin,null,signal,false,emptyList(),0L,false,
                worker=generation){}
            if(status==MORE){
                // The next address was committed while holding the lease.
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
            else Result.failure(workDataOf("message" to
                "Review stopped. Inspect the sealed progress and resume from Results."))
        }
    }
    companion object{
        const val MORE="nexus.review.checkpoint"
        private fun name(sha:String)="nexus-sealed-review-$sha"
        private fun slice(generation:String)="nexus-sealed-slice-$generation"
        /** Startup examines retained trial grants only, never media or
         * evaluator evidence. No signed pending dispatch means no enqueue. */
        fun recover(c:Context):List<String> = NexusIntegratedExecutables.profiles.mapNotNull{profile->
            try{
                val trials=NexusIntegratedExecutables.candidates(c,profile)
                var deferred=false
                for(trial in trials)try{NexusPhoneReview.rejoinQueue(c,trial.binding,null)}
                    catch(_:Exception){deferred=true}
                if(deferred)profile else null
            }catch(_:Exception){profile}
        }
        fun pause(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):String{
            // Interrupt a running observation before taking the owner lease.
            // The signed pause is authoritative even if scheduler cleanup fails.
            runCatching{
                val manager=WorkManager.getInstance(c)
                manager.cancelAllWorkByTag(name(pin.sha)).result.get()
                manager.cancelUniqueWork(name(pin.sha)).result.get() // legacy chains
            }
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
        fun status(c:Context,sha:String,generation:String):String{
            val manager=WorkManager.getInstance(c)
            val entries=manager.getWorkInfosForUniqueWork(slice(generation)).get().ifEmpty{
                manager.getWorkInfosForUniqueWork(name(sha)).get()
            }
            val active=entries.firstOrNull{!it.state.isFinished}
            return active?.state?.name?:entries.firstNotNullOfOrNull{it.outputData.getString("message")}
                ?:"Queue stopped. Resume the remaining approved steps."
        }
        fun enqueue(c:Context,pin:NexusPrivateReviewSource.Binding,generation:String){
            val manager=WorkManager.getInstance(c)
            val id=slice(generation)
            // Failed and cancelled tasks are also acknowledgements. Do not
            // silently turn a failed review into a fresh allowance.
            if(manager.getWorkInfosForUniqueWork(id).get().isNotEmpty())return
            val limits=Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiresCharging(true).build()
            val work=OneTimeWorkRequestBuilder<NexusReviewWorker>().setInputData(workDataOf(
                "trial" to pin.sha,"profile" to pin.profile,"generation" to generation))
                .addTag(name(pin.sha)).setConstraints(limits).setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
            // Separate names prevent a dead predecessor from cancelling an
            // already committed successor. Only one address can run at a time.
            manager.enqueueUniqueWork(id,ExistingWorkPolicy.KEEP,work).result.get()
        }
    }
}
