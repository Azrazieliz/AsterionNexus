package com.azrael.pixivdumpsync

import com.openlocal.office.core.FgTeraboxClient
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/** Shared direct upload worker for foreground app use and scheduled retries. */
object NduUploadEngine {
    private val inProgress=AtomicBoolean(false)
    private val recoveredGallery=AtomicBoolean(false)
    private val recoveredPhone=AtomicBoolean(false)
    private val recoveredAcquisition=AtomicBoolean(false)
    internal fun reconsiderUnassigned(){
        recoveredGallery.set(false)
        recoveredPhone.set(false)
        recoveredAcquisition.set(false)
    }
    private fun observePublication(context:Context,scope:String,receipt:NduRemoteReceipt):Boolean=
        runCatching {
            val cloud=com.openlocal.office.core.FgTeraboxClient.forScope(context,scope)
            com.openlocal.office.core.FgTeraboxSearchIndex(context,cloud,scope,null).use { index ->
                index.noteVerifiedFile(scope,receipt.path,receipt.size,receipt.fsId,receipt.remoteMd5,
                    receipt.remoteModifiedSeconds,receipt.previewUnavailable)
            }
            true
        }.onFailure { android.util.Log.w("NduUpload","Verified upload retained; incremental catalogue observation deferred ("+it.javaClass.simpleName+")") }.getOrDefault(false)
    /** A committed outbox receipt may outlive process death before its
     * separate catalogue transaction. Reconcile only the actual retained
     * account and exact job/object, or durably invalidate its one parent
     * when current metadata is uncertain. Never send another upload. */
    private fun replayCatalogue(context:Context,queue:NduCloudQueue,account:NduSettings.UploadAccount,
                                r:NduCloudQueue.CatalogueReplay,stop:()->Boolean){
        val scope=account.browserScope
        val proof=r.receipt
        try{
            com.asterion.nexus.NexusPublicationLock.withFolderLock(context.filesDir,scope,
                proof.path.substringBeforeLast('/').ifEmpty{"/"},stop){
                if(stop()||!NduSettings.stillAuthorized(context,account)||!queue.catalogueCurrent(r))return@withFolderLock Unit
                val cloud=FgTeraboxClient.forScope(context,scope)
                cloud.requireScope(scope)
                if(stop()||!NduSettings.stillAuthorized(context,account)||!queue.catalogueCurrent(r))return@withFolderLock Unit
                // The old receipt cannot establish a changed revision:
                // parent invalidation is the existing durable, incremental
                // authority when readback's original timestamp is unknown
                // or when the provider object is no longer ascertainable.
                val observed=proof.copy(remoteModifiedSeconds=0L)
                if(observePublication(context,scope,observed))queue.catalogueObserved(r)
                else queue.catalogueRetry(r,System.currentTimeMillis()+120_000L)
                Unit
            }
        }catch(e:Exception){
            if(!stop())queue.catalogueRetry(r,System.currentTimeMillis()+120_000L)
        }
    }
    data class Result(val uploaded:Int,val attempted:Int,val pending:Int,
                      val connectionError:String?=null,val continuation:Boolean=false,
                      val nextDueAt:Long?=null){
        /** Continue a productive batch promptly. Empty, interrupted or
         * failing batches do not enter a tight wake loop. */
        internal fun followUpMs(now:Long=System.currentTimeMillis()):Long?{
            val due=nextDueAt?.let{at->
                if(at<=now&&uploaded>0)1_000L else (at.coerceAtLeast(now)-now).coerceAtLeast(30_000L)
            }
            return when{
                continuation->minOf(due?:30_000L,30_000L)
                due!=null->due
                pending>0->120_000L
                else->null
            }
        }
    }

