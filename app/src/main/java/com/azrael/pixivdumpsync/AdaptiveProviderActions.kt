package com.azrael.pixivdumpsync

import android.content.Context
import android.content.Intent
import com.azrael.galleryflow.AdaptiveGalleryAdapter
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.AdaptiveSelectedDestination
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.GalleryListing
import com.azrael.galleryflow.GalleryRequestLedger
import com.azrael.galleryflow.MediaKind
import com.azrael.galleryflow.SourceId
import com.azrael.galleryflow.SyncForegroundService
import com.azrael.galleryflow.SyncMode

/** Route only verified media kinds, not provider names or URL guesses. */
internal object AdaptiveProviderRouting {
    val modules=linkedMapOf("VIDEOS" to "Videos","ADULT" to "Porn","HENTAI" to "Animation",
        "COSPLAY" to "Cosplay","ARTWORK" to "Artwork","BOOKS" to "Books","COMICS" to "Comics",
        "ASSETS" to "3D assets","GAMES" to "Games","AUDIO" to "Audio")
    val areas=modules.keys
    /** The shelf can be reassigned independently of the registered format. */
    fun registrationLabel(site:IndexedSource):String {
        val module=modules[site.moduleArea]?:site.moduleArea
        val media=RegistrationMedia.label(RegistrationMedia.kind(site.url,site.area))
        return if(media==null || module==media+"s")module else "$module · $media"
    }
    /** Selection is the owner's decision; evidence only validates originals. */
    fun accepts(area:String,kind:MediaKind,fileArea:String?):Boolean=when(area){
        "VIDEOS","ADULT","HENTAI"->kind==MediaKind.VIDEO
        "ARTWORK","COSPLAY"->kind==MediaKind.IMAGE||kind==MediaKind.ARCHIVE
        "BOOKS"->kind==MediaKind.FILE&&(fileArea==null||fileArea==area)
        "ASSETS","GAMES","AUDIO"->kind==MediaKind.ARCHIVE||
            kind==MediaKind.FILE&&(fileArea==null||fileArea==area)
        "COMICS"->kind==MediaKind.IMAGE||
            kind==MediaKind.FILE&&(fileArea==null||fileArea==area)
        else->false
    }
    fun area(kind:MediaKind,fileArea:String?=null):String=when(kind){
        MediaKind.VIDEO -> "VIDEOS"
        MediaKind.IMAGE -> "ARTWORK"
        MediaKind.ARCHIVE -> requireNotNull(fileArea){"Choose the actual archive module"}.also{require(it in areas && accepts(it,kind,null))}
        MediaKind.FILE -> requireNotNull(fileArea).also{require(it in com.azrael.galleryflow.AdaptiveFileFormat.areas)}
    }
    fun itemKind(kind:MediaKind):String=when(kind){
        MediaKind.VIDEO->"provider_video"
        MediaKind.FILE->"provider_file"
        else->"provider_album"
    }
    fun publicationCategory(kind:MediaKind,mime:String?=null):String=when(kind){
        MediaKind.VIDEO -> "videos"
        MediaKind.IMAGE -> "images"
        MediaKind.ARCHIVE -> "originals"
        MediaKind.FILE -> requireNotNull(com.azrael.galleryflow.AdaptiveFileFormat.fromMime(mime)).category
    }
}

internal object AdaptiveProviderActions {
    const val ADAPTER = "adaptive"
    const val PENDING = "adaptive_pending"
    const val CONTINUATION_BLOCKED="Unsupported website continuation · history incomplete"
    fun isRegistration(adapter:String)=adapter==ADAPTER||adapter==PENDING
    private const val ALBUM = "provider_album"
    private const val VIDEO = "provider_video"
    private const val FILE = "provider_file"

    data class Enrollment(
        val entries: List<IndexedItem>,
        val revision: Long,
        val verifiedSelections: Int,
        val next: String?,
        val area:String,
        // Registration identity is independent of the visible/admitted rows.
        val source:String,
        val areas:Set<String> = entries.map{it.area}.toSet(),
        val continuationBlocked:Boolean=false
    )

    const val CLEAN_WEBSITE="Use an HTTPS website address without a query or fragment"

    // A media/detail link may require a query to resolve. A new, retained
    // website identity must not capture transient arguments. Check before
    // parse(), which intentionally removes fragments for transport.
    fun websiteAddress(address:String):okhttp3.HttpUrl?{
        if(address.length !in 1..4095 || '?' in address || '#' in address)return null
        return AdaptiveProviderUrl.parse(address)?.takeIf{it.toString().length<4096}
    }

