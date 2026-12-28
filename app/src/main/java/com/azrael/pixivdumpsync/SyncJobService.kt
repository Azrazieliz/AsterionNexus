package com.azrael.pixivdumpsync

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Handler
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Live polling and previously authorized manual history share one engine lease. */
class SyncJobService : JobService() {
    private val executor=Executors.newSingleThreadExecutor()
    private data class Run(val stopped:AtomicBoolean,val engine:SyncEngine)
    private val runs=java.util.concurrent.ConcurrentHashMap<Int,Run>()
    override fun onStartJob(params:JobParameters?):Boolean{
        // The new engine owns this provider's recurring work.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredJob(javaClass.name))return false

        val job=params?:return false
        if(!AppPower.enabled(this))return false
        val owner=SessionStore.verifiedAccount(this)?:return false
        val manual=job.jobId==Scheduler.MANUAL_JOB_ID
        if(!manual&&(!SessionStore.autoSync(this)||!SessionStore.followingFeedEnabled(this)))return false
        if(manual&&PixivBackfillRequests.nextDelay(this,owner)==null)return false
        if(!manual&&SyncControl.snapshot().running)return false
        val stopped=AtomicBoolean(false)
        val engine=SyncEngine(applicationContext,owner){stopped.get()}
        val run=Run(stopped,engine)
        if(runs.putIfAbsent(job.jobId,run)!=null)return false
        executor.execute{
            var claimed:PixivBackfillRequests.Request?=null
            var complete=false
            var retry=false
            try{
                if(stopped.get()||!AppPower.enabled(this)||SessionStore.verifiedAccount(this)!=owner)return@execute
                if(manual){
                    val candidate=PixivBackfillRequests.next(this,owner)
                    if(candidate==null||SyncControl.snapshot().running){retry=true;return@execute}
                    val claim=PixivBackfillRequests.claim(this,candidate.id,owner)
                    claimed=claim
                    engine.manualBackfillId=claim.id
                    val stats=engine.run(mode=SyncMode.BACKFILL,selectedOnly=claim.selectedOnly,
                        targetArtistId=claim.artist,queueLiveIfBusy=false)
                    complete=stats.backfillPassCompleted&&SessionStore.verifiedAccount(this)==owner&&!stopped.get()
                    retry=!stats.started||stats.backfillRetryPublication||stopped.get()
                }else{
                    SessionStore.setLastAutoSyncResult(this,"Running",owner)
                    val stats=engine.run(mode=SyncMode.LIVE,selectedOnly=false,feedOnly=true,
                        queueLiveIfBusy=false,automatic=true)
                    retry=stats.errors>0
                    SessionStore.setLastAutoSyncResult(this,when{
                        !stats.started->"Deferred"
                        stats.errors>0->"Finished with "+stats.errors+" error(s)"
                        else->"OK • "+stats.worksCompleted+" downloaded • "+stats.skippedDone+" already done"
                    },owner)
                }
            }catch(t:Throwable){
                retry=true
                if(!manual)SessionStore.setLastAutoSyncResult(this,"Failed • "+(t.message?:t.javaClass.simpleName),owner)
                android.util.Log.w("NexusPixivJob","Retained sync attempt ended",t)
            }finally{
                val saved=runCatching{claimed?.let{
                    PixivBackfillRequests.finish(this,it.id,it.owner,complete,retry||stopped.get())
                }}.isSuccess
                Handler(mainLooper).post{
                    if(runs.remove(job.jobId,run)){
                        // A failed claim/lease uses Android backoff. A retained request
                        // has its own due time and must not be discarded by job completion.
                        val reschedule=!saved||(!manual&&retry)||(manual&&claimed==null&&retry)
                        jobFinished(job,reschedule)
                        if(manual&&!reschedule)runCatching{Scheduler.requestManual(this,force=true)}
                    }else if(manual&&AppPower.enabled(this)){
                        runCatching{Scheduler.requestManual(this)}
                    }
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters?):Boolean{
        val run=params?.let{runs.remove(it.jobId)}
        run?.stopped?.set(true)
        run?.engine?.cancelOwned()
        return AppPower.enabled(this)
    }
    override fun onDestroy(){
        runs.values.forEach{it.stopped.set(true);it.engine.cancelOwned()}
        runs.clear()
        executor.shutdown()
        super.onDestroy()
    }
}