    fun drain(context:Context, maximum:Int, durationMs:Long,
              stop:()->Boolean={false}, report:(String)->Unit={},
              manual:Boolean=false,nexusOnly:Boolean=false,scopedAll:Boolean=false,oneOff:Long=0L):Result {
        if(!AppPower.enabled(context)) return Result(0,0,0,"Downloader paused")
        if(NduSettings.expired(context))return Result(0,0,0,"Waiting for storage access")
        if(oneOff!=0L){
            if(!scopedAll||manual||!NduSettings.allowsPass(context,oneOff))return Result(0,0,0,"One-time upload authorization unavailable")
        }else if(if(nexusOnly||scopedAll)!NduSettings.enabled(context)||!NduSettings.cloudOnly(context) else !NduSettings.configured(context)) return Result(0,0,0,"TeraBox publication disabled")
        if(!inProgress.compareAndSet(false,true))
            return Result(0,0,0,"Another direct upload is active",continuation=true)
        try {
            return drainScopedNexus(context,maximum,durationMs,stop,report,oneOff!=0L||nexusOnly&&!scopedAll,oneOff)
        } finally { inProgress.set(false) }
    }
    private fun drainScopedNexus(context:Context,maximum:Int,durationMs:Long,
                                 stop:()->Boolean,report:(String)->Unit,nexusOnly:Boolean,oneOff:Long):Result{
        val begin=SystemClock.elapsedRealtime()
        // A queue slice limits admissions, not the size of one original.
        // A forced eight-minute cutoff inside the SHA pass restarted that
        // pass from byte zero forever. Android's lease, power, account,
        // source and row cancellation still apply to every in-flight read.
        fun expired()=SystemClock.elapsedRealtime()-begin>=durationMs
        // A quick OFF/ON must not revive the old pass, including the gap
        // before an HTTP body is bound or while reading a part reply.
        val power=AppPower.ticket(context)
        val policy=NduSettings.policyEpoch(context)
        fun cancelled()=stop()||Thread.currentThread().isInterrupted||
            policy!=NduSettings.policyEpoch(context)||!NduSettings.allowsPass(context,oneOff,power)
        if(cancelled()||expired())return Result(0,0,0,continuation=true)
        com.asterion.videoflow.VideoDb(context).use{videos->
        // Each donor ledger repairs its own obligations. A broken or
        // temporarily locked video/comic ledger must not prevent a manual
        // file upload or any unrelated registered original from sending.
        if(oneOff==0L)runCatching{com.asterion.videoflow.VideoPublication.repair(context,videos)}
        ChapterQueue(context).use{chapters->
        if(oneOff==0L)runCatching{ChapterPublication.repair(context,chapters)}
        NovelEpubQueue(context).use{novels->
        if(oneOff==0L)runCatching{NovelPublication.repair(context,novels)}
        val accounts=NduSettings.uploadAccounts(context)
        var uploaded=0
        var attempted=0
        var error:String?=null
        runCatching{NduBoundUpload.Session.reapScratch(context,32)}
        NduCloudQueue(context).use{queue->
            if(oneOff==0L)queue.reconcileReceiptEvidence()
            // Keep each lane's continuation independent. Reconsideration
            // during a pass leaves its flag clear for the following wake.
            var continuation=false
            fun recover(kind:NduCloudQueue.RecoveryKind,done:AtomicBoolean){
                if(!done.compareAndSet(false,true))return
                val more=try{
                    com.asterion.nexus.NexusCloudPublication.recoverUnassigned(context,queue,kind,accounts,oneOff,
                        canStart={SystemClock.elapsedRealtime()-begin<durationMs/4},stop=::cancelled)
                }catch(failure:Exception){
                    if(!cancelled())error="Checking retained downloads was interrupted"
                    true
                }
                if(more)done.set(false)
                if(!done.get())continuation=true
            }
            if(accounts.isNotEmpty()){
                if(oneOff>0L)recover(NduCloudQueue.RecoveryKind.GALLERY,recoveredPhone)
                else{
                    recover(NduCloudQueue.RecoveryKind.GALLERY,recoveredGallery)
                    recover(NduCloudQueue.RecoveryKind.ACQUISITION,recoveredAcquisition)
                }
            }
            // Receipts are already durable. Repair a bounded number of
            // missed index commits independently from new publication work.
            for(account in accounts){
                if(cancelled()||expired())break
                for(r in queue.pendingCatalogue(account.scope,16)){
                    if(cancelled()||expired()){continuation=true;break}
                    replayCatalogue(context,queue,account,r,::cancelled)
                }
            }
            val clients=mutableMapOf<String,NduTeraboxClient>()
            val failedAccounts=mutableMapOf<String,Long>()
            while(attempted<maximum&&!cancelled()&&!expired()){
                var advanced=false
                for(account in accounts){
                    if(attempted>=maximum||cancelled()||expired())break
                    if(account.scope in failedAccounts||!NduSettings.stillAuthorized(context,account))continue
                    var job=queue.nextBatchScoped(account.scope,1,nexusOnly,oneOff).firstOrNull()?:continue
                    advanced=true;attempted++
                    var edition:com.asterion.nexus.NexusCloudPublication.EditionLease?=null
                    var retained:NduCloudQueue.RetainedPublication?=null
                    val attachmentOwner by lazy{CreatorTransferGrant.publicationOwner(context,videos,job)}
                    fun sourceAllowed():Boolean=runCatching{
                        if(!job.uri.startsWith("content://"+context.packageName+".library/"))return@runCatching true
                        attachmentOwner?.let{if(!videos.allowed(it))return@runCatching false}
                        when(job.category){
                            "videos"->if(job.editionLocation==null)videos.publicationAllowed(job,account.browserScope)
                                else if(edition?.current()!=true)false
                                else edition?.videoSelectionOrigin?.let{origin->
                                    com.asterion.videoflow.VideoPublication.allowedExact(
                                        videos,job,account.browserScope,origin,retained!=null)
                                }?:true
                            "images"->job.editionLocation==null||edition?.current()==true
                            "comics"->if(job.editionLocation==null)ChapterPublication.allowed(chapters,job) else edition?.current()==true
                            "books"->runCatching{NovelPublication.allowed(novels,job)}.getOrDefault(false)
                            "x"->XPhotoQueue(context).use{it.publicationAllowed(job.uri,account.scope)}
                            "kuroha"->AppDb(context).use{it.publicationAllowed(job.uri,account.scope,job.name)}
                            else->true
                        }
                    }.getOrDefault(false)
                    fun stopped()=cancelled()||!NduSettings.stillAuthorized(context,account)||!queue.isRunnable(job,oneOff)||
                        edition?.current()==false||!sourceAllowed()
                    try{
                        if(!queue.isRunnable(job,oneOff))continue
                        retained=queue.retainedPublication(job)
                        val retainedCopy=retained
                        edition=com.asterion.nexus.NexusCloudPublication.editionLease(context,job,account,retainedCopy)
                        if(edition?.current(true)==false){
                            if(job.category=="comics"&&job.editionLocation!=null)queue.deferSource(job)
                            continue
                        }
                        if(oneOff>0L)check(job.category=="phone-upload")
                        if(job.category=="phone-upload"){
                            check(job.destinationFolderId!=null&&job.destination!=null)
                            if(stopped())continue
                            check(com.openlocal.office.core.FgTeraboxClient.forScope(context,account.browserScope)
                                .sameAuthorizedSession(account.browserScope,account.token)){"Renew TeraBox access for this destination"}
                        }
                        if(!sourceAllowed()){
                            queue.deferSource(job)
                            continue
                        }
                        // Retained originals require only a scoped readback.
                        // A temporarily unavailable write bootstrap must not
                        // prevent verifying an already transferred original.
                        val client=if(retainedCopy!=null)null else clients[account.scope]?:NduTeraboxClient.forAccount(context,account).also{
                            com.openlocal.office.core.FgTeraboxClient.forScope(context,account.browserScope)
                                .requireScope(account.browserScope)
                            it.connect()
                            com.openlocal.office.core.FgTeraboxClient.forScope(context,account.browserScope)
                                .retainAccountIdentity(account.browserScope)
                            clients[account.scope]=it
                        }
                        if(stopped())continue
                        val path=retainedCopy?.destination?:com.asterion.nexus.NexusPublicationFolders.forJob(context,queue,job,account)
                        val uri=Uri.parse(job.uri)
                        val nexus=uri.authority==context.packageName+".library"
                        var lastPhase:NduCloudQueue.TransferPhase?=null
                        var lastBytes=-1L
                        var lastAt=0L
                        fun observe(phase:NduCloudQueue.TransferPhase,bytes:Long,total:Long){
                            if(!nexus||bytes<0||bytes>total||total<=0)return
                            val now=SystemClock.elapsedRealtime()
                            if(phase==lastPhase&&(bytes==lastBytes||bytes>lastBytes&&bytes!=total&&now-lastAt<2000L))return
                            lastPhase=phase;lastAt=now;lastBytes=bytes
                            // History is best effort. A display write cannot
                            // cancel or authorize the real multipart journal.
                            try{queue.observeTransfer(job,oneOff,phase,bytes,total)}
                            catch(_:android.database.SQLException){}
                        }
                        fun legacyProgress(done:Long,total:Long){
                            observe(NduCloudQueue.TransferPhase.PARTS,done,total)
                            report(if(total>0&&done==total)"Checking TeraBox copy / "+job.name
                                else "TeraBox "+(if(total>0)done*100/total else 0)+"% / "+job.name)
                        }
                        val progress:(Long,Long)->Unit=if(nexus&&job.category=="phone-upload"){
                            val app=context.applicationContext
                            val wireRow by lazy{
                                try{queue.uploadWireRow(job,oneOff)}catch(_:android.database.SQLException){null}
                            }
                            object:NduUploadFeedback{
                                override val cancellationOwner get()=
                                    NduPhoneBodyCancellation.Owner(job.accountScope,job.uri,job.obligationKey,job.authority)
                                override fun invoke(done:Long,total:Long)=Unit
                                override fun acknowledged(bytes:Long,extent:Long){
                                    observe(NduCloudQueue.TransferPhase.ACCEPTED,bytes,extent)
                                    report(if(bytes==extent)"Checking TeraBox copy / "+job.name
                                        else "TeraBox "+(bytes*100/extent)+"% accepted / "+job.name)
                                }
                                override fun startWriting(accepted:Long,partBytes:Long,extent:Long):NduUploadWireMeter.Attempt?{
                                    val row=wireRow?:return null
                                    return NduUploadWireMeter.live.begin(row,accepted,partBytes,extent){
                                        NduSettings.policyEpoch(app)==row.epoch&&NduSettings.allowsPass(app,oneOff,power)
                                    }
                                }
                            }
                        }else ::legacyProgress
                        var accepted=false
                        fun bind():Long?{
                            if(stopped())throw java.io.InterruptedIOException("Publication stopped")
                            val cloud=com.openlocal.office.core.FgTeraboxClient.forScope(context,account.browserScope)
                            val id=cloud.directoryIdentity(account.browserScope,path)
                            check(id>0){"Select an existing non-root publication folder"}
                            job=queue.bindResolvedDestination(job,path,id)
                            return id
                        }
                        fun record(proof:NduRemoteReceipt){
                            // Called under the same folder lease as transfer;
                            // late user pause/cancel may retain evidence but
                            // cannot silently change the queue to completed.
                            // Retain a late verified receipt even if the source,
                            // account or worker authorization was withdrawn.
                            // Do not acknowledge completion in that case.
                            val allowed=!stopped()&&edition?.current(true)!=false
                            accepted=if(retainedCopy!=null)queue.reverified(job,retainedCopy,proof,allowed) else queue.completed(job,proof,allowed)
                            if(accepted){
                                if(context.packageName.startsWith("com.asterion.nexus")){
                                    val observation=NduCloudQueue.CatalogueReplay(account.scope,job.category,job.uri,job.obligationKey,proof)
                                    if(observePublication(context,account.browserScope,proof))queue.catalogueObserved(observation)
                                    else queue.catalogueRetry(observation,System.currentTimeMillis()+120_000L)
                                }else observePublication(context,account.browserScope,proof)
                                if(!nexus)RounderOutbox(context).use{it.ack(uri,proof)}
                            }
                        }
                        if(retainedCopy!=null)com.asterion.nexus.NexusCloudPublication.reverifyRetained(
                            context,uri,account,retainedCopy,::stopped,::record,oneOff,::observe,edition)
                        else if(nexus)com.asterion.nexus.NexusCloudPublication.publishScopedRecorded(
                            context,checkNotNull(client),uri,job.name,path,account,::stopped,progress,job.destinationFolderId,::bind,::record,
                            oneOff,job.category=="phone-upload",::observe,edition)
                        else com.asterion.nexus.NexusCloudPublication.publishDonorRecorded(
                            context,checkNotNull(client),uri,job.name,path,account,::stopped,progress,::bind,::record)
                        if(!accepted)continue
                        if(nexus&&job.category=="x")runCatching{XPhotoQueue(context).use{it.markPublished(job.uri,account.scope)}}
                        if(nexus&&job.category=="videos")
                            runCatching{videos.markPublished(job.uri,account.scope)}
                        if(nexus&&job.category=="comics"&&job.editionLocation==null)runCatching{
                            ChapterPublication.repair(context,chapters,job.uri,account.scope)
                        }
                        if(nexus&&job.category=="books")runCatching{
                            NovelPublication.repair(context,novels,job.uri,account.scope)
                        }
                        uploaded++
                    }catch(t:Exception){
                        if(stopped()||t is InterruptedException){
                            if(!sourceAllowed())queue.deferSource(job)
                            continue
                        }
                        if(t is NduRemoteProof.ReviewedNameOccupied){
                            if(queue.holdPhoneName(job,oneOff))
                                error=NexusPublicationIssue.explain(NduCloudQueue.PHONE_NAME_HOLD)
                            continue
                        }
                        val failure=if(t is FgTeraboxClient.MetadataFailure&&t.sessionExpired)try{
                            // A rejected path or file does not expire the
                            // account. Consult its exact live browse root.
                            FgTeraboxClient.forScope(context,account.browserScope)
                                .distinguishLocationFailure(account.browserScope,t)
                        }catch(probe:Exception){probe}else t
                        if(stopped()||failure is InterruptedException||
                            (failure is java.io.InterruptedIOException&&failure !is java.net.SocketTimeoutException))continue
                        val reason=if(NduSettings.expired(context))"Renew TeraBox access for this destination"
                            else if(failure is NduTeraboxClient.SessionRejected||NexusPublicationIssue.needsReconnect(failure.message))
                                "Temporary upload access failure"
                            else failure.message?:failure.javaClass.simpleName
                        val throttle=(failure as? com.openlocal.office.core.FgProviderRateGate.RateLimitedException)?.retryAtMs
                        val reconnect=NduSettings.expired(context)&&NduSettings.stillAuthorized(context,account)
                        if(reconnect&&throttle==null){
                            if(!queue.failedScopedLogin(job,account,reason,oneOff))continue
                        }else queue.failed(job,reason,throttle?:0L)
                        error=NexusPublicationIssue.explain(reason)
                        if(throttle!=null||!clients.containsKey(account.scope)||reconnect)
                            failedAccounts[account.scope]=throttle?:System.currentTimeMillis()+120_000L
                    }finally{
                        if(edition?.denied==true)queue.holdEdition(job)
                    }
                }
                if(!advanced)break
            }
            val registry=com.asterion.nexus.NexusRegistry(context)
            var nextDueAt:Long?=null
            fun reconsiderAt(time:Long){nextDueAt=minOf(time,nextDueAt?:time)}
            for(account in accounts){
                if(cancelled()||expired()){continuation=true;break}
                fun stopped()=cancelled()||!NduSettings.uploadBindingCurrent(context,account)
                if(stopped())continue
                val sweepOwner=if(oneOff==0L)account.browserScope else "phone:"+account.browserScope
                var sweep=queue.sweep(NduCloudQueue.RecoveryKind.STAGING,sweepOwner){
                    registry.stagingCeiling(account.browserScope)
                }?:continue
                val page=registry.stagedLocations(account.browserScope,sweep.visited,sweep.ceiling,33)
                var interrupted=false
                val inspected=hashSetOf<String>()
                for(location in page.take(32)){
                    if(stopped()||expired()){interrupted=true;break}
                    // Reserve only an inspection position, not a cleanup
                    // decision. A large or interrupted readback cannot starve
                    // later originals; this one is reconsidered on the next pass.
                    sweep=queue.advance(sweep,location.fsId)
                    if(registry.cleanupRetryAt(location.sha256)>System.currentTimeMillis())continue
                    val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,location.sha256).toString()
                    val reading=registry.readingStageLocation(location.sha256)
                    val approval=if(reading>0L)com.asterion.nexus.NexusRegistry.StagingAuthorization.withReadingEdition(
                        location,account.scope,reading){knownCloud->
                        !stopped()&&location.account==account.browserScope&&
                            NduSettings.browserForReceipt(context,account.scope)==location.account&&
                            knownCloud.matches(location.account,location.fsId,location.path,location.length,location.md5)&&
                            queue.exactReadingStagingReceipt(uri,account.scope,location,reading,oneOff)&&!stopped()
                    }else com.asterion.nexus.NexusRegistry.StagingAuthorization.withExact(
                        location,account.scope){phoneOwned,legacy,shared,knownCloud->
                        var selectedShared:Long?=null
                        !stopped()&&location.account==account.browserScope&&
                            NduSettings.browserForReceipt(context,account.scope)==location.account&&
                            !queue.hasPendingPublication(uri)&&
                            legacy.all{scope->
                                val receipt=queue.receiptForScoped(uri,scope)
                                receipt!=null&&receipt.fullReadbackVerified&&receipt.size==location.length&&
                                    receipt.readbackSha256==location.sha256
                            }&&shared.all{required->
                                val browser=NduSettings.browserForReceipt(context,required.scope())?:return@all false
                                if(required.browser()!=null&&required.browser()!=browser)return@all false
                                val row=queue.savedOriginalPublication(uri,required.scope(),required.category(),required.name(),
                                    required.destination(),required.folder(),required.location())?:return@all false
                                val id=row.fsId?:return@all false
                                val path=row.path?:return@all false
                                val md5=row.md5?.lowercase(java.util.Locale.ROOT)?:return@all false
                                val valid=row.state=="VERIFIED"&&row.receiptValid&&row.sha256==location.sha256&&
                                    row.size==location.length&&row.destination==required.destination()&&
                                    knownCloud.matches(browser,id,path,row.size,md5)&&
                                    NduSettings.browserForReceipt(context,required.scope())==browser
                                if(valid&&required.scope()==account.scope&&browser==location.account&&
                                    id==location.fsId&&path==location.path&&md5==location.md5)
                                    selectedShared=required.location()
                                valid
                            }&&queue.exactStagingReceipt(uri,account.scope,location,phoneOwned,oneOff,selectedShared)&&!stopped()
                    }
                    if(location.sha256 in inspected||!registry.canReleaseStaging(location,approval))continue
                    inspected+=location.sha256
                    try{
                        if(oneOff==0L)videos.markPublished(uri,account.scope)
                        com.asterion.nexus.NexusCloudRetention.releaseStaging(context,location,::stopped,approval)
                    }catch(failure:Exception){
                        if(stopped()||failure is InterruptedException||Thread.currentThread().isInterrupted){
                            interrupted=true;break
                        }
                        val notice="TeraBox verified; temporary cleanup pending"
                        error=notice
                        registry.cleanupFailed(location,NexusPublicationIssue.storable(failure.message.orEmpty()))
                        reconsiderAt(registry.cleanupRetryAt(location.sha256))
                        report(notice)
                    }
                }
                if(interrupted||page.size>32)continuation=true else queue.finish(sweep)
            }
            val pending=accounts.sumOf{account->
                val waiting=queue.waitingScoped(account.scope,nexusOnly,oneOff)
                waiting.dueAt?.let{at->reconsiderAt(maxOf(at,failedAccounts[account.scope]?:0L))}
                val catalogue=queue.catalogueDue(account.scope)
                catalogue?.let(::reconsiderAt)
                waiting.count+(if(catalogue==null)0 else 1)+(if(oneOff==0L)registry.cleanupOutstanding(account.browserScope) else 0)
            }
            return Result(uploaded,attempted,pending,error,continuation,nextDueAt)
        }
        }
        }
        }
    }

}