    private fun inspectable(address:String):Boolean {
        val url=AdaptiveProviderUrl.parse(address)?:return false
        return !ProviderRetirement.isRetired(address) &&
            AdultGalleryActions.automaticCatalogAllowed(address) &&
            (!(DIRECT_FILE.containsMatchIn(url.encodedPath)||
                TeraBoxRemoteOriginals.hasKnownFileExtension(url.pathSegments.lastOrNull().orEmpty())||
                com.azrael.galleryflow.AdaptiveFileFormat.fromName(url.encodedPath)!=null) || isMediaDescription(address))
    }

    /** A root pasted into Search may be a new registration even if a single
     * feed already exists under that host. Only actual registration aliases
     * may redirect the owner to an existing catalogue. */
    internal const val AMBIGUOUS_REGISTRATION="This host has several registrations. Enter the exact registered site URL."
    fun registeredWebsite(context:Context,address:String):IndexedSource? =
        registeredChoices(context,address).singleOrNull()

    internal fun registeredChoices(context:Context,address:String):List<IndexedSource>{
        val candidate=websiteAddress(address)?:return emptyList()
        val normalized=candidate.toString()
        if(ProviderRetirement.isRetired(normalized)||RegistrationMedia.removedGallerySource(normalized))return emptyList()
        return SourceIndexDb(context).use{it.matchingRegistrations(normalized)}
    }

    /** Adding and repairing are deliberately different owner commands. */
    fun supports(address: String): Boolean = inspectable(address) &&
        AlohaSources.all.none { SiteControls.key(it.url)==SiteControls.key(address) } &&
        !com.asterion.videoflow.VideoSiteProfiles.isVideoPage(address)

    fun canRepair(site:IndexedSource):Boolean =
        site.area in AdaptiveProviderRouting.areas&&RegistrationMedia.catalogueRecipe(site)&&inspectable(site.url)

    /** Keep private addresses, signed paths and raw transport failures out of
     * cards and notifications. Only known progress and actionable categories
     * are presentation data; the registration itself is the durable identity. */
    fun statusLabel(message:String?):String {
        val reason=message.orEmpty().trim()
        return when {
            reason=="Provider route saved; sync update unavailable"||
                reason=="The provider changed during pagination; reopen the catalogue"||
                reason==AdaptiveGalleryAdapter.PRIVATE_SELECTION->reason
            reason==CONTINUATION_BLOCKED || reason.contains("continuation unsupported",true)->CONTINUATION_BLOCKED
            reason.contains("pagination",true)||reason.contains("continuation",true)->
                "Website page could not be verified · retry indexing"
            reason.contains("inspection request limit",true)->"Website inspection budget reached · coverage incomplete"
            reason=="Incomplete publisher page"||reason=="Provider returned an empty page"->
                "Website returned an incomplete page · retry indexing"
            reason.contains("inspection size limit",true)->
                "Website page too large · choose a narrower listing"
            reason==PendingAdaptation.STOPPED->"Adaptation stopped · Retry to resume"
            reason in setOf("Adaptation pending","Discovering publisher structure",
                "Checking saved provider procedure","Testing publisher media",
                "Saving verified download procedure","Website already registered; use its existing provider controls",
                "Website is already registered in another module","This website is already being adapted",
                "Website registration changed; reopen its controls","Website assignment changed; reopen its controls",
                "The registered website is no longer available","Enter a supported HTTPS website",
                "Select the provider's content module","Use this website's existing Nexus module",AMBIGUOUS_REGISTRATION,CLEAN_WEBSITE,
                RegistrationMedia.PICTURE_WEBSITE,
                "Choose a website, not a file or restricted address")->reason
            reason.contains("resume downloads",true)->"Downloads paused · resume to continue indexing"
            reason.contains("account",true)||reason.contains("verification in its own browser",true)||
                reason.contains("session verification",true)->"Website session required · check account access"
            reason.contains("No catalog",true)||reason.contains("verified original",true)||
                reason.contains("No verified",true)->"No verified originals in this module · check the site and module"
            reason.contains("redirect",true)->"Website redirect could not be verified"
            reason.contains("interrupted",true)->"Indexing interrupted · retry adaptation"
            reason.contains("catalogue scheduling",true)->"Registration retained · retry indexing"
            else->"Indexing unavailable · check the website and retry"
        }
    }

