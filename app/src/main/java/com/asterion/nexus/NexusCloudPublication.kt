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
import java.io.InputStream

internal class ArtworkIngressDeferred(message:String,val retryAfterPublication:Boolean=false):java.io.IOException(message)
internal class GalleryDestinationDeferred(message:String,cause:Throwable?=null):java.io.IOException(message,cause)
internal class SavedTeraBoxBindingChanged:java.io.IOException("Saved TeraBox download account needs review")

/** Reuse the donor's durable upload ledger and verified remote receipts.
 * Local originals are retained until a separate, owner-approved cleanup policy.
 */
object NexusCloudPublication {
    private const val PREF="nexus_cloud_binding"
    internal fun retainedBinding(context:Context):Boolean =
        context.getSharedPreferences(PREF,0).let{it.contains("browser")||it.contains("upload")}
    fun canPublish(context:Context):Boolean{
        if(!NduSettings.enabled(context)||!NduSettings.cloudOnly(context))return false
        val scope=NduSettings.currentAccountScope(context)
        val binding=context.getSharedPreferences(PREF,0)
        val browser=binding.getString("browser",null).orEmpty()
        return scope.isNotBlank()&&browser.isNotBlank()&&binding.getString("upload",null)==scope&&
            runCatching{FgTeraboxClient.forScope(context,browser).requireScope(browser)}.isSuccess
    }
    fun publicationScope(context:Context):String=if(canPublish(context))context.getSharedPreferences(PREF,0).getString("browser","").orEmpty() else ""
    internal fun uploadScope(context:Context):String?=
        NduSettings.currentAccountScope(context).takeIf{canPublish(context)}
    /** Existing explicit upload binding, including a temporarily disconnected
     * destination. A browsing-only reconnect is not a new upload selection. */
    @Synchronized internal fun directDestination(context:Context):String?{
        if(!NduSettings.enabled(context)||!NduSettings.cloudOnly(context))return null
        val binding=context.getSharedPreferences(PREF,0)
        val selected=NduSettings.currentAccountScope(context)
        val browser=binding.getString("browser",null)?:return null
        return selected.takeIf{it.isNotBlank()&&it==binding.getString("upload",null)&&
            NduSettings.uploadAccount(context,browser)?.scope==it}
    }
    /** Snapshot only the existing account and explicit folder choice when
     * the owner queues a video or comic. The transfer worker must still revalidate
     * account authority and the live folder identity. */
    internal fun videoDestination(context:Context)=acquisitionDestination(context,"videos")
    @Synchronized internal fun acquisitionDestination(context:Context,category:String):Pair<String,String?>?{
        require(category=="videos"||category=="comics"||category=="books")
        if(!NduSettings.enabled(context))return null
        val selected=NduSettings.currentAccountScope(context)
        val binding=context.getSharedPreferences(PREF,0)
        val browser=binding.getString("browser",null)?.takeIf{it.isNotBlank()}?:return null
        if(!selected.matches(Regex("[0-9a-f-]{36}"))||!browser.matches(Regex("[0-9a-f-]{36}"))||
            binding.getString("upload",null)!=selected)return null
        return selected to NexusPublicationFolders.configured(context,browser,category)
    }
    fun hasUploadAccount(context:Context,scope:String):Boolean=NduSettings.hasAccount(context,scope)
    @Synchronized fun addAccount(context:Context,label:String,input:String,firstOnly:Boolean=false):FgTeraboxClient.Account{
        if(firstOnly)check(NexusCloudAccess(context.applicationContext,true).read().uploadChoice()==
            NexusCloudAccess.UploadChoice.CONNECT_FIRST){"Account list changed"}
        val token=NduSettings.parseNdus(input)
        // A valid reading session must not be rejected by an unrelated upload bootstrap.
        // Reuse an existing account namespace when the encrypted vault has this credential.
        val known=FgTeraboxClient.accounts(context).firstOrNull{
            NduSettings.uploadAccount(context,it.scope)?.token==token
        }
        if(known!=null){
            FgTeraboxClient.forScope(context,known.scope).listPage("/",1)
            return known
        }
        // Explicit cookie syntax preserves opaque token padding such as "=".
        val account=FgTeraboxClient.addAccount(context,label,"ndus="+token)
        NduSettings.saveAccount(context,account.scope,token)
        return account
    }
    /** Repair the legacy browser-only case on an explicit upload/destination
     * request. Use the existing exact account's credential inside the app;
     * never request a second login, change the destination, enable automatic
     * saving, or adopt an ambiguous historical upload namespace. */
    @Synchronized internal fun reuseSingleBrowserForUpload(context:Context,shown:NexusCloudAccess.Snapshot,
            stopped:()->Boolean={false}){
        check(!stopped()&&!Thread.currentThread().isInterrupted&&shown.reusableSingleBrowser()&&com.azrael.pixivdumpsync.AppPower.enabled(context))
        val directory=NexusCloudAccess(context.applicationContext,true)
        check(shown.sameDownloadSettings(directory.read()))
        val scope=shown.accounts.single().scope
        val cloud=FgTeraboxClient.forScope(context,scope)
        val power=com.azrael.pixivdumpsync.AppPower.ticket(context)
        val proof=cloud.prepareRenewal(scope,null)
        proof.verifySavedPublisher{token->
            NduTeraboxClient(token,NduSettings.domain(context)).verifyRenewal(proof)
        }
        synchronized(NduSettings){
            check(!stopped()&&!Thread.currentThread().isInterrupted&&shown.sameDownloadSettings(directory.read())&&
                com.azrael.pixivdumpsync.AppPower.current(context,power)&&!NduSettings.hasAccount(context,scope))
            // Lock settings before the browser fence, matching renewal's
            // established lock ordering. Preserve an exact legacy outbox ID.
            proof.retainSavedPublisher{token->
                val legacy=NduSettings.session(context)
                val binding=context.getSharedPreferences(PREF,0)
                val oldBrowser=binding.getString("browser",null)
                val oldUpload=binding.getString("upload",null)
                val upload=when{
                    !oldBrowser.isNullOrBlank()||!oldUpload.isNullOrBlank()->{
                        check(oldBrowser==scope&&legacy!=null&&legacy.scope==oldUpload&&legacy.token==token){
                            "Previous download account needs reconciliation"
                        }
                        legacy.scope
                    }
                    legacy!=null->{
                        check(legacy.token==token){"Previous upload session belongs to another account"}
                        legacy.scope
                    }
                    else->{
                        check(!shown.previousUpload){"Previous upload account needs reconciliation"}
                        scope
                    }
                }
                NduSettings.saveAccount(context,scope,token,upload)
            }
        }
        val retained=NduSettings.uploadAccount(context,scope)?:error("The verified upload session was not retained")
        check(NduSettings.stillAuthorized(context,retained)&&cloud.sameAuthorizedSession(scope,retained.token))
    }

