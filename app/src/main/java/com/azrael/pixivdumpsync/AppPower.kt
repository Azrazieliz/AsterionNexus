package com.azrael.pixivdumpsync

import android.app.job.JobScheduler
import android.content.Context

/** One persistent master switch, independent of all artist and site preferences.
 * OFF prevents scheduled and manual background networking, preserving all queues. */
object AppPower {
    private const val NAME="asterion_master_power"
    // Serialize only background effects. OFF is still stored immediately;
    // an old cancelAll cannot race a later ON rebuilding the same jobs.
    private val changes=PowerChanges(java.util.concurrent.Executors.newSingleThreadExecutor{task->
        Thread(task,"asterion-power-effects").apply{isDaemon=true}
    })
    fun enabled(context:Context):Boolean =
        context.getSharedPreferences(NAME,Context.MODE_PRIVATE).getBoolean("enabled",true)
    internal fun ticket():Any=changes.ticket()
    internal fun current(context:Context,ticket:Any):Boolean=changes.active(ticket)&&enabled(context)

    @Synchronized fun set(context:Context,value:Boolean) {
        context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit()
            .putBoolean("enabled",value).commit()
        val request=changes.replace()
        if(value){
            BackfillStatusNotification.show(context)
            // Scheduling and database initialization must never run on the UI
            // thread when the user resumes a large existing library.
            val app=context.applicationContext
            changes.dispatch(request) resume@{
                if(!current(app,request))return@resume
                fun step(action:()->Unit){
                    if(current(app,request))runCatching(action)
                }
                android.os.Process.setThreadPriority(
                    android.os.Process.THREAD_PRIORITY_BACKGROUND)
                // On paused startup these operations are skipped. Resume
                // initializes them here so no source is silently lost.
                runCatching{
                    com.azrael.galleryflow.GalleryDb(app).use{
                        it.seedCatalogOnce(app)
                    }
                }
                step{AlohaDefaults.ensure(app)}
                step{CreatorNames.seed(app)}
                step{Scheduler.ensure(app)}
                step{XPhotoScheduler.ensure(app)}
                step{com.azrael.galleryflow.Scheduler.ensure(app)}
                step{com.asterion.videoflow.Scheduling.ensure(app)}
                step{SourceIndex.ensure(app)}
                step{SiteRunControl.scheduleIfPending(app)}
                step{CreatorArchiveScheduler.ensure(app)}
                step{KoikatsuFollowing.ensure(app)}
                step{RounderDispatch.ensure(app)}
                step{com.asterion.nexus.NexusOrganizationJob.schedule(app,immediate=true)}
                step{Mp4SeriesSync.ensure(app)}
                step{TorrentSourceBackfill.ensure(app)}
                step{DirectDownloadRetry.ensure(app)}
                step{AsterionDownloadWorker.ensure(app)}
                if(!current(app,request))return@resume
                runCatching{NovelEpubService.ensure(app)}
                runCatching{ChapterRecovery.ensure(app)}
                step{NduCloudScheduler.restoreAfterPowerOn(app)}
                step{RounderDispatch.scanAsync(app)}
                step{com.asterion.videoflow.NexusDirectAcquisitionWorker.restoreQueuedAfterPowerOn(app)}
            }
        }else{
            // The active established phone body is captured now, not by
            // the delayed OFF effects that may see a newer power cycle.
            NduPhoneBodyCancellation.live.powerOff()
            BackfillStatusNotification.hide(context)
            // Persist the OFF state above before doing any cancellation.
            // Crucially, never block a frozen UI on JobScheduler, service
            // teardown or the TeraBox uploader. All workers consult enabled().
            com.azrael.galleryflow.SyncControl.stop()
            SyncControl.stop()
            val app=context.applicationContext
            changes.dispatch(request) stop@{
                fun superseded()=!changes.active(request)||enabled(app)
                if(superseded())return@stop
                runCatching{Scheduler.cancel(app)}
                if(superseded())return@stop
                runCatching{XPhotoScheduler.cancel(app)}
                if(superseded())return@stop
                runCatching{com.azrael.galleryflow.Scheduler.cancel(app)}
                if(superseded())return@stop
                runCatching{com.asterion.videoflow.Scheduling.cancel(app)}
                if(superseded())return@stop
                runCatching{
                    app.startService(android.content.Intent(app,NduUploadService::class.java)
                        .setAction(NduUploadService.ACTION_STOP))
                }
                // Do not delete any downloaded files, subscriptions, or queues.
                for(service in listOf(
                    com.azrael.galleryflow.SyncForegroundService::class.java,
                    com.asterion.videoflow.TransferService::class.java,
                    ChapterArchiveService::class.java,
                    NduUploadService::class.java
                )){
                    if(superseded())return@stop
                    runCatching{app.stopService(android.content.Intent(app,service))}
                }
                if(!enabled(app))runCatching{app.getSystemService(JobScheduler::class.java)?.cancelAll()}
            }
        }
    }
}