    internal class AdaptationBusyException:IllegalStateException("This website is already being adapted")

    private class Attempt(val epoch:Long){ @Volatile var cancelled=false }
    private val repairing=java.util.concurrent.ConcurrentHashMap<String,Attempt>()
    private fun claim(site:IndexedSource):Attempt {
        val token=Attempt(site.historyEpoch)
        if(repairing.putIfAbsent(site.url,token)!=null)throw AdaptationBusyException()
        return token
    }
    private fun release(context:Context,url:String,token:Attempt){
        repairing.remove(url,token)
        // The last progress write can be observed before this lease is
        // released. Re-read state after release so no spinner survives it.
        DownloadStateSignals.catalogChanged(context)
    }
    internal fun adaptationRunning(site:IndexedSource):Boolean =
        repairing[site.url]?.let{!it.cancelled && it.epoch==site.historyEpoch}==true
    internal fun pendingLabel(site:IndexedSource,enabled:Boolean):String =
        PendingAdaptation.label(site,adaptationRunning(site),enabled,::statusLabel)
    internal fun stopPending(context:Context,site:IndexedSource) {
        SourceIndexDb(context).use{it.changePendingHold(site,stop=true)}
        repairing[site.url]?.takeIf{it.epoch==site.historyEpoch}?.cancelled=true
    }

    /**
     * Relearn a selected registered website, in its existing owner-selected
     * module. A successful discovery alone is not sufficient: inspect a
     * complete selected original route before committing any ownership change.
     * No legacy provider implementation, original bytes or transfer receipts
     * are deleted. Other websites are not inspected or modified.
     */
    fun repairExisting(context:Context,site:IndexedSource,progress:(String)->Unit={},
                       checkpoint:()->Boolean={!Thread.currentThread().isInterrupted&&AppPower.enabled(context)}):Enrollment {
        if(site.adapter==PENDING){
            // Only the explicit Retry action can release an owner stop.
            check(checkpoint()){"Website registered; resume downloads to continue adaptation"}
            if(repairing.containsKey(site.url))throw AdaptationBusyException()
            val retry=if(PendingAdaptation.stopped(site))
                SourceIndexDb(context).use{it.changePendingHold(site,stop=false)}
            else site
            SourceIndex.retainAdaptationRequest(context,retry.url)
            return resumePending(context,retry,stop={!checkpoint()},progress=progress)
        }
        check(AppPower.enabled(context)){"Resume downloads first"}
        require(canRepair(site)){"This provider is not eligible for automatic original adaptation"}
        val attempt=claim(site)
        val active={checkpoint()&&!attempt.cancelled&&!Thread.currentThread().isInterrupted&&AppPower.enabled(context)}
        try {
            val current=SourceIndexDb(context).use{db->db.exactSource(site.url)}
                ?:error("The website is no longer registered")
            check(current.area==site.area && current.adapter==site.adapter &&
                current.historyEpoch==site.historyEpoch){"Website registration changed; reopen its controls"}
            val adapter=AdaptiveGalleryAdapter(context.applicationContext)
            val catalog=adapter.repairCatalog(current.url,current.area,progress,active)
            val entries=try{
                if(!active())throw InterruptedException("Adaptation interrupted")
                check(AdaptiveProviderRouting.accepts(current.area,catalog.kind,catalog.fileArea)){
                    "Provider did not expose a verified original in its selected module"
                }
                progress("Saving verified download procedure")
                index(context,catalog,current.area,register=true,repairExpected=current,active=active)
                    ?:error("Website registration changed during adaptation")
            }catch(failure:Exception){
                if(catalog.repairChanged)try{
                    com.azrael.galleryflow.AdaptiveRecipeHistory.rollbackRepair(context,
                        catalog.entity.stableId,catalog.version,catalog.repairPrevious)
                }catch(rollback:Exception){failure.addSuppressed(rollback)}
                throw failure
            }
            ensureTransferEntity(context,catalog.entity)
            if(current.adapter!=ADAPTER)SiteRunControl.stop(context,current.url)
            // Preserve the owner's existing site Sync choice, but no longer
            // schedule the superseded site-level native acquisition route.
            check(SiteControls.applyToEngines(context,current.url)){"Provider route saved; sync update unavailable"}
            return Enrollment(entries,catalog.version,catalog.samples,catalog.next,current.area,current.url,
                continuationBlocked=catalog.continuationBlocked)
        }finally{release(context,site.url,attempt)}
    }

