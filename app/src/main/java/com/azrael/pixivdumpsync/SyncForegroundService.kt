package com.azrael.pixivdumpsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Manual backfill can ask an active Live pass to yield at existing checkpoints. */
internal object PixivManualBackfillPriority {
    fun shouldPreempt(running:Boolean,mode:SyncMode?,stopping:Boolean):Boolean =
        running && mode==SyncMode.LIVE && !stopping
}

class SyncForegroundService : Service() {
    companion object {
        const val ACTION_START = "com.azrael.pixivdumpsync.START"
        const val ACTION_PAUSE = "com.azrael.pixivdumpsync.PAUSE"
        const val ACTION_RESUME = "com.azrael.pixivdumpsync.RESUME"
        const val ACTION_STOP = "com.azrael.pixivdumpsync.STOP"
        const val ACTION_RECOVER_BACKFILLS = "com.azrael.pixivdumpsync.RECOVER_BACKFILLS"
        internal const val EXTRA_BACKFILL_REQUEST = "backfill_request"
        const val EXTRA_MODE = "sync_mode"
        const val EXTRA_SELECTED_ONLY = "selected_only"
        const val EXTRA_TARGET_ARTIST_ID = "target_artist_id"
        const val EXTRA_TARGET_ARTWORK_ID = "target_artwork_id"
        const val EXTRA_FEED_ONLY = "feed_only"
        const val EXTRA_AUTO_TRIGGERED = "auto_triggered"
        const val EXTRA_PIXIV_ACCOUNT = "pixiv_account"
        internal const val EXTRA_VISIBLE_LEASE = "pixiv_visible_lease"

        private const val CHANNEL_ID = "kuroha_sync"
        private const val NOTIFICATION_ID = 41
    }

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var currentRun: Future<*>? = null
    // Main-thread service ownership. A previous worker's completion
    // callback must never clear a newer manually requested Pixiv job.
    private var runGeneration=0L
    @Volatile private var lastNotificationAt = 0L
    private val mainHandler=Handler(Looper.getMainLooper())
    private var activeOwner:String?=null
    @Volatile private var stopGeneration=-1L

