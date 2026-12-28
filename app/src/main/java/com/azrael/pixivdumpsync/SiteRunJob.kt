package com.azrael.pixivdumpsync

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Resume the same durable manual requests. Each Android job invocation
 * has its own cancellation token: restarting a job cannot revive an
 * interrupted previous worker or finish the replacement's job handle. */
class SiteRunJob:JobService(){
    private class Run{
        val stopped=AtomicBoolean(false)
        var worker:Thread?=null
        fun stop(){stopped.set(true);worker?.interrupt()}
    }
    private val active=mutableMapOf<Int,Run>()
    private val main=Handler(Looper.getMainLooper())
    override fun onStartJob(params:JobParameters):Boolean{
        // The new engine owns this provider's recurring work.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredJob(javaClass.name))return false

        val run=Run()
        active.put(params.jobId,run)?.stop()
        run.worker=thread(name="asterion-manual-provider-backfill"){
            var retry=false
            try{
                SiteRunControl.resumePending(applicationContext){run.stopped.get()||Thread.currentThread().isInterrupted}
            }catch(e:Exception){retry=true}
            finally{
                main.post{
                    if(active[params.jobId]!==run||run.stopped.get())return@post
                    active.remove(params.jobId)
                    jobFinished(params,retry)
                    if(!retry)SiteRunControl.scheduleIfPending(applicationContext,force=true)
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        active.remove(params.jobId)?.stop()
        return true
    }
    override fun onDestroy(){
        active.values.forEach{it.stop()};active.clear()
        super.onDestroy()
    }
}