    /** A file-namespaced document can describe an original while being HTML itself. */
    fun isMediaDescription(address: String): Boolean {
        val name = AdaptiveProviderUrl.parse(address)?.pathSegments?.lastOrNull() ?: return false
        return name.startsWith("File:", true) || name.startsWith("Image:", true)
    }

    fun isItem(kind: String): Boolean = kind in setOf(ALBUM,VIDEO,FILE)

    /** Register only a source, never an acquisition or permission. Return the
     * saved receipt before discovery touches a provider, so rotation, worker
     * contention or an unreadable catalogue cannot erase the user's choice. */
    fun prepareWebsite(context:Context,address:String,area:String):IndexedSource {
        require(area in AdaptiveProviderRouting.areas){"Select the provider's content module"}
        val parsed=requireNotNull(websiteAddress(address)){CLEAN_WEBSITE}
        val seed=parsed.toString()
        require(RegistrationMedia.mayRegisterWebsite(seed,area)){RegistrationMedia.PICTURE_WEBSITE}
        require(inspectable(seed)){"Choose a website, not a file or restricted address"}
        val choices=registeredChoices(context,seed)
        check(choices.size<=1){AMBIGUOUS_REGISTRATION}
        val existing=choices.singleOrNull()
        val site=if(existing!=null){
            check(isRegistration(existing.adapter)){"Website already registered; use its existing provider controls"}
            check(existing.moduleArea==area){"Website is already registered in another module"}
            existing
        }else{
            require(supports(seed)){"Use this website's existing Nexus module"}
            SourceIndexDb(context).use{it.registerPendingAdaptive(seed,parsed.host,area)}
        }
        // Keep both the journal and the original pending row as fallback.
        // An existing verified source never re-enrolls or reactivates Sync.
        if(site.adapter==PENDING&&!PendingAdaptation.stopped(site))
            SourceIndex.retainAdaptationRequest(context,site.url)
        return site
    }

    /** Null denotes an existing or concurrently claimed registration, not
     * proof that a single card was indexed. Read its exact saved state in
     * the selected module. A changed assignment cannot reuse this receipt. */
    fun resumeWebsite(context:Context,site:IndexedSource,progress:(String)->Unit={}):Enrollment? {
        require(isRegistration(site.adapter))
        val current=SourceIndexDb(context).use{db->db.exactSource(site.url)}
            ?:error("The registered website is no longer available")
        check(current.moduleArea==site.moduleArea&&current.area==site.area&&
            !ProviderRetirement.isRetired(current.url)){"Website assignment changed; reopen its controls"}
        if(current.adapter==ADAPTER || PendingAdaptation.stopped(current))return null
        check(current.adapter==PENDING&&site.adapter==PENDING&&current.historyEpoch==site.historyEpoch){
            "Website registration changed; reopen its controls"
        }
        return try{
            resumePending(context,current,progress=progress)
        }catch(_:AdaptationBusyException){
            // The same durable lookup is already running. Never start a second request.
            null
        }
    }

    /** Existing discovery callers expect a concrete first page, not just
     * the receipt returned to the direct-link and module handoff surfaces. */
    fun enroll(context:Context,address:String,area:String,progress:(String)->Unit={}):Enrollment {
        val site=prepareWebsite(context,address,area)
        check(site.adapter==PENDING){"Website already registered; use its existing provider controls"}
        return resumePending(context,site,progress=progress)
    }

