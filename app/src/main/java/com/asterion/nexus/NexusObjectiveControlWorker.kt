package com.asterion.nexus

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Cancellation reconciliation is independent of idle production and never
 * starts new work. It remains available while the rest of autonomous work
 * is paused or the phone is being used. */
internal class NexusObjectiveControlWorker(c:Context,p:WorkerParameters):Worker(c,p){
    override fun doWork():Result=try{
        while(!isStopped&&NexusPersistentIntent.advanceControl(applicationContext)){}
        if(NexusPersistentIntent.pendingControl(applicationContext))Result.retry()else Result.success()
    }catch(_:Exception){Result.retry()}
    companion object{
        fun wake(c:Context){
            WorkManager.getInstance(c.applicationContext).enqueueUniqueWork("nexus-objective-control",ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<NexusObjectiveControlWorker>().setBackoffCriteria(BackoffPolicy.LINEAR,10L,TimeUnit.SECONDS).build())
        }
    }
}
