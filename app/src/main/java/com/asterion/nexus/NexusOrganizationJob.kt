package com.asterion.nexus

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.azrael.pixivdumpsync.AppPower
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
        if(!AppPower.enabled(applicationContext)||!NexusAutomaticOrganization.anyEnabled(applicationContext))return false
        active.remove(params.jobId)?.let{it.stop.set(true);it.future?.cancel(true)}
        if(params.jobId==CONTINUE_JOB)started()
        val run=Run(params);active[params.jobId]=run
        run.future=worker.submit{
            var more=false
            try{
                for(account in FgTeraboxClient.accounts(applicationContext)){
                    if(run.stop.get()||Thread.currentThread().isInterrupted||!AppPower.enabled(applicationContext))break
                    // Gallery subtitle production is independent of the
                    // organization switch. Its own durable worker owns the
                    // speech/translation operation and interruption policy.
                    runCatching{NexusStandaloneOvestWorker.request(applicationContext,account.scope)}
                    if(!com.ailm.android.runtime.NexusAutomationPolicy.enabled(applicationContext,
                            com.ailm.android.runtime.NexusAutomationPolicy.Feature.ORGANIZATION)){
                        // Readback of an already issued move receipt remains
                        // necessary even with new organization disabled.
                        runCatching{NexusLibraryOrganizationAgenda.recoverIssued(applicationContext,account.scope){
                            run.stop.get()||Thread.currentThread().isInterrupted||!AppPower.enabled(applicationContext)
                        }}
                        continue
                    }
                    runCatching{NexusAutomaticOrganization.run(applicationContext,account.scope,params.jobId==CONTINUE_JOB){run.stop.get()||Thread.currentThread().isInterrupted}}
                        .onSuccess{if(it.moreWork)more=true}
                        .onFailure{android.util.Log.w("NexusOrganization","Cycle unavailable: "+it.javaClass.simpleName)}
                }
            }finally{
                main.post{
                    if(active[params.jobId]===run&&!run.stop.get()){
                        active.remove(params.jobId);jobFinished(params,false)
                        runCatching{
                            if(params.jobId==CONTINUE_JOB)finished(applicationContext,more)
                            else if(more)requestContinuation(applicationContext)
                            Unit
                        }
                            .onFailure{android.util.Log.w("NexusOrganization","Continuation deferred",it)}
                    }
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        active.remove(params.jobId)?.let{it.stop.set(true);it.future?.cancel(true)}
        if(params.jobId==CONTINUE_JOB)stopped()
        return AppPower.enabled(applicationContext)&&NexusAutomaticOrganization.anyEnabled(applicationContext)
    }
    override fun onDestroy(){
        if(CONTINUE_JOB in active)stopped()
        active.values.forEach{it.stop.set(true);it.future?.cancel(true)};active.clear()
        worker.shutdownNow();super.onDestroy()
    }
    companion object{
        private const val JOB=153729
        private const val IMMEDIATE_JOB=153730
        private const val CONTINUE_JOB=153731
        private var running=false
        private var requested=false
        @Synchronized private fun started(){running=true;requested=false}
        @Synchronized private fun stopped(){running=false;requested=false}
        @Synchronized private fun finished(context:Context,more:Boolean){
            val next=more||requested
            stopped()
            if(next)enqueue(context,true)
        }
        /** Owner runs and catalogue wakes join the same persisted continuation;
         * rescheduling a running JobScheduler job would stop its live worker. */
        @Synchronized internal fun requestContinuation(context:Context):Boolean{
            if(!AppPower.enabled(context)||!NexusAutomaticOrganization.anyEnabled(context))return false
            if(running){requested=true;return true}
            return enqueue(context,false)
        }
        private fun enqueue(context:Context,replaceFinished:Boolean):Boolean{
            if(!AppPower.enabled(context)||!NexusAutomaticOrganization.anyEnabled(context))return false
            val scheduler=context.getSystemService(JobScheduler::class.java)?:return false
            if(!replaceFinished&&scheduler.getPendingJob(CONTINUE_JOB)!=null)return true
            val service=ComponentName(context,NexusOrganizationJob::class.java)
            check(scheduler.schedule(JobInfo.Builder(CONTINUE_JOB,service)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true).setMinimumLatency(1000L).setPersisted(true).build())==JobScheduler.RESULT_SUCCESS){
                "Organization continuation could not be queued"
            }
            return true
        }
        fun schedule(context:Context,immediate:Boolean=false){
            val scheduler=context.getSystemService(JobScheduler::class.java)?:return
            if(!AppPower.enabled(context)||!NexusAutomaticOrganization.anyEnabled(context)){
                scheduler.cancel(JOB);scheduler.cancel(IMMEDIATE_JOB);scheduler.cancel(CONTINUE_JOB);return
            }
            val service=ComponentName(context,NexusOrganizationJob::class.java)
            if(scheduler.getPendingJob(JOB)==null){
                val result=scheduler.schedule(JobInfo.Builder(JOB,service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                    .setPeriodic(15L*60L*1000L).setPersisted(true).build())
                check(result==JobScheduler.RESULT_SUCCESS){"Automatic organization could not be scheduled"}
            }
            if(immediate&&scheduler.getPendingJob(IMMEDIATE_JOB)==null){
                val result=scheduler.schedule(JobInfo.Builder(IMMEDIATE_JOB,service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true)
                    .setRequiresStorageNotLow(true).setPersisted(true).build())
                check(result==JobScheduler.RESULT_SUCCESS){"Immediate organization could not be queued"}
            }
        }
    }
}