    internal fun resumePending(context:Context,site:IndexedSource,stop:()->Boolean={false},
                               progress:(String)->Unit={}):Enrollment{
        require(site.adapter==PENDING && canRepair(site))
        check(!PendingAdaptation.stopped(site)){PendingAdaptation.STOPPED}
        val attempt=claim(site)
        fun active()=!stop()&&!Thread.currentThread().isInterrupted&&AppPower.enabled(context)&&!attempt.cancelled
        try{
            check(active()){"Website registered; resume downloads to continue adaptation"}
            val current=SourceIndexDb(context).use{db->db.exactSource(site.url)}
                ?:error("The website is no longer registered")
            check(current.adapter==PENDING&&!PendingAdaptation.stopped(current)&&
                current.area==site.area&&current.historyEpoch==site.historyEpoch){
                "Website registration changed; reopen its controls"
            }
            fun report(message:String){
                if(!active() || !SourceIndexDb(context).use{it.recordPendingAdaptation(current,message)})
                    throw InterruptedException("Adaptation interrupted")
                progress(message)
            }
            try{
                val catalog=AdaptiveGalleryAdapter(context.applicationContext)
                    .catalogPending(current.url,current.area,::active,::report)
                if(!active())throw InterruptedException("Adaptation interrupted")
                check(catalog.samples>0&&catalog.entries.isNotEmpty()&&
                    AdaptiveProviderRouting.accepts(current.area,catalog.kind,catalog.fileArea)){
                    "Provider did not expose a verified original for the selected module"
                }
                report("Saving verified download procedure")
                val entries=index(context,catalog,current.area,register=true,repairExpected=current,active=::active)
                    ?:error("Website registration changed during adaptation")
                // Transfer registration is recoverable from the committed
                // provider row. No automatic original download is started.
                ensureTransferEntity(context,catalog.entity)
                check(SiteControls.applyToEngines(context,current.url)){"Provider route saved; sync update unavailable"}
                return Enrollment(entries,catalog.version,catalog.samples,catalog.next,current.area,current.url,
                continuationBlocked=catalog.continuationBlocked)
            }catch(failure:Exception){
                SourceIndexDb(context).use{it.recordPendingAdaptation(current,
                    if(!active())"Adaptation interrupted; registration retained"
                    else failure.message?:"Adaptation unavailable; registration retained")}
                throw failure
            }
        }finally{release(context,site.url,attempt)}
    }

    fun continueCatalogue(context:Context,source:String):Enrollment {
        val site=SourceIndexDb(context).use{db->
            db.exactSource(source)?.takeIf{it.adapter==ADAPTER}
        } ?: error("The provider is no longer registered")
        check(!site.historyComplete){"The discovered catalogue has already been indexed"}
        return nextPage(context,site,site.cursor?:site.url)
    }

    fun next(context: Context, source: String, address: String): Enrollment {
        val site = SourceIndexDb(context).use { db ->
            db.exactSource(source)?.takeIf{it.adapter==ADAPTER}
        } ?: error("The provider is no longer registered")
        return nextPage(context,site,address)
    }

    private fun nextPage(context:Context,site:IndexedSource,address:String):Enrollment {
        check(RegistrationMedia.catalogueRecipe(site)){RegistrationMedia.PICTURE_WEBSITE}
        fun active()=!Thread.currentThread().isInterrupted&&AppPower.enabled(context)
        check(active()){"Resume downloads first"}
        check(!site.historyComplete&&(site.cursor?:site.url)==address&&
            AdaptiveProviderUrl.samePublisher(site.url,address)){
            "The provider changed during pagination; reopen the catalogue"
        }
        val page=AdaptiveGalleryAdapter(context.applicationContext).catalogAuthorized(site.url,address,site.area,::active)
        if(!active())throw InterruptedException("Adaptation interrupted")
        check(page.entity.canonicalUrl==site.url){"Provider registration changed during pagination"}
        check(page.next==null || (page.next!=address && AdaptiveProviderUrl.samePublisher(site.url,page.next))){
            "Provider catalogue returned an invalid continuation"
        }
        val step=SourceIndexDb.AdaptiveHistoryStep(site.historyEpoch,address,page.next,explicitEnd=page.explicitEnd)
        val entries = index(context,page,site.area,
            history=step,allowDisabledHistory=true,expected=site,active=::active)
            ?: error("The provider changed during pagination; reopen the catalogue")
        return Enrollment(entries,page.version,page.samples,page.next,site.area,site.url,
            continuationBlocked=page.continuationBlocked)
    }

