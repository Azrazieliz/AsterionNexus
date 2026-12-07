package com.azrael.galleryflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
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
        return if(job.mode==SyncMode.BACKFILL)
            result.galleriesSeen>0||(job.siteSource=="adaptive"&&result.adaptiveBackfillComplete)
            else true
    }
}

class SyncForegroundService : Service() {
    companion object {
        const val ACTION_START = "com.azrael.galleryflow.START"
        const val ACTION_PAUSE = "com.azrael.galleryflow.PAUSE"
        const val ACTION_RESUME = "com.azrael.galleryflow.RESUME"
        const val ACTION_STOP = "com.azrael.galleryflow.STOP"
        const val ACTION_RECOVER = "com.azrael.galleryflow.RECOVER_SELECTED"
        const val EXTRA_MODE = "sync_mode"
        const val EXTRA_SITE_ID = "target_site_id"
        const val EXTRA_SITE_HOST = "target_site_host"
        const val EXTRA_SITE_SOURCE = "target_site_source"
        const val EXTRA_ALBUM_URL = "target_album_url"
        const val EXTRA_ALBUM_TITLE = "target_album_title"
        private const val CHANNEL_ID = "galleryflow_sync"
        private const val NOTIFICATION_ID = 91
    }

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var currentRun: Future<*>? = null
    @Volatile private var activeRequest:GalleryRequestLedger.Request?=null
    private val pending=ArrayDeque<GalleryRequestLedger.Request>()
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private var workerGeneration=0L
    private var latestStartId=0
    private var destroyed=false

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "GalleryFlow sync", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId=startId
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
        when(intent?.action){
            ACTION_PAUSE->{SyncControl.pause();notifyNow();return START_NOT_STICKY}
            ACTION_RESUME->{SyncControl.resume();notifyNow();return START_NOT_STICKY}
            ACTION_STOP->{
                synchronized(pending){workerGeneration++;pending.clear()}
                GalleryRequestLedger.clear(this)
                SyncControl.stop()
                currentRun?.cancel(true)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
        if(!com.azrael.pixivdumpsync.AppPower.enabled(this)){
            synchronized(pending){pending.clear()}
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        val mode=runCatching{
            SyncMode.valueOf(intent?.getStringExtra(EXTRA_MODE)?:SyncMode.LIVE.name)
        }.getOrDefault(SyncMode.LIVE)
        val requested=if(intent?.action==ACTION_RECOVER)null
            else GalleryRequestLedger.Request(
                mode,intent?.getStringExtra(EXTRA_SITE_ID),
                intent?.getStringExtra(EXTRA_SITE_HOST),
                intent?.getStringExtra(EXTRA_ALBUM_URL),
                intent?.getStringExtra(EXTRA_ALBUM_TITLE),
                intent?.getStringExtra(EXTRA_SITE_SOURCE))
        if(requested?.targeted==true)GalleryRequestLedger.remember(this,requested)
        // Recover unfinished album taps first. An untargeted automatic Live
        // run is not persisted and cannot turn an opted-out Sync back on.
        // A user-tapped gallery takes priority over old failed site-wide
        // backfills. Do not discard those durable jobs; process them AFTER
        // the current explicit selection instead of appearing hung on source.
        val jobs=(listOfNotNull(requested)+GalleryRequestLedger.pending(this))
            .filterNot{it.retired}
            .distinctBy{it.signature()}
        synchronized(pending){
            if(currentRun!=null){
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
            startDrainLocked()
        }
        return START_NOT_STICKY
    }

    /** Called on the main thread under the pending monitor. Keep the worker
     * reference until main-thread finalization so a start racing the last
     * item cannot be erased by the old worker's finally block. */
    private fun startDrainLocked(){
        if(destroyed||pending.isEmpty()||currentRun!=null)return
        val token=++workerGeneration
        activeRequest=pending.removeFirst()
        val first=requireNotNull(activeRequest)
        currentRun=executor.submit{
            try{
                var next:GalleryRequestLedger.Request?=first
                while(next!=null&&!Thread.currentThread().isInterrupted&&
                    com.azrael.pixivdumpsync.AppPower.enabled(applicationContext)){
                    val job=next
                    val result=SyncEngine(applicationContext).run(job.mode,
                        targetEntityId=job.entityId,targetSiteHost=job.siteHost,
                        targetSiteSource=job.siteSource,targetGalleryUrl=job.albumUrl,
                        targetGalleryTitle=job.albumTitle){notifyNow()}
                    if(GalleryCompletionPolicy.completed(job,result,SyncControl.isStopping())){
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
                            if(job.siteSource=="adaptive"&&job.mode==SyncMode.BACKFILL&&
                                job.albumUrl==null&&result.adaptiveContinuation&&result.errors==0&&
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
                        currentRun=null
                        if(pending.isNotEmpty()&&com.azrael.pixivdumpsync.AppPower.enabled(applicationContext)){
                            startDrainLocked()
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
        synchronized(pending){workerGeneration++;pending.clear()}
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy(){
        synchronized(pending){destroyed=true;workerGeneration++;pending.clear()}
        currentRun?.cancel(true)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notifyNow() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    private fun notification(): Notification {
        val s = SyncControl.snapshot()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this,
                com.azrael.pixivdumpsync.AsterionHomeActivity::class.java)
                .putExtra("asterion_page","Site"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val toggleAction = if (s.paused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = if (s.paused) "Resume" else "Pause"
        val toggle = PendingIntent.getService(
            this, 1, Intent(this, SyncForegroundService::class.java).setAction(toggleAction), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = com.azrael.pixivdumpsync.EmergencyBackfillStopReceiver.action(this)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Asterion · Kyora")
            .setContentText(s.message.take(180))
            .setContentIntent(open)
            .setOngoing(s.running)
            .addAction(Notification.Action.Builder(null, toggleLabel, toggle).build())
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }
}
