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
import com.openlocal.office.core.FgPermanentStorage
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/** The one permanent filesystem has one durable metadata frontier even
 * when no Library screen or Core run is open. The existing catalogue owns
 * all checkpoints, incremental page/delta cursors and identity verification;
 * this service only resumes its ordinary bounded slices. It does not read
 * originals, create folders, grant automation or rebuild an existing index. */
class NexusFilesystemCatalogueJob:JobService(){
    private class Run(val params:JobParameters){
        val stopped=AtomicBoolean(false)
        var future:Future<*>?=null
    }
    private val worker=Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    private var active:Run?=null
    override fun onStartJob(params:JobParameters):Boolean{
        if(!AppPower.enabled(applicationContext))return false
        if(!claim())return false
        val run=Run(params);active=run
        run.future=worker.submit{
            val app=applicationContext
            var next=0L
            fun running()=!run.stopped.get()&&!Thread.currentThread().isInterrupted&&AppPower.enabled(app)
            try{
                val owner=FgPermanentStorage.checked(app)
                if(owner!=null&&!owner.expired&&running()){
                    fun current()=running()&&FgPermanentStorage.current(app)?.let{
                        it.generation==owner.generation&&it.browser==owner.browser&&!it.expired
                    }==true
                    val cloud=FgTeraboxClient.forScope(app,owner.browser)
                    FgTeraboxSearchIndex(app,cloud,owner.browser,null).use{index->
                        val slice=index.prepareArtworkCatalogSlice{current()}
                        if(current()&&!slice.sessionRequired){
                            next=when{
                                slice.continuationReady->System.currentTimeMillis()+1000L
                                slice.retryAtMs>0L->slice.retryAtMs
                                !slice.complete->System.currentTimeMillis()+30_000L
                                else->0L
                            }
                        }
                    }
                }
            }catch(error:Exception){
                // No local migration problem, cooldown or interruption
                // becomes a credential rejection. Native verified rejection
                // is handled by the single authority and stops network work.
                if(running()&&FgPermanentStorage.current(app)?.expired!=true)
                    next=(error as? com.openlocal.office.core.FgProviderRateGate.RateLimitedException)?.retryAtMs
                        ?:System.currentTimeMillis()+60_000L
            }finally{
                main.post{
                    if(active===run&&!run.stopped.get()){
                        active=null;jobFinished(params,false)
                        runCatching{finish(app,next)}.onFailure{android.util.Log.w("NexusCatalogue","Metadata continuation deferred")}
                    }
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        active?.takeIf{it.params.jobId==params.jobId}?.let{it.stopped.set(true);it.future?.cancel(true);active=null;release()}
        return AppPower.enabled(applicationContext)&&FgPermanentStorage.current(applicationContext)?.expired!=true
    }
    override fun onDestroy(){
        active?.let{it.stopped.set(true);it.future?.cancel(true);active=null;release()}
        worker.shutdownNow();super.onDestroy()
    }
    companion object{
        private const val PERIODIC=153733
        private const val CONTINUE=153734
        private var running=false
        private var requested=false
        @Synchronized private fun claim():Boolean{
            if(running){requested=true;return false}
            running=true;requested=false;return true
        }
        @Synchronized private fun release(){running=false;requested=false}
        private fun eligible(app:Context)=AppPower.enabled(app)&&FgPermanentStorage.current(app)?.let{!it.expired}==true
        private fun builder(app:Context,id:Int)=JobInfo.Builder(id,ComponentName(app,NexusFilesystemCatalogueJob::class.java))
            .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
        @Synchronized internal fun configure(context:Context){
            val app=context.applicationContext
            if(!eligible(app)){cancel(app);return}
            val scheduler=app.getSystemService(JobScheduler::class.java)
            if(scheduler.getPendingJob(PERIODIC)==null)check(scheduler.schedule(builder(app,PERIODIC)
                .setPeriodic(15*60_000L).build())==JobScheduler.RESULT_SUCCESS){"Library metadata wake unavailable"}
            request(app)
        }
        @Synchronized internal fun request(context:Context,replaceDelayed:Boolean=false){
            val app=context.applicationContext
            if(!eligible(app))return
            if(running){requested=true;return}
            schedule(app,System.currentTimeMillis()+1000L,replaceDelayed)
        }
        private fun schedule(app:Context,at:Long,replace:Boolean){
            if(!eligible(app))return
            val scheduler=app.getSystemService(JobScheduler::class.java)
            if(!replace&&scheduler.getPendingJob(CONTINUE)!=null)return
            check(scheduler.schedule(builder(app,CONTINUE).setMinimumLatency((at-System.currentTimeMillis()).coerceAtLeast(1000L))
                .build())==JobScheduler.RESULT_SUCCESS){"Library metadata continuation unavailable"}
        }
        @Synchronized private fun finish(app:Context,next:Long){
            val wake=requested
            release()
            if(!eligible(app))return
            if(next>0L)schedule(app,next,true)
            else if(wake)schedule(app,System.currentTimeMillis()+1000L,true)
        }
        @Synchronized internal fun cancel(context:Context){
            val scheduler=context.getSystemService(JobScheduler::class.java)
            scheduler.cancel(PERIODIC);scheduler.cancel(CONTINUE)
        }
    }
}