    fun scan(context: Context, source: IndexedSource, stop: () -> Boolean,
             manual: Boolean, previewOnly: Boolean,maxPages:Int=if(manual)8 else 1,
             commitAllowed:()->Boolean={!stop()}) {
        check(RegistrationMedia.catalogueRecipe(source)){RegistrationMedia.PICTURE_WEBSITE}
        val adapter = AdaptiveGalleryAdapter(context.applicationContext)
        val visited = linkedSetOf<String>()
        val plan=CatalogPass.plan(manual,previewOnly,SiteControls.sync(context,source.url),
            SiteControls.backfill(context,source.url),source.historyComplete,source.cursor)
        var history=false
        fun authorized()=!Thread.currentThread().isInterrupted&&AppPower.enabled(context)&&
            (manual||previewOnly||if(history)SiteControls.backfill(context,source.url)
                else SiteControls.sync(context,source.url))
        fun active()=!stop()&&authorized()
        fun canCommit()=commitAllowed()&&authorized()
        if(plan.head&&active()){
            val head=adapter.catalogAuthorized(source.url,source.url,source.area,::active)
            if(!active())return
            // Live sync can discover a changed tail after verified exhaustion,
            // but never consumes an unfinished historical cursor.
            if(index(context,head,source.area,allowDisabledHistory=previewOnly||manual,
                refreshHead=source.takeIf{!previewOnly&&it.historyComplete},
                expected=source,active=::canCommit)==null)return
            if(head.continuationBlocked&&source.historyComplete&&!previewOnly)
                throw com.azrael.galleryflow.AdapterException(CONTINUATION_BLOCKED)
        }
        if(!plan.history)return
        history=true
        var address: String? = source.cursor ?: source.url
        val scope=maxPages.coerceIn(1,8)
        repeat(scope) {
            val current = address ?: return
            if(!active())return
            check(visited.add(current)) { "Provider catalog repeated its pagination cursor" }
            val page=adapter.catalogAuthorized(source.url,current,source.area,::active)
            if(!active())return
            val next = page.next
            if (next != null) {
                check(next !in visited && next != current) { "Provider catalog repeated its pagination cursor" }
                check(AdaptiveProviderUrl.samePublisher(source.url,next)) { "Provider pagination left its registered origin" }
            }
            val step=SourceIndexDb.AdaptiveHistoryStep(source.historyEpoch,current,next,explicitEnd=page.explicitEnd)
            if(index(context,page,source.area,history=step,allowDisabledHistory=manual,
                    expected=source,active=::canCommit)==null)return
            if(page.continuationBlocked)throw com.azrael.galleryflow.AdapterException(CONTINUATION_BLOCKED)
            if (next == null) return
            address = next
        }
    }

    private fun index(context: Context, page: AdaptiveGalleryAdapter.IndexedCatalog,
                      area: String, register:Boolean=false,
                      history:SourceIndexDb.AdaptiveHistoryStep?=null,
                      allowDisabledHistory:Boolean=false,
                      repairExpected:IndexedSource?=null,refreshHead:IndexedSource?=null,
                      expected:IndexedSource?=null,active:()->Boolean={true}): List<IndexedItem>? {
        val provider = page.entity.canonicalUrl
        val stamp = System.currentTimeMillis()
        val items=page.entries.map{item->
            val recipe=page.routes.getValue(item.url)
            check(AdaptiveProviderRouting.accepts(area,recipe.kind,recipe.fileArea)){
                "Provider selection does not match the registered module"
            }
            IndexedItem(item.url,item.title,item.preview,provider,area,
                AdaptiveProviderRouting.itemKind(recipe.kind),stamp,false)
        }
        return SourceIndexDb(context).use { db ->
            if(!db.commitAdaptivePage(provider,page.entity.displayName,area,items,register,history,
                    rootObserved=register,firstNext=page.next.takeIf{register||refreshHead!=null},
                    continuationBlocked=page.continuationBlocked,refreshHead=refreshHead,
                    expected=expected,active=active,
                    allowDisabledHistory=allowDisabledHistory,repairExpected=repairExpected,
                    verifiedRoutes=page.verifiedRoutes.associateWith{page.routes.getValue(it)}))null
            else db.admittedAdaptiveItems(provider,items.map{it.url})
        }
    }

    private fun ensureTransferEntity(context:Context,entity:com.azrael.galleryflow.SourceEntity){
        GalleryDb(context).use{it.ensureManualEntity(entity)}
    }

    fun acquire(context: Context, source: String, target: String, title: String): String =
        request(context, source, target, title)

    fun backfill(context: Context, source: String): String = request(context, source, null, null)

