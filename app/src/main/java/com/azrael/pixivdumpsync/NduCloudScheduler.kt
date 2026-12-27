package com.azrael.pixivdumpsync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/** A wake is not a second work queue. The existing outbox and import
 * database always decide what can run. Keep an earlier wake when later
 * events arrive and never replace the job currently doing a readback. */
internal class SavingWakeOrder {
    class Lease(val id:Int){
        val stopped=AtomicBoolean()
        internal var requestedAt:Long?=null
    }
    private var active:Lease?=null
    fun start(id:Int,now:Long):Lease?{
        if(offer(now))return null
        return Lease(id).also{active=it}
    }
    fun offer(at:Long):Boolean{
        val current=active?:return false
        if(current.stopped.get())return false
        current.requestedAt=minOf(current.requestedAt?:at,at)
        return true
    }
    fun finish(lease:Lease,nextAt:Long?):Long?{
        if(active!==lease)return null
        active=null
        if(lease.stopped.get())return null
        return listOfNotNull(lease.requestedAt,nextAt).minOrNull()
    }
    fun retire(lease:Lease){
        lease.stopped.set(true)
        if(active===lease)active=null
    }
    fun revoke(){active?.let(::retire)}
}

object NduCloudScheduler {
    private const val JOB_ID=9321
    private const val NOW_ID=9322
    private const val CONTINUE_ID=9323
    private const val DUE="saving-wake-at"
    private val wakes=SavingWakeOrder()
    /** A later ON must never let a previous worker continue through a
     * cancellation boundary. This ticket grants no work by itself; each
     * row still needs its exact live authority and destination. */
    internal class Execution(ctx:Context){
        private val power=AppPower.ticket(ctx)
        val policy=NduSettings.policyEpoch(ctx)
        val oneOff=NduSettings.oneOffEpoch(ctx)
        fun current(ctx:Context)=AppPower.current(ctx,power)&&policy==NduSettings.policyEpoch(ctx)&&
            NduSettings.allowsPass(ctx,oneOff)
    }
    internal fun allowed(ctx:Context)=!NduSettings.expired(ctx)&&NduSettings.cloudOnly(ctx)&&AppPower.enabled(ctx)&&
        (NduSettings.enabled(ctx)||NduSettings.oneOffEpoch(ctx)>0L)
    /** Android may discard even a persisted job after a force stop. This
     * does not enable automation, enqueue, retry or change row state. The
     * regular worker rechecks authority and all evidence after the wake. */
    internal fun restorePhoneWake(ctx:Context,execution:Execution=Execution(ctx)){
        if(!execution.current(ctx))return
        val policy=execution.policy
        val scopes=NduSettings.phoneWakeScopes(ctx)
        if(scopes.isEmpty())return
        val due=NduCloudQueue(ctx).use{queue->
            // Positive epoch restricts this projection to approved direct
            // uploads even when ordinary automatic saving is also enabled.
            val at=scopes.keys.mapNotNull{queue.waitingScoped(it,true,policy).dueAt}.minOrNull()
            if(at!=null&&at<=System.currentTimeMillis())at
            else if(com.asterion.nexus.NexusPhoneUpload.needsIntakeSweep(ctx,queue,scopes,policy))0L
            else at
        }?:return
        if(!execution.current(ctx)||NduSettings.phoneWakeScopes(ctx)!=scopes)return
        val now=System.currentTimeMillis()
        requestAfter(ctx,due.coerceAtLeast(now)-now)
    }
    /** Off-main restore sites only. Auto-save normally wakes every fifteen
     * minutes; a waiting approved direct upload should not have to wait for
     * that interval after the owner turns Nexus back on or the phone reboots. */
    internal fun restoreAfterPowerOn(ctx:Context){
        val execution=Execution(ctx)
        if(!execution.current(ctx))return
        configure(ctx,execution.oneOff==0L)
        if(execution.oneOff==0L)restorePhoneWake(ctx,execution)
    }
    fun requestImmediate(ctx:Context):Boolean=requestAfter(ctx,1_000L)
    @Synchronized fun requestAfter(ctx:Context,delayMs:Long):Boolean{
        if(!allowed(ctx))return false
        val due=System.currentTimeMillis()+delayMs.coerceIn(1_000L,60L*60_000L)
        return wakes.offer(due)||schedule(ctx,due,-1)
    }
    private fun schedule(ctx:Context,due:Long,active:Int):Boolean{
        val scheduler=ctx.getSystemService(JobScheduler::class.java)
        val ids=listOf(NOW_ID,CONTINUE_ID).filter{it!=active}
        val pending=ids.mapNotNull{scheduler.getPendingJob(it)}
        if(pending.any{it.extras.getLong(DUE,0L) in 1..due})return true
        val target=pending.firstOrNull()?.id?:ids.first()
        val delay=(due-System.currentTimeMillis()).coerceIn(1_000L,60L*60_000L)
        val job=JobInfo.Builder(target,ComponentName(ctx,NduCloudJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setExtras(PersistableBundle().apply{putLong(DUE,due)})
            .setMinimumLatency(delay)
            .setPersisted(true)
            .build()
        return scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS
    }
    @Synchronized internal fun start(ctx:Context,id:Int):SavingWakeOrder.Lease?{
        if(!allowed(ctx))return null
        return wakes.start(id,System.currentTimeMillis()+1_000L)
    }
    @Synchronized internal fun finish(ctx:Context,lease:SavingWakeOrder.Lease,nextDelay:Long?):Boolean{
        val due=wakes.finish(lease,nextDelay?.let{System.currentTimeMillis()+it.coerceIn(1_000L,60L*60_000L)})
        return due==null||!allowed(ctx)||schedule(ctx,due,lease.id)
    }
    @Synchronized internal fun retire(lease:SavingWakeOrder.Lease)=wakes.retire(lease)
    @Synchronized fun configure(ctx:Context,enabled:Boolean){
        val scheduler=ctx.getSystemService(JobScheduler::class.java)
        if(!allowed(ctx)){
            wakes.revoke()
            for(id in listOf(JOB_ID,NOW_ID,CONTINUE_ID))scheduler.cancel(id)
            return
        }
        if(!enabled||!NduSettings.enabled(ctx)){
            // After a reboot or emergency stop, restore a single constrained
            // wake for expressly approved rows. No periodic automatic work.
            if(NduSettings.oneOffEpoch(ctx)>0L)requestImmediate(ctx)
            return
        }
        if(scheduler.getPendingJob(JOB_ID)!=null)return
        val info=JobInfo.Builder(JOB_ID,ComponentName(ctx,NduCloudJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(15*60_000L)
            .setPersisted(true)
            .build()
        scheduler.schedule(info)
    }
}

class NduCloudJobService : JobService() {
    private val executor=Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    // JobService callbacks and final delivery run on main. A periodic wake
    // arriving during an immediate run cannot steal that run's Future.
    private class Run(val lease:SavingWakeOrder.Lease){
        var future:Future<*>?=null
    }
    private var active:Run?=null
    override fun onStartJob(params:JobParameters):Boolean{
        val execution=NduCloudScheduler.Execution(this)
        if(!execution.current(this))return false
        val lease=NduCloudScheduler.start(this,params.jobId)?:return false
        val run=Run(lease)
        active=run
        run.future=executor.submit{
            var next:Long?=null
            val oneOff=execution.oneOff
            fun stopped()=lease.stopped.get()||Thread.currentThread().isInterrupted||!execution.current(this)
            fun sooner(delay:Long){next=minOf(next?:delay,delay)}
            try{
                if(!stopped()&&com.openlocal.office.core.FgPermanentStorage.current(this)?.recovery==true)
                    com.asterion.nexus.NexusCloudPublication.restoreAsync(this)
                // Stage completed acquisitions and explicitly requested
                // uploads before polling a backlog of server-side URL
                // imports. Slow import polling must not consume every job
                // lease before the ordinary uploader receives a chance.
                var stagedPending=false
                if(!stopped()&&NduSettings.uploadAccounts(this).isNotEmpty())try{
                    val staged=NduUploadEngine.drain(this,8,8*60_000L,stop=::stopped,scopedAll=true,oneOff=oneOff)
                    stagedPending=staged.pending>0||staged.continuation
                    if(!stopped())staged.followUpMs()?.let(::sooner)
                    if(oneOff==0L&&!stopped())runCatching{com.asterion.nexus.NexusBookIndex(this).retryUnavailableCloudSources()}
                    if(oneOff==0L&&!stopped())runCatching{com.asterion.nexus.NexusTranslationQueue(this).retryUnavailableCloudSources()}
                }catch(_:Exception){if(!stopped())sooner(120_000L)}
                if(oneOff==0L&&!stopped())try{
                    TeraBoxRemoteQueue(this).use{queue->
                        queue.drain(this,if(stagedPending)4 else 24,::stopped)
                        if(!stopped())queue.nextDueDelayMs()?.let{sooner(it.coerceAtLeast(30_000L))}
                    }
                }catch(_:Exception){if(!stopped())sooner(120_000L)}
                if(oneOff==0L&&!stopped()&&TeraboxSettings.retainedTarget(this)!=null)
                    SyncEngine(this,cancelled=::stopped).resumeRetainedUploads()
            }catch(_:Exception){if(!stopped())sooner(120_000L)}
            finally{
                main.post{
                    if(active===run){
                        active=null
                        // Withdraw a stale worker's retry, but preserve an
                        // independent wake coalesced by the new power cycle.
                        val scheduled=runCatching{NduCloudScheduler.finish(this,lease,next.takeIf{execution.current(this)})}.getOrDefault(false)
                        if(!lease.stopped.get())jobFinished(params,!scheduled&&NduCloudScheduler.allowed(this))
                    }
                }
            }
        }
        return true
    }
    private fun stop(run:Run){
        if(active===run)active=null
        NduCloudScheduler.retire(run.lease)
        run.future?.cancel(true)
    }
    override fun onStopJob(params:JobParameters):Boolean{
        val run=active?.takeIf{it.lease.id==params.jobId}?:return false
        stop(run)
        return NduCloudScheduler.allowed(this)
    }
    override fun onDestroy(){
        active?.let(::stop)
        executor.shutdownNow()
        super.onDestroy()
    }
}
