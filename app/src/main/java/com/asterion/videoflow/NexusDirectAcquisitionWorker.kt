package com.asterion.videoflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRecovery
import com.asterion.nexus.NexusDownloadRequirement
import com.asterion.nexus.NexusLibraryProvider
import com.azrael.pixivdumpsync.AppPower
import com.asterion.nexus.NexusRegistry
import com.azrael.pixivdumpsync.DownloadStateSignals
import com.azrael.pixivdumpsync.DirectRetryVault
import com.azrael.pixivdumpsync.CrossSourceDedup
import com.azrael.pixivdumpsync.CreatorTransferGrant
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.galleryflow.CreatorAttachment
import com.azrael.galleryflow.SelectedPageTransfer
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit

/** An accepted direct request is an Android-persisted job, not an Activity executor task. */
class NexusDirectAcquisitionWorker(context:Context, params:WorkerParameters):Worker(context,params) {
    private val transport=DirectTransportStop{close->
        kotlin.concurrent.thread(name="nexus-direct-stop",isDaemon=true,block=close)
    }
    override fun onStopped(){
        transport.stop()
        super.onStopped()
    }
    internal class Unconfirmed(val job:UUID):IllegalStateException("Download admission could not be confirmed.")

    override fun doWork():Result {
        val app=applicationContext
        // Revision 11 migration owns any replay of this retained exact
        // locator. A stale Android wake cannot start the donor transfer.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredDirectWorker())return Result.retry()

        fun edge(){
            runCatching{DirectTransferIndex(app).use{it.changed(id)}}
            DownloadStateSignals.changed(app)
        }
        edge()
        return try{receive()}finally{edge()}
    }
    private fun receive():Result{
        val app=applicationContext
        val sealed=inputData.getString("sealedAddress") ?: return Result.failure(workDataOf("problem" to "Direct request is missing."))
        val root=try{inputData.getString("originalJob")?.let(UUID::fromString)?:id}
        catch(e:IllegalArgumentException){return Result.failure(workDataOf("problem" to "Direct request identity is invalid."))}
        val sharedTags=tags.filter{it.startsWith(SHARED)}
        val sharedKey=sharedTags.singleOrNull()?.removePrefix(SHARED)
        if(sharedTags.isNotEmpty()){
            if(sharedKey==null||!sharedKey.matches(Regex("[0-9a-f]{64}")))return Result.failure()
            try{observeSharedStart(app,root,sharedKey,sealed)}catch(interrupted:InterruptedException){
                Thread.currentThread().interrupt();return Result.retry()
            }catch(_:Exception){return Result.retry()}
        }
        if(DirectTransferControl.hidden(app,root)||DirectTransferControl.stopped(app,id))
            return Result.failure(workDataOf("problem" to "Request stopped by owner."))
        val power=AppPower.ticket(app)
        fun powerOff()=!AppPower.current(app,power)
        fun cancelled()=isStopped||powerOff()||DirectTransferControl.stopped(app,id)||DirectTransferControl.hidden(app,root)
        if(powerOff())return Result.retry()
        val revealed=try{DirectRetryVault.reveal(sealed)}catch(e:Exception){
            if(e is InterruptedException)Thread.currentThread().interrupt()
            if(cancelled()||Thread.currentThread().isInterrupted)return Result.retry()
            val exact=runCatching{DirectTransferControl.read(app,id,root)==sealed}.getOrDefault(false)
            if(keepUnreadableSelection(e,exact)){
                // Keep only the already sealed exact locator. An explicit
                // Retry still has to read and authenticate the same request.
                return Result.failure(workDataOf(
                    "problem" to "Android could not open this saved request. Unlock this device, then retry the same download.",
                    "retrySealedAddress" to sealed))
            }
            return Result.failure(workDataOf("problem" to "The saved download request cannot be opened. Check the original selection."))
        }
        val submitted=try{DirectSubmission.decode(root,revealed)}catch(_:Exception){
            return Result.failure(workDataOf("problem" to "The saved selection no longer matches this download."))
        }
        if(submitted.shared?.key()!=sharedKey)return Result.failure(workDataOf("problem" to "Shared video choice no longer matches."))
        val address=submitted.address
        val selected=try{SelectedPageTransfer.parse(address)}catch(_:Exception){
            return Result.failure(workDataOf("problem" to "Selected item is no longer supported. Check its provider."))
        }
        if(selected==null)NexusDirectAcquisition.admissionProblem(address)?.let{
            return Result.failure(workDataOf("problem" to it))
        }
        if(powerOff())return Result.retry()
        var observed:DirectTransferIndex.Seen?=null
        var lastSaved:DirectTransferIndex.Seen?=null
        var nextSave=0L
        fun saveObservation(){
            val current=observed?:return
            if(current==lastSaved)return
            // Observation is optional, not part of intake, resume or custody.
            runCatching{
                DirectTransferIndex(app).use{it.lastObservation(id,root,current)}
                lastSaved=current
            }
        }
        fun progress(received:Long,expected:Long?,receiving:Boolean,unit:String?=null){
            val now=android.os.SystemClock.elapsedRealtime()
            // A negative counter ends measurement. Keep the last reading
            // of this original, but never carry it to another album page.
            if(received>=0L||unit!=observed?.unit){
                observed=DirectTransferIndex.Seen(received,expected?:-1L,unit)
                if(now>=nextSave&&(received>0L||unit!=null)){
                    nextSave=now+5_000L
                    saveObservation()
                }
            }
            setProgressAsync(transferProgress(received,expected,receiving,unit))
            DownloadStateSignals.changed(app)
        }
        // Scope automatic recovery to the actual exact acquisition, not
        // foreground admission, later publication or receipt failures.
        fun <T> receiveExact(acquire:()->T):T=try{acquire()}
        catch(problem:Exception){
            if(!cancelled() && !Thread.currentThread().isInterrupted &&
                NexusDownloadRecovery.requirement(problem)==null &&
                DirectTransferInterruption.canResume(problem,runAttemptCount))
                throw DirectTransferInterruption.Resume(problem)
            throw problem
        }
        return try{
            selected?.creator?.let{entry->
                val accepted=CrossSourceDedup(app).use{it.acceptWorker(selected.address,root)}
                if(!accepted)return Result.failure(workDataOf("problem" to "Attachment request changed. Check the selected post."))
                when(VideoDb(app).use{CreatorTransferGrant.state(it,entry.grant,entry.creator)}){
                    CreatorTransferGrant.State.ACTIVE->DirectTransferControl.markSourceWait(app,id,false)
                    CreatorTransferGrant.State.PAUSED->throw SelectedPageTransfer.SourcePaused()
                    CreatorTransferGrant.State.RETIRED->throw SelectedPageTransfer.SourceRetired()
                }
            }
            try{
                val manager=checkNotNull(app.getSystemService(NotificationManager::class.java))
                manager.createNotificationChannel(NotificationChannel(CHANNEL,"Direct downloads",NotificationManager.IMPORTANCE_LOW))
                val notification=Notification.Builder(app,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle(if(selected==null)"Nexus · Direct download" else "Nexus · Selected item").setContentText(title(address))
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setContentIntent(com.asterion.nexus.NexusDownloadNotice.open(app,id))
                    .setOngoing(true).build()
                setForegroundAsync(ForegroundInfo(0x40000000 or (id.hashCode() and 0x3fffffff),
                    notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get(15,TimeUnit.SECONDS)
            }catch(cancelled:java.util.concurrent.CancellationException){throw cancelled}
            catch(interrupted:InterruptedException){throw interrupted}
            catch(failure:Exception){
                // This gate occurs before any provider retrieval or byte
                // validation. Do not report it as a damaged original.
                throw NexusDownloadBlocked(NexusDownloadRequirement.ANDROID,failure)
            }
            if(selected!=null){
                var last=0L
                var previous=-1L
                val indexedJob=id.takeIf{TAG in tags}
                val saved=receiveExact {
                    SelectedPageTransfer.acquire(app,selected,root,indexedJob,::cancelled,transport::watch){received,expected,unit->
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(received<0L||previous<0L||received<previous||received==expected||now-last>=1000L){
                            progress(received,expected,received>0&&received!=expected,unit)
                            last=now;previous=received
                        }
                    }
                }
                if(selected.creator!=null)check(CrossSourceDedup(app).use{it.completeWorker(selected.address,root)})
                val detail=if(saved.count>1&&indexedJob!=null)
                    "${saved.count} verified · Open each saved original. TeraBox saving is separate."
                    else "${saved.count} verified · check TeraBox publication separately"
                return Result.success(workDataOf("uri" to saved.first.contentUri,"mime" to saved.first.mimeType,
                    "bytes" to saved.bytes,"publication" to detail))
            }
            val registry=NexusRegistry(app)
            val shared=submitted.shared
            val exactFolder=shared?.let{
                val owner=checkNotNull(registry.sharedPublicVideo(root.toString()))
                check(TAG in tags&&tags.singleOrNull{tag->tag.startsWith(ROOT)}==ROOT+root&&
                    DirectTransferControl.read(app,id,root)==sealed){"Shared video worker identity changed"}
                SharedDirectVideo.route(app,root,it,sealed,owner)
            }
            val origin=origin(root,address)
            var lastAt=0L
            var previous=-1L
            var total:Long?=null
            val existing=if(shared!=null)
                registry.findSourceIdentity("downloader/videos",shared.upload,origin)
            else if(submitted.destination!=null)
                registry.findSourceIdentity("downloader-direct",submitted.destination,origin)
            else registry.findSourceIdentity("device-direct","device",origin)
                ?:registry.findSourceIdentity("downloader-direct","owner",origin)
            val item=if(existing!=null){
                // A restart after the registry commit must not fetch changed bytes for this ID.
                val local=registry.verifyOriginal(existing)
                if(!local){
                    val pin=checkNotNull(exactFolder){"Retained original no longer verifies"}
                    val proof=com.asterion.nexus.NexusSavedOriginal.registered(app,registry,existing,existing.sha256,
                        existing.length,com.asterion.nexus.NexusSavedOriginal.Reservation(pin.accountScope,pin.category,
                            pin.destination,pin.folderObject,existing.locationId),preferLocal=false)
                    check(proof.openable){"Retained original no longer verifies"}
                }
                NexusDirectAcquisition.releaseVerified(app,origin,address,existing)
                if(cancelled())throw java.util.concurrent.CancellationException("Direct publication cancelled")
                registry.job(origin,"INDEXED",existing.length,null)
                existing
            } else receiveExact {
                NexusDirectAcquisition.acquireRegistered(app,address,null,origin,::cancelled,{},false,
                    onBytesComplete={
                        progress(previous,total,false)
                    },measured={received,expected->
                        val now=android.os.SystemClock.elapsedRealtime()
                        // Refresh also for unknown-length bodies, retries that
                        // restart from zero, and exact final receipt readback.
                        if(previous<0 || received<previous || expected!=total ||
                            (expected==received && received!=previous) || now-lastAt>=1000L){
                            lastAt=now
                            previous=received
                            total=expected
                            progress(received,expected,received>0&&received!=expected)
                        }
                    },destination=submitted.destination,watch=transport::watch,exactFolder=exactFolder,
                    exactBinding=shared?.let{plan->{folder->SharedDirectVideo.bind(app,plan,folder)}})
            }
            if(cancelled())throw java.util.concurrent.CancellationException("Direct publication cancelled")
            com.asterion.nexus.NexusLibraryOwnership.record(app,address,item)
            // Publication is separate from durable verified acquisition. A failure there
            // must not lose the saved original or force the source to be downloaded again.
            val location=NexusLibraryProvider.uriForItem(app,item).toString()
            val publication=runCatching {
                if(submitted.destination!=null)NexusCloudPublication.enqueueIfConnected(app,item)
                NexusCloudPublication.status(app,item)
            }.getOrDefault("Original verified; storage publication status unavailable.")
            Result.success(workDataOf("uri" to location,"mime" to item.mime,"bytes" to item.length,"publication" to publication.take(200)))
        }catch(_:SelectedPageTransfer.SourcePaused){
            // Retain the same work ID, range journal and original account.
            DirectTransferControl.markSourceWait(app,id,true)
            Result.retry()
        }catch(_:SelectedPageTransfer.SourceRetired){
            CrossSourceDedup(app).use{it.dismissWorker(root)}
            Result.failure(workDataOf("problem" to "Creator request ended. Choose the original again in View posts."))
        }catch(e:java.util.concurrent.CancellationException){
            // WorkManager owns the cancelled state. Do not misreport a
            // stopped request as a provider or integrity failure.
            if(isStopped||powerOff())Result.retry()
            else Result.failure(workDataOf("problem" to "Transfer interrupted; retry the selected original.","retrySealedAddress" to sealed))
        }catch(e:InterruptedException){
            Thread.currentThread().interrupt()
            Result.retry()
        }catch(_:DirectTransferInterruption.Resume){
            // WorkManager retains this UUID, sealed request, byte journals
            // and selected members while applying its normal network backoff.
            Result.retry()
        }catch(e:Exception){
            // Reuse the app's keystore-sealed locator for explicit retry only.
            // Exceptions/provider URLs are not echoed into UI or logs.
            if(isStopped||powerOff())return Result.retry()
            val routeBlocked=NexusDownloadRecovery.requirement(e)?.needsNetwork==true
            Result.failure(workDataOf("problem" to safeFailure(e),"routeBlocked" to routeBlocked,
                "retrySealedAddress" to sealed))
        }finally{
            saveObservation()
        }
    }

    /** The scheduler reached this exact immutable root. Persist positive
     * evidence before power/state exits, foreground or publisher requests.
     * The lock ends here, before any transfer or WorkManager await. */
    private fun observeSharedStart(app:Context,root:UUID,key:String,sealed:String){
        com.asterion.nexus.NexusPublicationLock.withFolderLock(app.noBackupFilesDir,"shared-direct-admission","/$key",{isStopped}){
            val registry=NexusRegistry(app)
            val owner=checkNotNull(registry.sharedPublicVideo(root.toString()))
            val stamp=tags.singleOrNull{it.startsWith(TIME)}?.removePrefix(TIME)?.toLongOrNull()
            check(stamp!=null&&stamp>0L&&owner.key()==key&&owner.seal()==sealed&&TAG in tags&&
                tags.singleOrNull{it.startsWith(ROOT)}==ROOT+root&&
                tags.singleOrNull{it.startsWith(INPUT)}==inputTag(id,root,stamp,sealed)&&
                (id!=root||stamp==owner.stamp()))
            if(owner.phase()==1&&id==root)check(registry.advanceSharedPublicVideo(key,owner.job(),1))
            else check(owner.phase()==2)
        }
    }

    companion object {
        internal const val LEGACY_TAG="nexus-direct-original"
        internal const val TAG="nexus-direct-indexed-original"
        internal fun belongs(info:WorkInfo)=TAG in info.tags||LEGACY_TAG in info.tags
        private const val CHANNEL="nexus-direct-original-progress"
        private const val NAME="nexus-direct-name:"
        private const val TIME="nexus-direct-at:"
        private const val ROOT="nexus-direct-root:"
        private const val INPUT="nexus-direct-bound:"
        private const val SHARED="nexus-direct-shared:"
        internal fun transferProgress(received:Long,expected:Long?,receiving:Boolean,unit:String?=null):Data =
            Data.Builder().putBoolean("receiving",receiving).apply {
                unit?.let{putString("selectionUnit",it)}
                if(received>=0L)putLong("receivedBytes",received)
                if(expected!=null && expected>0L && received in 0L..expected){
                    putLong("expectedBytes",expected)
                    // Exact byte counters may be complete before intake verifies.
                    putInt("percent",(100.0*received/expected).toInt().coerceIn(0,99))
                }
            }.build()
        internal fun safeFailure(e:Exception):String {
            // Fixed messages only; never interpolate publisher URLs or response text.
            NexusDownloadRecovery.requirement(e)?.let{return it.guidance}
            val message=e.message.orEmpty()
            val causes=generateSequence<Throwable>(e){it.cause}.take(8).toList()
            val http=causes.filterIsInstance<com.azrael.galleryflow.HttpStatusException>().firstOrNull()?.code
                ?:causes.firstNotNullOfOrNull{error->
                    error.message?.takeIf{it.startsWith("Native media HTTP ")}?.removePrefix("Native media HTTP ")
                        ?.substringBefore(';')?.toIntOrNull()
                }
            return when {
                e is SelectedPageTransfer.FragmentUnavailable->"This page didn’t identify the selected fragment. Choose an exact item link."
                e is SelectedPageTransfer.SelectionChanged->"The page no longer matches the saved selection. Check the original address."
                e is SelectedPageTransfer.FrozenSelectionUnavailable->
                    "The saved selection could not be opened. Retry it; Nexus will not choose a different original."
                e is com.azrael.galleryflow.AdaptiveInspectionLimit||message.contains("inspection budget",true)||
                    message.contains("inspection size limit",true)->"This selection exceeds the inspection budget. Choose a narrower item."
                message.contains("redirected away from the selected item",true)->"The publisher opened another item. Check the original link."
                http==401||http==403||e is com.azrael.galleryflow.InteractiveProviderRequiredException->
                    "Check this provider’s authorized account access, then retry."
                http==429->"The provider is rate limiting downloads. Retry later."
                http==404||http==410->"The selected original is unavailable. Check its URL."
                http!=null&&http in 500..599->"The provider is unavailable. Retry later."
                causes.any{it is java.net.SocketTimeoutException||it is java.net.ConnectException||
                    it is java.net.UnknownHostException||it is java.net.NoRouteToHostException}->
                    "The provider could not be reached. Check the connection and retry."
                causes.any{error->
                    val reason=error.message.orEmpty()
                    reason.contains("ENOSPC")||reason.contains("No space left on device",true)||
                        reason.startsWith("Free storage before")||reason.startsWith("Not enough private storage")||
                        reason.startsWith("Insufficient ")&&(reason.contains("storage")||reason.contains("working space"))
                }->"Free space on this device, then retry the selected original."
                message.contains("No verified originals",true)->"No complete original verified. Check the selected item and module."
                message.contains("verification in its own browser",true)->"Verify your account in this provider’s own module."
                message.startsWith("No verified playable") || message.startsWith("Media URL returned")->
                    "The source did not return a verifiable video. Check the original link."
                message.contains("range",true) || message.contains("revision",true)->
                    "The provider changed the file or returned an incompatible range. Retry this download."
                e is java.io.IOException->"Transfer or storage interrupted. Retry to recheck the saved bytes."
                else->"The original could not be verified and saved."
            }
        }
        internal fun logicalId(info:WorkInfo):UUID =
            info.tags.singleOrNull{it.startsWith(ROOT)}?.removePrefix(ROOT)?.let{
                runCatching{UUID.fromString(it)}.getOrNull()
            }?:info.id
        private fun uniqueName(root:UUID)="nexus-direct-original:"+root
        /** Never turn damaged or unowned data into a retryable selection.
         * A temporarily unavailable local key does not itself revoke one. */
        internal fun keepUnreadableSelection(problem:Exception,exact:Boolean):Boolean=
            exact&&generateSequence<Throwable>(problem){it.cause}.take(8).none{
                it is IllegalArgumentException||it is javax.crypto.BadPaddingException||
                    it is javax.crypto.IllegalBlockSizeException||
                    it is android.security.keystore.KeyPermanentlyInvalidatedException
            }
        internal fun retryable(state:WorkInfo.State,recorded:String?,expected:String)=
            state==WorkInfo.State.FAILED&&!recorded.isNullOrEmpty()&&recorded==expected
        internal fun origin(id:UUID,address:String)="nexus-direct-job:"+id+"\n"+address
        internal fun title(address:String):String=SelectedPageTransfer.parse(address)?.label()?:URI(address).path.substringAfterLast('/')
            .filterNot { it.isISOControl() }.trim().take(100).ifBlank{"Direct original"}
        internal fun title(info:WorkInfo):String=info.tags.singleOrNull{it.startsWith(NAME)}
            ?.removePrefix(NAME)?.ifBlank{"Direct original"} ?: "Direct original"
        internal fun order(info:WorkInfo):Long=info.tags.singleOrNull{it.startsWith(TIME)}
            ?.removePrefix(TIME)?.toLongOrNull() ?: 0L
        internal fun state(state:WorkInfo.State,routeBlocked:Boolean=false)=when(state){
            WorkInfo.State.SUCCEEDED->"DONE"
            WorkInfo.State.FAILED->if(routeBlocked)"HELD" else "FAILED"
            WorkInfo.State.CANCELLED->"HELD"
            WorkInfo.State.RUNNING->"ACTIVE"
            else->"QUEUED"
        }
        /** Invoke off the main thread; report the ID only once WorkManager confirms insertion. */
        internal fun submit(context:Context,address:String,job:UUID=UUID.randomUUID()):UUID{
            NexusDownloadRecovery.power(context)
            NexusDirectAcquisition.admissionProblem(address)?.let{throw IllegalArgumentException(it)}
            // Fail before allocating a sealed job if this new transfer
            // cannot use the saved egress. This performs no DNS or HTTP.
            NetworkRoute.acquisitionRoute(context,address)
            val shared=SharedDirectVideo.prepare(context,address,title(address),null,null,fromSearch=false)
            if(shared!=null)submitSharedPublic(context,shared,job,fromSearch=false)?.let{return it}
            val destination=checkNotNull(NexusCloudPublication.directDestination(context)){
                "Connect TeraBox before downloading an original."
            }
            val sealed=DirectRetryVault.protect(DirectSubmission(job,address,destination).encode())
            return enqueue(context,address,sealed,job,job,true)
        }
        /** Selected Search result reaches this only after the actual
         * provider route and explicit origin/file choice have been checked. */
        internal fun submitSharedPublicResult(context:Context,address:String,label:String,
                                              referer:String?,filename:String?):UUID?{
            if(!SharedDirectVideoPlan.compatible(address,referer,filename,anonymous=true,video=true))return null
            val shared=SharedDirectVideo.prepare(context,address,label,referer,filename,fromSearch=true)?:return null
            return submitSharedPublic(context,shared,UUID.randomUUID(),fromSearch=true)
        }

        internal fun matchesSharedInfo(info:WorkInfo,owner:NexusRegistry.SharedPublicVideo,stamp:Long):Boolean{
            val root=UUID.fromString(owner.job())
            return owner.phase()>0&&TAG in info.tags&&order(info)==stamp&&
                info.tags.singleOrNull{it.startsWith(ROOT)}==ROOT+root&&
                info.tags.singleOrNull{it.startsWith(SHARED)}==SHARED+owner.key()&&
                info.tags.singleOrNull{it.startsWith(INPUT)}==inputTag(info.id,root,stamp,owner.seal())
        }

        private fun submitSharedPublic(context:Context,plan:SharedDirectVideoPlan,proposed:UUID,fromSearch:Boolean):UUID?{
            val power=NexusDownloadRecovery.power(context)
            val registry=NexusRegistry(context)
            val sealed=DirectRetryVault.protect(DirectSubmission(proposed,plan.url,plan.upload,plan).encode())
            val key=plan.key()
            val work=WorkManager.getInstance(context)
            var operation:androidx.work.Operation?=null
            var confirmed:UUID?=null
            val owner=com.asterion.nexus.NexusPublicationLock.withFolderLock(
                context.noBackupFilesDir,"shared-direct-admission","/$key",{!AppPower.current(context,power)}){
                var current=registry.sharedPublicVideoForPlan(key)
                if(current!=null&&DirectTransferControl.hidden(context,UUID.fromString(current.job()))){
                    registry.forgetSharedPublicVideo(current.job())
                    current=null
                }
                // Both entries first look for the exact shared plan. Only
                // if absent do they leave old VideoFlow jobs on their path.
                if(current==null&&VideoDb(context).use{it.stateForUrl(plan.url)}!=null)return@withFolderLock null
                val retained=current?:registry.reserveSharedPublicVideo(key,proposed.toString(),origin(proposed,plan.url),
                    sealed,System.currentTimeMillis(),plan.upload,plan.path,plan.folder)
                val root=UUID.fromString(retained.job())
                val exact=DirectSubmission.decode(root,DirectRetryVault.reveal(retained.seal()))
                check(exact.shared==plan&&retained.key()==key&&!DirectTransferControl.hidden(context,root)){
                    "The saved video ownership is unavailable"}
                SharedDirectVideo.route(context,root,plan,retained.seal(),retained,dispatched=false)
                try{
                    DirectTransferIndex(context).use{index->
                        index.currentShared(root)?.let{
                            check(retained.phase()>0)
                            registry.advanceSharedPublicVideo(key,retained.job(),1)
                            confirmed=it.id
                            return@use
                        }
                        // A failed/timed-out query, foreign WorkInfo, or
                        // prior worker/terminal evidence is never absence.
                        val observed=work.getWorkInfoById(root).get(5,TimeUnit.SECONDS)
                        if(observed!=null){
                            check(observed.id==root&&matchesSharedInfo(observed,retained,retained.stamp()))
                            index.confirm(root,observed)
                            confirmed=checkNotNull(index.currentShared(root)).id
                            return@use
                        }
                        check(retained.phase() in 0..1)
                        if(retained.phase()==0){
                            DirectTransferControl.keepRetry(context,root,root,retained.seal())
                            if(!index.pendingSharedFirst(root,retained.stamp()))
                                index.offer(root,root,retained.stamp(),title(plan.url),null,publication=true,sharedOwner=true)
                        }
                        check(index.pendingSharedFirst(root,retained.stamp())&&
                            DirectTransferControl.read(context,root,root)==retained.seal())
                        SharedDirectVideo.recheckNewAdmission(context,plan,fromSearch)
                        check(AppPower.current(context,power))
                        if(retained.phase()==0)check(registry.advanceSharedPublicVideo(key,retained.job(),0))
                        // WorkManager 2.10.0's unnamed WorkSpec insertion
                        // is IGNORE on the UUID key. Named KEEP can delete
                        // terminal work; never use it for this crash replay.
                        operation=work.enqueue(buildDirect(plan.url,retained.seal(),root,root,retained.stamp(),key))
                    }
                }catch(problem:Exception){
                    if(problem is InterruptedException)Thread.currentThread().interrupt()
                    throw Unconfirmed(root)
                }
                retained
            }?:return null
            confirmed?.let{return it}
            val root=UUID.fromString(owner.job())
            try{
                // No scheduler operation await while the worker's start
                // lock is held. A late commit still owns this same UUID.
                checkNotNull(operation).result.get(8,TimeUnit.SECONDS)
                val latest=checkNotNull(registry.sharedPublicVideo(owner.job()))
                val info=checkNotNull(work.getWorkInfoById(root).get(5,TimeUnit.SECONDS))
                check(info.id==root&&matchesSharedInfo(info,latest,latest.stamp()))
                DirectTransferIndex(context).use{
                    it.confirm(root,info)
                    return checkNotNull(it.currentShared(root)).id
                }
            }catch(problem:Exception){
                if(problem is InterruptedException)Thread.currentThread().interrupt()
                throw Unconfirmed(root)
            }finally{DownloadStateSignals.changed(context)}
        }

        internal fun submitSelected(context:Context,address:String,area:String,job:UUID):UUID{
            NexusDownloadRecovery.power(context)
            val selected=SelectedPageTransfer.request(context,address,area)
            NetworkRoute.acquisitionSystemNetwork(context,selected.address)
            val value=selected.encoded()
            return enqueue(context,value,DirectRetryVault.protect(DirectSubmission(job,value,null).encode()),job,job,true)
        }
        /** No manager-id surrogate: an attachment has one sealed request
         * and a real WorkManager root retained through every retry. */
        internal fun submitAttachment(context:Context,address:String,entry:CreatorAttachment,
                                      claims:CrossSourceDedup):UUID?{
            val scope=NexusCloudPublication.uploadScope(context)
                ?:throw com.asterion.nexus.GalleryDestinationDeferred("Reconnect the chosen TeraBox destination")
            val selected=SelectedPageTransfer.Request(address,entry.area,scope,entry)
            selected.validate()
            val root=UUID.randomUUID()
            val value=selected.encoded()
            val sealed=DirectRetryVault.protect(DirectSubmission(root,value,null).encode())
            require(sealed.length<=8192)
            if(!claims.offerWorker(address,root))return null
            try{
                check(enqueue(context,value,sealed,root,root,true)==root)
                check(claims.acceptWorker(address,root))
                return root
            }catch(e:Unconfirmed){
                // The scheduler may still commit after a timeout. Leave the
                // offer recoverable instead of risking a second submission.
                throw e
            }catch(e:Exception){
                if(claims.abandonOffer(address,root))DirectTransferControl.release(context,root)
                throw e
            }
        }

        /** Repair a process death between scheduler admission and the
         * acknowledgement. Never replace a pending/known WorkInfo. */
        internal fun recoverOffer(context:Context,claims:CrossSourceDedup,address:String){
            val offer=claims.claim(address)?:return
            if(offer.state!="offered")return
            val root=offer.worker?:return
            val job=WorkManager.getInstance(context).getWorkInfoById(root).get(5,TimeUnit.SECONDS)
            if(job!=null){
                check(belongs(job)&&logicalId(job)==root)
                claims.acceptWorker(address,root)
            }else if(System.currentTimeMillis()-offer.created>=2*60*60*1000L&&claims.abandonOffer(address,root))
                DirectTransferControl.release(context,root)
        }
        internal fun phase(context:Context,info:WorkInfo)=
            if(DirectTransferControl.held(context,info))"PAUSED"
            else if(!info.state.isFinished&&DirectTransferControl.waitingForSource(context,info.id))"HELD"
            else state(info.state,info.outputData.getBoolean("routeBlocked",false))

        private fun current(context:Context,job:UUID):WorkInfo{
            val work=WorkManager.getInstance(context)
            val info=work.getWorkInfoById(job).get(5,TimeUnit.SECONDS)
                ?:throw IllegalStateException("Selected request no longer exists")
            check(belongs(info)&&!DirectTransferControl.hidden(context,logicalId(info)))
            return info
        }
        /** An older notification cannot stop, hide or change a newer attempt. */
        private fun attemptsFor(context:Context,root:UUID):List<WorkInfo>{
            val work=WorkManager.getInstance(context)
            val named=work.getWorkInfosForUniqueWork(uniqueName(root)).get(5,TimeUnit.SECONDS)
            val shared=if(DirectTransferIndex(context).use{it.sharedRoot(root)})
                NexusRegistry(context).sharedPublicVideo(root.toString()) else null
            val first=if(shared==null)null else work.getWorkInfoById(root).get(5,TimeUnit.SECONDS)?.also{
                check(it.id==root&&matchesSharedInfo(it,shared,shared.stamp())){"Shared video scheduler input changed"}
            }
            return (named+listOfNotNull(first)).distinctBy{it.id}
                .filter{belongs(it)&&logicalId(it)==root}.sortedByDescending(::order)
        }
        private fun latest(context:Context,info:WorkInfo):Boolean=
            attemptsFor(context,logicalId(info)).firstOrNull()?.id==info.id

        @Synchronized internal fun retry(context:Context,previous:UUID)=repeat(context,previous,false)
        @Synchronized internal fun resume(context:Context,previous:UUID)=repeat(context,previous,true)

        private fun retained(context:Context,job:UUID):DirectTransferIndex.Record=
            DirectTransferIndex(context).use{index->
                val row=checkNotNull(index.exact(job)){"Download changed"}
                check(!index.pending(row.root)){"Submission is not yet confirmed"}
                row
            }
        /** After WorkManager prunes a finished result, the acknowledged
         * receipt and exact sealed choice still support an explicit Retry.
         * They grant no right to replace a live or successor attempt. */
        private fun repeat(context:Context,previous:UUID,resume:Boolean):UUID{
            val prior=retained(context,previous)
            val root=prior.root
            check(prior.finished)
            if(resume)check(prior.phase=="PAUSED"&&DirectTransferControl.stopped(context,previous))
            else check(prior.retry&&prior.phase in setOf("FAILED","HELD"))
            val sealed=DirectTransferControl.read(context,previous,root)
            val visible=attemptsFor(context,root).firstOrNull()
            if(visible!=null){
                check(visible.id==previous&&visible.state.isFinished&&phase(context,visible)==prior.phase)
                if(resume)check(DirectTransferControl.held(context,visible))
                else check(retryable(visible.state,visible.outputData.getString("retrySealedAddress"),sealed))
            }
            val submission=DirectSubmission.decode(root,DirectRetryVault.reveal(sealed))
            val address=submission.address
            val selected=SelectedPageTransfer.parse(address)
            if(selected==null)NexusDirectAcquisition.admissionProblem(address)?.let{throw IllegalArgumentException(it)}
            return enqueue(context,address,sealed,UUID.randomUUID(),root,
                selected!=null||submission.destination!=null,prior.stamp,previous,sharedKey=submission.shared?.key())
        }

        @Synchronized internal fun pause(context:Context,job:UUID){
            val info=current(context,job)
            check(!info.state.isFinished&&latest(context,info))
            DirectTransferControl.read(context,job,logicalId(info))
            // Commit the hold first: after process death a queued attempt will
            // observe it even if the cancellation call never reached Android.
            DirectTransferControl.pause(context,job)
            cancel(context,job)
        }

        @Synchronized internal fun cancel(context:Context,job:UUID){
            val info=current(context,job)
            check(!info.state.isFinished&&latest(context,info)){"Selected request is no longer active"}
            try{WorkManager.getInstance(context).cancelWorkById(job).result.get(8,TimeUnit.SECONDS)}
            finally{
                runCatching{DirectTransferIndex(context).use{it.changed(job)}}
                DownloadStateSignals.changed(context)
            }
        }

        @Synchronized internal fun dismiss(context:Context,job:UUID,expected:String){
            val shown=retained(context,job)
            val root=shown.root
            check(shown.phase==expected)
            val latest=attemptsFor(context,root).firstOrNull()
            if(latest!=null){
                check(latest.id==job&&phase(context,latest)==expected){"Download changed"}
                if(!latest.state.isFinished){
                    cancel(context,job)
                    check(current(context,job).state==WorkInfo.State.CANCELLED){"Cancellation unconfirmed"}
                }
            }else check(shown.finished)
            val attempts=attemptsFor(context,root)
            check(attempts.all{it.state.isFinished}&&(attempts.isEmpty()||attempts.first().id==job))
            val locator=runCatching{DirectTransferControl.read(context,job,root)}.getOrNull()
            if(shown.phase!="DONE")CrossSourceDedup(context).use{it.dismissWorker(root)}
            DirectTransferControl.dismiss(context,root,(attempts.map{it.id}+job).distinct())
            DirectTransferIndex(context).use{it.forget(root)}
            runCatching{NexusRegistry(context).forgetSharedPublicVideo(root.toString())}
            runCatching{SelectedPageTransfer.releaseSelection(context,root,waitForWriter=true)}
            DownloadStateSignals.changed(context)
            // Dismissing a job must not remove an indexed file, a verified
            // candidate, an independent cloud job or the user's Library copy.
            if(locator!=null&&shown.phase!="DONE")runCatching{
                val value=DirectSubmission.decode(root,DirectRetryVault.reveal(locator)).address
                if(SelectedPageTransfer.parse(value)==null)
                    NexusDirectAcquisition.releasePartial(context,origin(root,value),value)
            }
        }
        internal fun inputTag(job:UUID,root:UUID,stamp:Long,sealed:String)=
            INPUT+DirectRangeJournal.digest("direct/1\n$job\n$root\n$stamp\n$sealed")
        private fun buildDirect(address:String,sealed:String,job:UUID,root:UUID,stamp:Long,sharedKey:String?=null)=
            OneTimeWorkRequestBuilder<NexusDirectAcquisitionWorker>().setId(job)
                .setInputData(workDataOf("sealedAddress" to sealed,"originalJob" to root.toString()))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .addTag(TAG).addTag(NAME+title(address)).addTag(TIME+stamp)
                .addTag(ROOT+root).addTag(inputTag(job,root,stamp,sealed))
                .apply{sharedKey?.let{addTag(SHARED+it)}}
                .keepResultsForAtLeast(30,TimeUnit.DAYS).build()

        /** The emergency stop cancels OS jobs, including Android's wake
         * for still-enqueued WorkManager rows. On deliberate power-on,
         * renew the identical request in place. Never enqueue a replacement,
         * unpause a row, or infer a legacy request from its display name. */
        internal fun restoreQueuedAfterPowerOn(context:Context){
            val app=context.applicationContext
            val ticket=com.azrael.pixivdumpsync.AppPower.ticket(app)
            fun enabled()=!Thread.currentThread().isInterrupted&&com.azrael.pixivdumpsync.AppPower.current(app,ticket)
            if(!enabled())return
            val work=WorkManager.getInstance(app)
            DirectTransferIndex(app).use{index->
                index.wakeCandidates(::enabled){row->
                    try{
                        val job=row.id
                        val root=row.root
                        fun allowed()=enabled()&&!DirectTransferControl.hidden(app,root)&&
                            !DirectTransferControl.stopped(app,job)&&!DirectTransferControl.waitingForSource(app,job)
                        if(!allowed())return@wakeCandidates
                        val attempts=attemptsFor(app,root)
                        if(attempts.firstOrNull()?.id!=job)return@wakeCandidates
                        val current=attempts.singleOrNull{!it.state.isFinished}?:return@wakeCandidates
                        if(current.id!=job||current.state!=WorkInfo.State.ENQUEUED||TAG !in current.tags||
                            current.tags.singleOrNull{it.startsWith(ROOT)}!=ROOT+root||
                            order(current)!=row.stamp||title(current)!=row.name)return@wakeCandidates
                        val sealed=DirectTransferControl.read(app,job,root)
                        if(current.tags.singleOrNull{it.startsWith(INPUT)}!=inputTag(job,root,row.stamp,sealed))
                            return@wakeCandidates
                        val encoded=DirectRetryVault.reveal(sealed)
                        val plan=DirectSubmission.decode(root,encoded)
                        if(plan.encode()!=encoded||title(plan.address)!=row.name)return@wakeCandidates
                        val selected=SelectedPageTransfer.parse(plan.address)
                        if(selected==null&&NexusDirectAcquisition.admissionProblem(plan.address)!=null)return@wakeCandidates
                        val destination=selected?.account?:plan.destination
                        if(row.publication!=(destination!=null))return@wakeCandidates
                        if(destination!=null){
                            val account=NduSettings.uploadAccounts(app).singleOrNull{it.scope==destination}?:return@wakeCandidates
                            if(!NduSettings.enabled(app)||!NduSettings.cloudOnly(app)||
                                !NduSettings.stillAuthorized(app,account))return@wakeCandidates
                        }
                        selected?.creator?.let{entry->
                            val claim=CrossSourceDedup(app).use{it.claim(selected.address)}
                            if(claim==null||claim.worker!=root||claim.state!="active")return@wakeCandidates
                            if(VideoDb(app).use{CreatorTransferGrant.state(it,entry.grant,entry.creator)}!=
                                CreatorTransferGrant.State.ACTIVE)return@wakeCandidates
                        }
                        if(!allowed()||index.pending(root)||index.exact(job)?.finished!=false)return@wakeCandidates
                        // updateWork cannot revive cancelled or finished work;
                        // a racing active run is not stopped or replaced.
                        val existing=buildDirect(plan.address,sealed,job,root,row.stamp,plan.shared?.key())
                        if(!allowed())return@wakeCandidates
                        val updated=work.updateWork(existing)
                            .get(8,TimeUnit.SECONDS)
                        if(updated!=WorkManager.UpdateResult.NOT_APPLIED)index.changed(job)
                    }catch(_:InterruptedException){Thread.currentThread().interrupt()}
                    catch(_:Exception){/* Leave the original request intact. No retry grant was created. */}
                }
            }
        }

        @Synchronized private fun enqueue(context:Context,address:String,sealed:String,job:UUID,root:UUID,
                                          publication:Boolean,previousOrder:Long=0L,previous:UUID?=null,
                                          sharedKey:String?=null):UUID{
            val power=NexusDownloadRecovery.power(context)
            val stamp=maxOf(System.currentTimeMillis(),Math.addExact(previousOrder,1L))
            val request=buildDirect(address,sealed,job,root,stamp,sharedKey)
            val work=WorkManager.getInstance(context)
            DirectTransferControl.retain(context,job,root,sealed)
            try{
                DirectTransferIndex(context).use{it.offer(job,root,stamp,title(address),previous,publication,sharedKey!=null)}
            }catch(e:Exception){
                DirectTransferControl.release(context,job)
                throw e
            }
            if(!AppPower.current(context,power)){
                // No scheduler call was made. Withdraw only this private
                // uncommitted attempt and keep an older retryable record.
                DirectTransferIndex(context).use{it.abandon(job)}
                DirectTransferControl.release(context,job)
                throw NexusDownloadBlocked(NexusDownloadRequirement.POWER)
            }
            try{
                work.enqueueUniqueWork(uniqueName(root),ExistingWorkPolicy.KEEP,request).result.get(8,TimeUnit.SECONDS)
                // KEEP may have retained an existing active attempt. Never
                // report the proposed UUID unless WorkManager actually owns it.
                val saved=work.getWorkInfoById(request.id).get(5,TimeUnit.SECONDS)
                if(saved==null){
                    val retained=work.getWorkInfosForUniqueWork(uniqueName(root)).get(5,TimeUnit.SECONDS)
                        .firstOrNull{logicalId(it)==root&&!it.state.isFinished}
                    if(retained==null)throw Unconfirmed(request.id)
                    DirectTransferIndex(context).use{it.abandon(job)}
                    DirectTransferControl.release(context,job)
                    return retained.id
                }
                if(sharedKey!=null)check(matchesSharedInfo(saved,checkNotNull(
                    NexusRegistry(context).sharedPublicVideo(root.toString())),stamp)){"Shared video scheduler input changed"}
                DirectTransferIndex(context).use{it.confirm(job,saved)}
            }catch(e:Exception){
                if(e is InterruptedException)Thread.currentThread().interrupt()
                // Insertion may finish after a timeout; never silently enqueue a duplicate.
                throw Unconfirmed(request.id)
            }finally{
                DownloadStateSignals.changed(context)
            }
            return request.id
        }
        internal fun totals(context:Context)=DirectTransferIndex(context).use{it.totals()}
        internal fun history(context:Context,pinned:String?)=DirectTransferIndex(context).use{it.sample(pinned)}
    }
}
