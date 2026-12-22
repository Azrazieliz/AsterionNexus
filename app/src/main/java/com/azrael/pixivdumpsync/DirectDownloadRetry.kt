package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.job.JobWorkItem
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRecovery
import com.asterion.nexus.NexusDownloadRequirement
import com.asterion.videoflow.NetworkRoute
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.thread

/** Android Keystore encrypted retry metadata. Signed URLs never enter plain preferences. */
internal object DirectRetryVault {
    private const val PREF="asterion_direct_retry_private"
    private const val ALIAS="asterion-download-retry-aes-gcm-v1"
    data class Request(val id:Long,val url:String,val folder:String,val name:String,
        val referer:String?,val attempts:Int,val after:Long,val staged:Boolean=false,
        val uploadScope:String?=null,val selection:String?=null,val destination:String?=null,
        val interAppBook:Boolean=false){
        /** New Android transfer IDs never change the selected source. */
        fun origin():String{
            val key=checkNotNull(selection)
            require(java.util.UUID.fromString(key).toString()==key)
            return "managed:"+key+":"+com.asterion.nexus.NexusOriginalStore.sourceKey(url)
        }
    }
    @Synchronized private fun key(create:Boolean):SecretKey{
        val keys=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val existing=keys.getKey(ALIAS,null)
        (existing as? SecretKey)?.let{return it}
        // A read of an accepted request may run before Android has made its
        // key available. Do not try to generate a replacement on that path.
        if(!create||existing!=null)throw java.security.KeyStoreException("Retained download key unavailable")
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
            .apply{init(KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())}.generateKey()
    }
    private fun encrypt(body:String):String{
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(create=true))
        return Base64.encodeToString(cipher.iv,Base64.NO_WRAP)+":"+
            Base64.encodeToString(cipher.doFinal(body.toByteArray()),Base64.NO_WRAP)
    }
    private fun decrypt(value:String):String{
        val parts=value.split(':',limit=2)
        require(parts.size==2)
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE,key(create=false),
            GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)))
        return String(c.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)))
    }
    fun protect(value:String):String=encrypt(value)
    fun reveal(value:String):String=decrypt(value)
    internal fun seal(request:Request):String{
        val obj=JSONObject().apply{
            put("url",request.url);put("folder",request.folder)
            put("name",request.name);put("referer",request.referer?:"")
            put("attempts",request.attempts);put("after",request.after)
            put("staged",request.staged)
            if(request.uploadScope!=null)put("upload_scope",request.uploadScope)
            if(request.selection!=null)put("selection",request.selection)
            if(request.destination!=null)put("destination",request.destination)
            if(request.interAppBook)put("inter_app_book",true)
        }
        return encrypt(obj.toString())
    }
    fun remember(ctx:Context,request:Request){
        check(ctx.getSharedPreferences(PREF,0).edit()
            .putString(request.id.toString(),seal(request)).commit()){"Retry record could not be saved"}
    }
    fun remove(ctx:Context,id:Long){
        ctx.getSharedPreferences(PREF,0).edit().remove(id.toString()).apply()
    }
    fun find(ctx:Context,id:Long):Request?=
        ctx.getSharedPreferences(PREF,0).getString(id.toString(),null)?.let{decode(id,it)}
    internal fun removeCommitted(ctx:Context,id:Long){
        check(ctx.getSharedPreferences(PREF,0).edit().remove(id.toString()).commit())
    }
    internal fun decode(id:Long,value:String):Request?=runCatching{
        val obj=JSONObject(decrypt(value))
        Request(id,obj.getString("url"),obj.getString("folder"),
            obj.getString("name"),obj.optString("referer").takeIf{it.isNotBlank()},
            obj.optInt("attempts"),obj.optLong("after"),obj.optBoolean("staged"),
            obj.optString("upload_scope").takeIf{it.isNotBlank()},
            obj.optString("selection").takeIf{it.isNotBlank()},
            obj.optString("destination").takeIf{it.isNotBlank()},obj.optBoolean("inter_app_book"))
    }.getOrNull()
    fun all(ctx:Context):List<Request>{
        val prefs=ctx.getSharedPreferences(PREF,0)
        return prefs.all.mapNotNull{(key,value)->
            val id=key.toLongOrNull()?:return@mapNotNull null
            (value as? String)?.let{decode(id,it)}
        }.sortedBy{it.id}
    }
}
object DirectDownloadRetry {
    private const val JOB=48764
    private const val STALL_JOB=48765
    internal const val COMPLETION_JOB=48766
    internal const val RECEIPT_JOB=48767
    // Prevent repeated taps and scheduled recovery from racing to replace
    // the same DownloadManager ID and leaving misleading ghost queue rows.
    private val inFlight=java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val manualScheduled=java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    fun ensure(ctx:Context){
        val jobs=ctx.getSystemService(JobScheduler::class.java)
        if(jobs.allPendingJobs.none{it.id==JOB})
            jobs.schedule(JobInfo.Builder(JOB,ComponentName(ctx,DirectRetryJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true).setPeriodic(15*60_000L).build())
    }
    /** Local receipt reconciliation does not require a live network. Android
     * may complete while Nexus is stopped, or before the receiver sees its
     * tracked ID. Reopen the retained descriptor instead of issuing a GET. */
    fun wakeRetained(ctx:Context){
        if(!AppPower.enabled(ctx))return
        runCatching{
            val scheduler=ctx.getSystemService(JobScheduler::class.java)
            if(scheduler.getPendingJob(RECEIPT_JOB)==null){
                val job=JobInfo.Builder(RECEIPT_JOB,ComponentName(ctx,DirectRetryJob::class.java))
                    .setPersisted(true).setMinimumLatency(1_000L)
                    .setBackoffCriteria(15_000L,JobInfo.BACKOFF_POLICY_LINEAR).build()
                check(scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS)
            }
        }.onFailure{runCatching{ensure(ctx)}}
    }
    /** A repaired TeraBox destination should pick up already received
     * originals even if Downloads was never opened again. This wakes receipt
     * reconciliation only: no failed publisher request is re-enqueued. */
    internal fun destinationAvailable(ctx:Context,account:NduSettings.UploadAccount,category:String?=null){
        if(!AppPower.enabled(ctx)||!NduSettings.stillAuthorized(ctx,account))return
        if(DirectRetryVault.all(ctx).any{request->
            request.staged&&request.uploadScope==account.scope&&
                (category==null||CloudOriginalRouting.category(request.folder)==category)&&
                OriginalReceiptState.get(ctx,request.id) in setOf("STORAGE_RETRY","CLEANUP_RETRY")
        })wakeRetained(ctx)
    }
    fun scheduleCompleted(ctx:Context,id:Long){
        if(!AppPower.enabled(ctx)||id<=0L)return
        runCatching{
            val scheduler=ctx.getSystemService(JobScheduler::class.java)
            val job=JobInfo.Builder(COMPLETION_JOB,ComponentName(ctx,DirectRetryJob::class.java))
                .setMinimumLatency(1_000L).build()
            check(scheduler.enqueue(job,JobWorkItem(Intent().putExtra(
                DownloadManager.EXTRA_DOWNLOAD_ID,id)))==JobScheduler.RESULT_SUCCESS)
        }.onFailure{wakeRetained(ctx)}
    }

    internal fun reconcileReceipts(ctx:Context):Boolean{
        val power=AppPower.ticket(ctx)
        fun active()=!Thread.currentThread().isInterrupted&&AppPower.current(ctx,power)
        if(!active())return false
        val unresolved=AndroidTransferAdmission.recover(ctx)
        val retained=DirectRetryVault.all(ctx)
        if(retained.isEmpty())return unresolved
        DirectDownloadTracker.recoverRetained(ctx,retained)
        val states=DirectDownloadTracker.allStates(ctx).associateBy{it.job.id}
        if(states.values.any{it.job.recoveredZeroSince>0L})runCatching{scheduleStallCheck(ctx)}
        var running=unresolved
        var legacySaved=false
        for(request in retained){
            if(!active())return false
            if(AndroidTransferAdmission.pending(ctx,request.id))continue
            val prior=OriginalReceiptState.get(ctx,request.id)
            if(prior in setOf("DISMISSED","INVALID","NEEDS_GALLERY","SELECT_DESTINATION"))continue
            val status=states[request.id]?.status
            if(prior in setOf("STAGED","CLEANUP_RETRY")||status==DownloadManager.STATUS_SUCCESSFUL){
                try{
                    if(validateCompleted(ctx,request.id))legacySaved=true
                    // A temporarily unreadable, completed OS descriptor is not
                    // a failed transfer. Keep the offline receipt job scheduled
                    // even if this was the last running request.
                    if(OriginalReceiptState.get(ctx,request.id)=="READ_RETRY")running=true
                }catch(_:Exception){
                    // One temporarily inaccessible descriptor must not strand
                    // unrelated completions. Preserve this job for the next pass.
                    running=true
                }
            }else if(prior=="READ_RETRY"||status==DownloadManager.STATUS_PENDING||status==DownloadManager.STATUS_RUNNING)
                running=true
        }
        if(legacySaved&&active())RounderDispatch.scan(ctx)
        if(active()){
            DownloadStateSignals.changed(ctx)
            ModuleOriginalAgents.startAll(ctx)
        }
        return running&&active()
    }
    /** The periodic 15-minute retry check is too slow for a zero-byte
     * request. One OS-scheduled check makes a stalled row retryable without
     * waiting for the next periodic poll or pinning a foreground service.
     */
    private fun scheduleStallCheck(ctx:Context){
        if(!AppPower.enabled(ctx))return
        val scheduler=ctx.getSystemService(JobScheduler::class.java)
        if(scheduler.allPendingJobs.any{it.id==STALL_JOB})return
        val delay=DirectTransferStallPolicy.ZERO_BYTE_TIMEOUT_MS
        scheduler.schedule(JobInfo.Builder(STALL_JOB,
            ComponentName(ctx,DirectRetryJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(delay)
            .setOverrideDeadline(delay+60_000L)
            .build())
    }
    internal fun admitted(ctx:Context){
        runCatching{scheduleStallCheck(ctx)}
        wakeRetained(ctx)
    }
    /** Stop a selected OS-owned transfer, not the entire download engine.
     * Release the URL claim and encrypted retry record so the user can
     * intentionally add that original again later. Never delete a saved file.
     */
    fun cancel(ctx:Context,id:Long):Boolean{
        if(manualScheduled.contains(id) || AndroidTransferAdmission.pending(ctx,id) || !inFlight.add(id))return false
        return try{
            val current=DirectDownloadTracker.state(ctx,id)?:return false
            if(current.status !in setOf(DownloadManager.STATUS_PENDING,
                    DownloadManager.STATUS_RUNNING,DownloadManager.STATUS_PAUSED))
                return false
            val manager=ctx.getSystemService(DownloadManager::class.java)
            manager.remove(id)
            CrossSourceDedup(ctx).use{it.releaseById(id)}
            DirectRetryVault.remove(ctx,id)
            DirectDownloadTracker.forget(ctx,id)
            OriginalReceiptState.clear(ctx,id)
            true
        }catch(_:Exception){false}
        finally{inFlight.remove(id)}
    }
    /** Clear a FAILED OS request without removing a possibly recoverable
     * partial from DownloadManager, discarding installed/saved files, or
     * allowing scheduled jobs to retry after the owner dismissed it.
     * The error receipt remains as a private tombstone.
     */
    fun clearFailed(ctx:Context,id:Long):Boolean {
        if(id<=0 || manualScheduled.contains(id) || AndroidTransferAdmission.pending(ctx,id) || !inFlight.add(id))return false
        return try{
            val state=DirectDownloadTracker.state(ctx,id)?:return false
            val receipt=OriginalReceiptState.get(ctx,id)
            if(!DirectDownloadClearPolicy.mayAcknowledge(state.status,receipt))return false
            OriginalReceiptState.set(ctx,id,"DISMISSED")
            OriginalReceiptState.recordRetryBlock(ctx,id,null)
            DirectRetryVault.remove(ctx,id)
            CrossSourceDedup(ctx).use{it.releaseById(id)}
            DownloadStateSignals.changed(ctx)
            true
        }finally{inFlight.remove(id)}
    }

    /** Old requests without a destination cannot inherit an account by
     * reconnect. The owner first sees the saved filename, account and
     * configured folder, then explicitly binds only that tracked request. */
    private data class Destination(val scope:String,val label:String,val path:String?)
    private fun destination(ctx:Context,folder:String):Destination?{
        val scope=com.asterion.nexus.NexusCloudPublication.directDestination(ctx)?:return null
        val account=NduSettings.uploadAccounts(ctx).singleOrNull{it.scope==scope}?:return null
        val label=com.openlocal.office.core.FgTeraboxClient.accounts(ctx)
            .singleOrNull{it.scope==account.browserScope}?.label?:return null
        val path=com.asterion.nexus.NexusPublicationFolders.configuredForJob(ctx,scope,CloudOriginalRouting.category(folder))
        return Destination(scope,label,path)
    }
    internal fun chooseDestination(a:android.app.Activity,id:Long){
        val app=a.applicationContext
        fun alert(value:String){
            a.runOnUiThread{if(!a.isFinishing&&!a.isDestroyed)
                android.widget.Toast.makeText(a,value,android.widget.Toast.LENGTH_LONG).show()}
        }
        thread(name="nexus-review-original-destination"){
            val record=DirectRetryVault.find(app,id)
            if(record==null||record.uploadScope!=null||OriginalReceiptState.get(app,id)!="SELECT_DESTINATION"){
                alert("The request changed. Refresh Downloads.");return@thread
            }
            val chosen=runCatching{destination(app,record.folder)}.getOrNull()
            if(chosen==null){alert("Choose a TeraBox upload account, then return here.");return@thread}
            val folder=chosen.path?:"Automatic folder for "+record.folder
            a.runOnUiThread{
                if(a.isFinishing||a.isDestroyed)return@runOnUiThread
                android.app.AlertDialog.Builder(a).setTitle("Use this destination?")
                    .setMessage(record.name+"\n\nTeraBox: "+chosen.label+"\n"+folder+
                        "\n\nApplies to this request only. If Android still has the original, Nexus will verify and save it without downloading it again.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Use for this original"){_,_->
                        thread(name="nexus-bind-original-destination") bind@{
                            if(!inFlight.add(id)){alert("The request is busy. Refresh and try again.");return@bind}
                            val next=record.copy(uploadScope=chosen.scope,destination=chosen.path,
                                selection=record.selection?:java.util.UUID.randomUUID().toString())
                            val changed=try{
                                runCatching{
                                    check(OriginalReceiptState.get(app,id)=="SELECT_DESTINATION"&&
                                        DirectRetryVault.find(app,id)==record&&destination(app,record.folder)==chosen)
                                    DirectRetryVault.remember(app,next)
                                    check(DirectRetryVault.find(app,id)==next)
                                    OriginalReceiptState.set(app,id,"UNVERIFIED")
                                }.isSuccess
                            }finally{inFlight.remove(id)}
                            if(changed){
                                runCatching{retrySelected(app,id,expected=next)}
                                DownloadStateSignals.changed(app)
                                alert("Destination saved. Check Downloads for the current step.")
                            }else alert("Selection changed. Review this request again.")
                        }
                    }.show()
            }
        }
    }
    /** UI affordance only. Never return the sealed locator or proxy values. */
    internal fun retryRouteSite(ctx:Context,id:Long):String?{
        val record=DirectRetryVault.find(ctx,id)?:return null
        val owner=record.referer?.takeIf{SearchRanking.validUrl(it)}?:record.url
        val selected=NetworkRoute.selectedRouteSite(owner,record.url,NetworkRoute.configured(ctx,record.url)?.mode)
        return NetworkRoute.siteKey(selected).takeIf{it.isNotBlank()}
    }

    fun retryNow(ctx:Context,id:Long,localOnly:Boolean=false):Boolean{
        val power=AppPower.ticket(ctx)
        if(!AppPower.current(ctx,power)||AndroidTransferAdmission.pending(ctx,id))return false
        val record=DirectRetryVault.find(ctx,id)?:return false
        DirectDownloadTracker.recoverRetained(ctx,listOf(record))
        if(OriginalReceiptState.get(ctx,id)=="NEEDS_GALLERY")return false
        if(record.uploadScope==null){
            OriginalReceiptState.set(ctx,id,"SELECT_DESTINATION")
            DownloadStateSignals.changed(ctx)
            return false
        }
        val state=DirectDownloadTracker.state(ctx,id)?:return false
        val receipt=OriginalReceiptState.get(ctx,id)
        val verifyOnly=localOnly||DirectRetryPolicy.retainsReceivedOriginal(receipt)
        if(state.status==DownloadManager.STATUS_PAUSED)return false
        if(receipt !in setOf("STORAGE_RETRY","CLEANUP_RETRY","READ_RETRY")&&!DirectRetryPolicy.manualRetryable(
                state.status==DownloadManager.STATUS_FAILED,
                state.status==DownloadManager.STATUS_PAUSED,
                state.status==DownloadManager.STATUS_SUCCESSFUL && receipt=="INVALID"
            ))return false
        if(inFlight.contains(id) || !manualScheduled.add(id))return false
        return try{
            // The click does not rewrite the retained attempt or its
            // automatic retry budget. Reset only a confirmed replacement.
            thread(name="asterion-manual-direct-retry"){
                try{retrySelected(ctx.applicationContext,id,power,record,verifyOnly)}
                finally{
                    manualScheduled.remove(id)
                    DownloadStateSignals.changed(ctx.applicationContext)
                }
            }
            true
        }catch(_:Exception){
            manualScheduled.remove(id)
            false
        }
    }
    /** DownloadManager broadcasts completion promptly, long before the
     * periodic retry poll. A transport-successful HTML error is not saved.
     */
    fun validateCompleted(ctx:Context,id:Long):Boolean {
        if(AndroidTransferAdmission.pending(ctx,id)||!inFlight.add(id))return false
        try {
            val record=DirectRetryVault.find(ctx,id)?:return false
            val manager=ctx.getSystemService(DownloadManager::class.java)
            if(record.staged && OriginalReceiptState.get(ctx,id) in setOf("STAGED","CLEANUP_RETRY")){
                releaseTransferredStaging(ctx,manager,id)
                return false
            }
            DirectDownloadTracker.recoverRetained(ctx,listOf(record))
            val done=DirectDownloadTracker.state(ctx,id)?.takeIf{
                it.status==DownloadManager.STATUS_SUCCESSFUL
            }?:return false
            val power=AppPower.ticket(ctx)
            var legacySaved=false
            val receipt=OriginalFileReceipt.withDownloadedFile(manager,id,record.name,done.total,record.staged){fd,length->
                if(AppPower.current(ctx,power)&&DirectRetryVault.find(ctx,id)==record)
                    legacySaved=finishVerified(ctx,record,fd,length)
            }
            if(!receipt.valid){
                if(!AppPower.current(ctx,power)||DirectRetryVault.find(ctx,id)!=record)return false
                OriginalReceiptState.set(ctx,id,if(receipt.retryRead)"READ_RETRY" else "INVALID")
                DownloadStateSignals.changed(ctx)
                return false
            }
            if(AppPower.current(ctx,power)&&OriginalReceiptState.get(ctx,id)=="STAGED")
                releaseTransferredStaging(ctx,manager,id)
            return legacySaved
        } finally { inFlight.remove(id) }
    }

    private fun finishVerified(ctx:Context,record:DirectRetryVault.Request,
                               descriptor:ParcelFileDescriptor,length:Long):Boolean{
        if(record.staged){
            if(record.uploadScope==null){
                OriginalReceiptState.set(ctx,record.id,"SELECT_DESTINATION")
                DownloadStateSignals.changed(ctx)
                return false
            }
            runCatching{
                val bound=if(record.selection!=null)record else{
                    // Upgrade an interrupted, already scoped donor request
                    // exactly once. This is not an account selection.
                    val next=record.copy(selection=java.util.UUID.randomUUID().toString(),
                        destination=com.asterion.nexus.NexusPublicationFolders.configuredForJob(ctx,
                            checkNotNull(record.uploadScope),CloudOriginalRouting.category(record.folder)))
                    DirectRetryVault.remember(ctx,next)
                    check(DirectRetryVault.find(ctx,next.id)==next)
                    next
                }
                val saved=NexusDownloadStaging.commitDescriptor(ctx,bound,descriptor,length)
                OriginalReceiptState.recordStaged(ctx,bound.id,saved)
            }.onFailure{
                // The verified OS original remains available. A failed
                // handoff is a retryable storage operation, not a second
                // file download or an invisible indefinitely queued job.
                val block=NexusDownloadRecovery.requirement(it)?.let{issue->
                    when(issue){
                        NexusDownloadRequirement.FOLDER->issue
                        NexusDownloadRequirement.ACCOUNT->issue.takeIf{
                            runCatching{NduSettings.uploadAccounts(ctx).none{it.scope==record.uploadScope}}
                                .getOrDefault(false)
                        }
                        else->null
                    }
                }
                OriginalReceiptState.recordRetryBlock(ctx,record.id,block)
                OriginalReceiptState.set(ctx,record.id,"STORAGE_RETRY")
                DownloadStateSignals.changed(ctx)
            }
            return false
        }
        OriginalReceiptState.recordRetryBlock(ctx,record.id,null)
        OriginalReceiptState.set(ctx,record.id,"VERIFIED")
        CrossSourceDedup(ctx).use{it.completeById(record.id)}
        DirectRetryVault.remove(ctx,record.id)
        return true
    }

    private fun releaseTransferredStaging(ctx:Context,manager:DownloadManager,id:Long){
        val request=DirectRetryVault.find(ctx,id)?:return
        val saved=OriginalReceiptState.staged(ctx,id)
        if(saved==null){
            // The previous build persisted only a Boolean handoff. It cannot
            // authorize removal. Revalidate from the retained OS descriptor.
            OriginalReceiptState.set(ctx,id,if(request.uploadScope==null)"SELECT_DESTINATION" else "STORAGE_RETRY")
            DownloadStateSignals.changed(ctx)
            return
        }
        runCatching{
            saved.release(ctx,manager,request)
            CrossSourceDedup(ctx).use{it.completeById(id)}
            DirectDownloadTracker.forget(ctx,id)
            DirectRetryVault.remove(ctx,id)
        }.onFailure{
            // Keep the exact handoff receipt. A failed release never causes
            // a fresh download, conversion or a new destination selection.
            OriginalReceiptState.set(ctx,id,"CLEANUP_RETRY")
            DownloadStateSignals.changed(ctx)
        }
    }
    /** Turn a genuine 150-second zero-byte OS transfer into a durable,
     * explicitly retryable failure. Stalled jobs never reserve both module
     * slots indefinitely, and progressing transfers are untouched.
     */
    fun reconcileStalled(ctx:Context):Int {
        val power=AppPower.ticket(ctx)
        fun active()=!Thread.currentThread().isInterrupted&&AppPower.current(ctx,power)
        if(!active())return 0
        val now=System.currentTimeMillis()
        val pending=runCatching{DirectRetryVault.all(ctx).associateBy{it.id}}
            .getOrDefault(emptyMap())
        val manager=ctx.getSystemService(DownloadManager::class.java)
        var stalled=0
        DirectDownloadTracker.recoverRetained(ctx,pending.values.toList())
        for(state in DirectDownloadTracker.allStates(ctx)){
            if(!active())break
            if(state.job.id !in pending)continue
            if(!DirectTransferStallPolicy.stalled(
                    state.status==DownloadManager.STATUS_PENDING ||
                    state.status==DownloadManager.STATUS_RUNNING,
                    state.bytes,state.job.created.takeIf{it>0L}?:state.job.recoveredZeroSince,now))continue
            val id=state.job.id
            val original=pending[id]?:continue
            if(manualScheduled.contains(id)||!inFlight.add(id))continue
            try{
                if(!active()||manualScheduled.contains(id)||AndroidTransferAdmission.pending(ctx,id)||
                    DirectRetryVault.find(ctx,id)!=original)continue
                // A fresh real row may withdraw the recovered clock. Never
                // remove from a synthetic pending row or a stale zero sample.
                val fresh=runCatching{DirectDownloadTracker.observedState(ctx,id)}.getOrNull()
                val stillEmpty=fresh!=null&&fresh.job==state.job&&fresh.bytes==0L&&
                    (fresh.status==DownloadManager.STATUS_PENDING||fresh.status==DownloadManager.STATUS_RUNNING)
                if(!stillEmpty||!active()||manualScheduled.contains(id))continue
                // Android returns 0 when the request was already gone; never
                // label a completed/unrelated file stalled in that race.
                if(runCatching{manager.remove(id)}.getOrDefault(0)<=0)continue
                DirectRetryVault.remember(ctx,original.copy(
                    attempts=DirectTransferStallPolicy.TERMINAL_RETRY_ATTEMPTS,
                    after=Long.MAX_VALUE))
                OriginalReceiptState.set(ctx,id,"STALLED")
                stalled++
            }finally{inFlight.remove(id)}
        }
        return stalled
    }
    fun retry(ctx:Context):Int{
        AndroidTransferAdmission.recover(ctx)
        reconcileStalled(ctx)
        return retrySelected(ctx,null)
    }
    private fun retrySelected(ctx:Context,forceId:Long?,power:AppPower.Ticket=AppPower.ticket(ctx),
                              expected:DirectRetryVault.Request?=null,localOnly:Boolean=false):Int{
        fun active()=!Thread.currentThread().isInterrupted&&AppPower.current(ctx,power)
        if(!active())return 0
        val manager=ctx.getSystemService(DownloadManager::class.java)
        val records=if(forceId==null)DirectRetryVault.all(ctx)
            else listOfNotNull(DirectRetryVault.find(ctx,forceId))
        DirectDownloadTracker.recoverRetained(ctx,records)
        val status=if(forceId==null)DirectDownloadTracker.allStates(ctx).associateBy{it.job.id}
            else listOfNotNull(DirectDownloadTracker.state(ctx,forceId)).associateBy{it.job.id}
        val now=System.currentTimeMillis()
        var count=0
        for(record in records){
            if(Thread.currentThread().isInterrupted)break
            if(forceId!=null && record.id!=forceId)continue
            if(expected!=null&&expected!=record)continue
            if(forceId==null&&manualScheduled.contains(record.id))continue
            if(AndroidTransferAdmission.pending(ctx,record.id)||!inFlight.add(record.id))continue
            try {
            if(forceId==null&&manualScheduled.contains(record.id))continue
            fun sameRequest()=DirectRetryVault.find(ctx,record.id)==record
            if(record.staged && OriginalReceiptState.get(ctx,record.id) in setOf("STAGED","CLEANUP_RETRY")){
                if(active()&&sameRequest())releaseTransferredStaging(ctx,manager,record.id)
                continue
            }
            val state=status[record.id]?:continue
            val systemSuccess=state.status==DownloadManager.STATUS_SUCCESSFUL
            val receipt=if(systemSuccess){
                if(!active()||!sameRequest())continue
                OriginalFileReceipt.withDownloadedFile(manager,record.id,record.name,state.total,record.staged){fd,length->
                    if(active()&&sameRequest())finishVerified(ctx,record,fd,length)
                }
            }else null
            if(receipt?.retryRead==true){
                if(active()&&sameRequest())OriginalReceiptState.set(ctx,record.id,"READ_RETRY")
                continue
            }
            if(receipt?.valid==true){
                if(active()&&OriginalReceiptState.get(ctx,record.id)=="STAGED")
                    releaseTransferredStaging(ctx,manager,record.id)
                continue
            }
            if(!DirectRetryPolicy.mayReplace(OriginalReceiptState.get(ctx,record.id),localOnly)){
                // Broken bytes need a separate, visible invalid-receipt
                // decision. A missing row or failed probe gives no verdict.
                if(receipt!=null&&active()&&sameRequest())
                    OriginalReceiptState.set(ctx,record.id,"INVALID")
                continue
            }
            // Old builds queued isolated Cosplay photos through the OS,
            // where their album's referer/session/pagination was lost and
            // all providers emitted "Download unsuccessful". Never replay
            // those same 403-prone jobs in a 15-minute retry loop.
            if(state.bytes<=0L &&
                state.status in setOf(DownloadManager.STATUS_FAILED,
                    DownloadManager.STATUS_PAUSED)){
                val owner=record.referer?.let{referer->
                    AlohaSources.by(AlohaArea.COSPLAY).firstOrNull{
                        SiteControls.key(it.url)==SiteControls.key(referer)
                    }
                }
                if(owner!=null &&
                    Regex("""(?i)\.(?:jpe?g|png|webp|gif|avif)$""")
                        .containsMatchIn(record.name)){
                    val exact=record.referer?.takeIf{
                        SiteBackfillProfiles.recognizesGalleryPage(
                            owner.url,it)
                    }
                    if(exact!=null){
                        if(!active()||!sameRequest())continue
                        val migrated=runCatching{
                            ApprovedCosplayActions.enqueueExactOriginal(ctx,
                                owner.url,exact,record.name)
                        }.getOrDefault(false)
                        if(migrated){
                            // Only obsolete zero-byte OS receipts are hidden;
                            // native Kyora gallery files and receipts remain.
                            DirectRetryVault.remove(ctx,record.id)
                            CrossSourceDedup(ctx).use{
                                it.releaseById(record.id)
                            }
                            OriginalReceiptState.set(ctx,record.id,"DISMISSED")
                            count++
                            continue
                        }
                        // If Android denies foreground promotion, the
                        // native request is still retained in its ledger.
                        // NEVER fall through to another isolated OS JPEG.
                        OriginalReceiptState.set(ctx,record.id,"NEEDS_GALLERY")
                        continue
                    }else{
                        // No provable album URL in the legacy request. Keep
                        // its record visible, but do not blindly re-enqueue.
                        OriginalReceiptState.set(ctx,record.id,"NEEDS_GALLERY")
                        continue
                    }
                }
            }
            val badReceipt=systemSuccess && receipt?.valid==false
            if(badReceipt)OriginalReceiptState.set(ctx,record.id,"INVALID")
            // The OS can report 200 OK for a login page, blocked provider
            // or an HTML error saved as .zip/.epub/.png. Never mark it done.
            // Retry corrupted responses at most twice automatically; account
            // pages require the owner to reconnect the provider manually.
            val manualResume=forceId==record.id &&
                (state.status==DownloadManager.STATUS_PAUSED ||
                    OriginalReceiptState.get(ctx,record.id)=="STALLED")
            // An OS-removed transfer is never retried on a timer: the
            // downloaded original may have been moved outside the app.
            // Requeue only following the owner's explicit RETRY action.
            val due=if(OriginalReceiptState.get(ctx,record.id)=="MISSING")
                forceId==record.id
                else if(badReceipt)
                DirectRetryPolicy.shouldRetryInvalidReceipt(checkNotNull(receipt),record.attempts,
                    record.after,now,forceId==record.id)
                else manualResume || DirectRetryPolicy.shouldAttempt(
                    state.status==DownloadManager.STATUS_FAILED,state.reason,
                    record.attempts,record.after,now,forceId==record.id)
            val manual=forceId==record.id
            if(!due||!DirectRetryPolicy.mayAttemptAfterAdmission(OriginalReceiptState.retryBlock(ctx,record.id),manual))continue
            if(!active()||!sameRequest())continue
            val scope=record.uploadScope
            if(scope==null){
                OriginalReceiptState.set(ctx,record.id,"SELECT_DESTINATION")
                DownloadStateSignals.changed(ctx)
                continue
            }
            try{
                val account=NduSettings.uploadAccounts(ctx).singleOrNull{it.scope==scope}
                    ?:throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
                // A paused Android transfer is still owned by DownloadManager.
                // Its partial must not race a second GET, even on repeated taps.
                if(state.status==DownloadManager.STATUS_PAUSED)continue
                val attempts=DirectRetryPolicy.replacementAttemptBase(record.attempts,manual)
                val next=record.copy(id=0L,staged=true,attempts=attempts+1,
                    selection=record.selection?:java.util.UUID.randomUUID().toString(),
                    after=now+DirectRetryPolicy.backoffMs(attempts,state.reason))
                val accepted=AndroidTransferAdmission.submit(ctx,next,previous=record.id){
                    if(!active())throw NexusDownloadBlocked(NexusDownloadRequirement.POWER)
                    if(!NduSettings.stillAuthorized(ctx,account))throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
                    check(sameRequest()&&DirectRetryPolicy.mayReplace(OriginalReceiptState.get(ctx,record.id),localOnly)){
                        "Original request changed"
                    }
                    val latest=checkNotNull(DirectDownloadTracker.state(ctx,record.id))
                    check(latest.status==state.status&&latest.bytes==state.bytes){"Transfer changed"}
                }
                if(accepted!=null)count++
            }catch(problem:Exception){
                if(problem is InterruptedException)Thread.currentThread().interrupt()
                // Preserve provider/route diagnosis without persisting URLs,
                // exception text, sessions, or a new upload account choice.
                if(sameRequest()){
                    val block=NexusDownloadRecovery.requirement(problem)?:NexusDownloadRequirement.ANDROID
                    OriginalReceiptState.recordRetryBlock(ctx,record.id,block)
                    DownloadStateSignals.changed(ctx)
                }
            }
            } finally {
                inFlight.remove(record.id)
            }
        }
        return count
    }
}
class DirectRetryJob:JobService(){
    private val executor=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val tokens=java.util.concurrent.ConcurrentHashMap<Int,Any>()
    private val tasks=java.util.concurrent.ConcurrentHashMap<Int,
        java.util.concurrent.FutureTask<Unit>>()
    override fun onStartJob(params:JobParameters):Boolean{
        val token=Any()
        val task=java.util.concurrent.FutureTask<Unit> {
            var retry=false
            var drained=false
            try {
                if(params.jobId==DirectDownloadRetry.COMPLETION_JOB){
                    while(!Thread.currentThread().isInterrupted){
                        val work=params.dequeueWork()
                        if(work==null){
                            // dequeueWork returning null already releases this
                            // job. jobFinished here could finish the next batch.
                            drained=true
                            break
                        }
                        val id=work.intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID,-1L)
                        if(id>0&&AppPower.enabled(applicationContext)){
                            if(DirectDownloadRetry.validateCompleted(applicationContext,id))
                                RounderDispatch.scan(applicationContext)
                            if(OriginalReceiptState.get(applicationContext,id)=="READ_RETRY")
                                DirectDownloadRetry.wakeRetained(applicationContext)
                        }
                        params.completeWork(work)
                        DownloadStateSignals.changed(applicationContext)
                    }
                }else if(params.jobId==DirectDownloadRetry.RECEIPT_JOB){
                    retry=DirectDownloadRetry.reconcileReceipts(applicationContext)
                }else DirectDownloadRetry.retry(applicationContext)
                Unit
            }catch(_:Exception){
                retry=AppPower.enabled(applicationContext)
            }finally{
                if(tokens.remove(params.jobId,token)){
                    tasks.remove(params.jobId)
                    if(!drained&&!Thread.currentThread().isInterrupted)
                        jobFinished(params,retry)
                }
            }
        }
        tokens[params.jobId]=token
        tasks.put(params.jobId,task)?.cancel(true)
        executor.execute(task)
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        tokens.remove(params.jobId)
        tasks.remove(params.jobId)?.cancel(true)
        return true
    }
    override fun onDestroy(){
        executor.shutdownNow()
        super.onDestroy()
    }
}
