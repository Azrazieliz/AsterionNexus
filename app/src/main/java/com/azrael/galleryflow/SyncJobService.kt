package com.azrael.galleryflow

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/**
 * JobScheduler already grants a bounded background execution window for
 * scheduled gallery Live sync. Android 12+ must not start a dataSync
 * foreground service from an ordinary background JobService invocation.
 *
 * The previous startForegroundService() in onStartJob crashed the entire
 * application on Android 17 (ForegroundServiceStartNotAllowedException).
 * Run the scheduled work inside this JobService and call jobFinished only
 * after the worker ends. User-initiated sync still uses the notification
 * foreground service; manual requests and retry receipts are unchanged.
 */
class SyncJobService : JobService() {
    private val executor=Executors.newSingleThreadExecutor()
    private val active=AtomicBoolean(false)
    @Volatile private var worker:Future<*>?=null
    @Volatile private var stopped=false
    @Volatile private var generation=0L
    @Volatile private var owner:Thread?=null

    override fun onStartJob(params:JobParameters?):Boolean {
        // The new engine owns this provider's recurring work.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredJob(javaClass.name))return false

        if(params==null ||
            !com.azrael.pixivdumpsync.AppPower.enabled(this) ||
            !Prefs.autoSync(this) ||
            SyncControl.snapshot().running ||
            !active.compareAndSet(false,true))return false
        stopped=false
        val lease=++generation
        return try{
            worker=executor.submit {
                owner=Thread.currentThread()
                fun allowed()=lease==generation&&!stopped&&!Thread.currentThread().isInterrupted&&
                    com.azrael.pixivdumpsync.AppPower.enabled(applicationContext)&&
                    Prefs.autoSync(applicationContext)
                try{
                    if(allowed()){
                        val stats=SyncEngine(applicationContext).run(SyncMode.LIVE)
                        // History is separately opt-in. Its worker admits
                        // one transactional page and at most four new
                        // albums per authorized source before yielding.
                        if(!stats.interrupted&&allowed()&&!SyncControl.snapshot().running)
                            SyncEngine(applicationContext).run(SyncMode.BACKFILL)
                    }
                }catch(t:Throwable){
                    Log.e("AsterionGalleryJob","Scheduled gallery sync failed",t)
                }finally{
                    owner=null
                    if(lease==generation)active.set(false)
                    if(lease==generation&&!stopped){
                        // JobScheduler owns the background lifetime; do not
                        // fabricate a foreground service launch from here.
                        jobFinished(params,false)
                    }
                }
            }
            true
        }catch(t:RuntimeException){
            active.set(false)
            Log.e("AsterionGalleryJob","Could not schedule gallery job",t)
            false
        }
    }

    override fun onStopJob(params:JobParameters?):Boolean {
        stopped=true
        generation++
        if(active.getAndSet(false)){
            SyncControl.stopScheduled(owner)
            worker?.cancel(true)
        }
        return com.azrael.pixivdumpsync.AppPower.enabled(this) &&
            Prefs.autoSync(this)
    }

    override fun onDestroy(){
        stopped=true
        generation++
        SyncControl.stopScheduled(owner)
        worker?.cancel(true)
        executor.shutdownNow()
        super.onDestroy()
    }
}
