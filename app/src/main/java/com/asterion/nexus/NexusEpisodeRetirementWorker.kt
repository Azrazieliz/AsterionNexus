package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.azrael.pixivdumpsync.AppPower
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.TimeUnit

/** The approved assembly can outlive its editor, the renderer and the
 * publication worker. Enroll a separate durable, exactly bound finalizer
 * before enqueueing the upload; no source is retired by submitting a job. */
internal object NexusEpisodeRetirementScheduler {
    fun schedule(context:Context,item:NexusRegistry.Item){
        if(!NexusEpisodeRetirement.hasPending(context,item)||
            NexusEpisodePublication.row(context,item)?.state in setOf("PAUSED","CANCELLED"))return
        require(item.locationId>0&&NexusAssemblyRequest.HEX.matches(item.sha256))
        val request=OneTimeWorkRequestBuilder<NexusEpisodeRetirementWorker>()
            .setInputData(workDataOf("sha" to item.sha256,"location" to item.locationId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30L,TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "episode-source-retirement-${item.sha256}-${item.locationId}",ExistingWorkPolicy.KEEP,request).result.get(10,TimeUnit.SECONDS)
    }
    /** The journal and WorkManager DB cannot commit together. Recover only
     * those admitted output identities, never scan or retire old assemblies
     * that predate this explicit owner instruction. */
    fun recover(context:Context){
        if(!AppPower.enabled(context))return
        val registry=NexusRegistry(context)
        for((sha,location) in NexusEpisodeRetirement.pendingOutputs(context)){
            if(!AppPower.enabled(context)||Thread.currentThread().isInterrupted)return
            val item=registry.findLocation(location,sha)?:continue
            runCatching{schedule(context,item)}
        }
    }
}

internal class NexusEpisodeRetirementWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p){
    override suspend fun doWork():Result{
        val c=applicationContext
        val sha=inputData.getString("sha")?:return Result.failure()
        val location=inputData.getLong("location",0L)
        if(location<=0L||!NexusAssemblyRequest.HEX.matches(sha))return Result.failure()
        val item=runInterruptible(Dispatchers.IO){NexusRegistry(c).findLocation(location,sha)}?:return Result.success()
        if(!NexusEpisodeRetirement.hasPending(c,item))return Result.success()
        val power=AppPower.ticket(c)
        if(!AppPower.current(c,power))return Result.retry()
        return try{
            // Waiting for upload is not yet a verification operation.
            // Avoid repeatedly entering foreground while a known exact
            // queue receipt hasn't reached its verified state.
            val delivery=runInterruptible(Dispatchers.IO){
                val replacement=NexusEpisodeReplacement.load(c,item)
                val row=NexusEpisodePublication.row(c,item)
                when{
                    row?.state in setOf("PAUSED","CANCELLED")->"stopped"
                    replacement?.completed==false||(row!=null&&row.state!="VERIFIED")->"waiting"
                    row!=null&&row.state=="VERIFIED"&&NexusEpisodePublication.read(c,item)?.let{
                        !NexusEpisodeSubtitleAssembly.verified(c,item,it)
                    }==true->"waiting"
                    else->"check"
                }
            }
            if(delivery=="stopped")return Result.success()
            if(delivery=="waiting")return Result.retry()
            // A complete remote SHA readback can be longer than a normal
            // background slot. Do not start it without foreground admission.
            setForeground(foreground())
            val terminal=runInterruptible(Dispatchers.IO){
                NexusEpisodeRetirement.process(c,item){
                    isStopped||Thread.currentThread().isInterrupted||!AppPower.current(c,power)
                }
            }
            if(terminal)Result.success()else Result.retry()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            android.util.Log.w("NexusEpisodeRetirement","Certified source retirement deferred: "+e.javaClass.simpleName)
            Result.retry()
        }
    }
    private fun foreground():ForegroundInfo{
        val channel="nexus_episode_retirement"
        val manager=applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel,"Episode assembly verification",NotificationManager.IMPORTANCE_LOW))
        val notification=Notification.Builder(applicationContext,channel)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Verifying assembled video")
            .setContentText("Original episodes are retained until certification.")
            .setOngoing(true).build()
        return ForegroundInfo(4406+(id.hashCode() and 0x7fff),notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