    private fun nextBackfill():Intent?{
        val owner=SessionStore.verifiedAccount(this)?:return null
        val next=PixivBackfillRequests.next(this,owner)?:return null
        return Intent(this,SyncForegroundService::class.java).setAction(ACTION_START)
            .putExtra(EXTRA_MODE,SyncMode.BACKFILL.name)
            .putExtra(EXTRA_PIXIV_ACCOUNT,owner)
            .putExtra(EXTRA_BACKFILL_REQUEST,next.id)
            .putExtra(EXTRA_SELECTED_ONLY,next.selectedOnly)
            .apply{next.artist?.let{putExtra(EXTRA_TARGET_ARTIST_ID,it)}}
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Nexus Pixiv sync",
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground panel controls are commands on a displayed run, never
        // permission to start a replacement or cancel another owner's history.
        if(intent?.hasExtra(EXTRA_VISIBLE_LEASE)==true){
            val owner=intent.getStringExtra(EXTRA_PIXIV_ACCOUNT)
            val lease=intent.getLongExtra(EXTRA_VISIBLE_LEASE,-1)
            val command=intent.action
            if(owner!=null&&SessionStore.verifiedAccount(this)==owner&&
                command in setOf(ACTION_PAUSE,ACTION_RESUME,ACTION_STOP)&&
                (currentRun==null||activeOwner==owner)){
                val delivered=SyncControl.controlIfCurrent(owner,lease){
                    when(command){
                        ACTION_PAUSE->SyncControl.pause()
                        ACTION_RESUME->SyncControl.resume()
                        ACTION_STOP->{if(currentRun!=null)stopGeneration=runGeneration;SyncControl.stop()}
                        else->Unit
                    }
                }
                if(delivered){
                    if(command==ACTION_STOP)runCatching{PixivBackfillRequests.cancel(this,owner)}
                    if(currentRun!=null)updateNotification(force=true)
                }
            }
            if(currentRun==null)stopSelf(startId)
            return START_NOT_STICKY
        }
        // A service command is never a start request. Validate the displayed
        // transition before foreground promotion or any queue mutation.
        if(intent!=null&&(intent.data?.scheme=="nexus-sync-command"||
            intent.action==ACTION_PAUSE||intent.action==ACTION_RESUME||intent.action==ACTION_STOP)){
            val address=intent.dataString
            if(address!=null){
                val owner=runCatching{SessionStore.verifiedAccount(this)}.getOrNull()
                when(intent.action){
                    ACTION_STOP->SyncControl.stopVisible(address,owner)?.let{mode->
                        if(currentRun!=null)stopGeneration=runGeneration
                        if(mode!=SyncMode.CLOUD&&owner!=null)runCatching{
                            PixivBackfillRequests.cancel(this,owner)
                        }.onFailure{
                            android.widget.Toast.makeText(this,"Sync stopped. Review queued Pixiv requests before resuming.",
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                    ACTION_PAUSE,ACTION_RESUME->SyncControl.applyNotice(address,intent.action==ACTION_PAUSE,owner)
                }
            }
            com.azrael.pixivdumpsync.DownloadStateSignals.changed(this)
            if(currentRun==null)stopSelfResult(startId)
            else updateNotification(force=true)
            return START_NOT_STICKY
        }
        // Persist an explicit new manual request before attempting foreground
        // promotion. Android refusal must not drop an authorized request.
        val incomingBackfill=intent!=null&&intent.getStringExtra(EXTRA_MODE)==SyncMode.BACKFILL.name&&
            (intent.action==ACTION_START||intent.action==null)&&intent.getStringExtra(EXTRA_BACKFILL_REQUEST)==null
        if(incomingBackfill){
            val owner=intent?.getStringExtra(EXTRA_PIXIV_ACCOUNT)?:SessionStore.verifiedAccount(this)
            if(owner!=null){
                val retained=runCatching{PixivBackfillRequests.enqueue(this,owner,
                    intent?.getStringExtra(EXTRA_TARGET_ARTIST_ID),
                    intent?.getBooleanExtra(EXTRA_SELECTED_ONLY,false)?:false,retry=currentRun==null)}
                if(retained.isFailure){
                    android.util.Log.e("AsterionPixivBackfill","Manual request could not be retained",retained.exceptionOrNull())
                    if(currentRun==null)stopSelf()
                    return START_NOT_STICKY
                }
                intent?.putExtra(EXTRA_PIXIV_ACCOUNT,owner)
                intent?.putExtra(EXTRA_BACKFILL_REQUEST,retained.getOrThrow().id)
            }
        }
        // Foreground-service promotion may be denied when a job resumes
        // after the user backgrounds the app. Never propagate that runtime
        // exception from onStartCommand and kill the whole application.
        try {
            startForeground(NOTIFICATION_ID, notification())
        }catch(t:RuntimeException){
            android.util.Log.e("AsterionKurohaSync",
                "Foreground promotion denied; saved jobs retained",t)
            // This may be a SECOND command to an already-running Live or
            // Backfill worker. stopSelfResult(latest startId) would tear down
            // that worker's service and silently lose the selected request.
            if(!PixivForegroundLifetimePolicy.keepExistingWorker(
                    currentRun!=null)){
                // Also covers a synthetic deferred start with an older ID.
                // No worker owns the service, so stop without relying on the
                // original Android startId.
                runCatching{
                    if(intent?.action==ACTION_RECOVER_BACKFILLS){
                        intent?.getStringExtra(EXTRA_PIXIV_ACCOUNT)?.let{owner->
                            Scheduler.requestManual(this,force=true,expectedOwner=owner)
                        }
                    }else Scheduler.requestManual(this)
                }
                stopSelf()
                return START_NOT_STICKY
            }
            // The existing foreground worker is still alive. Process
            // pause/stop/queued-backfill controls without killing its service.
        }
        when (intent?.action) {
            ACTION_RECOVER_BACKFILLS -> {
                if(currentRun==null&&AppPower.enabled(this)){
                    val owner=intent?.getStringExtra(EXTRA_PIXIV_ACCOUNT)
                    // The owner-scoped journal was already updated by the
                    // admission path. A running worker will drain it at its
                    // normal completion, without changing its own lease.
                    if(owner!=null&&owner==SessionStore.verifiedAccount(this)){
                        val next=runCatching{nextBackfill()}.getOrNull()
                        if(next!=null)return onStartCommand(next,flags,startId)
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
                }else if(currentRun==null){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()}
                return START_NOT_STICKY
            }
        }

        if(!AppPower.enabled(this)){
            if(currentRun==null){stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(startId)}
            return START_NOT_STICKY
        }
        val mode = runCatching {
            SyncMode.valueOf(intent?.getStringExtra(EXTRA_MODE) ?: SyncMode.LIVE.name)
        }.getOrDefault(SyncMode.LIVE)
        val selectedOnly = intent?.getBooleanExtra(EXTRA_SELECTED_ONLY, false) ?: false
        val targetArtistId = intent?.getStringExtra(EXTRA_TARGET_ARTIST_ID)
        val targetArtworkId = intent?.getStringExtra(EXTRA_TARGET_ARTWORK_ID)
        val feedOnly = intent?.getBooleanExtra(EXTRA_FEED_ONLY, false) ?: false
        val autoTriggered = intent?.getBooleanExtra(EXTRA_AUTO_TRIGGERED, false) ?: false
        val currentAccount=SessionStore.verifiedAccount(this)
        val requestAccount=intent?.getStringExtra(EXTRA_PIXIV_ACCOUNT)?:currentAccount
        if(mode!=SyncMode.CLOUD&&(requestAccount==null||requestAccount!=currentAccount)){
            val retained=mode==SyncMode.BACKFILL&&requestAccount!=null&&intent?.getStringExtra(EXTRA_BACKFILL_REQUEST)!=null
            SyncControl.updateMessage(if(retained)"Pixiv backfill retained for its original account" else "Pixiv account changed; request was not started")
            if(currentRun==null){stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(startId)}
            return START_NOT_STICKY
        }

        if (currentRun!=null) {
            if(mode==SyncMode.BACKFILL){
                val size=runCatching{PixivBackfillRequests.count(this,requireNotNull(requestAccount))}
                size.onSuccess{position->
                    val current=SyncControl.snapshot()
                    if(PixivManualBackfillPriority.shouldPreempt(
                            current.running,current.mode,current.stopping)){
                        // The manual request is durably queued first. Then
                        // Live yields through its normal checkpoints. Do not
                        // cancel the Future: it can claim isDone before the
                        // worker releases the original Pixiv database lease.
                        SyncControl.stop()
                        SyncControl.updateMessage("Pixiv manual backfill prioritized · "+
                            position+" queued; finishing current Live request")
                    }else{
                        SyncControl.updateMessage("Pixiv backfill queued behind active "+
                            (current.mode?.name?:"sync")+" · "+position+
                            " manual request(s) pending")
                    }
                }.onFailure{failure->
                    android.util.Log.e("AsterionPixivBackfill",
                        "Could not persist manual request",failure)
                    SyncControl.updateMessage("Pixiv backfill queue rejected · "+
                        (failure.message?:failure.javaClass.simpleName).take(90))
                }
                updateNotification(force=true)
            }
            return START_NOT_STICKY
        }

        val backfill=if(mode==SyncMode.BACKFILL){
            val id=intent?.getStringExtra(EXTRA_BACKFILL_REQUEST)
            val claimed=runCatching{PixivBackfillRequests.claim(this,requireNotNull(id),requireNotNull(requestAccount))}
                .getOrElse{
                    stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY
                }
            // Intent fields must agree with the exact retained request.
            if(claimed.artist!=targetArtistId||claimed.selectedOnly!=selectedOnly){
                PixivBackfillRequests.finish(this,claimed.id,claimed.owner,false)
                stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY
            }
            claimed
        }else null
        val thisGeneration=++runGeneration
        activeOwner=requestAccount.takeIf{mode!=SyncMode.CLOUD}
        currentRun = executor.submit {
            var completedBackfill=false
            var retryBackfill=false
            try {
                if(stopGeneration==thisGeneration)return@submit
                if (autoTriggered) {
                    SessionStore.setLastAutoSyncResult(applicationContext,"Running",requestAccount)
                }
                val engine=SyncEngine(applicationContext,requestAccount){stopGeneration==thisGeneration}
                engine.manualBackfillId=backfill?.id
                val stats = engine.run(
                    mode = mode,
                    selectedOnly = selectedOnly,
                    targetArtistId = targetArtistId,
                    targetArtworkId = targetArtworkId,
                    feedOnly = feedOnly,
                    automatic=autoTriggered
                ) {
                    updateNotification()
                }
                retryBackfill=(!stats.started||stats.backfillRetryPublication)&&stopGeneration!=thisGeneration
                completedBackfill=stats.backfillPassCompleted&&stopGeneration!=thisGeneration&&
                    SessionStore.verifiedAccount(applicationContext)==requestAccount
                if (autoTriggered) {
                    SessionStore.setLastAutoSyncResult(
                        applicationContext,
                        if (stats.errors > 0) {
                            "Finished with ${stats.errors} error(s)"
                        } else {
                            "OK • ${stats.worksCompleted} downloaded • ${stats.skippedDone} already done"
                        },requestAccount
                    )
                }
            } catch (t: Throwable) {
                if (autoTriggered) {
                    SessionStore.setLastAutoSyncResult(
                        applicationContext,
                        "Failed • ${t.message ?: t.javaClass.simpleName}",requestAccount
                    )
                }
                // The engine owns its lease. It releases it before returning
                // or propagating failure; never force-finish another worker
                // that acquired SyncControl after that release.
                android.util.Log.w("AsterionPixivSync","Foreground sync request ended",t)
                updateNotification(force = true)
            } finally {
                updateNotification(force = true)
                // The next owner-requested Backfill has priority over a new
                // periodic JobScheduler pass and must not wait for the OS to
                // start a second foreground service minutes later.
                mainHandler.post {
                    if(!PixivForegroundLifetimePolicy.ownsCompletion(
                            thisGeneration,runGeneration))return@post
                    currentRun=null;activeOwner=null
                    if(backfill!=null)runCatching{
                        PixivBackfillRequests.finish(this,backfill.id,backfill.owner,
                            completedBackfill&&stopGeneration!=thisGeneration,retryBackfill&&stopGeneration!=thisGeneration)
                    }.onFailure{android.util.Log.e("AsterionPixivBackfill","Retained request needs recovery",it)}
                    val next=if(AppPower.enabled(this)&&stopGeneration!=thisGeneration)
                        runCatching{nextBackfill()}.getOrNull() else null
                    if(next!=null){
                        onStartCommand(next,0,startId)
                    }else{
                        if(stopGeneration!=thisGeneration)runCatching{Scheduler.requestManual(this)}
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        getSystemService(NotificationManager::class.java)
                            .cancel(NOTIFICATION_ID)
                        // A second control/start command can advance Android's
                        // startId while this original worker is still active.
                        // All queued work is now drained and currentRun=null;
                        // stop the actual idle Service, not an obsolete ID.
                        stopSelf()
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun updateNotification(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotificationAt < 750L) return
        lastNotificationAt = now
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification())
    }

    private fun notification(): Notification {
        val (s,address)=SyncControl.noticeFor(runCatching{SessionStore.verifiedAccount(this)}.getOrNull(),includeCloud=true)
        val uploading=s.mode==SyncMode.CLOUD
        val source=if(uploading)com.asterion.nexus.NexusNoticeSource.UPLOADS
            else com.asterion.nexus.NexusNoticeSource.PIXIV
        val title=if(uploading)"Nexus · Saving to TeraBox" else "Nexus · Pixiv sync"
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
