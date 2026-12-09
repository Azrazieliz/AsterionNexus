package com.asterion.nexus

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Metadata-only retained catalogue advance discovery; ordinary reads
 * never depend on this persisted periodic job. */
class NexusLibraryInventoryJob:JobService(){
    companion object{
        private const val JOB=0x4e4c4931
        internal fun schedule(c:Context){
            val scheduler=c.getSystemService(JobScheduler::class.java)
            if(scheduler.getPendingJob(JOB)!=null)return
            val job=JobInfo.Builder(JOB,ComponentName(c,NexusLibraryInventoryJob::class.java))
                .setPersisted(true).setRequiresStorageNotLow(true)
                .setPeriodic(30L*60_000L).build()
            NexusCorpusProtocol.require(scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS,
                "RESOURCE","Retained catalogue maintenance could not be scheduled")
        }
    }
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var stopped=AtomicBoolean()
    override fun onStartJob(params:JobParameters):Boolean{
        val token=AtomicBoolean();stopped=token
        worker.execute{
            try{NexusLibraryInventory.maintain(applicationContext){token.get()}}
            finally{if(!token.get())jobFinished(params,false)}
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{stopped.set(true);return true}
    override fun onDestroy(){stopped.set(true);worker.shutdownNow();super.onDestroy()}
}
