package com.azrael.pixivdumpsync

import android.content.Context

/** One persistent master switch, independent of all artist and site preferences.
 * OFF prevents scheduled and manual background networking, preserving all queues. */
object AppPower {
    private const val LEGACY="asterion_master_power"
    private fun marker(context:Context)=AcquisitionPowerMarker(context.noBackupFilesDir)
    private fun legacyEnabled(context:Context)=
        context.getSharedPreferences(LEGACY,Context.MODE_PRIVATE).getBoolean("enabled",true)
    private fun stamp(context:Context,marker:AcquisitionPowerMarker)=marker.read{legacyEnabled(context)}
    internal class Ticket internal constructor(internal val file:java.io.File,
        internal val local:Any,internal val stamp:AcquisitionPowerMarker.Stamp?)
    // Serialize only background effects. OFF is still stored immediately;
    // an old cancellation cannot race a later ON rebuilding the same jobs.
    private val changes=PowerChanges(java.util.concurrent.Executors.newSingleThreadExecutor{task->
        Thread(task,"asterion-power-effects").apply{isDaemon=true}
    })
    fun enabled(context:Context):Boolean=stamp(context,marker(context))?.enabled==true
    // A UI confirmation can precede its worker by minutes. This in-memory
    // marker only rejects intervening power changes. The worker must also
    // acquire and recheck the durable ticket before touching any source.
    internal fun requestGeneration():Any=changes.ticket()
    internal fun ticket(context:Context):Ticket{
        val marker=marker(context)
        return Ticket(marker.file,changes.ticket(),stamp(context,marker))
    }
    internal fun current(context:Context,ticket:Ticket):Boolean{
        if(!changes.active(ticket.local)||ticket.stamp?.enabled!=true)return false
        val marker=marker(context)
        return marker.file==ticket.file&&stamp(context,marker)==ticket.stamp&&changes.active(ticket.local)
    }
    /** The service can receive a Recovery intent after an intervening OFF/ON. */
    internal fun resumeTicket(context:Context,generation:String?):Ticket?{
        if(generation==null)return null
        val ticket=ticket(context)
        return ticket.takeIf{it.stamp?.generation?.toString()==generation&&current(context,it)}
    }
    internal fun emergencyOff(context:Context)=marker(context).store(false)
    internal fun stillEmergencyOff(context:Context,stamp:AcquisitionPowerMarker.Stamp,effect:()->Unit):Boolean{
        require(!stamp.enabled)
        return marker(context).ifCurrent(stamp,effect)
    }

    @Synchronized fun set(context:Context,value:Boolean) {
        val marker=marker(context)
        val resume=if(value)marker.resume{legacyEnabled(context)}else null
        if(resume!=null&&!resume.changed)return
        val saved=resume?.stamp?:marker.store(false)
        val request=changes.replace()
        val permit=Ticket(marker.file,request,saved)
        if(value){
            // AppPower owns this wake, not notification permission or state.
            runCatching{BackfillStatusNotification.show(context)}
            // Scheduling and database initialization must never run on the UI
            // thread when the user resumes a large existing library.
            val app=context.applicationContext
            changes.dispatch(request) resume@{
                if(!current(app,permit))return@resume
                fun step(action:()->Unit){
                    if(current(app,permit))runCatching(action)
                }
                android.os.Process.setThreadPriority(
                    android.os.Process.THREAD_PRIORITY_BACKGROUND)
                // The donor's foreground Resume rearmed selected Gallery
                // work even with periodic Gallery sync off. Both new UI
                // surfaces use this power transition instead of its header.
                if(resume?.wasPaused==true)step{
                    com.azrael.galleryflow.GalleryRequestLedger.recoverAfterExplicitResume(app,permit)
                }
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
                step{DirectDownloadRetry.wakeRetained(app)}
                step{AsterionDownloadWorker.ensure(app)}
                if(!current(app,permit))return@resume
                runCatching{NovelEpubService.ensure(app)}
                runCatching{ChapterRecovery.ensure(app)}
                step{com.asterion.nexus.NexusCloudPublication.restoreAsync(app)}
                step{NduCloudScheduler.restoreAfterPowerOn(app)}
                step{RounderDispatch.scanAsync(app)}
                // Reinstalling periodic jobs alone can leave a retained
                // owner selection idle for the first 15-minute interval.
                // Wake the existing queues under their current policy.
                // Resume itself creates no request or retry grant.
                step{
                    if(app.getDatabasePath("videoflow.sqlite").isFile&&
                        com.asterion.videoflow.VideoDb(app).use{it.next()!=null}&&current(app,permit))
                        com.asterion.videoflow.Scheduling.requestImmediate(app,scan=false)
                }
                step{
                    if(app.getDatabasePath("asterion_chapter_queue.sqlite").isFile&&
                        ChapterQueue(app).use{it.next()!=null}&&current(app,permit))
                        ChapterArchives.schedule(app)
                }
                step{
                    if(app.getDatabasePath("asterion_novel_epub.sqlite").isFile&&
                        NovelEpubQueue(app).use{it.next()!=null}&&current(app,permit))
                        NovelEpubService.schedule(app)
                }
                step{com.asterion.videoflow.NexusDirectAcquisitionWorker.restoreQueuedAfterPowerOn(app)}
            }
        }else{
            // The marker is durable. Capture the old body now, under the
            // power transition, never inside delayed OFF effects after ON.
            NduPhoneBodyCancellation.live.powerOff()
            runCatching{BackfillStatusNotification.hide(context)}
            // Persist the OFF state above before doing any cancellation.
            // Crucially, never block a frozen UI on JobScheduler, service
            // teardown or the TeraBox uploader. All workers consult enabled().
            com.azrael.galleryflow.SyncControl.stop()
            SyncControl.stop()
            val app=context.applicationContext
            changes.dispatch(request){
                runCatching{
                    marker.ifCurrent(saved){
                        if(changes.active(request)){
                            runCatching{Scheduler.cancel(app)}
                            runCatching{XPhotoScheduler.cancel(app)}
                            runCatching{com.azrael.galleryflow.Scheduler.cancel(app)}
                            runCatching{com.asterion.videoflow.Scheduling.cancel(app)}
                            // Preserve all files, source settings and queues.
                            for(service in listOf(
                                com.azrael.galleryflow.SyncForegroundService::class.java,
                                com.asterion.videoflow.TransferService::class.java,
                                com.asterion.videoflow.TransferAgentTwoService::class.java,
                                ChapterArchiveService::class.java,
                                NduUploadService::class.java
                            ))runCatching{app.stopService(android.content.Intent(app,service))}
                            runCatching{AcquisitionSchedules.cancel(app)}
                            runCatching{com.asterion.nexus.NexusFilesystemCatalogueJob.cancel(app)}
                        }
                    }
                }
            }
        }
    }
}