    private fun request(context: Context, source: String, target: String?, title: String?): String {
        check(AppPower.enabled(context)) { "Resume downloads first" }
        require(GalleryListing.retainable(source)&&(target==null||GalleryListing.retainable(target))){
            AdaptiveGalleryAdapter.PRIVATE_SELECTION
        }
        val normalized = AdaptiveProviderUrl.parse(source)?.toString() ?: error("Invalid provider URL")
        require(target == null || AdaptiveProviderUrl.sameProvider(normalized, target)) {
            "The item belongs to a different provider"
        }
        val power=AppPower.ticket(context)
        var imageVideoCategory:String?=null
        val registration=SourceIndexDb(context).use{db->
            val site=(db.exactSource(source)?:db.exactSource(normalized))
                ?.takeIf{it.adapter==ADAPTER&&!ProviderRetirement.isRetired(it.url)}
                ?:error("The provider is no longer registered")
            check(RegistrationMedia.catalogueRecipe(site)){RegistrationMedia.PICTURE_WEBSITE}
            if(target!=null){
                val selected=db.admittedAdaptiveItems(site.url,listOf(target)).singleOrNull()
                check(selected?.area==site.area){"The selected original is not registered in this provider's module"}
                if(selected?.kind==VIDEO)
                    check(!RegistrationMedia.pictureResult(target,VIDEO,site.url)){RegistrationMedia.PICTURE_WEBSITE}
                val recipe=db.adaptiveSelectionRecipe(site,target)
                imageVideoCategory=when{
                    recipe?.kind==MediaKind.IMAGE&&site.area=="ARTWORK"->"images"
                    selected?.kind==VIDEO&&site.area in setOf("VIDEOS","HENTAI","ADULT")->"videos"
                    else->null
                }
            }
            site
        }
        val seed=registration.url
        val id = AdaptiveGalleryAdapter.entityId(seed)
        ensureTransferEntity(context,com.azrael.galleryflow.SourceEntity(SourceId.ADAPTIVE,id,
            registration.name,registration.url,"site"))
        val mode = SyncMode.BACKFILL
        val work = GalleryRequestLedger.Request(mode, id,
            albumUrl = target, albumTitle = title?.take(160), siteSource = SourceId.ADAPTIVE.wireName)
        val bound=imageVideoCategory?.let{category->
            val saved=GalleryRequestLedger.selected(context,work)
            if(saved!=null)saved else {
                val galleryId=com.azrael.galleryflow.KyoraSelectedGalleryIdentity.galleryId(SourceId.ADAPTIVE,checkNotNull(target))
                // An album already started by older source must not gain a
                // new account or pin merely because its card was selected again.
                if(GalleryDb(context).use{it.galleryMedia(SourceId.ADAPTIVE,galleryId).isNotEmpty()})return@let null
                val destination=AdaptiveSelectedDestination.capture(context,category)
                check(AppPower.current(context,power)){"Resume downloads first"}
                SourceIndexDb(context).use{db->
                    val current=db.exactSource(seed)
                    check(current?.url==registration.url&&current.area==registration.area&&
                        current.adapter==registration.adapter&&current.historyEpoch==registration.historyEpoch&&
                        db.admittedAdaptiveItems(seed,listOfNotNull(target)).size==1){
                        "The selected original is not registered in this provider's module"}
                }
                GalleryRequestLedger.rememberBound(context,work.copy(destination=destination,boundSelection=true))
            }
        }
        if(bound?.accountHoldAt?.let{it>0L}==true)
            return "Original request retained. Reconnect its TeraBox account in Downloads, then retry."
        if(bound==null)GalleryRequestLedger.remember(context, work)
        val retainedPermit=if(bound?.boundSelection==true)
            bound.boundPermit()?:throw com.asterion.nexus.DestinationMappingPending("Saved selection requires its original destination")
            else null
        check(AppPower.current(context,power)){"Resume downloads first"}
        checkNotNull(context.startForegroundService(Intent(context, SyncForegroundService::class.java).apply {
            action = SyncForegroundService.ACTION_START
            if(retainedPermit!=null)putExtra(SyncForegroundService.EXTRA_BOUND_SELECTION,retainedPermit)
            putExtra(SyncForegroundService.EXTRA_MODE, mode.name)
            putExtra(SyncForegroundService.EXTRA_SITE_ID, id)
            putExtra(SyncForegroundService.EXTRA_SITE_SOURCE, SourceId.ADAPTIVE.wireName)
            putExtra(SyncForegroundService.EXTRA_ALBUM_URL, target)
            putExtra(SyncForegroundService.EXTRA_ALBUM_TITLE, title?.take(160))
        })){"Android did not confirm Gallery acquisition; the selection was retained"}
        return if (target == null) "Provider backfill queued" else "Selected original queued"
    }

    private val DIRECT_FILE = Regex("""(?i)\.(?:mp4|webm|mov|m3u8|mpd|mkv|zip|rar|7z|epub|torrent|png|jpe?g|webp|avif|apk)$""")
}
