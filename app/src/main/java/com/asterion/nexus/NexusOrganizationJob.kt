package com.asterion.nexus

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.openlocal.office.core.FgTeraboxClient
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

class NexusOrganizationJob:JobService(){
    private class Run(val params:JobParameters){
        val stop=AtomicBoolean(false)
        var future:Future<*>?=null
    }
    private val worker=Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    private val active=mutableMapOf<Int,Run>()
    override fun onStartJob(params:JobParameters):Boolean{
        active.remove(params.jobId)?.let{it.stop.set(true);it.future?.cancel(true)}
        val run=Run(params);active[params.jobId]=run
        run.future=worker.submit{
            try{
                for(account in FgTeraboxClient.accounts(applicationContext)){
                    if(run.stop.get()||Thread.currentThread().isInterrupted)break
                    runCatching{NexusAutomaticOrganization.run(applicationContext,account.scope){run.stop.get()||Thread.currentThread().isInterrupted}}
                        .onFailure{android.util.Log.w("NexusOrganization","Cycle unavailable: "+it.javaClass.simpleName)}
                }
            }finally{
                main.post{
                    if(active[params.jobId]===run&&!run.stop.get()){active.remove(params.jobId);jobFinished(params,false)}
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        active.remove(params.jobId)?.let{it.stop.set(true);it.future?.cancel(true)}
        return true
    }
    override fun onDestroy(){
        active.values.forEach{it.stop.set(true);it.future?.cancel(true)};active.clear()
        worker.shutdownNow();super.onDestroy()
    }
    companion object{
        private const val JOB=153729
        private const val IMMEDIATE_JOB=153730
        fun schedule(context:Context,immediate:Boolean=false){
            val scheduler=context.getSystemService(JobScheduler::class.java)?:return
            if(!NexusAutomaticOrganization.anyEnabled(context)){scheduler.cancel(JOB);scheduler.cancel(IMMEDIATE_JOB);return}
            val service=ComponentName(context,NexusOrganizationJob::class.java)
            if(scheduler.getPendingJob(JOB)==null){
                val result=scheduler.schedule(JobInfo.Builder(JOB,service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(15L*60L*1000L).setPersisted(true).build())
                check(result==JobScheduler.RESULT_SUCCESS){"Automatic organization could not be scheduled"}
            }
            if(immediate&&scheduler.getPendingJob(IMMEDIATE_JOB)==null){
                val result=scheduler.schedule(JobInfo.Builder(IMMEDIATE_JOB,service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
                check(result==JobScheduler.RESULT_SUCCESS){"Immediate organization could not be queued"}
            }
        }
    }
}