    /** A stale confirmation cannot revoke uploads approved under a newer
     * policy or another destination. This is the existing global stop, not
     * a per-account toggle and not a deletion or a sign-out. */
    @Synchronized internal fun stopAutomatic(context:Context,expectedBrowser:String,expectedPolicy:Long){
        synchronized(NduSettings){
            check(NduSettings.enabled(context)&&expectedPolicy==NduSettings.policyEpoch(context)&&
                publicationScope(context)==expectedBrowser)
            NduSettings.setEnabled(context,false)
        }
    }
    @Synchronized fun selectAccount(context:Context,browserScope:String,expectedActive:String?=null){
        selectAccount(context,browserScope,expectedActive,NduSettings.policyEpoch(context))
    }
    @Synchronized internal fun selectAccount(context:Context,browserScope:String,expectedActive:String?,
                                               expectedPolicy:Long){
        val browser=FgTeraboxClient.forScope(context,browserScope)
        val account=NduSettings.uploadAccount(context,browserScope)?:error("Account upload session unavailable")
        fun current(){
            check(expectedPolicy>0L&&NduSettings.policyEpoch(context)==expectedPolicy){"Saving settings changed"}
            check(expectedActive==null||expectedActive==publicationScope(context)){"Download destination changed"}
            check(NduSettings.stillAuthorized(context,account)&&
                NduSettings.browserForReceipt(context,account.scope)==browserScope&&
                browser.sameAuthorizedSession(browserScope,account.token)){"Account binding needs review"}
        }
        // A stale account sheet must not replace a more recent selection.
        current()
        browser.checkSavedBrowseRoot(browserScope)
        NduTeraboxClient(account.token,account.host).verifyAccountAccess()
        current()
        val binding=context.getSharedPreferences(PREF,0)
        // Keep the previous binding intact until the validated new account
        // is installed. While slots differ, canPublish fails closed.
        val oldBrowser=binding.getString("browser",null)
        val oldUpload=binding.getString("upload",null)
        if(!oldBrowser.isNullOrBlank()&&!oldUpload.isNullOrBlank())
            NexusPublicationFolders.migrateLegacy(context,oldBrowser,oldUpload)
        // A simultaneous global stop must win against an older confirmation,
        // including when both screens show no currently active destination.
        // Do not keep the settings lock during the provider connection.
        synchronized(NduSettings){
            current()
            val uploadScope=NduSettings.activateAccount(context,browserScope)
            if(!binding.edit().putString("upload",uploadScope).putString("browser",browserScope).commit()){
                if(!oldBrowser.isNullOrBlank())NduSettings.activateAccount(context,oldBrowser)
                error("Account binding failed")
            }
            NduSettings.setEnabled(context,true)
        }
        NduUploadEngine.reconsiderUnassigned()
        NduCloudScheduler.requestImmediate(context)
        NexusLearningCloudArchive.scheduleAll(context)
    }
    @Synchronized fun connect(context:Context,cloud:FgTeraboxClient,input:String){
        val token=NduSettings.parseNdus(input)
        val uploader=NduTeraboxClient(token,NduSettings.domain(context))
        uploader.connect()
        // The same authorized account powers browsing and publication.
        val binding=context.getSharedPreferences(PREF,0)
        binding.edit().clear().commit()
        check(cloud.setCookie("ndus="+token)){"Unable to persist browsing session"}
        cloud.listPage("/",1)
        NduSettings.save(context,token)
        NduSettings.saveAccount(context,cloud.metadataScope(),token,NduSettings.accountScope(context))
        check(binding.edit().putString("upload",NduSettings.accountScope(context))
            .putString("browser",cloud.metadataScope()).commit()){"Account binding not saved"}
        NduSettings.setEnabled(context,true)
        NduUploadEngine.reconsiderUnassigned()
        NduCloudScheduler.requestImmediate(context)
        NexusLearningCloudArchive.scheduleAll(context)
    }
    /** Reconnect is never enrollment or account selection. Verify the old
     * account and both provider views first. An expired, unbound legacy slot
     * cannot be matched on a path or label and stays held for review. */
    internal fun renewAccount(context:Context,browserScope:String,input:String,
            expectedUpload:String,requireSavingProof:Boolean=false):FgTeraboxClient.Account{
        val publication=expectedUpload.isNotEmpty()
        if(requireSavingProof&&!publication)throw SavedTeraBoxBindingChanged()
        val cloud=FgTeraboxClient.forScope(context,browserScope)
        val account=FgTeraboxClient.accounts(context).singleOrNull{it.scope==browserScope}
            ?:throw SavedTeraBoxBindingChanged()
        val supplied=input.takeIf{it.isNotBlank()}?.let(NduSettings::parseNdus)
        // Provider proof may take multiple network requests. Do not hold
        // the publication monitor which also protects read-only destination
        // snapshots used by normal Downloads and Library actions.
        val lease=synchronized(this){
            if(publication!=hasUploadAccount(context,browserScope))throw SavedTeraBoxBindingChanged()
            if(!publication)null else NduSettings.uploadAccounts(context).singleOrNull{it.browserScope==browserScope}
                ?.takeIf{it.scope==expectedUpload&&cloud.sameAuthorizedSession(browserScope,it.token)}
                ?:throw SavedTeraBoxBindingChanged()
        }
        val token=supplied?:lease?.token
        val change=cloud.prepareRenewal(browserScope,token)
        val writerVerified=if(lease==null)false else try{
            NduTeraboxClient(checkNotNull(token),lease.host).verifyRenewal(change)
            true
        }catch(failure:Exception){
            // A lookup of the existing credential proved live browsing.
            // A failed independent writer check neither revokes that read
            // nor authorizes clearing upload holds. Rotation still requires
            // both views to authenticate the exact replacement.
            if(requireSavingProof||change.changesCredential()||failure !is java.io.IOException||
                (failure is java.io.InterruptedIOException&&failure !is java.net.SocketTimeoutException)||
                Thread.currentThread().isInterrupted)throw failure
            false
        }
        val renewed=synchronized(this){
            if(publication!=hasUploadAccount(context,browserScope))throw SavedTeraBoxBindingChanged()
            if(lease==null||!writerVerified){
                if(lease!=null){
                    check(!change.changesCredential()&&NduSettings.stillAuthorized(context,lease)&&
                        cloud.sameAuthorizedSession(browserScope,lease.token))
                }
                // Validate unchanged browsing access without rotating or
                // acknowledging a writer lease that was not verified.
                change.install()
                null
            }else{
                if(!NduSettings.stillAuthorized(context,lease))throw SavedTeraBoxBindingChanged()
                NduSettings.renewAuthorized(context,lease,checkNotNull(token),change)
                val renewed=NduSettings.uploadAccount(context,browserScope)
                check(renewed!=null&&renewed.scope==lease.scope&&renewed.host==lease.host&&
                    NduSettings.stillAuthorized(context,renewed)&&cloud.sameAuthorizedSession(browserScope,renewed.token))
                renewed
            }
        }
        if(renewed!=null){
            // Credentials are already committed. A temporary ledger or
            // Android scheduling problem must not report sign-in failure.
            runCatching{NduSettings.acknowledgeVerifiedSession(context,renewed)}
            NduUploadEngine.reconsiderUnassigned()
            // No account selection, replay of completed jobs, pausing
            // changes, or bypass of the existing power and consent gates.
            runCatching{NduCloudScheduler.requestImmediate(context)}
            runCatching{DirectDownloadRetry.destinationAvailable(context,renewed)}
        }
        cloud.requireScope(browserScope)
        runCatching{NexusArtworkCatalogBridge.onVerifiedBrowseRenewal(context,browserScope)}
        // The root has been verified on this exact account. A persisted
        // catalogue login warning must not immediately ask to reconnect again.
        runCatching{
            com.openlocal.office.core.FgTeraboxSearchIndex(context,cloud,browserScope,null).use{
                it.clearVerifiedBrowseLoginWarning()
            }
        }
        // Scoped previews and saved rows should not retain an expired
        // access result after the same account has been verified again.
        com.azrael.pixivdumpsync.DownloadStateSignals.previewAccessChanged(context)
        com.azrael.pixivdumpsync.DownloadStateSignals.changed(context)
        return account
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
            if(item.sourceKind!="nexus-translation"&&registry.publicationEdition(item.sha256)!=0L)return@withArtworkIntakeLock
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
            if(item.sourceKind=="nexus-comic-release")return@withArtworkIntakeLock
            val book=item.takeIf{it.sourceKind=="nexus-translation"}
            if(book!=null){
                if(targetUploadScope(context,book)!=scope)return@withArtworkIntakeLock
                queue.approvedBook(scope,key,book.displayName,book.locationId,registry.publicationEdition(book.sha256)==book.locationId)
            }
            if(!assigned)queue.enqueueScoped(category,item.displayName,uri,scope,route?.destination,route?.folderObject,
                editionLocation=book?.locationId?:route?.folderObject?.let{item.locationId})
            if(route!=null)registry.markGalleryRouteQueued(route,item.locationId)
            if(item.sourceKind=="downloader-direct")registry.confirmDirectObligation(item)
        }
    }

    private fun category(item:NexusRegistry.Item):String=when{
        item.sourceKind=="nexus-extraction-folder"->"originals"
        item.sourceKind==com.asterion.videoflow.VideoPublication.KIND->"videos"
        item.sourceKind==com.azrael.pixivdumpsync.ChapterPublication.KIND->"comics"
        item.sourceKind==com.azrael.pixivdumpsync.NovelPublication.KIND->"books"
        item.sourceKind.startsWith("downloader/")->item.sourceKind.substringAfter('/')
        item.sourceKind=="nexus-comic"->"comics"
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
            throw GalleryDestinationDeferred("Reconnect the original TeraBox account before retrying this selection")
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
        if(item.sourceKind in setOf(NexusPhoneUpload.KIND,NexusBookAssembly.KIND,"nexus-comic-release","nexus-extraction-folder","device-direct","torrent-local",
                "nexus-comic",com.azrael.pixivdumpsync.ChapterPublication.KIND,
                "nexus-novel",com.azrael.pixivdumpsync.NovelPublication.LOCAL,
                com.azrael.pixivdumpsync.NovelPublication.KIND))return null
        if(item.sourceKind!="nexus-translation"){
            recordedUploadScope(item)?.let{return it}
            // A browsing reconnect or later upload selection is not a
            // retroactive grant over any unassigned legacy acquisition.
            // Already recorded NDU obligations remain independently bound.
            if(item.sourceKind.startsWith("downloader/")||item.sourceKind=="downloader-direct")return null
            return uploadScope(context)
        }
        if(!NduSettings.enabled(context)||!isProse(item.mime))return null
        val registry=NexusRegistry(context)
        if(!registry.hasTranslationSource(item.sha256))return null
        val sourceAccounts=registry.translationSourceAccounts(item.sha256)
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
        "nexus-translation","nexus-extraction","nexus-extraction-folder","office-edit","pdf-edit","nexus-artwork","nexus-geometry","nexus-sound")
    fun enqueueIfConnected(context:Context,item:NexusRegistry.Item):Boolean=withArtworkIntakeLock(context){
        // This intake must never follow an automatic category mapping.
        if(item.sourceKind==NexusPhoneUpload.KIND||item.sourceKind=="nexus-comic-release"||item.sourceKind==NexusBookAssembly.KIND)return@withArtworkIntakeLock false
        if(item.sourceKind=="nexus-extraction-folder"||
            item.sourceKind==com.asterion.videoflow.VideoPublication.KIND||
            item.sourceKind==com.azrael.pixivdumpsync.ChapterPublication.KIND||
            item.sourceKind==com.azrael.pixivdumpsync.NovelPublication.KIND||
            item.sourceKind==com.azrael.pixivdumpsync.NovelPublication.LOCAL)return@withArtworkIntakeLock false
        val registry=NexusRegistry(context)
        if(item.sourceKind!="nexus-translation"&&registry.publicationEdition(item.sha256)!=0L)return@withArtworkIntakeLock false
        if(item.sourceKind=="downloader-direct"&&!registry.directReady(item))return@withArtworkIntakeLock false
        val route=registry.galleryRouteForLocation(item.locationId)
        val uri=NexusLibraryProvider.uriFor(context,item.sha256)
        runCatching{
            NduCloudQueue(context).use{queue->
                val book=item.takeIf{it.sourceKind=="nexus-translation"}
                val approved=if(book==null)null else (targetUploadScope(context,book)?:return@withArtworkIntakeLock false)
                // A recovered derivative is not a new account selection.
                // Keep its exact content/category/name obligations, including
                // paused or temporarily disconnected destinations.
                val prior=if(route==null&&independentEdition(item))
                    queue.publicationScopes(uri.toString(),category(item),item.displayName) else emptyList()
                if(prior.isNotEmpty()){
                    if(book!=null){
                        if(approved==null||approved !in prior)return@withArtworkIntakeLock false
                        queue.approvedBook(approved,uri.toString(),book.displayName,book.locationId,
                            registry.publicationEdition(book.sha256)==book.locationId)
                    }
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
            NduCloudScheduler.requestImmediate(context)
            true
        }.onFailure{
            NduUploadEngine.reconsiderUnassigned()
            runCatching{NduCloudScheduler.requestAfter(context,30_000L)}
        }.getOrDefault(false)
    }
    fun status(context:Context,item:NexusRegistry.Item):String{
        if(item.sourceKind=="nexus-comic-release")return "Local comic release · direct transfers are in Upload history"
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
            "nexus-assembly","nexus-video-edit"->
                category==NexusPhoneUpload.CATEGORY&&bound==location&&unique==0L&&
                    mime=="video/mp4"&&sourceName.endsWith(".mp4",true)&&remoteName.endsWith(".mp4",true)
            NexusBookAssembly.KIND->category==NexusPhoneUpload.CATEGORY&&bound==location&&unique==0L&&
                ((mime=="application/zip"&&sourceName.endsWith(".zip",true)&&remoteName.endsWith(".zip",true))||
                 (mime=="application/epub+zip"&&sourceName.endsWith(".epub",true)&&remoteName.endsWith(".epub",true)))
            "nexus-comic-release"->category==NexusPhoneUpload.CATEGORY&&bound==location&&
                mime=="application/vnd.comicbook+zip"&&remoteName.endsWith(".cbz",true)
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
        return EditionLease(job,original){
            val selected=registry.findLocation(id,sha)
            selected!=null&&(!phone||original!=null&&NexusRegistry.sameDeviceChoice(original,selected)&&
                (retained!=null||registry.localPresent(selected)))&&
                uri==NexusLibraryProvider.uriFor(context,sha)&&job.accountScope==account.scope&&
                editionRoute(selected.sourceKind,selected.mime,job.category,selected.locationId,job.editionLocation,
                    registry.publicationEdition(sha),selected.displayName,job.name)&&
                when(selected.sourceKind){
                    // Don't resolve another location with these bytes. A
                    // missing local original or invalidated direct index
                    // receipt puts this one request on hold.
                    "document","torrent-local","device-direct"->registry.phoneUploadSource(selected)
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
        return NexusPublicationLock.withFolderLock(context.filesDir,account.browserScope,folder,{stop()}){
            val id=bind()
            check(destinationFolderId==null||id==destinationFolderId){"Reserved folder changed"}
            publishRegisteredLocked(context,client,uri,name,folder,account,::stop,progress,id,phoneSource,observe,edition).also(record)
        }
    }
    internal fun pinnedStageName(folderId:Long,sha:String,name:String):String{
        return com.azrael.pixivdumpsync.NduBoundUpload.folderStageName(folderId,sha,name)
    }
    private fun publishRegisteredLocked(context:Context,client:NduTeraboxClient,uri:Uri,name:String,folder:String,
                account:NduSettings.UploadAccount,stop:()->Boolean,progress:(Long,Long)->Unit,
                destinationFolderId:Long?,phoneSource:Boolean,observe:(TransferPhase,Long,Long)->Unit,edition:EditionLease?):NduRemoteReceipt{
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
        // Scan the retained local source exactly once before negotiating.
        // SHA-256, MD5, per-part digests, length and EOF are established in
        // that single pass. Multipart transfer still verifies every part
        // against the manifest; an edited or replaced source cannot pass.
        val localPlan=if(local){
            require(item.length in 1..NduBoundUpload.MAX_SOURCE_BYTES)
            retainedOriginal().buffered().use{
                observe(TransferPhase.SOURCE,0L,item.length)
                NduBoundUpload.scan(it,item.length,NduTeraboxClient.chunkSizeFor(item.length),stop,item.sha256){bytes->
                    observe(TransferPhase.SOURCE,bytes,item.length)
                }
            }
        }else null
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
            val existing=client.remoteOriginalReceipt(NexusCloudOperations.target(folder,safeName))
            if(existing!=null){
                val at=verifyKnownOriginal(cloud,account.browserScope,existing,item.sha256,item.length,stop,observe)
                folderCheck()
                recordLocation(context,item,account.browserScope,existing,at)
                return existing.withReadback(item.sha256,at)
            }
        }
        // An evicted shared location may only reverify this exact final.
        // Never reopen the digest URI's same-byte Library aliases for upload.
        val plan=localPlan?:if(privateSource)throw IllegalStateException("Selected private original is unavailable")
            else NduBoundUpload.scan(context,uri,stop,item.sha256,item.length){bytes,total->
                observe(TransferPhase.SOURCE,bytes,total)
            }
        // On retry, credit a pre-existing final path only if its actual
        // remote whole-file hash matches the original.
        val reviewedFinal:(()->Unit)?=if(phoneSource)::folderCheck else null
        val existing=client.verifyPinned(plan,safeName,folder,stop,settle=false,reviewedPhoneName=reviewedFinal)
        if(existing?.hashVerified==true){
            val verifiedAt=verifyRemoteBytes(cloud,account.browserScope,existing,plan,stop,observe)
            folderCheck()
            recordLocation(context,item,account.browserScope,existing,verifiedAt)
            return existing.withReadback(plan.sha256,verifiedAt)
        }
        check(!stop()){"Publication cancelled"}
        val browserScope=account.browserScope
        check(!stop()){"Cloud account authorization changed"}
        NexusPublicationFolders.requireExisting(cloud,browserScope,folder)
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
                destinationFolderId,safeName,::folderCheck,if(localPlan!=null) ::retainedOriginal else null,sharedVideoKey)}
        check(staged.size==item.length&&staged.fsId>0&&staged.hashVerified&&staged.remoteMd5.equals(plan.md5,true)){"Remote staging identity/length mismatch"}
        // A provider MD5 receipt cannot admit a move of unproven bytes.
        verifyRemoteBytes(cloud,browserScope,staged,plan,stop,observe,TransferPhase.STAGE)
        val final=finishMove(client,cloud,staged,plan,folder,safeName,browserScope,stop,::folderCheck,reviewedFinal)
        check(final.hashVerified){"Remote final checksum is unavailable"}
        val verifiedAt=verifyRemoteBytes(cloud,account.browserScope,final,plan,stop,observe)
        folderCheck()
        recordLocation(context,item,account.browserScope,final,verifiedAt)
        return final.withReadback(plan.sha256,verifiedAt)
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
                           reviewedFinal:(()->Unit)?=null):NduRemoteReceipt{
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
            cloud.moveFileChecked(staged.path,folder,name,plan.bytes,staged.fsId,plan.md5)
        },::active)
    }
    /** Provider MD5 is a transfer receipt, not full SHA-256 evidence.
     * Prove each exact source-manifest part against actual final remote bytes
     * before completing the outbox or admitting a verified cloud location. */
    private fun verifyRemoteBytes(cloud:FgTeraboxClient,scope:String,receipt:NduRemoteReceipt,
                                  plan:NduBoundUpload.Plan,stop:()->Boolean,
                                  observe:(TransferPhase,Long,Long)->Unit={_,_,_->},
                                  phase:TransferPhase=TransferPhase.FINAL):Long{
        check(receipt.size==plan.bytes&&receipt.remoteMd5.equals(plan.md5,true)){"Original changed"}
        return readPublication(cloud,scope,receipt,stop){input->
            observe(phase,0L,plan.bytes)
            NduBoundUpload.verifyMeasured(input,plan,{
                cloud.requireScope(scope);stop()
            }){bytes->observe(phase,bytes,plan.bytes)}
        }
    }

    /** The receipt, the signed-link resolution and the final provider check
     * must name one object and one revision, even on an expired-link retry. */
    private fun readPublication(cloud:FgTeraboxClient,scope:String,receipt:NduRemoteReceipt,
                                stop:()->Boolean,verify:(InputStream)->Unit):Long{
        val pin=NexusViewerOriginalPin()
        val md5=checkNotNull(receipt.remoteMd5).lowercase(java.util.Locale.ROOT)
        fun confirm():com.openlocal.office.core.FgCloudRevision.Selection{
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            cloud.requireScope(scope)
            val row=cloud.selectedFileDetails(receipt.path)
            cloud.requireScope(scope)
            val bound=pin.bind(scope,receipt.path,receipt.size,null,row)
            bound.requireRetained(scope,receipt.path,receipt.fsId,receipt.size,md5)
            if(receipt.remoteModifiedSeconds>0L)check(bound.revision.modified==
                com.openlocal.office.core.FgCloudRevision.fromProviderSeconds(receipt.remoteModifiedSeconds)){
                "Publication revision changed"
            }
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            return bound.revision
        }
        val revision=confirm()
        val stream=try{cloud.openVerificationStream(receipt.path,receipt.size,revision)}
        catch(prefix:com.openlocal.office.core.FgCloudRevision.IncompleteInitialRange){
            confirm()
            cloud.openCompleteVerificationStream(receipt.path,revision)
        }
        stream.use(verify)
        confirm()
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
        return NexusPublicationLock.withFolderLock(context.filesDir,account.browserScope,retained.remote.path.substringBeforeLast('/').ifEmpty{"/"},{stop()}){
            check(!stop()){"Publication authorization changed"}
            val cloud=FgTeraboxClient.forScope(context,account.browserScope)
            val old=retained.remote
            val actual=NexusCloudOperations.inspect(context,account.browserScope,old.path)
            check(actual.fsId==old.fsId&&actual.bytes==old.size&&actual.md5.equals(old.remoteMd5,true)){"Retained remote object changed; original preserved"}
            val proof=if(uri.authority==context.packageName+".library"){
                val sha=uri.lastPathSegment?:error("Missing original identity")
                val exactMedia=edition?.job?.let{it.category in setOf("images","videos")&&it.editionLocation!=null}==true
                val item=if(exactMedia)checkNotNull(edition?.original){"Selected original is unavailable"}
                    else edition?.original?:NexusRegistry(context).find(sha)?:error("Registered original unavailable")
                check(item.sha256==sha)
                val at=verifyKnownOriginal(cloud,account.browserScope,old,item.sha256,item.length,::stop,observe)
                check(!stop()&&edition?.current(true)!=false){"Publication authorization changed"}
                recordLocation(context,item,account.browserScope,old,at)
                old.withReadback(item.sha256,at)
            }else{
                val plan=com.azrael.pixivdumpsync.NduBoundUpload.scan(context,uri,::stop,old.readbackSha256,old.size)
                check(plan.md5.equals(old.remoteMd5,true)){"Retained donor original changed"}
                val at=verifyRemoteBytes(cloud,account.browserScope,old,plan,::stop)
                context.contentResolver.openInputStream(uri)?.buffered()?.use{
                    com.azrael.pixivdumpsync.NduBoundUpload.verifyStream(it,plan,::stop)
                }?:error("Original unavailable")
                old.withReadback(plan.sha256,at)
            }
            proof.also(record)
        }
    }
    /** Recheck a retained registered identity even if its temporary local
     * source has already been safely evicted. No MD5-only completion. */
    private fun verifyKnownOriginal(cloud:FgTeraboxClient,scope:String,receipt:NduRemoteReceipt,
                                    sha:String,bytes:Long,stop:()->Boolean,
                                    observe:(TransferPhase,Long,Long)->Unit):Long{
        check(receipt.hashVerified&&receipt.size==bytes){"Registered original changed"}
        return readPublication(cloud,scope,receipt,stop){input->
            val md5=checkNotNull(receipt.remoteMd5).lowercase(java.util.Locale.ROOT)
            observe(TransferPhase.FINAL,0L,bytes)
            val digest=NexusCloudReadback.read(input,bytes,md5,null,stop){read->
                cloud.requireScope(scope)
                observe(TransferPhase.FINAL,read,bytes)
            }
            check(digest==sha){"Remote bytes differ from registered original"}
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
        return NexusPublicationLock.withFolderLock(context.filesDir,account.browserScope,folder,{stop()}){
            publishDonorLocked(context,client,uri,name,folder,account,::stop,progress,bind()).also(record)
        }
    }
    private fun publishDonorLocked(context:Context,client:NduTeraboxClient,uri:Uri,name:String,folder:String,
                account:NduSettings.UploadAccount,stop:()->Boolean,progress:(Long,Long)->Unit,folderId:Long?):NduRemoteReceipt{
        check(!stop()&&uri.scheme=="content"){"Original or account unavailable"}
        val cloud=FgTeraboxClient.forScope(context,account.browserScope)
        fun folderCheck(){
            check(!stop()){"Publication cancelled"}
            cloud.requireScope(account.browserScope)
            folderId?.let{check(cloud.directoryIdentity(account.browserScope,folder)==it){"Reserved folder changed"}}
        }
        NexusPublicationFolders.requireExisting(cloud,account.browserScope,folder);folderCheck()
        val safeName=NduTeraboxClient.safeFileName(name)
        val plan=com.azrael.pixivdumpsync.NduBoundUpload.scan(context,uri,stop)
        val size=plan.bytes
        val sha=plan.sha256
        fun requireReadable(receipt:NduRemoteReceipt):Long{
            check(!stop()&&receipt.size==size&&receipt.remoteMd5.equals(plan.md5,true)){"Publication cancelled or original changed"}
            cloud.requireScope(account.browserScope)
            // Donor URIs can be replaced while uploading. Revalidate their
            // complete current source before permitting the outbox receipt.
            context.contentResolver.openInputStream(uri)?.buffered()?.use{
                com.azrael.pixivdumpsync.NduBoundUpload.verifyStream(it,plan,stop)
            }?:error("Original unavailable")
            val at=verifyRemoteBytes(cloud,account.browserScope,receipt,plan,stop)
            folderCheck();return at
        }
        val existing=client.verifyPinned(plan,safeName,folder,stop)
        if(existing!=null){
            return existing.withReadback(sha,requireReadable(existing))
        }
        check(!stop()){"Publication cancelled"}
        val legacyName="nexus-"+sha+"-"+safeName.takeLast(100)
        val stageName=folderId?.let{pinnedStageName(it,sha,safeName)}?:legacyName
        folderCheck()
        val previous=client.verifyPinned(plan,stageName,folder,stop)?:
            if(stageName!=legacyName)client.verifyPinned(plan,legacyName,folder,stop)else null
        val staged=previous?:client.uploadPinned(context,uri,stageName,folder,account.scope,plan,stop,progress,folderId,safeName,::folderCheck)
        check(staged.size==size&&staged.fsId>0&&staged.hashVerified){"Remote donor bytes require matching hash evidence"}
        requireReadable(staged)
        val final=finishMove(client,cloud,staged,plan,folder,safeName,account.browserScope,stop,::folderCheck)
        check(final.size==size&&final.hashVerified){"Remote donor original hash unverified"}
        return final.withReadback(sha,requireReadable(final))
    }
    private fun recordLocation(context:Context,item:NexusRegistry.Item,scope:String,receipt:NduRemoteReceipt,verifiedAt:Long){
        val md5=receipt.remoteMd5.orEmpty().lowercase(java.util.Locale.ROOT)
            .takeIf{it.matches(Regex("[0-9a-f]{32}"))}.orEmpty()
        FgTeraboxClient.forScope(context,scope).requireScope(scope)
        NexusRegistry(context).bindReadbackRemote(item,scope,receipt.fsId,receipt.path,receipt.size,md5,verifiedAt)
    }
}
