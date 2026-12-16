package com.azrael.pixivdumpsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Foreground direct NDUS uploader. No Round Sync interaction. */
class NduUploadService : Service() {
    companion object {
        private const val CHANNEL="nocturne_ndus_cloud"
        private const val ID=193
        const val ACTION_UPLOAD="com.azrael.nocturne.ndus.UPLOAD"
        const val ACTION_MANUAL_UPLOAD="com.azrael.nocturne.ndus.MANUAL_UPLOAD"
        const val ACTION_STOP="com.azrael.nocturne.ndus.STOP"
        const val ACTION_QUEUE_EXISTING="com.azrael.nocturne.ndus.QUEUE_EXISTING"
        private val executor=Executors.newSingleThreadExecutor()
        @Volatile var currentStatus:String="Idle"
            private set
        fun launch(context:android.content.Context, backfill:Boolean=false) {
            if (!NduSettings.cloudOnly(context) ||
                !AppPower.enabled(context) || !NduSettings.configured(context))return
            val i=Intent(context,NduUploadService::class.java)
                .setAction(if(backfill) ACTION_QUEUE_EXISTING else ACTION_UPLOAD)
            context.startForegroundService(i)
        }
        /** Explicit TeraBox upload; does not turn on site backfill/sync. */
        fun uploadNow(context:android.content.Context):Boolean{
            if(!AppPower.enabled(context)||!NduSettings.cloudOnly(context) ||
                !NduSettings.configured(context))return false
            context.startForegroundService(Intent(context,NduUploadService::class.java)
                .setAction(ACTION_MANUAL_UPLOAD))
            return true
        }
    }
    // The main thread owns the service start IDs. A delayed worker from
    // before OFF cannot dismiss the notification for a newer execution.
    private class Run(val execution:NduCloudScheduler.Execution,var latestId:Int){
        @Volatile var stopped=false
        var future:Future<*>?=null
        fun cancel(){stopped=true;future?.cancel(true)}
    }
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private var running:Run?=null
    private fun retire(){
        val old=running
        running=null
        old?.cancel()
    }
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL,"Nexus TeraBox uploads",
                NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        // Every startForegroundService launch must promote before any early
        // return, including paused sync and an already active uploader.
        startForeground(ID,notification("Preparing direct TeraBox uploads"))
        if(intent?.action==ACTION_STOP) {
            currentStatus="Upload stopping";retire()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val manual=intent?.action==ACTION_MANUAL_UPLOAD
        val execution=NduCloudScheduler.Execution(this)
        // A one-off grant belongs to the constrained outbox worker, not
        // the general remote-import / automatic foreground service.
        if(execution.oneOff!=0L||!execution.current(this)){
            retire()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val previous=running
        if(previous!=null&&previous.execution.current(this)){
            previous.latestId=startId
            return START_NOT_STICKY
        }
        retire()
        val run=Run(execution,startId)
        running=run
        run.future=executor.submit {
            fun stopped()=run.stopped||Thread.currentThread().isInterrupted||!execution.current(this)
            try {
                if(stopped()||!NduSettings.configured(this))return@submit
                // Cloud-first: only queue explicit originals. Do not scan
                // historical Kuroha/device storage or manufacture new phone
                // transfers from DownloadManager. Existing pending legacy
                // uploads remain readable and may finish separately.
                val remote=runCatching{
                    TeraBoxRemoteQueue(this).use{q->q.drain(this,24,::stopped)}
                }
                if(stopped())return@submit
                if(remote.isFailure){
                    currentStatus="Remote cloud transfer not confirmed: "+
                        remote.exceptionOrNull()?.javaClass?.simpleName
                    notifyNow()
                }
                val outcome=NduUploadEngine.drain(this,20000,12*60_000L,
                    stop=::stopped,
                    report={status->
                        if(!stopped()){currentStatus=status;notifyNow()}
                    },
                    manual=manual)
                if(stopped())return@submit
                outcome.followUpMs()?.let{NduCloudScheduler.requestAfter(this,it)}
                if(outcome.connectionError!=null) {
                    currentStatus="Direct upload: "+outcome.connectionError
                    notifyNow()
                }
            } catch(t:Throwable) {
                if(stopped())return@submit
                currentStatus="TeraBox connection failed: " +
                    NexusPublicationIssue.explain(t.message.orEmpty())
                notifyNow()
            } finally {
                main.post{
                    if(running===run){
                        running=null
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelfResult(run.latestId)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }
    private fun notification(text:String):Notification {
        val open = com.asterion.nexus.NexusDownloadNotice.source(this,com.asterion.nexus.NexusNoticeSource.UPLOADS)
        val halt=EmergencyBackfillStopReceiver.action(this)
        return Notification.Builder(this,CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Nexus · TeraBox uploads")
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
            .setContentText(text.take(110))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null,"Power off Nexus",halt).build())
            .build()
    }
    private fun notifyNow() {
        getSystemService(NotificationManager::class.java)
            .notify(ID,notification(currentStatus))
    }
    override fun onDestroy(){retire();super.onDestroy()}
    override fun onBind(intent:Intent?):IBinder?=null
}
