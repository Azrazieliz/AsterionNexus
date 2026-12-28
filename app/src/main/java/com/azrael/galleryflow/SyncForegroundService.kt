package com.azrael.galleryflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.azrael.pixivdumpsync.AppPower
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Completion must be judged by the OWNED original-file transaction.
 * Targeted requests never become automatic site-wide subscriptions.
 * Replaying an already completed selected album stalls all other providers.
 */
internal object GalleryCompletionPolicy {
    fun completed(job:GalleryRequestLedger.Request,
                  result:SyncEngine.Stats,stopping:Boolean):Boolean {
        if(stopping || result.interrupted || result.errors>0 || result.incompleteGalleries>0)
            return false
        if(job.albumUrl!=null)
            return result.galleriesCompleted>0
        if(result.entities<=0)return false
        if(job.mode!=SyncMode.BACKFILL)return true
        if(result.nativeHistoryUsed)return result.nativeBackfillComplete&&!result.nativeContinuation
        return result.galleriesSeen>0||(job.siteSource=="adaptive"&&result.adaptiveBackfillComplete)
    }
}

class SyncForegroundService : Service() {
    companion object {
        const val ACTION_START = "com.azrael.galleryflow.START"
        const val ACTION_PAUSE = "com.azrael.galleryflow.PAUSE"
        const val ACTION_RESUME = "com.azrael.galleryflow.RESUME"
        const val ACTION_STOP = "com.azrael.galleryflow.STOP"
        internal const val ACTION_STOP_PASS = "com.azrael.galleryflow.STOP_PASS"
        const val ACTION_RECOVER = "com.azrael.galleryflow.RECOVER_SELECTED"
        internal const val EXTRA_RESUME_GENERATION = "target_power_generation"
        const val EXTRA_MODE = "sync_mode"
        const val EXTRA_SITE_ID = "target_site_id"
        const val EXTRA_SITE_HOST = "target_site_host"
        const val EXTRA_SITE_SOURCE = "target_site_source"
        const val EXTRA_ALBUM_URL = "target_album_url"
        const val EXTRA_ALBUM_TITLE = "target_album_title"
        internal const val EXTRA_BOUND_SELECTION = "target_existing_bound_album"
        private const val CHANNEL_ID = "galleryflow_sync"
        private const val NOTIFICATION_ID = 91
    }

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var currentRun: Future<*>? = null
    @Volatile private var activeRequest:GalleryRequestLedger.Request?=null
    private val pending=ArrayDeque<GalleryRequestLedger.Request>()
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private var workerGeneration=0L
    private var activePowerGeneration:String?=null
    private var recoverAfterDrainPower:String?=null
    private var latestStartId=0
    private var destroyed=false

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Nexus gallery sync", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredDirectWorker()){
            stopSelf(startId);return START_NOT_STICKY
        }

        latestStartId=startId
        // A service command is never a start request. Validate the displayed
        // transition before foreground promotion or any queue mutation.
        if(intent!=null&&(intent.data?.scheme=="nexus-sync-command"||
            intent.action==ACTION_PAUSE||intent.action==ACTION_RESUME||intent.action==ACTION_STOP_PASS)){
            val address=intent.dataString
            if(address!=null)when(intent.action){
                ACTION_PAUSE,ACTION_RESUME->SyncControl.applyNotice(address,intent.action==ACTION_PAUSE)
                ACTION_STOP_PASS,ACTION_STOP->{
                    if(!SyncControl.stopVisible(address)){
                        android.widget.Toast.makeText(this,"The gallery run changed. Review it before stopping.",
                            android.widget.Toast.LENGTH_LONG).show()
                    }else if(intent.action==ACTION_STOP){
                        cancelAllRequests(startId)
                        return START_NOT_STICKY
                    }
                }
            }
            com.azrael.pixivdumpsync.DownloadStateSignals.changed(this)
            if(currentRun==null)stopSelfResult(startId)
            else notifyNow()
            return START_NOT_STICKY
        }
        // A scheduled background restart can be denied foreground-service
        // promotion by Android. Preserve the durable queue and return safely:
        // an uncaught exception here used to kill the whole app in background.
        try {
            startForeground(NOTIFICATION_ID, notification())
        }catch(t:RuntimeException){
            android.util.Log.e("AsterionGallerySync",
                "Foreground promotion denied; saved gallery jobs retained",t)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val powerRecovery=intent?.takeIf{it.action==ACTION_RECOVER&&it.hasExtra(EXTRA_RESUME_GENERATION)}
        val resumeGeneration=powerRecovery?.getStringExtra(EXTRA_RESUME_GENERATION)
        val resumeTicket=AppPower.resumeTicket(this,resumeGeneration)
        if(powerRecovery!=null&&resumeTicket==null){
            // A late start must not read the ledger or dismiss a newer run.
            if(currentRun==null){
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }
        when(intent?.action){
            ACTION_STOP->{
                // Explicit module-wide cancellation from Downloads.
                SyncControl.stop()
                cancelAllRequests(startId)
                return START_NOT_STICKY
            }
        }
        if(!AppPower.enabled(this)){
            synchronized(pending){pending.clear();recoverAfterDrainPower=null}
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        val mode=runCatching{
            SyncMode.valueOf(intent?.getStringExtra(EXTRA_MODE)?:SyncMode.LIVE.name)
        }.getOrDefault(SyncMode.LIVE)
        val received=if(intent?.action==ACTION_RECOVER)null
            else GalleryRequestLedger.Request(
                mode,intent?.getStringExtra(EXTRA_SITE_ID),
                intent?.getStringExtra(EXTRA_SITE_HOST),
                intent?.getStringExtra(EXTRA_ALBUM_URL),
                intent?.getStringExtra(EXTRA_ALBUM_TITLE),
                intent?.getStringExtra(EXTRA_SITE_SOURCE))
        val selectedPermit=intent?.getStringExtra(EXTRA_BOUND_SELECTION)
        val requested=received?.let{candidate->
            val retained=if(candidate.targeted)GalleryRequestLedger.selected(this,candidate) else null
            when{
                selectedPermit!=null->retained?.takeIf{it.accountHoldAt==0L&&it.boundPermit()==selectedPermit}
                retained!=null->retained.takeIf{it.accountHoldAt==0L}
                else->candidate.also{if(it.targeted)GalleryRequestLedger.remember(this,it)}
            }
        }
        if(selectedPermit!=null&&requested==null){
            // Delayed IPC is not a request to recreate a cancelled selection
            // or run a newer tap whose destination/signature differs.
            if(currentRun==null){
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }
        // Recover unfinished album taps first. An untargeted automatic Live
        // run is not persisted and cannot turn an opted-out Sync back on.
        // A user-tapped gallery takes priority over old failed site-wide
        // backfills. Do not discard those durable jobs; process them AFTER
        // the current explicit selection instead of appearing hung on source.
        val jobs=(listOfNotNull(requested)+GalleryRequestLedger.ready(this))
            .filterNot{it.retired||it.suppressedListing}
            .distinctBy{it.signature()}
        synchronized(pending){
            if(currentRun!=null){
                // The old worker can still own the same signature while
                // stopping. Recheck the retained ledger once it retires;
                // never replay an album it finished or the owner removed.
                if(resumeGeneration!=null&&resumeGeneration!=activePowerGeneration){
                    recoverAfterDrainPower=resumeGeneration
                    return START_NOT_STICKY
                }
                for(job in jobs){
                    if(job.signature()==activeRequest?.signature())continue
                    if(requested!=null && job.signature()==requested.signature() &&
                        job.albumUrl!=null){
                        pending.removeAll{it.signature()==job.signature()}
                        pending.addFirst(job)
                    }else if(pending.none{it.signature()==job.signature()})pending.addLast(job)
                }
                notifyNow()
                return START_NOT_STICKY
            }
            if(jobs.isEmpty()){
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            pending.clear()
            pending.addAll(jobs)
            startDrainLocked(resumeTicket)
        }
        return START_NOT_STICKY
    }

    /** Called on the main thread under the pending monitor. Keep the worker
     * reference until main-thread finalization so a start racing the last
     * item cannot be erased by the old worker's finally block. */
    private fun startDrainLocked(resumeTicket:AppPower.Ticket?=null){
        if(destroyed||pending.isEmpty()||currentRun!=null)return
        val token=++workerGeneration
        val power=resumeTicket?:AppPower.ticket(applicationContext)
        activePowerGeneration=power.stamp?.generation?.toString()
        activeRequest=pending.removeFirst()
        val first=requireNotNull(activeRequest)
        currentRun=executor.submit{
            try{
                var next:GalleryRequestLedger.Request?=first
                while(next!=null&&!Thread.currentThread().isInterrupted&&
                    AppPower.current(applicationContext,power)){
                    val job=next
                    val result=if(job.boundSelection&&job.destination==null)SyncEngine.Stats(errors=1)
                    else SyncEngine(applicationContext).run(job.mode,
                        targetEntityId=job.entityId,targetSiteHost=job.siteHost,
                        targetSiteSource=job.siteSource,targetGalleryUrl=job.albumUrl,
                        targetGalleryTitle=job.albumTitle,selectedDestination=job.destination){notifyNow()}
                    if(result.selectedAccountHeld){
                        GalleryRequestLedger.holdAccount(applicationContext,job)
                        com.azrael.pixivdumpsync.DownloadStateSignals.changed(applicationContext)
                    }else if(GalleryCompletionPolicy.completed(job,result,SyncControl.isStopping())){
                        GalleryRequestLedger.completed(applicationContext,job)
                    }else{
                        android.util.Log.w("AsterionGallerySync",
                            "Request retained: "+job.siteHost.orEmpty()+
                            " errors="+result.errors+" incomplete="+result.incompleteGalleries)
                    }
                    if(result.interrupted)break
                    next=synchronized(pending){
                        if(token!=workerGeneration)null
                        else {
                            if(job.targeted&&job.mode==SyncMode.BACKFILL&&job.albumUrl==null&&
                                (result.nativeContinuation||result.adaptiveContinuation)&&
                                pending.none{it.signature()==job.signature()})pending.addLast(job)
                            (if(pending.isEmpty())null else pending.removeFirst()).also{activeRequest=it}
                        }
                    }
                }
            }finally{
                main.post{
                    synchronized(pending){
                        if(destroyed||token!=workerGeneration)return@post
                        activeRequest=null
                        activePowerGeneration=null
                        currentRun=null
                        val recovery=AppPower.resumeTicket(this,recoverAfterDrainPower)
                        recoverAfterDrainPower=null
                        if(recovery!=null){
                            val retained=runCatching{GalleryRequestLedger.ready(this)}.onFailure{
                                android.util.Log.w("AsterionGallerySync","Selected albums kept for later resume")
                            }.getOrNull()
                            val signatures=retained.orEmpty().mapTo(hashSetOf()){it.signature()}
                            pending.removeAll{it.targeted&&it.signature() !in signatures}
                            for(job in retained.orEmpty()){
                                if(pending.none{it.signature()==job.signature()})pending.addLast(job)
                            }
                        }
                        if(pending.isNotEmpty()&&AppPower.enabled(applicationContext)){
                            startDrainLocked(recovery)
                        }else{
                            pending.clear()
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                            stopSelfResult(latestStartId)
                        }
                    }
                }
            }
        }
    }

    /** Android 15+ will crash dataSync services that exceed the foreground
     * quota unless they terminate promptly. Preserve already downloaded
     * originals and database retry rows; interrupt the current request.
     */
    override fun onTimeout(startId:Int,fgsType:Int){
        SyncControl.stop()
        currentRun?.cancel(true)
        synchronized(pending){workerGeneration++;pending.clear();recoverAfterDrainPower=null}
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy(){
        synchronized(pending){destroyed=true;workerGeneration++;pending.clear();recoverAfterDrainPower=null}
        currentRun?.cancel(true)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun cancelAllRequests(startId:Int){
        synchronized(pending){workerGeneration++;pending.clear();recoverAfterDrainPower=null}
        runCatching{GalleryRequestLedger.clear(this)}.onFailure{
            android.widget.Toast.makeText(this,"The pass stopped. Some retained gallery jobs may still be waiting.",
                android.widget.Toast.LENGTH_LONG).show()
        }
        currentRun?.cancel(true)
        com.azrael.pixivdumpsync.DownloadStateSignals.changed(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }

    private fun notifyNow() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    private fun notification(): Notification {
        val (s,address)=SyncControl.notice()
        val source=com.asterion.nexus.NexusNoticeSource.GALLERY
        val title="Nexus · Gallery sync"
        val builder=Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setContentText(when {
                !s.running->"Preparing…"
                s.stopping->"Stopping safely…"
                s.paused->"Paused"
                else->s.message.take(180)
            })
            .setContentIntent(com.asterion.nexus.NexusDownloadNotice.source(this,source))
            .setOngoing(s.running)
        if(address!=null){
            val toggle=Intent(this,SyncForegroundService::class.java)
                .setAction(if(s.paused)ACTION_RESUME else ACTION_PAUSE)
                .setData(android.net.Uri.parse(address))
            builder.addAction(Notification.Action.Builder(null,if(s.paused)"Resume" else "Pause",
                PendingIntent.getService(this,1,toggle,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
        }
        return builder.addAction(Notification.Action.Builder(null,"Power off Nexus",
            com.azrael.pixivdumpsync.EmergencyBackfillStopReceiver.action(this)).build()).build()
    }
}
