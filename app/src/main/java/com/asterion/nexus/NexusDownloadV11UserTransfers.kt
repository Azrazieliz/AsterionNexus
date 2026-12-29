package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Android 14+ user-initiated network jobs are used ONLY by the existing
 * explicit Acquire gesture. Automatic discovery, maintenance, Control and
 * periodic transfer agents never schedule a UIDT or revive a stopped one. */
internal object NexusDownloadV11UserTransfers {
    private const val CHANNEL="nexus-explicit-acquisition"
    private const val NONCE="request"
    private const val WORK="work"
    private val submitting=ConcurrentHashMap.newKeySet<String>()
    private val running=ConcurrentHashMap<String,Int>()
    fun available()=Build.VERSION.SDK_INT>=34
    fun schedule(c:Context,request:NexusDownloadV11Store.UserTransfer):Boolean{
        if(!available())return false
        submitting.add(request.nonce)
        try{
            val scheduler=c.getSystemService(JobScheduler::class.java)?:return false
            if(scheduler.getPendingJob(request.jobId)!=null)return false
            val extras=PersistableBundle().apply{putString(NONCE,request.nonce);putString(WORK,request.workId)}
            val builder=JobInfo.Builder(request.jobId,ComponentName(c,NexusDownloadV11UserTransferJob::class.java))
                .setUserInitiated(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setExtras(extras)
                .setBackoffCriteria(30_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            NexusDownloadV11Store(c).use{it.userTransferNetworkEstimate(request)}?.let{(download,upload)->
                builder.setEstimatedNetworkBytes(download,upload)
            }
            val job=builder.build()
            // Android alone decides whether the current visible user
            // interaction is an allowed scheduling context. Denial uses the
            // normal durable background path, never a service exemption.
            return scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS
        }catch(_:RuntimeException){return false}
        finally{submitting.remove(request.nonce)}
    }
    fun cancelPlatform(c:Context,request:NexusDownloadV11Store.UserTransfer){
        if(!available())return
        val scheduler=c.getSystemService(JobScheduler::class.java)?:return
        if(scheduler.getPendingJob(request.jobId)?.extras?.getString(NONCE)==request.nonce)scheduler.cancel(request.jobId)
    }
    fun request(c:Context,params:JobParameters):NexusDownloadV11Store.UserTransfer?{
        val work=params.extras.getString(WORK)?:return null;val nonce=params.extras.getString(NONCE)?:return null
        return NexusDownloadV11Store(c).use{it.userTransfer(work)}?.takeIf{it.nonce==nonce&&it.jobId==params.jobId&&!it.held}
    }
    fun started(nonce:String){running.merge(nonce,1){a,b->a+b}}
    fun ended(nonce:String){running.computeIfPresent(nonce){_,n->if(n<=1)null else n-1}}
    /** A Task Manager stop can kill the process without callback. Do not
     * silently requeue an exact reserved transfer that disappeared from the
     * platform. The next explicit selection can reopen its byte journal. */
    fun reconcilePlatform(c:Context){
        if(!available())return
        val scheduler=c.getSystemService(JobScheduler::class.java)?:return
        val now=System.currentTimeMillis()
        NexusDownloadV11Store(c).use{store->for(req in store.userTransfers()){
            if(req.nonce in submitting||running.containsKey(req.nonce)||now-req.created<120_000L)continue
            val job=scheduler.getPendingJob(req.jobId)
            if(job?.extras?.getString(NONCE)!=req.nonce){
                if(store.userTransferState(req)==NexusDownloadV11Store.UserTransferState.COMPLETE)store.completeUserTransfer(req)
                else store.holdUserTransfer(req)
            }
        }}
    }
    fun notice(c:Context,req:NexusDownloadV11Store.UserTransfer,progress:Int?=null):Notification{
        val manager=c.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Selected downloads",NotificationManager.IMPORTANCE_LOW))
        val intent=Intent(c,NexusDownloadV11UserTransferCancel::class.java).putExtra(WORK,req.workId).putExtra(NONCE,req.nonce)
        val cancel=PendingIntent.getBroadcast(c,req.jobId,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Nexus download").setContentText("Acquiring and verifying your selected work")
            .setOnlyAlertOnce(true).setOngoing(true).setProgress(100,progress?:0,progress==null)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(c,android.R.drawable.ic_menu_close_clear_cancel),"Pause",cancel).build()).build()
    }
    fun pauseFromNotice(c:Context,intent:Intent){
        val work=intent.getStringExtra(WORK)?:return;val nonce=intent.getStringExtra(NONCE)?:return
        val req=NexusDownloadV11Store(c).use{store->store.userTransfer(work)?.takeIf{it.nonce==nonce}?.also(store::holdUserTransfer)}?:return
        cancelPlatform(c,req)
    }
}

/** No special foreground service, separate engine or auto-discovery. The
 * exact owner network job uses the same durable claim and byte pipeline. */
class NexusDownloadV11UserTransferJob:JobService(){
    private data class Running(val request:NexusDownloadV11Store.UserTransfer,val cancel:AtomicBoolean)
    private val active=ConcurrentHashMap<JobParameters,Running>()
    override fun onStartJob(params:JobParameters):Boolean{
        if(Build.VERSION.SDK_INT<34)return false
        val request=NexusDownloadV11UserTransfers.request(applicationContext,params)?:return false
        val cancel=AtomicBoolean(false);val state=Running(request,cancel)
        NexusDownloadV11UserTransfers.started(request.nonce)
        try{
            setNotification(params,request.jobId,NexusDownloadV11UserTransfers.notice(applicationContext,request),JOB_END_NOTIFICATION_POLICY_REMOVE)
            active[params]=state
        }catch(_:RuntimeException){
            NexusDownloadV11UserTransfers.ended(request.nonce)
            return false
        }
        Thread({
            val updates=java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
            val pulse=updates.scheduleAtFixedRate({runCatching{
                if(!cancel.get()){
                    val counts=NexusDownloadV11Store(applicationContext).use{it.userTransferProgress(request)}
                    val percent=counts?.takeIf{it.first>0}?.let{(100L*it.second/it.first).toInt().coerceIn(0,100)}
                    if(!cancel.get())applicationContext.getSystemService(NotificationManager::class.java).notify(request.jobId,NexusDownloadV11UserTransfers.notice(applicationContext,request,percent))
                }
            }},10,10,java.util.concurrent.TimeUnit.SECONDS)
            var retry=true
            try{retry=NexusDownloadV11Runtime.runUserTransfer(applicationContext,request,cancel)}
            catch(_:Exception){/* Exact durable claim/stage remains for platform retry. */}
            finally{
                cancel.set(true);pulse.cancel(true);updates.shutdownNow()
                if(active.remove(params,state))jobFinished(params,retry)
                NexusDownloadV11UserTransfers.ended(request.nonce)
            }
        },"nexus-exact-user-transfer").apply{isDaemon=true;start()}
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        val state=active.remove(params);state?.cancel?.set(true)
        val userStopped=params.stopReason in setOf(JobParameters.STOP_REASON_USER,JobParameters.STOP_REASON_CANCELLED_BY_APP)
        if(userStopped&&state!=null)Thread({runCatching{NexusDownloadV11Store(applicationContext).use{it.holdUserTransfer(state.request)}}},"nexus-user-transfer-pause").start()
        return !userStopped
    }
}
class NexusDownloadV11UserTransferCancel:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        val pending=goAsync()
        Thread({try{NexusDownloadV11UserTransfers.pauseFromNotice(context.applicationContext,intent)}finally{pending.finish()}},"nexus-user-transfer-pause").start()
    }
}
