package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.azrael.pixivdumpsync.NduBoundUpload
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.DirectDownloadRetry
import com.azrael.pixivdumpsync.NduCloudQueue.TransferPhase
import com.azrael.pixivdumpsync.NduCloudScheduler
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduTeraboxClient
import com.azrael.pixivdumpsync.NduRemoteReceipt
import com.azrael.pixivdumpsync.NduUploadEngine
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgPermanentStorage
import java.io.InputStream

internal class ArtworkIngressDeferred(message:String,val retryAfterPublication:Boolean=false):java.io.IOException(message)
internal class GalleryDestinationDeferred(message:String,cause:Throwable?=null):java.io.IOException(message,cause)

/** Reuse the donor's durable upload ledger and verified remote receipts.
 * Local originals are retained until a separate, owner-approved cleanup policy.
 */
object NexusCloudPublication {
    internal fun retainedBinding(context:Context)=FgPermanentStorage.checked(context)!=null
    private fun destination(context:Context)=FgPermanentStorage.current(context)?.takeUnless{it.paused}
    fun canPublish(context:Context)=destination(context)!=null
    fun publicationScope(context:Context)=destination(context)?.browser.orEmpty()
    internal fun uploadScope(context:Context)=destination(context)?.upload
    internal fun directDestination(context:Context)=uploadScope(context)
    internal fun videoDestination(context:Context)=acquisitionDestination(context,"videos")
    internal fun acquisitionDestination(context:Context,category:String):Pair<String,String?>?{
        require(category=="videos"||category=="comics"||category=="books")
        val owner=destination(context)?:return null
        return owner.upload to NexusPublicationFolders.configured(context,owner.browser,category)
    }
    fun hasUploadAccount(context:Context,scope:String)=NduSettings.hasAccount(context,scope)

