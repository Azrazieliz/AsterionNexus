package com.asterion.nexus

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ConcurrentHashMap

/** Metadata-only retained catalogue advance discovery; ordinary reads
 * never depend on this persisted periodic job. */
class NexusLibraryInventoryJob:JobService(){
    companion object{
        private const val JOB=0x4e4c4931
        private const val CONTINUE_A=0x4e4c4932
        private const val CONTINUE_B=0x4e4c4933
        /** Install maintenance once. A cold UI launch never enumerates
         * a provider or replaces an existing inventory. */
        @JvmStatic fun ensureMaintenance(c:Context){
            runCatching{
                if(schedule(c.applicationContext))scheduleContinuation(c.applicationContext)
            }.onFailure{android.util.Log.w("NexusLibrary","Metadata maintenance dispatch unavailable",it)}
        }
        internal fun schedule(c:Context):Boolean{
            val scheduler=c.getSystemService(JobScheduler::class.java)
            if(scheduler.getPendingJob(JOB)!=null)return false
            val job=JobInfo.Builder(JOB,ComponentName(c,NexusLibraryInventoryJob::class.java))
                .setPersisted(true).setRequiresStorageNotLow(true)
                .setPeriodic(30L*60_000L).build()
            NexusCorpusProtocol.require(scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS,
                "RESOURCE","Retained catalogue maintenance could not be scheduled")
            return true
        }
        internal fun scheduleContinuation(c:Context,active:Int=-1){
            val scheduler=c.getSystemService(JobScheduler::class.java)
            val next=if(active==CONTINUE_A)CONTINUE_B else CONTINUE_A
            if(listOf(CONTINUE_A,CONTINUE_B).any{it!=active&&scheduler.getPendingJob(it)!=null})return
            val job=JobInfo.Builder(next,ComponentName(c,NexusLibraryInventoryJob::class.java))
                .setPersisted(true).setRequiresStorageNotLow(true).setMinimumLatency(15_000L).build()
            NexusCorpusProtocol.require(scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS,
                "RESOURCE","Catalogue continuation could not be scheduled")
        }
    }
    private val worker=Executors.newSingleThreadExecutor()
    private val running=ConcurrentHashMap<Int,AtomicBoolean>()
    override fun onStartJob(params:JobParameters):Boolean{
        val token=AtomicBoolean();running.put(params.jobId,token)?.set(true)
        worker.execute{
            try{
                if(!token.get()&&NexusLibraryInventory.maintain(applicationContext){token.get()}&&!token.get())
                    scheduleContinuation(applicationContext,params.jobId)
            }catch(_:Exception){
                // The periodic job and retained source cursors remain the
                // durable recovery path if a one-shot dispatch fails.
            }finally{
                running.remove(params.jobId,token)
                if(!token.get())jobFinished(params,false)
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{running.remove(params.jobId)?.set(true);return true}
    override fun onDestroy(){running.values.forEach{it.set(true)};worker.shutdownNow();super.onDestroy()}
}
