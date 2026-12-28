package com.azrael.pixivdumpsync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/** Schedules recovery after network returns or Android restarts the app. */
object ChapterRecovery {
    private const val JOB_ID=28913
    fun ensure(context:Context){
        val manager=context.getSystemService(JobScheduler::class.java)
        if(manager.allPendingJobs.any{it.id==JOB_ID})return
        manager.schedule(JobInfo.Builder(JOB_ID,
            ComponentName(context,ChapterRecoveryService::class.java))
            .setPersisted(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(15*60*1000L)
            .build())
    }
}
class ChapterRecoveryService:JobService(){
    private var active:Thread?=null
    override fun onStartJob(params:JobParameters?):Boolean {
        // The new engine owns this provider's recurring work.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredJob(javaClass.name))return false

        val job=params?:return false
        if(!AppPower.enabled(this))return false
        val app=applicationContext
        active?.interrupt()
        val worker=Thread({
            val completed=runCatching{
                val pending=ChapterQueue(app).use{db->
                    // Only the archive runner may recover old worker claims.
                    ChapterPublication.repair(app,db)
                    if(db.count("publication_pending")>0)NduCloudScheduler.requestImmediate(app)
                    db.retryDueFailures()
                    db.refreshDue()
                    db.next()!=null||(!ChapterArchives.active()&&db.count("working")>0)
                }
                if(pending&&!Thread.currentThread().isInterrupted&&AppPower.enabled(app))
                    ChapterArchives.start(app)
            }.isSuccess
            val self=Thread.currentThread()
            android.os.Handler(mainLooper).post{
                if(active===self){
                    active=null
                    jobFinished(job,!completed&&AppPower.enabled(app))
                }
            }
        },"nexus-comic-recovery")
        active=worker
        worker.start()
        return true
    }
    override fun onStopJob(params:JobParameters?):Boolean{
        active?.interrupt();active=null
        return AppPower.enabled(this)
    }
    override fun onDestroy(){
        active?.interrupt();active=null
        super.onDestroy()
    }
}