    internal fun connect(context:Context,input:String):FgTeraboxClient.Account{
        val app=context.applicationContext
        val account=FgTeraboxClient.connect(app,NduSettings.parseNdus(input))
        // Storage is already durable. A busy ledger or Android scheduler must
        // never turn a successful credential change into another login prompt.
        com.azrael.pixivdumpsync.DownloadStateSignals.previewAccessChanged(app)
        com.azrael.pixivdumpsync.DownloadStateSignals.changed(app)
        runCatching{NexusFilesystemCatalogueJob.configure(app);NexusFilesystemCatalogueJob.request(app,replaceDelayed=true)}
        runCatching{NexusPreviewPreparation.onCatalogueChanged(app)}
        restoreAsync(app)
        return account
    }
    private val recovery=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val requested=java.util.concurrent.atomic.AtomicBoolean(false)
    private val running=java.util.concurrent.atomic.AtomicBoolean(false)
    internal fun restoreAsync(context:Context){
        val app=context.applicationContext
        requested.set(true)
        if(!running.compareAndSet(false,true))return
        recovery.execute{
            try{
                while(requested.getAndSet(false)){
                    runCatching{restore(app)}.onFailure{
                        android.util.Log.w("NexusStorage","Filesystem recovery deferred: "+it.javaClass.simpleName)
                        // No upload scheduler can run while a legacy identity is still
                        // unresolved. Keep one network-constrained retry of the migration.
                        if(it !is FgTeraboxClient.AccountUnproved&&com.azrael.pixivdumpsync.AppPower.enabled(app)&&
                            !NduSettings.expired(app))runCatching{NexusFilesystemRecovery.schedule(app)}
                    }
                }
            }finally{
                running.set(false)
                // A credential/policy change racing the final observation is
                // handled by the next single-flight restoration, not lost.
                if(requested.get())restoreAsync(app)
            }
        }
    }
    private val restoreLock=Any()
    internal fun restore(context:Context):Unit=synchronized(restoreLock){
        val owner=FgPermanentStorage.restore(context,com.azrael.pixivdumpsync.AppPower.enabled(context))?:return
        if(owner.expired){
            NexusFilesystemCatalogueJob.cancel(context)
            NexusRegisteredRelocation.cancel(context)
            NexusOrganizationJob.schedule(context)
            com.openlocal.office.core.FgSavedBrowseAccess.restoreExpired(owner.browser)
            return
        }
        // Metadata discovery is independent of upload pause, and must not
        // be held hostage by a busy or unavailable publication ledger.
        val scheduleFailures=mutableListOf<Exception>()
        fun schedule(action:()->Unit){try{action()}catch(error:Exception){scheduleFailures.add(error)}}
        schedule{NexusFilesystemCatalogueJob.configure(context)}
        schedule{NexusRegisteredRelocation.configure(context)}
        // Existing fully indexed installations may have no catalogue delta
        // on first launch after upgrading. Restore Automation regardless of
        // former source registration or the upload-only pause setting.
        schedule{NexusOrganizationJob.schedule(context,immediate=true)}
        if(com.azrael.pixivdumpsync.AppPower.enabled(context))schedule{com.ailm.android.workers.LibraryAutomationWorker.requestLibraryDiscovery(context)}
        schedule{NduCloudScheduler.configure(context,!owner.paused)}
        // Periodic archive outbox recovery also runs on ordinary reopen,
        // without enumerating the private Knowledge roster on every launch.
        if(!owner.paused)schedule{NexusKnowledgeCloudArchive.schedule(context)}
        if(!owner.recovery){
            if(scheduleFailures.isNotEmpty())throw java.io.IOException("Filesystem scheduler recovery deferred",scheduleFailures.first())
            return
        }
        val cloud=FgTeraboxClient.forScope(context,owner.browser)
        val lease=checkNotNull(NduSettings.uploadAccount(context,owner.browser))
        if(lease.cipherIdentity!=owner.generation)return
        if(!com.azrael.pixivdumpsync.AppPower.enabled(context))return
        val policy=NduSettings.policyEpoch(context)
        fun current():Boolean=com.azrael.pixivdumpsync.AppPower.enabled(context)&&
            NduSettings.policyEpoch(context)==policy&&NduSettings.stillAuthorized(context,lease)&&
            FgPermanentStorage.current(context)?.let{it.generation==owner.generation&&it.paused==owner.paused&&!it.expired&&it.recovery}==true
        fun requireCurrent(){if(!current()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Filesystem recovery scope changed")}
        // The exact committed browser transaction is the sole session
        // authority. After a successful verification, every operation still
        // retains its own original-id/byte/owner fences. Never repeatedly
        // probe the remote account merely because a local queue was busy.
        fun finishStep(name:String,action:()->Unit){
            requireCurrent()
            if(FgPermanentStorage.recoveryStepDone(context,owner.generation,owner.paused,name))return
            action()
            synchronized(NduSettings){
                requireCurrent()
                FgPermanentStorage.recoveryStepCompleted(context,owner.generation,owner.paused,name)
            }
        }
        finishStep("verified-session"){
            cloud.checkSavedBrowseRoot(owner.browser)
            cloud.retainAccountIdentity(owner.browser)
        }
        val failures=scheduleFailures
        fun restoreStep(name:String,action:()->Unit){
            try{finishStep(name,action)}catch(error:Exception){requireCurrent();failures.add(error)}
        }
        restoreStep("legacy-folders"){NexusPublicationFolders.migrateLegacy(context,owner.browser,owner.upload)}
        restoreStep("upload-login-holds"){check(NduSettings.acknowledgeVerifiedSession(context,lease))}
        restoreStep("unassigned-publications"){NduUploadEngine.reconsiderUnassigned()}
        restoreStep("core-source-holds"){NexusArtworkCatalogBridge.onVerifiedBrowseRenewal(context,owner.browser)}
        restoreStep("catalogue-login-hold"){
            com.openlocal.office.core.FgTeraboxSearchIndex(context,cloud,owner.browser,null).use{it.clearVerifiedBrowseLoginWarning()}
        }
        restoreStep("previews"){NexusPreviewPreparation.onCatalogueChanged(context)}
        // Reading/indexing/translation use the renewed original source
        // regardless of publication pause. Requeue all exact matching
        // waiting originals, including failures from the last two minutes.
        // Do not reopen unrelated historical identities or reset progress.
        restoreStep("reader-source-holds"){NexusBookCloudReplay.afterReconnect(context,owner.browser)}
        if(!owner.paused){
            restoreStep("download-v11"){NexusDownloadV11Runtime.kick(context)}
            restoreStep("learning-archives"){NexusLearningCloudArchive.scheduleAll(context)}
            restoreStep("knowledge-archive"){NexusKnowledgeCloudArchive.schedule(context)}
            restoreStep("organization"){NexusOrganizationJob.schedule(context,immediate=true)}
            restoreStep("publication-wake"){
                NduCloudScheduler.requestImmediate(context)
                NexusEpisodeRetirementScheduler.recover(context)
            }
        }
        if(failures.isNotEmpty())throw java.io.IOException("Retained filesystem recovery will resume",failures.first())
        synchronized(NduSettings){
            requireCurrent()
            FgPermanentStorage.recovered(context,owner.generation,owner.paused)
        }
        com.azrael.pixivdumpsync.DownloadStateSignals.changed(context)
        Unit
    }
    /** One bounded pass through the existing NDU outbox. The cursor is
     * only an inspection position; never infer upload or permission from
     * it. Account selection and renewal must not walk or hash the Library. */
    internal fun recoverUnassigned(context:Context,queue:NduCloudQueue,kind:NduCloudQueue.RecoveryKind,
                                  accounts:List<NduSettings.UploadAccount>,oneOff:Long=0L,
                                  canStart:()->Boolean={true},stop:()->Boolean):Boolean {
        require(kind!=NduCloudQueue.RecoveryKind.STAGING)
        require(oneOff==0L||kind==NduCloudQueue.RecoveryKind.GALLERY)
        val gallery=kind==NduCloudQueue.RecoveryKind.GALLERY
        val registry=NexusRegistry(context)
        val limit=if(gallery)NexusPhoneUpload.INTAKE_PAGE else 128
        if(stop()||!canStart())return true
        var sweep=queue.sweep(kind,if(oneOff==0L)"library-intake" else "phone-intake"){
            registry.publicationCeiling(gallery)
        }?:return false
        val page=if(gallery)registry.pendingGalleryPublications(sweep.visited,sweep.ceiling,limit+1,oneOff>0L)
            else registry.pendingAcquisitions(sweep.visited,sweep.ceiling,limit+1)
        for(item in page.take(limit)){
            if(stop()||!canStart())return true
            // Commit the inspection cursor only after its effect. A crash
            // between reservation and acknowledgement re-enters the exact
            // idempotent reservation, not the next location.
            try {
                recoverLocation(context,registry,queue,accounts,item,gallery,oneOff,stop)
            } catch(failure:Exception){
                if(stop()||failure is InterruptedException||Thread.currentThread().isInterrupted)return true
                // Leave the actual owner ledger unacknowledged, never
                // manufacture a terminal result from a failed inspection.
                android.util.Log.w("NduUpload","Retained intake deferred: "+failure.javaClass.simpleName)
            }
            if(stop())return true
            sweep=queue.advance(sweep,item.locationId)
        }
        if(page.size>limit)return true
        queue.finish(sweep)
        // A killed process may leave a finite sweep whose ceiling predates
        // the next reviewed phone intake. Never extend that sweep in place;
        // request its usual continuation only for an authorized phone tail.
        val epoch=NduSettings.policyEpoch(context)
        return gallery&&!stop()&&accounts.any{account->
            NduSettings.stillAuthorized(context,account)&&queue.awaitingPhoneIntake(account.scope,epoch)&&
                registry.pendingPhoneIntakes(account.scope,account.browserScope,sweep.ceiling,Long.MAX_VALUE,1).isNotEmpty()
        }
    }

    private fun recoverLocation(context:Context,registry:NexusRegistry,queue:NduCloudQueue,
                                accounts:List<NduSettings.UploadAccount>,item:NexusRegistry.Item,
                                gallery:Boolean,oneOff:Long,stop:()->Boolean){
        if(oneOff>0L&&item.sourceKind!=NexusPhoneUpload.KIND)return
        if(!registry.localPresent(item))return
        val route=registry.galleryRouteForLocation(item.locationId)
        if((route!=null)!=gallery)return
        val scope=route?.accountScope?:targetUploadScope(context,item)?:return
        val account=accounts.singleOrNull{it.scope==scope}?:return
        val exactBrowser=route?.takeIf{it.folderObject!=null}?.let{registry.adaptiveGalleryBrowser(it.originKey)}
        if(exactBrowser!=null&&account.browserScope!=exactBrowser)return
        val uri=NexusLibraryProvider.uriFor(context,item.sha256)
        val key=uri.toString()
        val category=category(item)
        val phoneEpoch=if(category==NexusPhoneUpload.CATEGORY)
            oneOff.takeIf{it>0L}?:NduSettings.policyEpoch(context) else null
        fun active()=!stop()&&NduSettings.stillAuthorized(context,account)&&
            (phoneEpoch==null||NduSettings.policyEpoch(context)==phoneEpoch)
        if(!active())return
        if(phoneEpoch!=null){
            val pin=checkNotNull(route)
            if(NexusPhoneUpload.approvedIntakeFolder(context,registry,queue,account.browserScope,
                    account.scope,item,pin,phoneEpoch)==null)return
        }
        if(gallery&&!NexusOriginalStore.matches(registry.original(item),item.length,item.sha256){
                if(!active())throw java.io.InterruptedIOException("Gallery recovery paused")
            })return
        withArtworkIntakeLock(context){
            if(!active()||!registry.localPresent(item))return@withArtworkIntakeLock
            val selected=registry.findLocation(item.locationId,item.sha256)?:return@withArtworkIntakeLock
            if(selected.accountKey!=item.accountKey||selected.sourceKind!=item.sourceKind||
                selected.length!=item.length||selected.displayName!=item.displayName)return@withArtworkIntakeLock
            val current=registry.galleryRouteForLocation(item.locationId)
            if(route!=null){
                if(current==null||current.originKey!=route.originKey||current.destination!=route.destination||
                    current.accountScope!=scope||current.category!=category||
                    current.folderObject!=route.folderObject)return@withArtworkIntakeLock
            }else if(current!=null||targetUploadScope(context,item)!=scope)return@withArtworkIntakeLock
            if(item.sourceKind !in setOf("nexus-translation","nexus-comic-release")&&registry.publicationEdition(item.sha256)!=0L)return@withArtworkIntakeLock
            if(item.sourceKind=="downloader-direct"&&!registry.directReady(item))return@withArtworkIntakeLock
            if(category=="x"&&!com.azrael.pixivdumpsync.XPhotoQueue(context).use{
                    it.publicationAllowed(key,scope)})return@withArtworkIntakeLock
            if(category=="kuroha"&&!com.azrael.pixivdumpsync.AppDb(context).use{
                    it.publicationAllowed(key,scope,item.displayName)})return@withArtworkIntakeLock
            if(phoneEpoch!=null){
                if(active())NexusPhoneUpload.handoff(context,registry,queue,account,item,checkNotNull(current),phoneEpoch)
                return@withArtworkIntakeLock
            }
            // Existing paused/cancelled jobs, including another account's
            // explicitly assigned derivative, must not be re-routed or reset.
            val assigned=when {
                route!=null -> queue.hasPublicationObligation(key,scope,category,item.displayName,route.destination,route.folderObject,
                    route.folderObject?.let{item.locationId})
                recordedUploadScope(item)!=null -> queue.hasPublicationObligation(key,scope,category,item.displayName)
                independentEdition(item) -> queue.publicationScopes(key,category,item.displayName).isNotEmpty()
                else -> queue.hasAnyPublication(key)
            }
            if(!active())return@withArtworkIntakeLock
            val book=item.takeIf{it.sourceKind in setOf("nexus-translation","nexus-comic-release")}
            if(book!=null){
                if(targetUploadScope(context,book)!=scope)return@withArtworkIntakeLock
                if(book.sourceKind=="nexus-translation")queue.approvedBook(scope,key,book.displayName,book.locationId,registry.publicationEdition(book.sha256)==book.locationId)
            }
            if(!assigned)queue.enqueueScoped(category,item.displayName,uri,scope,route?.destination,route?.folderObject,
                editionLocation=book?.locationId?:route?.folderObject?.let{item.locationId})
            if(route!=null)registry.markGalleryRouteQueued(route,item.locationId)
            if(item.sourceKind=="downloader-direct")registry.confirmDirectObligation(item)
            registry.confirmOutputObligation(item)
        }
    }

    private fun category(item:NexusRegistry.Item):String=when{
        item.sourceKind=="nexus-extraction-folder"->"originals"
        item.sourceKind==com.asterion.videoflow.VideoPublication.KIND->"videos"
        item.sourceKind==com.azrael.pixivdumpsync.ChapterPublication.KIND->"comics"
        item.sourceKind==com.azrael.pixivdumpsync.NovelPublication.KIND->"books"
        item.sourceKind.startsWith("downloader/")->item.sourceKind.substringAfter('/')
        item.sourceKind in setOf("nexus-comic","nexus-comic-release")->"comics"
        item.sourceKind=="nexus-novel"->"books"
        item.mime.startsWith("image/")->"images"
        item.mime.startsWith("video/")->"videos"
        item.mime.startsWith("audio/")->"audio"
        item.mime.contains("comic")->"comics"
        item.mime.contains("epub")||item.mime.contains("pdf")||
            (item.sourceKind=="nexus-translation"&&NexusBookIndex.supported(item.mime))->"books"
        else->"originals"
    }

    // Automatic artwork synchronisation may not fill the phone while
    // publication is blocked. These are transient backpressure thresholds,
    // not limits on the cloud catalogue or the number of followed creators.
    internal fun <T> withArtworkIntakeLock(context:Context,action:()->T):T {
        return NexusPublicationLock.withLock(context.filesDir){action()}
    }
    internal fun artworkIngressScope(context:Context,category:String,source:String?=null):String{
        require(category=="x"||category=="kuroha")
        val scope=uploadScope(context)?:throw ArtworkIngressDeferred("Artwork sync waiting for a connected TeraBox publication account")
        val registry=NexusRegistry(context)
        val usage=registry.artworkStagingUsage()
        val recovering=source!=null&&registry.hasArtworkIntake(category,scope,source)
        if((usage[0]>=32||usage[1]>=128L*1024*1024)&&!recovering){
            NduCloudScheduler.requestImmediate(context)
            throw ArtworkIngressDeferred("Artwork sync waiting for pending TeraBox publications; no new originals fetched",true)
        }
        val browser=publicationScope(context)
        val account=NduSettings.uploadAccount(context,browser)
            ?:throw ArtworkIngressDeferred("Artwork sync waiting for an authorized TeraBox account")
        // A live destination probe belongs to publication, not publisher
        // intake. A TeraBox cooldown or an unresolved folder must not prevent
        // receiving originals into the bounded, account-pinned staging area.
        // forJob() still resolves and verifies the folder before any upload.
        if(account.scope!=scope||uploadScope(context)!=scope||!NduSettings.stillAuthorized(context,account))
            throw ArtworkIngressDeferred("Artwork publication account changed; retry after reconnecting")
        return scope
    }

    private data class GalleryFolder(val path:String,val checked:Long)
    private val galleryFolders=java.util.concurrent.ConcurrentHashMap<String,GalleryFolder>()
    private val galleryFolderLocks=Array(32){Any()}

    /** A new cloud-only transfer has an immutable account/category/folder
     * before it opens any publisher bytes. Existing legacy device receipts
     * are handled separately and are never reassigned by this reservation. */
    internal fun reserveGalleryRoute(context:Context,category:String,source:String,
                                     parent:NexusRegistry.GalleryRoute?=null,
                                     selectedScope:String?=null):NexusRegistry.GalleryRoute?{
        val registry=NexusRegistry(context)
        registry.galleryRoute(source)?.let{
            if(it.category!=category)
                throw GalleryDestinationDeferred("This original already has a different reserved publication category")
            if(selectedScope!=null&&it.accountScope!=selectedScope)
                throw GalleryDestinationDeferred("The saved request belongs to a different publication account")
            if(parent!=null&&it.accountScope!=parent.accountScope)
                throw GalleryDestinationDeferred("Archive member already belongs to another publication account")
            return it
        }
        if(registry.findSourceIdentity("downloader/"+category,"device",source)!=null ||
            category!="kyora"&&source.startsWith("adaptive:")&&
            registry.findSourceIdentity("downloader/kyora","device",source)!=null)return null
        val scope=parent?.accountScope?:selectedScope?:uploadScope(context)
            ?:throw GalleryDestinationDeferred("Connect TeraBox before acquiring new originals")
        if(selectedScope!=null&&scope!=selectedScope)
            throw GalleryDestinationDeferred("The selected publication account changed")
        val account=NduSettings.uploadAccounts(context).singleOrNull{it.scope==scope}
            ?:throw GalleryDestinationDeferred("The reserved TeraBox account is unavailable")
        val folder=try{
            if(parent!=null&&parent.category==category)parent.destination
            else{
                val key=scope+":"+category
                synchronized(galleryFolderLocks[(key.hashCode() and Int.MAX_VALUE)%galleryFolderLocks.size]){
                    val now=android.os.SystemClock.elapsedRealtime()
                    val explicit=NexusPublicationFolders.configuredForJob(context,scope,category)
                    val cached=galleryFolders[key]
                    if(cached!=null&&now-cached.checked<60_000L&&(explicit==null||explicit==cached.path))
                        cached.path
                    else NexusPublicationFolders.resolveForAccount(context,account,category).also{
                        galleryFolders[key]=GalleryFolder(it,now)
                    }
                }
            }
        }catch(e:Exception){
            if(e is InterruptedException||Thread.currentThread().isInterrupted)throw e
            throw GalleryDestinationDeferred("Waiting for verified download destination: "+
                (e.message?:e.javaClass.simpleName).substringBefore("https://").take(160),e)
        }
        if(!NduSettings.stillAuthorized(context,account))
            throw GalleryDestinationDeferred("The reserved TeraBox account changed during destination verification")
        return registry.reserveGalleryRoute(source,category,scope,folder)
    }

    /** Local authorization only; a transport-verified receipt can finish
     * staging even if the pinned cloud folder cannot be reached right now. */
    internal fun requireGalleryAccount(context:Context,route:NexusRegistry.GalleryRoute?):NduSettings.UploadAccount?{
        if(route==null){
            if(uploadScope(context)==null)
                throw GalleryDestinationDeferred("Connect TeraBox before retrieving missing legacy originals")
            return null
        }
        val account=NduSettings.uploadAccounts(context).singleOrNull{it.scope==route.accountScope}
            ?:throw GalleryDestinationDeferred("The reserved TeraBox account is unavailable")
        if(!NduSettings.stillAuthorized(context,account))
            throw GalleryDestinationDeferred("The reserved TeraBox account changed during transfer preparation")
        return account
    }

    /** Existing callers preparing new bytes must verify the live folder. */
    internal fun requireGalleryTransfer(context:Context,route:NexusRegistry.GalleryRoute?):NduSettings.UploadAccount?{
        val account=requireGalleryAccount(context,route)
        if(route!=null)requireGalleryFolder(context,route,checkNotNull(account))
        return account
    }

    /** Verify only the already pinned account/category/folder; never route a
     * resumed selection to a new folder because its old one is unavailable. */
    internal fun requireGalleryFolder(context:Context,route:NexusRegistry.GalleryRoute,account:NduSettings.UploadAccount){
        if(account.scope!=route.accountScope||!NduSettings.stillAuthorized(context,account))
            throw GalleryDestinationDeferred("The reserved TeraBox account changed during transfer preparation")
        val key=route.accountScope+":"+route.category
        val exactBrowser=if(route.folderObject==null)null else NexusRegistry(context).adaptiveGalleryBrowser(route.originKey)
        if(exactBrowser!=null&&account.browserScope!=exactBrowser)
            throw GalleryDestinationDeferred("Waiting for the original destination")
        try{
            val exact=route.folderObject
            if(exact!=null){
                val cloud=FgTeraboxClient.forScope(context,account.browserScope)
                check(cloud.directoryIdentity(account.browserScope,route.destination)==exact){
                    "Reserved TeraBox folder was replaced or moved"}
            }else synchronized(galleryFolderLocks[(key.hashCode() and Int.MAX_VALUE)%galleryFolderLocks.size]){
                val now=android.os.SystemClock.elapsedRealtime()
                val cached=galleryFolders[key]
                if(cached==null||cached.path!=route.destination||now-cached.checked>=60_000L){
                    val cloud=FgTeraboxClient.forScope(context,account.browserScope)
                    NexusPublicationFolders.requireExisting(cloud,account.browserScope,route.destination)
                    galleryFolders[key]=GalleryFolder(route.destination,now)
                }
            }
        }catch(e:Exception){
            if(e is InterruptedException||Thread.currentThread().isInterrupted)throw e
            throw GalleryDestinationDeferred("Reserved download destination is unavailable: "+
                (e.message?:e.javaClass.simpleName).substringBefore("https://").take(150),e)
        }
        if(!NduSettings.stillAuthorized(context,account))
            throw GalleryDestinationDeferred("The reserved TeraBox account changed during transfer preparation")
    }

    /** A verified cloud proof is not a request to read damaged local
     * staging, and no caller may infer one from a matching SHA alone. */
    internal data class RetainedGallery(val item:NexusRegistry.Item,val verifiedLocal:java.io.File?)

    private fun verifiedGalleryCloud(context:Context,registry:NexusRegistry,item:NexusRegistry.Item,
            route:NexusRegistry.GalleryRoute,outbox:(()->NduCloudQueue)?=null):Boolean=
        NexusSavedOriginal.registered(context,registry,item,item.sha256,item.length,
            NexusSavedOriginal.Reservation(route.accountScope,route.category,route.destination,
                route.folderObject,route.folderObject?.let{item.locationId}),
            preferLocal=false,outbox=outbox).state==NexusSavedOriginal.State.CLOUD_RECEIPT

    /** Existing adaptive obligations were staged under kyora. Keep that
     * durable source identity and destination on a retry; route only new originals. */
    internal fun retainedGalleryOriginal(context:Context,category:String,source:String,
                                         route:NexusRegistry.GalleryRoute?):NexusRegistry.Item?=
        retainedGalleryEvidence(context,category,source,route)?.item

    internal fun retainedGalleryEvidence(context:Context,category:String,source:String,
                                         route:NexusRegistry.GalleryRoute?):RetainedGallery?{
        val registry=NexusRegistry(context)
        val item=if(route!=null)
            registry.findSourceIdentity("downloader/"+route.category,route.accountScope,source)
        else registry.findSourceIdentity("downloader/"+category,"device",source)
            ?:if(category!="kyora"&&source.startsWith("adaptive:"))
                registry.findSourceIdentity("downloader/kyora","device",source) else null
        if(item==null)return null
        if(registry.localPresent(item)){
            val local=try{if(registry.verifyOriginal(item))registry.original(item) else null}
                catch(problem:java.io.IOException){
                    if(problem is java.io.InterruptedIOException||Thread.currentThread().isInterrupted)throw problem
                    null
                }
            if(local!=null){
                if(route!=null&&!enqueueIfConnected(context,item))
                    throw GalleryDestinationDeferred("Verified original retained; publication reservation awaits recovery")
                return RetainedGallery(item,local)
            }
            // Only independent cloud proof for the same Gallery obligation
            // can keep the selected batch moving past damaged local bytes.
            if(route!=null&&verifiedGalleryCloud(context,registry,item,route))return RetainedGallery(item,null)
            throw GalleryDestinationDeferred("Previously retained original failed SHA-256 verification")
        }
        // A verified, evicted cloud copy is not a failed download. Reuse its
        // exact durable readback receipt rather than contacting the publisher.
        val uri=NexusLibraryProvider.uriFor(context,item.sha256).toString()
        val scopes=if(route!=null)listOf(route.accountScope)
            else NduCloudQueue(context).use{it.publicationScopes(uri,this.category(item),item.displayName)}
        val recovered=NduCloudQueue(context).use{queue->
            scopes.any{scope->
                // The immutable receipt_path proves the original destination.
                // remote_path may legitimately change after a verified move.
                val proof=queue.receiptForPublication(uri,scope,this.category(item),item.displayName,route?.destination,route?.folderObject,
                    route?.folderObject?.let{item.locationId})
                publicationProven(proof,item.sha256,item.length)
            }
        }
        return if(recovered)RetainedGallery(item,null)else null
    }

    /** Acquisition evidence is not a live network availability probe.
     * Return null for legacy media without an immutable gallery route, so
     * those records retain their existing content-provider validation.
     * A scoped original must match its own source, SHA and outbox obligation;
     * another equal-content item cannot satisfy a different reservation. */
    internal fun galleryReceiptRecorded(context:Context,source:String,sha:String,
                                        expectedBytes:Long?=null):Boolean?{
        val registry=NexusRegistry(context)
        val route=registry.galleryRoute(source)?:return null
        val item=registry.findSourceIdentity("downloader/"+route.category,route.accountScope,source)
            ?:return false
        if(item.sha256!=sha||item.length<=0L||expectedBytes!=null&&expectedBytes!=item.length)return false
        val uri=NexusLibraryProvider.uriFor(context,item.sha256).toString()
        NduCloudQueue(context).use{queue->
            if(!queue.hasPublicationObligation(uri,route.accountScope,route.category,item.displayName,route.destination,route.folderObject,
                route.folderObject?.let{item.locationId}))
                return false
            if(registry.localPresent(item)){
                // The bytes were SHA-verified at ingestion. Check the
                // immutable file/length without rereading gigabytes per scan.
                return try{registry.original(item);true}catch(problem:java.io.IOException){
                    if(problem is java.io.InterruptedIOException||Thread.currentThread().isInterrupted)throw problem
                    verifiedGalleryCloud(context,registry,item,route,outbox={queue})
                }
            }
            // An independently verified upload remains an acquisition
            // receipt when its account or network is temporarily offline.
            // Actual reads still require NexusCloudRetention authorization
            // and current remote object verification; no access is granted here.
            val proof=queue.receiptForPublication(uri,route.accountScope,route.category,item.displayName,route.destination,route.folderObject,
                route.folderObject?.let{item.locationId})
            return publicationProven(proof,item.sha256,item.length)
        }
    }

    /** Rejoin the existing Gallery publication transaction after admitting
     * a sealed transfer file; the private seal must remain until the NDU
     * obligation is committed or exact recovery can finish that step. */
    internal fun stageSealedGallery(context:Context,name:String,mime:String,source:String,length:Long,
            sha:String,route:NexusRegistry.GalleryRoute,selection:String,binding:String,
            stop:()->Boolean):NexusRegistry.Item {
        val registry=NexusRegistry(context)
        val item=registry.adoptSealedGallery(source,route,selection,binding,name,mime,length,sha){stop()}
        if(stop())throw java.io.InterruptedIOException("Download stopped after verified local registration")
        if(!enqueueIfConnected(context,item))
            throw GalleryDestinationDeferred("Verified original retained; publication reservation awaits recovery")
        return item
    }

    internal fun stageGalleryOriginal(context:Context,input:InputStream,name:String,mime:String,
                                     category:String,source:String,length:Long,sha:String,
                                     route:NexusRegistry.GalleryRoute?=null,
                                     beforePublication:(NexusRegistry.Item)->Unit={}):NexusRegistry.Item {
        val registry=NexusRegistry(context)
        if(route!=null){
            check(route.originKey==NexusOriginalStore.sourceKey(source)){"Gallery reservation identity changed"}
            check(route.category==category){"Gallery publication category changed"}
            val item=registry.ingestForPublication(input,name,mime,"downloader/"+route.category,
                route.accountScope,source,length,sha)
            beforePublication(item)
            // Do not return a newly staged file to GalleryDb until its exact
            // durable outbox obligation exists. Recovery retries only this step.
            if(!enqueueIfConnected(context,item))
                throw GalleryDestinationDeferred("Verified original retained; publication reservation awaits recovery")
            return item
        }
        val existing=registry.findSourceIdentity("downloader/"+category,"device",source)
            ?:if(category!="kyora"&&source.startsWith("adaptive:"))
                registry.findSourceIdentity("downloader/kyora","device",source)else null
        // Null routes are legacy receipts only. Preserve their established
        // identity, bytes and prior account obligations; never duplicate them
        // to the account currently selected in the UI.
        checkNotNull(existing){"A new gallery original requires a durable route"}
        check(existing.sha256.equals(sha,true)){"Provider original differs from its existing publication record"}
        val restored=if(registry.localPresent(existing))existing else
            registry.ingestForPublication(input,existing.displayName,existing.mime,
                existing.sourceKind,"device",source,length,sha)
        beforePublication(restored)
        val uri=NexusLibraryProvider.uriFor(context,restored.sha256).toString()
        val scopes=NduCloudQueue(context).use{it.publicationScopes(uri,this.category(restored),restored.displayName)}
        if(scopes.isEmpty())enqueueIfConnected(context,restored)
        else NduCloudScheduler.requestImmediate(context)
        return restored
    }

    internal fun stage(context:Context,input:InputStream,name:String,mime:String,category:String,
                       source:String,length:Long,sha:String?=null,requestedUploadScope:String?=null,
                       stop:()->Boolean={false},
                       publicationGate:(NexusRegistry.Item,()->Unit)->Unit={_,submit->submit()}):NexusRegistry.Item {
        fun ingest(stream:InputStream):NexusRegistry.Item {
            if(stop())throw java.util.concurrent.CancellationException("Acquisition authorization changed")
            val item=NexusRegistry(context).ingestForPublication(
                stream,name,mime,"downloader/"+category,requestedUploadScope ?: "device",source,length,sha)
            if(stop())throw java.util.concurrent.CancellationException("Acquisition authorization changed before publication")
            NexusLibraryOwnership.record(context,source,item)
            publicationGate(item){enqueueIfConnected(context,item)}
            return item
        }
        if(category !in setOf("x","kuroha") || !mime.startsWith("image/"))return ingest(input)
        // Serialize intake across Android processes. The lock is automatically
        // released on process death; no persistent reservation can strand capacity.
        return withArtworkIntakeLock(context){
                val scope=artworkIngressScope(context,category,source)
                if(requestedUploadScope!=scope)throw ArtworkIngressDeferred("Artwork account changed during acquisition")
                val checked=object:java.io.FilterInputStream(input){
                    private fun checkAuthorization(){
                        if(stop())throw java.util.concurrent.CancellationException("Acquisition authorization changed")
                        if(uploadScope(context)!=scope)throw ArtworkIngressDeferred("Artwork account changed during acquisition")
                    }
                    override fun read():Int {checkAuthorization();return super.read()}
                    override fun read(buffer:ByteArray,offset:Int,length:Int):Int{checkAuthorization();return super.read(buffer,offset,length)}
                }
                try{ingest(checked)}catch(problem:java.io.IOException){
                    if(problem.message?.contains("temporary storage capacity")==true)
                        throw ArtworkIngressDeferred("Artwork sync waiting for temporary storage capacity; partial bytes retained",true)
                    throw problem
                }
        }
    }
    internal fun resumeStaged(context:Context,category:String,source:String,scope:String,name:String,mime:String,
                              stop:()->Boolean,
                              publicationGate:(NexusRegistry.Item,()->Unit)->Unit={_,submit->submit()}):NexusRegistry.Item? =
        withArtworkIntakeLock(context){
            val registry=NexusRegistry(context)
            val item=registry.findSourceIdentity("downloader/"+category,scope,source)
            if(item!=null&&!registry.localPresent(item)){
                val uri=NexusLibraryProvider.uriFor(context,item.sha256).toString()
                val route=registry.galleryRouteForLocation(item.locationId)
                val receipt=NduCloudQueue(context).use{queue->queue.receiptForPublication(uri,scope,category,item.displayName,
                    route?.destination,route?.folderObject,route?.folderObject?.let{item.locationId})}
                if(publicationProven(receipt,item.sha256,item.length)){
                    val browser=NduSettings.browserForReceipt(context,scope)
                    val ownership=if(browser==null)NexusLibraryOwnership.State.UNKNOWN else
                        NexusLibraryOwnership.retainedRemote(context,browser,checkNotNull(receipt))
                    if(ownership==NexusLibraryOwnership.State.OWNED){
                        if(stop())throw java.util.concurrent.CancellationException("Acquisition authorization changed")
                        // Keep the source's grant/history in sync without
                        // re-requesting or re-uploading its verified original.
                        publicationGate(item){}
                        return@withArtworkIntakeLock item
                    }
                    if(ownership==NexusLibraryOwnership.State.UNKNOWN)
                        throw ArtworkIngressDeferred("Waiting for the Library to reconcile the previously published original",true)
                }
            }
            if(item==null||!registry.localPresent(item)){
                if(!registry.hasReadyArtworkIntake(category,scope,source))return@withArtworkIntakeLock null
                // READY bytes were already verified before the interrupted
                // registry commit. Recover them before any provider request.
                return@withArtworkIntakeLock stage(context,java.io.ByteArrayInputStream(byteArrayOf()),name,mime,
                    category,source,-1L,requestedUploadScope=scope,stop=stop,publicationGate=publicationGate)
            }
            check(registry.verifyOriginal(item)){"Retained artwork failed verification"}
            if(stop())throw java.util.concurrent.CancellationException("Acquisition authorization changed")
            publicationGate(item){enqueueIfConnected(context,item)}
            item
        }
    private fun recordedUploadScope(item:NexusRegistry.Item):String?=
        item.accountKey.takeIf{(item.sourceKind.startsWith("downloader/")||item.sourceKind=="downloader-direct")&&
            it.matches(Regex("[0-9a-f-]{36}"))}

    /** A same-size file, path or account alone is not a publication
     * receipt for the selected original. */
    internal fun publicationProven(proof:NduRemoteReceipt?,sha:String,length:Long)=
        proof!=null&&proof.fullReadbackVerified&&proof.size==length&&proof.readbackSha256==sha

    private fun targetUploadScope(context:Context,item:NexusRegistry.Item):String?{
        // Hierarchy members belong only to their explicit path/identity
        // reservations. Generic automatic routing must never adopt them.
        if(item.sourceKind in setOf(NexusPhoneUpload.KIND,NexusBookAssembly.KIND,"nexus-extraction-folder","device-direct","torrent-local",
                "nexus-comic",com.azrael.pixivdumpsync.ChapterPublication.KIND,
                "nexus-novel",com.azrael.pixivdumpsync.NovelPublication.LOCAL,
                com.azrael.pixivdumpsync.NovelPublication.KIND))return null
        if(item.sourceKind !in setOf("nexus-translation","nexus-comic-release")){
            recordedUploadScope(item)?.let{return it}
            // A browsing reconnect or later upload selection is not a
            // retroactive grant over any unassigned legacy acquisition.
            // Already recorded NDU obligations remain independently bound.
            if(item.sourceKind.startsWith("downloader/")||item.sourceKind=="downloader-direct")return null
            return uploadScope(context)
        }
        if(!NduSettings.enabled(context))return null
        val source=if(item.sourceKind=="nexus-comic-release")NexusTranslationReadingReadiness.readyComic(context,item)?:return null
            else item.takeIf{isProse(it.mime)}?:return null
        val registry=NexusRegistry(context)
        if(!registry.hasTranslationSource(source.sha256))return null
        val sourceAccounts=registry.translationSourceAccounts(source.sha256)
        if(sourceAccounts.size>1)return null // Do not guess which source account owns the edition.
        val target=if(sourceAccounts.size==1){
            val account=NduSettings.uploadAccount(context,sourceAccounts.single())?:return null
            account.scope.takeIf{NduSettings.stillAuthorized(context,account)}
        }else uploadScope(context)
        val browser=NduSettings.browserForReceipt(context,target?:return null)?:return null
        return target.takeIf{acceptedFor(context,item,browser)}
    }

    private fun independentEdition(item:NexusRegistry.Item)=item.sourceKind in setOf(
        "nexus-comic","nexus-novel","nexus-assembly","nexus-video-edit","nexus-derivative",
        "nexus-translation","nexus-comic-release","nexus-extraction","nexus-extraction-folder","office-edit","pdf-edit","nexus-artwork","nexus-geometry","nexus-sound",
        "nexus-writing","nexus-animation")
    fun enqueueIfConnected(context:Context,item:NexusRegistry.Item):Boolean=withArtworkIntakeLock(context){
        // This intake must never follow an automatic category mapping.
        if(item.sourceKind==NexusPhoneUpload.KIND||item.sourceKind==NexusBookAssembly.KIND)return@withArtworkIntakeLock false
        if(item.sourceKind=="nexus-extraction-folder"||
            item.sourceKind==com.asterion.videoflow.VideoPublication.KIND||
            item.sourceKind==com.azrael.pixivdumpsync.ChapterPublication.KIND||
            item.sourceKind==com.azrael.pixivdumpsync.NovelPublication.KIND||
            item.sourceKind==com.azrael.pixivdumpsync.NovelPublication.LOCAL)return@withArtworkIntakeLock false
        val registry=NexusRegistry(context)
        if(item.sourceKind !in setOf("nexus-translation","nexus-comic-release")&&registry.publicationEdition(item.sha256)!=0L)return@withArtworkIntakeLock false
        if(item.sourceKind=="downloader-direct"&&!registry.directReady(item))return@withArtworkIntakeLock false
        val route=registry.galleryRouteForLocation(item.locationId)
        val uri=NexusLibraryProvider.uriFor(context,item.sha256)
        runCatching{
            NduCloudQueue(context).use{queue->
                val book=item.takeIf{it.sourceKind in setOf("nexus-translation","nexus-comic-release")}
                val approved=if(book==null)null else (targetUploadScope(context,book)?:return@withArtworkIntakeLock false)
                // A recovered derivative is not a new account selection.
                // Keep its exact content/category/name obligations, including
                // paused or temporarily disconnected destinations.
                val prior=if(route==null&&independentEdition(item))
                    queue.publicationScopes(uri.toString(),category(item),item.displayName) else emptyList()
                if(prior.isNotEmpty()){
                    if(book!=null){
                        if(approved==null||approved !in prior)return@withArtworkIntakeLock false
                        if(book.sourceKind=="nexus-translation")queue.approvedBook(approved,uri.toString(),book.displayName,book.locationId,
                            registry.publicationEdition(book.sha256)==book.locationId)
                    }
                    registry.confirmOutputObligation(item)
                    NduCloudScheduler.requestImmediate(context)
                    return@withArtworkIntakeLock true
                }
                val scope=route?.accountScope?:approved?:targetUploadScope(context,item)?:return@withArtworkIntakeLock false
                if(approved!=null&&approved!=scope)return@withArtworkIntakeLock false
                val exactBrowser=route?.takeIf{it.folderObject!=null}?.let{registry.adaptiveGalleryBrowser(it.originKey)}
                if(exactBrowser!=null&&NduSettings.browserForReceipt(context,scope)!=exactBrowser)
                    return@withArtworkIntakeLock false
                queue.enqueueScoped(category(item),item.displayName,uri,scope,route?.destination,route?.folderObject,
                editionLocation=book?.locationId?:route?.folderObject?.let{item.locationId})
            }
            if(route!=null)registry.markGalleryRouteQueued(route,item.locationId)
            if(item.sourceKind=="downloader-direct")registry.confirmDirectObligation(item)
            registry.confirmOutputObligation(item)
            NduCloudScheduler.requestImmediate(context)
            true
        }.onFailure{
            NduUploadEngine.reconsiderUnassigned()
            runCatching{NduCloudScheduler.requestAfter(context,30_000L)}
        }.getOrDefault(false)
    }
    fun status(context:Context,item:NexusRegistry.Item):String{
        if(item.sourceKind=="nexus-comic-release"&&NexusTranslationReadingReadiness.readyComic(context,item)==null)return "Local comic release · direct transfers are in Upload history"
        if(item.sourceKind==com.azrael.pixivdumpsync.NovelPublication.KIND)
            return "EPUB edition · exact saving and access are in Downloads"
        if(item.sourceKind in setOf("device-direct","torrent-local",com.azrael.pixivdumpsync.NovelPublication.LOCAL))return "Verified in Library · manual transfers are in Upload history"
        if(item.sourceKind=="nexus-extraction-folder")return "Archive member · review exact destination receipts in Activity"
        val uri=NexusLibraryProvider.uriFor(context,item.sha256).toString()
        val route=NexusRegistry(context).galleryRouteForLocation(item.locationId)
        return runCatching{
            NduCloudQueue(context).use{
                val assigned=if(route==null&&independentEdition(item))it.publicationScopes(uri,category(item),item.displayName)else emptyList()
                if(assigned.isEmpty()&&item.sourceKind=="nexus-novel")
                    return@use "Existing EPUB · no automatic destination assigned"
                if(assigned.isEmpty()&&item.sourceKind=="nexus-translation"&&
                    (!isProse(item.mime)||!NexusMediaEditionUpload.allowedForPublication(context,item)))
                    return@use "Local review copy · direct releases are available from Translation"
                if(assigned.size>1){
                    val verified=assigned.count{scope->publicationProven(
                        it.receiptForPublication(uri,scope,category(item),item.displayName),item.sha256,item.length)}
                    return@use "TeraBox: "+verified+" of "+assigned.size+" assigned accounts verified · "+item.displayName
                }
                val scope=route?.accountScope?:assigned.singleOrNull()?:targetUploadScope(context,item)
                    ?:return@use "Waiting for TeraBox publication · "+item.displayName
                val proof=it.receiptForPublication(uri,scope,category(item),item.displayName,route?.destination,route?.folderObject,
                    route?.folderObject?.let{item.locationId})
                val state=if(route?.folderObject==null)it.publicationState(uri,scope,category(item),item.displayName,route?.destination)
                    else it.savedOriginalPublication(uri,scope,category(item),item.displayName,route.destination,
                        route.folderObject,item.locationId)?.state
                when{
                    publicationProven(proof,item.sha256,item.length)->"TeraBox verified · "+item.displayName
                    state=="VERIFIED"->"TeraBox receipt requires rechecking · "+item.displayName
                    state=="PAUSED"->"TeraBox publication paused · "+item.displayName
                    state=="CANCELLED"->"TeraBox publication cancelled · "+item.displayName
                    state!=null->"TeraBox publication pending · "+item.displayName
                    else->"Waiting for TeraBox publication · "+item.displayName
                }
            }
        }.getOrDefault("TeraBox publication status unavailable")
    }
    private fun isProse(mime:String)=mime in setOf("text/plain","application/epub+zip",NexusDocxEdition.MIME)
    private fun acceptedFor(context:Context,item:NexusRegistry.Item,browser:String):Boolean{
        if(!NexusMediaEditionUpload.allowedForPublication(context,item))return false
        return runCatching{NexusMediaEditionUpload.requireDestination(context,item,browser)}.isSuccess
    }

    /** A Library SHA may have unrelated aliases. Neither a filename nor
     * a direct-upload grant over some other location can release a draft. */
    internal fun editionRoute(kind:String,mime:String,category:String,location:Long,bound:Long?,
                              unique:Long,sourceName:String,remoteName:String):Boolean{
        if(location<=0L||bound!=null&&bound!=location)return false
        return when(kind){
            // A restricted translation alias must keep its veto even
            // when the same bytes have an explicit non-book location.
            "document","torrent-local","device-direct"->
                category==NexusPhoneUpload.CATEGORY&&bound==location&&unique==0L
            NexusEpisodeSubtitleAssembly.KIND->
                category==NexusPhoneUpload.CATEGORY&&bound==location&&unique==0L&&
                    sourceName==remoteName&&NexusEpisodeSubtitleAssembly.compatibleName(mime,sourceName)
            "nexus-assembly","nexus-video-edit"->
                category==NexusPhoneUpload.CATEGORY&&bound==location&&unique==0L&&
                    mime=="video/mp4"&&sourceName.endsWith(".mp4",true)&&remoteName.endsWith(".mp4",true)
            NexusBookAssembly.KIND->category==NexusPhoneUpload.CATEGORY&&bound==location&&unique==0L&&
                ((mime=="application/zip"&&sourceName.endsWith(".zip",true)&&remoteName.endsWith(".zip",true))||
                 (mime=="application/epub+zip"&&sourceName.endsWith(".epub",true)&&remoteName.endsWith(".epub",true)))
            "nexus-comic-release"->bound==location&&when(category){
                "comics"->mime=="application/zip"&&sourceName==remoteName&&remoteName.endsWith(".zip",true)
                NexusPhoneUpload.CATEGORY->(mime=="application/vnd.comicbook+zip"&&remoteName.endsWith(".cbz",true))||
                    (mime=="application/zip"&&remoteName.endsWith(".zip",true))
                else->false
            }
            "nexus-translation"->isProse(mime)&&when(category){
                "books"->sourceName==remoteName&&(bound==location||unique==location)
                NexusPhoneUpload.CATEGORY->bound==location
                else->false
            }
            else->false
        }
    }

    /** Refresh before every provider mutation and receipt. During long
     * hash/read loops, use a short check interval, not a DB reopen for
     * every 128 KiB. Once withdrawn the current lease cannot revive. */
    internal class EditionLease(val job:NduCloudQueue.Job,val original:NexusRegistry.Item?=null,
                               val videoSelectionOrigin:String?=null,private val authorize:()->Boolean){
        private var nextCheck=0L
        var denied=false
            private set
        fun current(fresh:Boolean=false):Boolean{
            if(denied)return false
            val now=android.os.SystemClock.elapsedRealtime()
            if(fresh||now>=nextCheck){
                denied=!runCatching(authorize).getOrDefault(false)
                nextCheck=now+750L
            }
            return !denied
        }
    }

    internal fun editionLease(context:Context,job:NduCloudQueue.Job,account:NduSettings.UploadAccount,
                              retained:NduCloudQueue.RetainedPublication?=null):EditionLease?{
        val uri=Uri.parse(job.uri)
        if(uri.authority!=context.packageName+".library"){
            require(job.editionLocation==null)
            return null
        }
        val registry=NexusRegistry(context)
        val sha=checkNotNull(uri.lastPathSegment)
        val id=job.editionLocation?:registry.publicationEdition(sha)
        if(job.category in setOf("images","videos")&&job.editionLocation!=null){
            val original=registry.findLocation(id,sha)
            if(job.category=="videos"&&original?.sourceKind==com.asterion.videoflow.VideoPublication.KIND){
                val pinned=registry.videoSelectionDestination(original)
                return EditionLease(job,original,pinned?.originKey){
                    val selected=registry.findLocation(id,sha)
                    pinned!=null&&selected!=null&&NexusRegistry.sameDeviceChoice(original,selected)&&
                        registry.videoSelectionDestination(selected)==pinned&&
                        selected.accountKey==job.accountScope&&selected.displayName==job.name&&
                        uri==NexusLibraryProvider.uriFor(context,sha)&&job.accountScope==account.scope&&
                        pinned.scope()==account.scope&&pinned.browser()==account.browserScope&&
                        pinned.path()==job.destination&&pinned.folder()==job.destinationFolderId&&
                        NduSettings.browserForReceipt(context,account.scope)==pinned.browser()&&
                        registry.publicationEdition(sha)==0L
                }
            }
            return EditionLease(job,original){
                val selected=registry.findLocation(id,sha)
                val route=registry.galleryRouteForLocation(id)
                val exactBrowser=route?.takeIf{it.folderObject!=null}?.let{registry.adaptiveGalleryBrowser(it.originKey)}
                original!=null&&selected!=null&&NexusRegistry.sameDeviceChoice(original,selected)&&
                    selected.sourceKind=="downloader/"+job.category&&
                    when(job.category){
                        "images"->exactBrowser!=null&&selected.mime.startsWith("image/")
                        else->selected.mime.startsWith("video/")&&
                            (selected.mime=="video/mp4"||exactBrowser!=null)
                    }&&
                    selected.accountKey==account.scope&&selected.displayName==job.name&&
                    uri==NexusLibraryProvider.uriFor(context,sha)&&job.accountScope==account.scope&&
                    NduSettings.browserForReceipt(context,account.scope)==account.browserScope&&
                    (exactBrowser==null||exactBrowser==account.browserScope)&&
                    route!=null&&route.category==job.category&&route.accountScope==job.accountScope&&
                    route.destination==job.destination&&route.folderObject!=null&&route.folderObject==job.destinationFolderId&&
                    registry.publicationEdition(sha)==0L
            }
        }
        if(id==0L&&job.editionLocation==null){
            // Preserve read-only recovery of historical receipts. A new
            // phone send, unlike a readback, must rejoin its original
            // picker approval; never infer a Library or MP4 location by SHA.
            if(job.category!=NexusPhoneUpload.CATEGORY||retained!=null)return null
            val original=NexusPhoneUpload.pickerOriginal(registry,job,account.browserScope,sha)
            return EditionLease(job,original){
                uri==NexusLibraryProvider.uriFor(context,sha)&&job.accountScope==account.scope&&
                    registry.publicationEdition(sha)==0L&&original!=null&&
                    NexusPhoneUpload.pickerOriginal(registry,job,account.browserScope,sha)?.let{
                        NexusRegistry.sameDeviceChoice(original,it)
                    }==true
            }
        }
        val phone=job.category==NexusPhoneUpload.CATEGORY
        val original=if(phone&&job.editionLocation!=null)registry.findLocation(id,sha) else null
        if(retained==null){
            registry.findLocation(id,sha)?.let{issued->
                if(issued.sourceKind in setOf("nexus-translation","nexus-comic-release"))
                    NexusTranslationReadingReadiness.confirmPublicationSource(context,issued)
            }
        }
        return EditionLease(job,original){
            val selected=registry.findLocation(id,sha)
            selected!=null&&(retained!=null||registry.localPresent(selected))&&(!phone||original!=null&&NexusRegistry.sameDeviceChoice(original,selected))&&
                uri==NexusLibraryProvider.uriFor(context,sha)&&job.accountScope==account.scope&&
                editionRoute(selected.sourceKind,selected.mime,job.category,selected.locationId,job.editionLocation,
                    registry.publicationEdition(sha),selected.displayName,job.name)&&
                when(selected.sourceKind){
                    // Don't resolve another location with these bytes. A
                    // missing local original or invalidated direct index
                    // receipt puts this one request on hold.
                    "document","torrent-local","device-direct"->registry.phoneUploadSource(selected)
                    NexusEpisodeSubtitleAssembly.KIND->job.destination!=null&&
                        NexusEpisodeSubtitleAssembly.admitted(context,selected,account.browserScope,job.destination)
                    "nexus-comic-release"->(job.category==NexusPhoneUpload.CATEGORY||NexusTranslationReadingReadiness.readyComic(context,selected)!=null)&&acceptedFor(context,selected,account.browserScope)
                    else->acceptedFor(context,selected,account.browserScope)
                }
        }
    }

    /** Stage in a content-identified remote folder and use the accepted
     * Rounder fail-on-conflict move. A collision never overwrites an original.
     */
    fun publish(context:Context,client:NduTeraboxClient,uri:Uri,name:String,folder:String,
                cancelled:()->Boolean,progress:(Long,Long)->Unit):NduRemoteReceipt{
        val browserScope=publicationScope(context)
        val account=NduSettings.uploadAccount(context,browserScope)?:error("TeraBox publication account unavailable")
        check(account.scope==NduSettings.currentAccountScope(context)){"TeraBox publication account not aligned"}
        return publishScoped(context,client,uri,name,folder,account,cancelled,progress)
    }
    internal fun publishScoped(context:Context,client:NduTeraboxClient,uri:Uri,name:String,folder:String,
                account:NduSettings.UploadAccount,cancelled:()->Boolean,progress:(Long,Long)->Unit):NduRemoteReceipt=
        publishScoped(context,client,uri,name,folder,account,cancelled,progress,null)
    internal fun publishScoped(context:Context,client:NduTeraboxClient,uri:Uri,name:String,folder:String,
                account:NduSettings.UploadAccount,cancelled:()->Boolean,progress:(Long,Long)->Unit,
                destinationFolderId:Long?):NduRemoteReceipt =
        publishScopedRecorded(context,client,uri,name,folder,account,cancelled,progress,destinationFolderId,{destinationFolderId},{})
    /** Persist the receipt before releasing the exact provider folder lane.
     * This prevents a concurrent organization move from losing an upload
     * completion between remote verification and the outbox transaction. */
    internal fun publishScopedRecorded(context:Context,client:NduTeraboxClient,uri:Uri,name:String,folder:String,
                account:NduSettings.UploadAccount,cancelled:()->Boolean,progress:(Long,Long)->Unit,
                destinationFolderId:Long?,bind:()->Long?,record:(NduRemoteReceipt)->Unit,
                oneOff:Long=0L,phoneSource:Boolean=false,
                observe:(TransferPhase,Long,Long)->Unit={_,_,_->},edition:EditionLease?=null):NduRemoteReceipt{
        require(oneOff==0L||phoneSource&&destinationFolderId!=null)
        fun stop()=cancelled()||!NduSettings.allowsPass(context,oneOff)||!NduSettings.stillAuthorized(context,account)
        val target=NexusCloudOperations.target(folder,NduTeraboxClient.safeFileName(name))
        // Exact destination coordination, shared with Revision 11. Distinct
        // files in the same folder can independently scan and transfer.
        val sourceLease=edition?.original?.let{NexusEpisodeSubtitleAssembly.sourceLease(context,it)}
        try{return NexusPublicationLock.withObjectLock(context.filesDir,account.browserScope,target,{stop()}){
            val id=NexusPublicationLock.withFolderLock(context.filesDir,account.browserScope,folder,{stop()}){
                bind().also{check(destinationFolderId==null||it==destinationFolderId){"Reserved folder changed"}}
            }
            val commit:(()->NduRemoteReceipt)->NduRemoteReceipt={admit->
                NexusPublicationLock.withFolderLock(context.filesDir,account.browserScope,folder,{stop()}){
                    admit().also{
                        record(it)
                        forgetPrivateV11(context,account.browserScope,it.fsId,checkNotNull(it.readbackSha256))
                        NexusLocalPublicationProof.forget(context,checkNotNull(it.readbackSha256))
                    }
                }
            }
            publishRegisteredLocked(context,client,uri,name,folder,account,::stop,progress,id,phoneSource,observe,edition,commit)
        }}finally{sourceLease?.close()}
    }
    internal fun pinnedStageName(folderId:Long,sha:String,name:String):String{
        return com.azrael.pixivdumpsync.NduBoundUpload.folderStageName(folderId,sha,name)
    }
    private fun publishRegisteredLocked(context:Context,client:NduTeraboxClient,uri:Uri,name:String,folder:String,
                account:NduSettings.UploadAccount,stop:()->Boolean,progress:(Long,Long)->Unit,
                destinationFolderId:Long?,phoneSource:Boolean,observe:(TransferPhase,Long,Long)->Unit,edition:EditionLease?,
                commit:(()->NduRemoteReceipt)->NduRemoteReceipt):NduRemoteReceipt{
        check(!stop()){"TeraBox publication account not aligned"}
        val sha=uri.lastPathSegment?:throw IllegalArgumentException("Original identity missing")
        val registry=NexusRegistry(context)
        val sharedVideo=edition?.job?.let{it.category in setOf("images","videos")&&it.editionLocation!=null}==true
        val privateSource=phoneSource||sharedVideo
        val item=if(privateSource)checkNotNull(edition?.original){"Selected original is no longer available"}
            else registry.find(sha)?:throw IllegalArgumentException("Original unavailable")
        check(item.sha256==sha)
        fun requireEdition(){
            if(edition==null)check(registry.publicationEdition(sha)==0L){"Translation review required"}
            else check(edition.job.uri==uri.toString()&&edition.job.accountScope==account.scope&&
                edition.job.name==name&&edition.current(true)){"Edition approval changed"}
        }
        requireEdition()
        val local=registry.localPresent(item)
        check(!phoneSource||local){"Selected phone original is no longer available"}
        // A Library URI can ordinarily resolve an evicted original in the
        // cloud. Direct uploads authorize the local bytes only, including
        // every reopen for multipart replay and rejected-session recovery.
        fun retainedOriginal():InputStream{
            check(!stop()){"Publication cancelled"}
            requireEdition()
            if(privateSource)check(edition?.current(true)==true&&
                uri==NexusLibraryProvider.uriFor(context,item.sha256))
            check(registry.localPresent(item)){"Selected original is no longer available"}
            return registry.original(item).inputStream()
        }
        val cloud=FgTeraboxClient.forScope(context,account.browserScope)
        cloud.requireScope(account.browserScope)
        fun folderCheck(){
            check(!stop()){"Publication authorization changed"}
            destinationFolderId?.let{expected->
                check(expected>0&&cloud.directoryIdentity(account.browserScope,folder)==expected){"Reserved TeraBox folder was replaced or moved"}
            }
            check(!stop()){"Publication authorization changed"}
            requireEdition()
        }
        folderCheck()
        val safeName=NduTeraboxClient.safeFileName(name)
        // Historical outbox rows can outlive an already verified local staging
        // eviction. Re-establish actual byte evidence at the pinned final
        // location without demanding a new local copy or changing identity.
        if(!local){
            val existing=client.remoteOriginalReceipt(NexusCloudOperations.target(folder,safeName),stop)
            if(existing!=null){
                return certifyRegisteredFinal(context,cloud,account.browserScope,item,existing,stop,observe,::folderCheck,commit)
            }
            // No local original and no exact retained final: do not reopen a
            // digest URI's arbitrary surviving aliases to upload a new copy.
            throw java.io.IOException("Exact previously published original unavailable; retained custody preserved")
        }
        // An interrupted final readback may already have independently
        // established its exact provider object. Resume that witness before
        // re-scanning the local part manifest; Registry still checks local
        // integrity at final admission. Private picker/mobile routes retain
        // their exact reviewed filename and source validation.
        val retainedFinal=if(!privateSource)client.remoteOriginalReceipt(NexusCloudOperations.target(folder,safeName),stop)else null
        if(retainedFinal!=null&&retainedFinal.hashVerified&&retainedFinal.size==item.length){
            val old=registry.remote(account.browserScope,retainedFinal.fsId)
            val exactBinding=old!=null&&old.path==retainedFinal.path&&old.sha256==item.sha256&&old.length==item.length&&
                old.md5.equals(retainedFinal.remoteMd5,true)&&registry.hasVerifiedCloudLocation(old)
            val witness=NexusV11Readback.file(context.noBackupFilesDir,NexusV11Readback.objectKey(account.browserScope,retainedFinal.fsId,item.sha256))
            if(exactBinding||witness.isFile)
                return certifyRegisteredFinal(context,cloud,account.browserScope,item,retainedFinal,stop,observe,::folderCheck,commit)
        }
        // Scan the retained local source exactly once before negotiating.
        // SHA-256, MD5, per-part digests, length and EOF are established in
        // that single pass. Multipart transfer still verifies every part
        // against the manifest; an edited or replaced source cannot pass.
        require(item.length in 1..NduBoundUpload.MAX_SOURCE_BYTES)
        requireEdition()
        observe(TransferPhase.SOURCE,0L,item.length)
        val prepared=NexusLocalPublicationProof.manifest(context,item,stop){bytes->
            observe(TransferPhase.SOURCE,bytes,item.length)
        }
        requireEdition()
        val plan=prepared.plan
        // On retry, credit a pre-existing final path only if its actual
        // remote whole-file hash matches the original.
        val reviewedFinal:(()->Unit)?=if(phoneSource)::folderCheck else null
        val existing=if(privateSource)client.verifyPinned(plan,safeName,folder,stop,settle=false,reviewedPhoneName=reviewedFinal)
            else retainedFinal?.also{
                check(it.hashVerified&&it.size==plan.bytes&&it.remoteMd5.equals(plan.md5,true)){"Existing cloud path is not the selected original"}
            }
        if(existing?.hashVerified==true){
            check(existing.remoteMd5.equals(plan.md5,true))
            return certifyRegisteredFinal(context,cloud,account.browserScope,item,existing,stop,observe,::folderCheck,commit,prepared.witness)
        }
        check(!stop()){"Publication cancelled"}
        val browserScope=account.browserScope
        check(!stop()){"Cloud account authorization changed"}
        if(destinationFolderId==null)NexusPublicationFolders.requireExisting(cloud,browserScope,folder)
        val final=NexusPublicationLock.withObjectLock(context.filesDir,"ordinary-publication-stage",browserScope+"\n"+folder+"\n"+sha,{stop()}){
            // Recover a previously staged upload if one exists, but do not
            // create a new publishing subdirectory in the owner's hierarchy.
            val legacyName=sha+"-"+safeName.takeLast(120)
            val legacyFolder=folder+"/Nexus publishing"
            val legacy=if(destinationFolderId==null&&cloud.existingDirectory(legacyFolder))
                client.verifyPinned(plan,legacyName,legacyFolder,stop) else null
            val sharedVideoKey=if(sharedVideo)checkNotNull(edition).job.obligationKey else null
            val stageName=if(sharedVideoKey!=null)
                NduBoundUpload.operationStageName(checkNotNull(destinationFolderId),sha,safeName,sharedVideoKey)
                else destinationFolderId?.let{pinnedStageName(it,sha,safeName)}?:("nexus-"+sha+"-"+safeName.takeLast(100))
            folderCheck()
            val staged=legacy?:client.verifyPinned(plan,stageName,folder,stop,settle=false)
                // Direct phone uploads never used the old truncated-name stage.
                // Do not claim a matching legacy object's move for this request.
                ?:(if(!privateSource&&destinationFolderId!=null)client.verifyPinned(plan,"nexus-"+sha+"-"+safeName.takeLast(100),folder,stop)else null)
                ?:run{folderCheck();client.uploadPinned(context,uri,stageName,folder,account.scope,plan,stop,progress,
                    destinationFolderId,safeName,::folderCheck,::retainedOriginal,sharedVideoKey)}
            check(staged.size==item.length&&staged.fsId>0&&staged.hashVerified&&staged.remoteMd5.equals(plan.md5,true)){"Remote staging identity/length mismatch"}
            // The same app-private revision journal used by ordinary V11
            // publication resumes at its durable block boundary; interruption
            // never restarts an unchanged remote stage from byte zero.
            val exactStage=proveOrdinaryPublication(context,cloud,browserScope,staged,plan.sha256,plan.md5,stop){bytes->
                observe(TransferPhase.STAGE,bytes,plan.bytes)
            }
            val stageFolder=staged.path.substringBeforeLast('/').ifEmpty{"/"}
            NexusPublicationLock.withFolderLocks(context.filesDir,browserScope,listOf(folder,stageFolder),{stop()}){
                folderCheck()
                finishMove(client,cloud,staged,plan,folder,safeName,browserScope,stop,::folderCheck,reviewedFinal,
                    qualifiedStage=exactStage.revision,acknowledgedMove={moved->
                        rebindPublicationMove(context,browserScope,exactStage.revision,moved,sha,plan.md5,stop)
                    })
            }
        }
        check(final.hashVerified){"Remote final checksum is unavailable"}
        check(final.remoteMd5.equals(plan.md5,true))
        return certifyRegisteredFinal(context,cloud,account.browserScope,item,final,stop,observe,::folderCheck,commit,prepared.witness)
    }

    /** Reconcile a lost move response against the actual exact final path.
     * Never delete the retained stage to recover an uncertain outcome. Both
     * callers must subsequently prove every final original byte. */
    internal fun <T:Any> reconcileMove(observe:()->T?,move:()->Unit,active:()->Unit):T{
        active();observe()?.let{return it}
        var failure:Exception?=null
        try{active();move()}catch(e:Exception){failure=e}
        active()
        val result=try{observe()}catch(e:Exception){failure?.let{e.addSuppressed(it)};throw e}
        if(result!=null)return result
        throw failure?:java.io.IOException("Remote final file not verified")
    }
    private fun finishMove(client:NduTeraboxClient,cloud:FgTeraboxClient,staged:NduRemoteReceipt,
                           plan:com.azrael.pixivdumpsync.NduBoundUpload.Plan,folder:String,name:String,
                           scope:String,stop:()->Boolean,folderCheck:()->Unit={},
                           reviewedFinal:(()->Unit)?=null,
                           qualifiedStage:com.openlocal.office.core.FgCloudRevision.Selection?=null,
                           acknowledgedMove:(com.openlocal.office.core.FgCloudRevision.Selection)->Unit={}):NduRemoteReceipt{
        fun active(){
            check(!stop()){"Publication account changed before receipt"}
            cloud.requireScope(scope)
            folderCheck()
        }
        var attempted=false
        return reconcileMove({
            client.verifyPinned(plan,name,folder,stop,settle=attempted,reviewedPhoneName=reviewedFinal)?.also{
                check(it.fsId==staged.fsId){"A different remote object occupies the publication destination"}
            }
        },{
            active()
            val current=client.verifyPinned(plan,staged.path.substringAfterLast('/'),
                staged.path.substringBeforeLast('/').ifEmpty{"/"},stop)
            check(current!=null&&current.path==staged.path&&current.fsId==staged.fsId&&
                current.size==plan.bytes&&current.remoteMd5.equals(plan.md5,true)){
                "Verified staging identity changed before move"
            }
            active()
            attempted=true
            if(qualifiedStage!=null){
                // No proof inheritance if a request is lost, the exact old
                // revision changed, or the provider reports a new revision.
                require(qualifiedStage.path==staged.path&&qualifiedStage.objectId==staged.fsId&&
                    qualifiedStage.size==staged.size&&qualifiedStage.md5==plan.md5)
                val moved=cloud.moveFileRevisionChecked(scope,qualifiedStage,folder,name){!stop()}
                acknowledgedMove(moved)
            }else cloud.moveFileChecked(staged.path,folder,name,plan.bytes,staged.fsId,plan.md5)
        },::active)
    }
    private data class OrdinaryProof(val receipt:NduRemoteReceipt,val revision:com.openlocal.office.core.FgCloudRevision.Selection,val at:Long)
    private fun exactPublicationRevision(cloud:FgTeraboxClient,scope:String,receipt:NduRemoteReceipt,md5:String,
                                         stop:()->Boolean):com.openlocal.office.core.FgCloudRevision.Selection{
        if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
        cloud.requireScope(scope)
        val bound=NexusViewerOriginalPin().bind(scope,receipt.path,receipt.size,null,cloud.selectedFileMetadata(receipt.path))
        bound.requireRetained(scope,receipt.path,receipt.fsId,receipt.size,md5)
        val exact=bound.qualifiedRevision()
        if(receipt.remoteModifiedSeconds>0L)require(exact.modified==
            com.openlocal.office.core.FgCloudRevision.fromProviderSeconds(receipt.remoteModifiedSeconds)){"Publication revision changed"}
        cloud.requireScope(scope)
        if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
        return exact
    }
    private fun proveOrdinaryPublication(context:Context,cloud:FgTeraboxClient,scope:String,receipt:NduRemoteReceipt,
            sha:String,md5:String,stop:()->Boolean,observe:(Long)->Unit={}):OrdinaryProof{
        check(receipt.hashVerified&&receipt.remoteMd5.equals(md5,true)){"Original changed"}
        val revision=exactPublicationRevision(cloud,scope,receipt,md5,stop)
        val exact=receipt.copy(remoteModifiedSeconds=revision.modified/1000L)
        val at=provePrivateV11(context,scope,exact,sha,stop,observe)
        // provePrivateV11 already freshly confirms the exact time-pinned
        // revision before the journal and after newly consumed bytes.
        // The subsequent move/admission independently rechecks it again.
        return OrdinaryProof(exact,revision,at)
    }
    /** Full digest custody may move only on the acknowledged exact same
     * provider revision. A lost response or changed clock must undergo
     * its own final readback; never inherit partial or MD5-only evidence. */
    private fun rebindPublicationMove(context:Context,scope:String,prior:com.openlocal.office.core.FgCloudRevision.Selection,
            moved:com.openlocal.office.core.FgCloudRevision.Selection,sha:String,md5:String,stop:()->Boolean){
        if(moved.modified!=prior.modified||stop())return
        val key=NexusV11Readback.objectKey(scope,prior.objectId,sha)
        NexusPublicationLock.withObjectLock(context.filesDir,"v11-readback",key,{stop()}){
            val file=NexusV11Readback.file(context.noBackupFilesDir,key)
            val from=NexusV11Readback.Identity(scope,prior.path,prior.objectId,prior.modified,prior.size,sha,md5)
            val to=NexusV11Readback.Identity(scope,moved.path,moved.objectId,moved.modified,moved.size,sha,md5)
            NexusV11Readback.Journal(file,from).rebindAcknowledgedMove(to)
        }
    }

    /** The receipt, the signed-link resolution and the final provider check
     * must name one object and one revision, even on an expired-link retry. */
    private fun readPublication(cloud:FgTeraboxClient,scope:String,receipt:NduRemoteReceipt,
                                stop:()->Boolean,verify:(InputStream)->Unit):Long{
        val pin=NexusViewerOriginalPin()
        val md5=checkNotNull(receipt.remoteMd5).lowercase(java.util.Locale.ROOT)
        fun confirm(row:org.json.JSONObject):com.openlocal.office.core.FgCloudRevision.Selection{
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            cloud.requireScope(scope)
            val bound=pin.bind(scope,receipt.path,receipt.size,null,row)
            bound.requireRetained(scope,receipt.path,receipt.fsId,receipt.size,md5)
            if(receipt.remoteModifiedSeconds>0L)check(bound.revision.modified==
                com.openlocal.office.core.FgCloudRevision.fromProviderSeconds(receipt.remoteModifiedSeconds)){
                "Publication revision changed"
            }
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            return bound.qualifiedRevision()
        }
        val revision=confirm(cloud.selectedFileMetadata(receipt.path))
        NexusCloudReadback.recoverStagedOriginal(null,stop,{confirm(cloud.selectedFileMetadata(receipt.path))}){complete,parts->
            val stream=when{
                parts->NexusImageRead.ranges(receipt.size,{
                    if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
                    cloud.requireScope(scope)
                }){offset,length->cloud.readOriginalVerificationRange(revision,offset,length)}
                complete->cloud.openCompleteVerificationStream(receipt.path,revision)
                else->cloud.openPinnedReadback(receipt.path,receipt.size,false,::confirm)
            }
            stream.use(verify)
        }
        if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
        confirm(cloud.selectedFileMetadata(receipt.path))
        return System.currentTimeMillis()
    }
    /** Existing receipt recovery is a read-only operation on the current
     * retained remote location. Do not send an upload or recreate a path
     * that the owner moved after publication. */
    internal fun reverifyRetained(context:Context,uri:Uri,account:NduSettings.UploadAccount,
            retained:NduCloudQueue.RetainedPublication,cancelled:()->Boolean,
            record:(NduRemoteReceipt)->Unit={},oneOff:Long=0L,
            observe:(TransferPhase,Long,Long)->Unit={_,_,_->},edition:EditionLease?=null):NduRemoteReceipt{
        fun stop()=cancelled()||!NduSettings.allowsPass(context,oneOff)||!NduSettings.stillAuthorized(context,account)||
            edition?.current()==false
        val old=retained.remote
        val scope=account.browserScope
        val folder=old.path.substringBeforeLast('/').ifEmpty{"/"}
        return NexusPublicationLock.withObjectLock(context.filesDir,scope,old.path,{stop()}){
            check(!stop()){"Publication authorization changed"}
            val cloud=FgTeraboxClient.forScope(context,scope)
            val actual=NexusCloudOperations.inspect(context,scope,old.path)
            check(actual.fsId==old.fsId&&actual.bytes==old.size&&actual.md5.equals(old.remoteMd5,true)){"Retained remote object changed; original preserved"}
            val commit:(()->NduRemoteReceipt)->NduRemoteReceipt={admit->
                NexusPublicationLock.withFolderLock(context.filesDir,scope,folder,{stop()}){
                    check(!stop()&&edition?.current(true)!=false){"Publication authorization changed"}
                    admit().also{
                        record(it)
                        forgetPrivateV11(context,scope,it.fsId,checkNotNull(it.readbackSha256))
                        if(uri.authority==context.packageName+".library")
                            NexusLocalPublicationProof.forget(context,checkNotNull(it.readbackSha256))
                    }
                }
            }
            if(uri.authority==context.packageName+".library"){
                val sha=uri.lastPathSegment?:error("Missing original identity")
                val exactMedia=edition?.job?.let{it.category in setOf("images","videos")&&it.editionLocation!=null}==true
                val item=if(exactMedia)checkNotNull(edition?.original){"Selected original is unavailable"}
                    else edition?.original?:NexusRegistry(context).find(sha)?:error("Registered original unavailable")
                check(item.sha256==sha)
                certifyRegisteredFinal(context,cloud,scope,item,old,::stop,observe,requirePublication={
                    check(!stop()&&edition?.current(true)!=false){"Publication authorization changed"}
                },commit=commit)
            }else{
                val plan=NduBoundUpload.scan(context,uri,::stop,old.readbackSha256,old.size)
                check(plan.md5.equals(old.remoteMd5,true)){"Retained donor original changed"}
                val proof=proveOrdinaryPublication(context,cloud,scope,old,plan.sha256,plan.md5,::stop){bytes->
                    observe(TransferPhase.FINAL,bytes,plan.bytes)
                }
                context.contentResolver.openInputStream(uri)?.buffered()?.use{
                    NduBoundUpload.verifyStream(it,plan,::stop)
                }?:error("Original unavailable")
                commit{
                    val revision=exactPublicationRevision(cloud,scope,proof.receipt,plan.md5,::stop)
                    require(revision.path==proof.revision.path&&revision.suffix()==proof.revision.suffix())
                    proof.receipt.withReadback(plan.sha256,proof.at)
                }
            }
        }
    }
    /** A final registered original keeps its complete, exact digest witness
     * until both Registry and outbox have committed. Interrupted readback
     * resumes at its saved block boundary. Reuse never changes the original
     * readback time; a new authoritative same-revision metadata observation
     * is required independently on every retry. */
    private fun certifyRegisteredFinal(context:Context,cloud:FgTeraboxClient,scope:String,item:NexusRegistry.Item,
            receipt:NduRemoteReceipt,stop:()->Boolean,observe:(TransferPhase,Long,Long)->Unit,
            requirePublication:()->Unit,commit:(()->NduRemoteReceipt)->NduRemoteReceipt={it()},
            priorLocal:NexusLocalPublicationProof.Witness?=null):NduRemoteReceipt{
        check(receipt.hashVerified&&receipt.size==item.length){"Registered original changed"}
        requirePublication()
        val md5=checkNotNull(receipt.remoteMd5).lowercase(java.util.Locale.ROOT)
        val pin=NexusViewerOriginalPin()
        fun confirm():com.openlocal.office.core.FgCloudRevision.Selection{
            cloud.requireScope(scope)
            if(stop())throw NexusCloudReadback.Stopped()
            val bound=pin.bind(scope,receipt.path,receipt.size,null,cloud.selectedFileMetadata(receipt.path))
            bound.requireRetained(scope,receipt.path,receipt.fsId,receipt.size,md5)
            if(receipt.remoteModifiedSeconds>0L)require(bound.revision.modified==
                com.openlocal.office.core.FgCloudRevision.fromProviderSeconds(receipt.remoteModifiedSeconds))
            return bound.qualifiedRevision()
        }
        val selection=confirm()
        val exact=receipt.copy(remoteModifiedSeconds=selection.modified/1000L)
        val at=provePrivateV11(context,scope,exact,item.sha256,stop){read->observe(TransferPhase.FINAL,read,item.length)}
        // No complete local byte scan belongs inside destination/Registry
        // admission locks. The exact manifest or resumed source digest
        // supplies the independently observed local witness instead.
        requirePublication()
        val localProof=NexusLocalPublicationProof.prepare(context,item,md5,priorLocal,stop)
        return commit{
            requirePublication()
            val current=confirm()
            check(current.path==selection.path&&current.suffix()==selection.suffix()){"Publication revision changed before Registry admission"}
            val metadataVerifiedAt=System.currentTimeMillis()
            NexusRegistry(context).bindRevalidatedReadbackRemote(item,scope,exact.fsId,exact.path,
                exact.size,md5,at,metadataVerifiedAt,localProof)
            exact.withReadback(item.sha256,at)
        }
    }

    /** Donor-owned content URIs retain the same fail-on-conflict publication
     * guarantee as registered Nexus originals. No replacement of user files. */
    internal fun publishDonorScoped(context:Context,client:NduTeraboxClient,uri:Uri,name:String,folder:String,
                account:NduSettings.UploadAccount,cancelled:()->Boolean,progress:(Long,Long)->Unit):NduRemoteReceipt =
        publishDonorRecorded(context,client,uri,name,folder,account,cancelled,progress,{null},{})
    internal fun publishDonorRecorded(context:Context,client:NduTeraboxClient,uri:Uri,name:String,folder:String,
                account:NduSettings.UploadAccount,cancelled:()->Boolean,progress:(Long,Long)->Unit,
                bind:()->Long?,record:(NduRemoteReceipt)->Unit):NduRemoteReceipt{
        fun stop()=cancelled()||!NduSettings.enabled(context)||!NduSettings.cloudOnly(context)||
            !NduSettings.stillAuthorized(context,account)
        val target=NexusCloudOperations.target(folder,NduTeraboxClient.safeFileName(name))
        return NexusPublicationLock.withObjectLock(context.filesDir,account.browserScope,target,{stop()}){
            val folderId=NexusPublicationLock.withFolderLock(context.filesDir,account.browserScope,folder,{stop()}){bind()}
            publishDonorLocked(context,client,uri,name,folder,account,::stop,progress,folderId,record)
        }
    }
    private fun publishDonorLocked(context:Context,client:NduTeraboxClient,uri:Uri,name:String,folder:String,
                account:NduSettings.UploadAccount,stop:()->Boolean,progress:(Long,Long)->Unit,folderId:Long?,
                record:(NduRemoteReceipt)->Unit):NduRemoteReceipt{
        check(!stop()&&uri.scheme=="content"){"Original or account unavailable"}
        val cloud=FgTeraboxClient.forScope(context,account.browserScope)
        val scope=account.browserScope
        fun folderCheck(){
            check(!stop()){"Publication cancelled"}
            cloud.requireScope(scope)
            folderId?.let{check(cloud.directoryIdentity(scope,folder)==it){"Reserved folder changed"}}
        }
        if(folderId==null)NexusPublicationFolders.requireExisting(cloud,scope,folder)
        folderCheck()
        val safeName=NduTeraboxClient.safeFileName(name)
        val plan=com.azrael.pixivdumpsync.NduBoundUpload.scan(context,uri,stop)
        val size=plan.bytes
        val sha=plan.sha256
        fun requireReadable(receipt:NduRemoteReceipt):OrdinaryProof{
            check(!stop()&&receipt.size==size&&receipt.remoteMd5.equals(plan.md5,true)){"Publication cancelled or original changed"}
            cloud.requireScope(scope)
            val proof=proveOrdinaryPublication(context,cloud,scope,receipt,sha,plan.md5,stop)
            // Donor URIs are mutable external grants. Revalidate the
            // entire current source after the potentially slow remote
            // proof, immediately before the exact move/admission.
            context.contentResolver.openInputStream(uri)?.buffered()?.use{
                NduBoundUpload.verifyStream(it,plan,stop)
            }?:error("Original unavailable")
            folderCheck();return proof
        }
        fun commit(proof:OrdinaryProof):NduRemoteReceipt=
            NexusPublicationLock.withFolderLock(context.filesDir,scope,folder,{stop()}){
                folderCheck()
                val revision=exactPublicationRevision(cloud,scope,proof.receipt,plan.md5,stop)
                require(revision.path==proof.revision.path&&revision.suffix()==proof.revision.suffix())
                // Record exactly the proven object while the folder lane is
                // still held, not a preflight receipt or an unchecked path.
                proof.receipt.withReadback(sha,proof.at).also{
                    record(it);forgetPrivateV11(context,scope,it.fsId,sha)
                }
            }
        val existing=client.verifyPinned(plan,safeName,folder,stop)
        if(existing!=null)return commit(requireReadable(existing))
        check(!stop()){"Publication cancelled"}
        val final=NexusPublicationLock.withObjectLock(context.filesDir,"ordinary-publication-stage",scope+"\n"+folder+"\n"+sha,{stop()}){
            val legacyName="nexus-"+sha+"-"+safeName.takeLast(100)
            val stageName=folderId?.let{pinnedStageName(it,sha,safeName)}?:legacyName
            folderCheck()
            val previous=client.verifyPinned(plan,stageName,folder,stop)?:
                if(stageName!=legacyName)client.verifyPinned(plan,legacyName,folder,stop)else null
            val staged=previous?:client.uploadPinned(context,uri,stageName,folder,account.scope,plan,stop,progress,folderId,safeName,::folderCheck)
            check(staged.size==size&&staged.fsId>0&&staged.hashVerified){"Remote donor bytes require matching hash evidence"}
            val stage=requireReadable(staged)
            NexusPublicationLock.withFolderLocks(context.filesDir,scope,listOf(folder,staged.path.substringBeforeLast('/').ifEmpty{"/"}),{stop()}){
                folderCheck()
                finishMove(client,cloud,staged,plan,folder,safeName,scope,stop,::folderCheck,
                    qualifiedStage=stage.revision,acknowledgedMove={moved->
                        rebindPublicationMove(context,scope,stage.revision,moved,sha,plan.md5,stop)
                    })
            }
        }
        check(final.size==size&&final.hashVerified){"Remote donor original hash unverified"}
        return commit(requireReadable(final))
    }
    /** Revision 11's ordinary bytes route. The long source scan, multipart
     * transmission and complete remote readback occupy only the exact
     * destination object lock. Folder coordination protects the brief final
     * move and metadata/admission transaction, not unrelated uploads. */
    internal fun publishPrivateV11(context:Context,account:NduSettings.UploadAccount,file:java.io.File,
            sha:String,name:String,folder:String,folderId:Long,cancelled:()->Boolean,
            recovering:Boolean=true,preparedPlan:NduBoundUpload.Plan?=null,
            record:(NduRemoteReceipt)->Unit):NduRemoteReceipt{
        val cloud=FgTeraboxClient.forScope(context,account.browserScope)
        val client=NduTeraboxClient.forAccount(context,account)
        fun stop()=cancelled()||!NduSettings.allowsPass(context,0L)||!NduSettings.stillAuthorized(context,account)
        fun active(){
            if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Publication stopped")
            cloud.requireScope(account.browserScope)
            check(cloud.directoryIdentity(account.browserScope,folder)==folderId){"Reserved TeraBox folder was replaced or moved"}
        }
        require(file.isFile&&file.canonicalFile==file&&folderId>0&&sha.matches(Regex("[0-9a-f]{64}")))
        val bytes=file.length();require(bytes in 1..NduBoundUpload.MAX_SOURCE_BYTES)
        val safeName=NduTeraboxClient.safeFileName(name)
        val plan=preparedPlan?.also{require(it.bytes==bytes&&it.sha256==sha)}?:
            file.inputStream().buffered().use{NduBoundUpload.scan(it,bytes,NduTeraboxClient.chunkSizeFor(bytes),::stop,sha)}
        val target=NexusCloudOperations.target(folder,safeName)
        return NexusPublicationLock.withObjectLock(context.filesDir,account.browserScope,target,{stop()}){
            active();client.connect()
            // Exact final/path and content, never a filename-only hit.
            // Fresh delivery has had an exact collision/absence check
            // and cannot have issued its own mutation. Avoid the read-after-
            // write settling delays on a merely absent final/stage. A
            // recovering delivery retains full uncertainty reconciliation.
            val existing=client.verifyPinned(plan,safeName,folder,::stop,settle=recovering)
            val final=if(existing!=null)existing else{
                val stageName=pinnedStageName(folderId,sha,safeName)
                val staged=client.verifyPinned(plan,stageName,folder,::stop,settle=recovering)
                    ?:client.uploadPinned(context,Uri.fromFile(file),stageName,folder,account.scope,plan,::stop,{_,_->},folderId,safeName,
                        ::active,{active();require(file.isFile&&file.canonicalFile==file&&file.length()==bytes);file.inputStream()})
                check(staged.size==bytes&&staged.fsId>0&&staged.hashVerified&&staged.remoteMd5.equals(plan.md5,true))
                // Stage must be proved before move, while other files in
                // the same folder can independently upload.
                val stagePin=NexusViewerOriginalPin().bind(account.browserScope,staged.path,staged.size,null,cloud.selectedFileMetadata(staged.path))
                stagePin.requireRetained(account.browserScope,staged.path,staged.fsId,staged.size,plan.md5)
                val exactStage=stagePin.qualifiedRevision()
                provePrivateV11(context,account.browserScope,staged.copy(remoteModifiedSeconds=exactStage.modified/1000L),sha,::stop)
                NexusPublicationLock.withFolderLock(context.filesDir,account.browserScope,folder,{stop()}){
                    active()
                    finishMove(client,cloud,staged,plan,folder,safeName,account.browserScope,::stop,::active,
                        qualifiedStage=exactStage,acknowledgedMove={moved->
                            // A move with an unchanged clock, object and MD5
                            // is an exact metadata-only relocation. Preserve
                            // the completed stage witness under the new path
                            // before releasing this operation's folder lock.
                            // Any failure falls back to actual final readback.
                            if(moved.modified==exactStage.modified&&!stop()){
                                val readbackKey=NexusV11Readback.objectKey(account.browserScope,exactStage.objectId,sha)
                                NexusPublicationLock.withObjectLock(context.filesDir,"v11-readback",readbackKey,{stop()}){
                                    val file=NexusV11Readback.file(context.noBackupFilesDir,readbackKey)
                                    val source=NexusV11Readback.Identity(account.browserScope,exactStage.path,
                                        exactStage.objectId,exactStage.modified,exactStage.size,sha,plan.md5)
                                    val target=NexusV11Readback.Identity(account.browserScope,moved.path,
                                        moved.objectId,moved.modified,moved.size,sha,plan.md5)
                                    // Final provePrivateV11 still performs a
                                    // fresh metadata confirmation against
                                    // this exact transferred witness.
                                    NexusV11Readback.Journal(file,source).rebindAcknowledgedMove(target)
                                }
                            }
                        })
                }
            }
            val selectedRow=cloud.selectedFileMetadata(final.path)
            val selected=NexusViewerOriginalPin().bind(account.browserScope,final.path,final.size,null,selectedRow)
            selected.requireRetained(account.browserScope,final.path,final.fsId,final.size,plan.md5)
            val exactFinal=final.copy(remoteModifiedSeconds=selectedRow.getLong("server_mtime"))
            require(exactFinal.remoteModifiedSeconds>0L)
            val at=provePrivateV11(context,account.browserScope,exactFinal,sha,::stop)
            NexusPublicationLock.withFolderLock(context.filesDir,account.browserScope,folder,{stop()}){
                active()
                // Recheck the exact final revision after the byte readback
                // but before making it visible to the shared Library.
                val row=cloud.selectedFileMetadata(final.path)
                val bound=NexusViewerOriginalPin().bind(account.browserScope,final.path,final.size,null,row)
                bound.requireRetained(account.browserScope,final.path,final.fsId,final.size,plan.md5)
                check(bound.revision.modified==
                    com.openlocal.office.core.FgCloudRevision.fromProviderSeconds(exactFinal.remoteModifiedSeconds))
                check(!stop())
                final.copy(remoteModifiedSeconds=row.getLong("server_mtime")).withReadback(sha,at).also{
                    record(it)
                    forgetPrivateV11(context,account.browserScope,it.fsId,sha)
                }
            }
        }
    }

    /** Resume the actual whole SHA-256 and MD5 for the same account/object/
     * revision across Android wake windows. The private journal contains no
     * original bytes. Every resumed transport is offset- and revision-pinned,
     * and a completed witness requires full coverage and current metadata. */
    internal fun provePrivateV11(context:Context,scope:String,receipt:NduRemoteReceipt,sha:String,stop:()->Boolean,
            observe:(Long)->Unit={}):Long{
        val cloud=FgTeraboxClient.forScope(context,scope)
        val pin=NexusViewerOriginalPin()
        val md5=checkNotNull(receipt.remoteMd5).lowercase(java.util.Locale.ROOT)
        val key=NexusV11Readback.objectKey(scope,receipt.fsId,sha)
        fun active(){if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped();cloud.requireScope(scope)}
        return NexusPublicationLock.withObjectLock(context.filesDir,"v11-readback",key,{stop()}){
            fun confirm(row:org.json.JSONObject):com.openlocal.office.core.FgCloudRevision.Selection{
                active()
                val bound=pin.bind(scope,receipt.path,receipt.size,null,row)
                bound.requireRetained(scope,receipt.path,receipt.fsId,receipt.size,md5)
                if(receipt.remoteModifiedSeconds>0L)check(bound.revision.modified==
                    com.openlocal.office.core.FgCloudRevision.fromProviderSeconds(receipt.remoteModifiedSeconds)){
                    "Publication revision changed"
                }
                active();return bound.qualifiedRevision()
            }
            val revision=confirm(cloud.selectedFileMetadata(receipt.path))
            val identity=NexusV11Readback.Identity(scope,receipt.path,receipt.fsId,revision.modified,receipt.size,sha,md5)
            val journal=NexusV11Readback.Journal(NexusV11Readback.file(context.noBackupFilesDir,key),identity)
            fun current(){confirm(cloud.selectedFileMetadata(receipt.path))}
            NexusCloudReadback.recoverBoundedOriginal(stop,::current){complete,parts->
                journal.verify({cloud.requireScope(scope);stop()},::current,observe){offset->
                    active()
                    when{
                        parts||complete&&offset>0L->NexusImageRead.ranges(receipt.size-offset,::active){position,length->
                            cloud.readOriginalVerificationRange(revision,offset+position,length)
                        }
                        complete->cloud.openCompleteVerificationStream(receipt.path,revision)
                        offset==0L->cloud.openPinnedReadback(receipt.path,receipt.size,false,::confirm)
                        else->cloud.openRangeStream(receipt.path,offset,receipt.size,revision)
                    }
                }
            }
        }
    }
    /** Compact progress is only needed until the verified stage has moved or
     * the final receipt is durably admitted. Failure to reclaim this tiny
     * private witness cannot revoke an already committed publication. */
    internal fun forgetPrivateV11(context:Context,scope:String,id:Long,sha:String){
        runCatching{
            val key=NexusV11Readback.objectKey(scope,id,sha)
            val file=NexusV11Readback.file(context.noBackupFilesDir,key)
            val pending=java.io.File(file.parentFile,file.name+".new")
            if(!file.exists()&&!pending.exists())return@runCatching
            // The caller may already own the delivery lock, never acquire a
            // destination lock while holding this readback-only lock.
            val started=System.nanoTime()
            NexusPublicationLock.withObjectLock(context.filesDir,"v11-readback",key,{
                Thread.currentThread().isInterrupted||System.nanoTime()-started>=1_000_000_000L
            }){
                if(file.isFile)file.delete()
                if(pending.isFile&&pending.canonicalFile==pending)pending.delete()
                Unit
            }
        }
    }

    /** Only the exact retained remote original may be restored into a new
     * temporary working file. Failed transport attempts truncate their
     * private stage, never append uncertain bytes to an assembled book. */
    internal fun restorePrivateV11(context:Context,scope:String,receipt:NduRemoteReceipt,sha:String,destination:java.io.File,
                                   stop:()->Boolean):java.io.File{
        val cloud=FgTeraboxClient.forScope(context,scope)
        require(destination.canonicalFile==destination&&!destination.exists())
        val stage=java.io.File(destination.parentFile,destination.name+".restore-"+java.util.UUID.randomUUID())
        require(stage.canonicalFile==stage&&stage.createNewFile())
        try{
            readPublication(cloud,scope,receipt,stop){input->
                stage.outputStream().use{output->
                    val actual=NexusCloudReadback.read(input,receipt.size,checkNotNull(receipt.remoteMd5),output,stop){}
                    if(actual!=sha)throw NexusCloudReadback.ChecksumMismatch("Retained original differs from verified publication")
                    output.fd.sync()
                }
            }
            require(stage.length()==receipt.size&&!destination.exists()&&stage.renameTo(destination))
            return destination
        }finally{if(stage.exists())stage.delete()}
    }

}
