package com.asterion.nexus

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.azrael.pixivdumpsync.AppPower
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Local-only preparation is an OS lifetime, not another acquisition engine.
 * No network is required, and the normal network job remains the sole
 * authority for actual original retrieval and permanent publication. */
internal object NexusDownloadV11LocalBookPreparation{
    private const val JOB=61272
    private val running=AtomicBoolean(false)
    @Synchronized fun schedule(context:Context,delay:Long){
        val c=context.applicationContext
        if(!AppPower.enabled(c)||NexusDownloadV11Runtime.paused(c,"Books")||running.get())return
        val scheduler=c.getSystemService(JobScheduler::class.java)?:return
        if(delay>0&&scheduler.getPendingJob(JOB)!=null)return
        // A local scheduling rejection does not invalidate ordinary source
        // acquisition. Its durable exact stage remains recoverable.
        runCatching{
            val job=JobInfo.Builder(JOB,ComponentName(c,NexusDownloadV11LocalBookPreparationJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE).setPersisted(true)
                .setMinimumLatency(delay.coerceAtLeast(0L)).setBackoffCriteria(30_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
            scheduler.schedule(job)
        }
    }
    fun begin()=running.compareAndSet(false,true)
    fun end(){running.set(false)}
}

class NexusDownloadV11LocalBookPreparationJob:JobService(){
    private val active=ConcurrentHashMap<JobParameters,AtomicBoolean>()
    override fun onStartJob(params:JobParameters):Boolean{
        if(!NexusDownloadV11LocalBookPreparation.begin())return false
        val stop=AtomicBoolean(false);active[params]=stop
        try{Thread({
            var pending=false
            try{pending=NexusDownloadV11Runtime.runLocalBookPreparation(applicationContext,stop)}
            catch(e:Exception){android.util.Log.w("NexusDownload","Local English preparation deferred: "+e.javaClass.simpleName);pending=true}
            finally{
                NexusDownloadV11LocalBookPreparation.end()
                if(active.remove(params,stop)){
                    jobFinished(params,false)
                    if(pending)NexusDownloadV11LocalBookPreparation.schedule(applicationContext,60_000L)
                }else if(pending)NexusDownloadV11LocalBookPreparation.schedule(applicationContext,60_000L)
            }
        },"nexus-book-local-preparation").apply{isDaemon=true;start()}}
        catch(t:Throwable){active.remove(params,stop);NexusDownloadV11LocalBookPreparation.end();return false}
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        active.remove(params)?.set(true)
        return true
    }
}
