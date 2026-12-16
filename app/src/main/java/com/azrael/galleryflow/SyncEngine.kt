package com.azrael.galleryflow

import android.content.Context

/** Hard, per-provider processing budget. A dead 4KHD backfill previously
 * generated 31,195 retained retries and prevented every other cosplay site
 * from receiving transfer time. Budgets never delete existing originals.
 */
internal object GalleryBackfillBudget {
    const val PRIOR_RETRIES=1
    const val NEW_GALLERIES_PER_PASS=4
    // Once even one original fails, give the NEXT provider a turn instead
    // of adding another large unsuccessful batch to the retry database.
    fun hasMore(visited:Int,previousFailure:Boolean=false):Boolean =
        visited>=if(previousFailure)1 else NEW_GALLERIES_PER_PASS
    // Prior retry failures are already durable and must not prevent a
    // distinct new catalogue slice. Newly failing work still yields promptly.
    fun continueAdaptive(targeted:Boolean,more:Boolean,progressed:Boolean,newFailure:Boolean)=
        targeted&&more&&progressed&&!newFailure
}

/** Persisted historical rows do not belong to a current publisher-selected
 * set simply because they share a gallery ID. The download transaction must
 * prove EVERY requested original, not every unrelated legacy scrape row.
 */
internal object GalleryOriginalSetPolicy {
    fun complete(requested:Set<String>,valid:Set<String>,verifiedIndependentMember:Boolean=false):Boolean =
        (requested.isNotEmpty()||verifiedIndependentMember)&&requested.all{it in valid}

    private fun archiveMembers(archive:MediaRef,records:List<MediaRecord>):Sequence<MediaRecord>{
        val legacy="archive:"+archive.normalizedUrl+"#"
        val opaque=if(archive.source==SourceId.ADAPTIVE)AdaptiveMediaHistory.archivePrefix(archive.normalizedUrl) else null
        return records.asSequence().filter{
            it.source==archive.source&&it.galleryId==archive.galleryStableId&&
                (it.url.startsWith(legacy)||opaque!=null&&it.url.startsWith(opaque))
        }
    }
    fun archiveMemberIds(archive:MediaRef,records:List<MediaRecord>):Set<String> =
        archiveMembers(archive,records).map{it.mediaId}.toSet()

    fun retainedIds(selected:List<MediaRef>,records:List<MediaRecord>):Set<String> =
        selected.map{it.stableId}.toSet()+selected.filter{
            it.kind==MediaKind.ARCHIVE
        }.flatMap{archiveMemberIds(it,records)}

    fun archiveReceiptComplete(archive:MediaRef,manifest:Map<String,String>?,
                               records:List<MediaRecord>,valid:Set<String>):Boolean{
        if(manifest==null)return false
        val members=archiveMembers(archive,records).associateBy{it.mediaId}
        if((archive.provider=="4KHD"||archive.expectedArchivePhotos!=null||archive.archiveVideosOnly) &&
            archiveNeedsRecovery(archive,members.values.filter{it.mediaId in manifest},valid))return false
        return manifest.all{(id,sha)->
            val row=members[id]
            id in valid&&row!=null&&row.state==TransferState.COMPLETE&&row.sha256==sha
        }
    }

    fun archiveRecoveryHeld(archive:MediaRef,records:List<MediaRecord>):Boolean {
        val members=archiveMemberIds(archive,records)
        return records.any{it.mediaId in members &&
            it.state in setOf(TransferState.CANCELLED,TransferState.SKIPPED)}
    }

    fun archiveNeedsRecovery(archive:MediaRef,records:List<MediaRecord>,
                             valid:Set<String>):Boolean {
        if(archiveRecoveryHeld(archive,records))return false
        val members=archiveMemberIds(archive,records)
        val verified=records.filter{
            it.mediaId in members && it.mediaId in valid &&
                it.state==TransferState.COMPLETE
        }
        val photos=verified.count{
            it.filename.orEmpty().matches(
                Regex("""(?i)^.*\.(?:jpg|jpeg|png|gif|webp|avif)$"""))
        }
        val videos=verified.count{
            it.filename.orEmpty().matches(Regex("""(?i)^.*\.(?:mp4|m4v|mkv|webm|mov|avi|ts)$"""))
        }
        // A saved container does not establish that its required members
        // were extracted. An empty extracted-member set needs recovery.
        return (archive.expectedArchivePhotos?.let{photos!=it}
            ?: (archive.provider=="4KHD" && photos==0)) ||
            (archive.archiveVideosOnly&&videos==0) ||
            members.any{it !in valid}
    }
}

class SyncEngine(private val context: Context) {
    data class Stats(
        var entities: Int = 0,
        var galleriesSeen: Int = 0,
        var galleriesCompleted: Int = 0,
        var mediaDownloaded: Int = 0,
        var mediaDeduped: Int = 0,
        var galleriesSkippedTags: Int = 0,
        var errors: Int = 0,
        var incompleteGalleries: Int = 0,
        var interrupted: Boolean = false,
        var adaptiveContinuation:Boolean=false,
        var adaptiveBackfillComplete:Boolean=false,
        var nativeContinuation:Boolean=false,
        var nativeBackfillComplete:Boolean=false,
        var nativeHistoryUsed:Boolean=false,
        var editionReview:Boolean=false,
        var reviewHandoff:Boolean=false
    )

    private val http = HttpClient(context)

    fun run(mode: SyncMode, targetEntityId: String? = null,
            targetSiteHost: String? = null,
            targetSiteSource: String? = null,
            targetGalleryUrl: String? = null,
            targetGalleryTitle: String? = null,
            progress: (String) -> Unit = {}): Stats {
        com.azrael.pixivdumpsync.BackfillPerformance.backgroundWorker()
        val stats = Stats()
        if (!SyncControl.tryStart(mode, queueLiveIfBusy =
            targetEntityId==null && targetSiteHost==null && targetGalleryUrl==null)) {
            // A targeted Kyora request must not be marked "completed" when
            // another sync owns the global lock. Its durable request ledger
            // will retry it after the active run. Never turn a busy worker
            // into an invisible zero-gallery success.
            stats.errors++
            progress("Gallery engine busy; targeted request retained for retry")
            return stats
        }
        val db = GalleryDb(context)
        val files = MediaStoreFiles(context, http, selectionHistory=db)
        val flow = FlowLinkEmitter(context, db)
        try {
            SyncControl.setMode(mode)
            if(targetGalleryUrl!=null){
                require(targetEntityId!=null){"Selected gallery must belong to a registered site"}
                runExactAlbum(db,files,flow,stats,progress,targetEntityId,
                    targetGalleryUrl,targetGalleryTitle,targetSiteHost,targetSiteSource)
            }else {
                // Legacy manual site:all requests without their owning host
                // must never fan out across every native gallery provider.
                require(targetEntityId!="site:all" || targetSiteHost!=null || targetSiteSource!=null){
                    "Manual site check needs its provider identity; select CHECK NEW on that site"
                }
                when (mode) {
                SyncMode.LIVE -> runLive(db, files, flow, stats, progress,
                    targetEntityId,targetSiteHost,targetSiteSource)
                SyncMode.BACKFILL -> runBackfill(db, files, flow, stats, progress,
                    targetEntityId,targetSiteHost,targetSiteSource)
                }
            }
            // A selected request is complete only on its own receipts.
            // Keep any subsequent scheduled live work out of that result.
            val targeted=targetEntityId!=null||targetSiteHost!=null||
                targetSiteSource!=null||targetGalleryUrl!=null
            val queuedLiveStats=if(targeted)Stats() else stats
            while (!SyncControl.isStopping() && SyncControl.takePendingLive()) {
                SyncControl.setMode(SyncMode.LIVE)
                progress("Running queued Live Sync…")
                runLive(db, files, flow, queuedLiveStats, progress)
            }
            val downloaded=stats.mediaDownloaded>0||queuedLiveStats.mediaDownloaded>0
            if (!SyncControl.isStopping() && downloaded &&
                com.azrael.pixivdumpsync.NduSettings.configured(context)) {
                runCatching {
                    com.azrael.pixivdumpsync.NduUploadService.launch(context)
                }.onFailure { progress("NDUS upload queued; open Cloud backup to retry") }
            }
            val label = if(stats.nativeContinuation||stats.adaptiveContinuation)
                "History checkpoint saved · more galleries remain"
            else if(stats.editionReview)EditionReview.MESSAGE
            else if (stats.errors > 0 || stats.incompleteGalleries > 0)
                "Gallery sync incomplete: ${stats.errors} errors, " +
                    "${stats.incompleteGalleries} incomplete galleries. Check source details."
            else mode.name.lowercase().replaceFirstChar { it.uppercase() } +
                " complete: ${stats.galleriesCompleted} galleries, " +
                "${stats.galleriesSkippedTags} tag-skipped"
            stats.interrupted=stats.interrupted||SyncControl.isStopping()||Thread.currentThread().isInterrupted
            SyncControl.finish(if (stats.interrupted) "Stopped" else label)
        } catch (t: Throwable) {
            stats.interrupted=SyncControl.isStopping()||Thread.currentThread().isInterrupted||
                t is SyncCancelledException||t is InterruptedException
            if (!stats.interrupted) stats.errors++
            val reason = if (stats.interrupted) "Stopped" else
                "Sync interrupted: " + (t.message ?: t.javaClass.simpleName)
            SyncControl.finish(reason)
            progress(reason)
        } finally {
            db.close()
        }
        return stats
    }

    /** Single tapped album, owned by its existing publisher site record.
     * No gallery URL ever becomes a new followed source/subscription.
     */
    private fun runExactAlbum(db:GalleryDb, files:MediaStoreFiles,
                              flow:FlowLinkEmitter,stats:Stats,
                              progress:(String)->Unit,entityId:String,
                              rawUrl:String,title:String?,siteHost:String?,
                              siteSource:String?){
        val entity=KyoraSelectedGalleryIdentity.parent(db.listEntities(),
            entityId,rawUrl,siteHost,siteSource) ?:throw AdapterException(
                "Selected album's exact parent provider is not registered")
        // This is ONE resolved native source entity, even though the work
        // is deliberately scoped to a single album. The old code left the
        // entity count at zero, so EVERY successful selected album was treated
        // as unverified and replayed indefinitely from the durable ledger.
        stats.entities=maxOf(stats.entities,1)
        // Preserve Kyora's original native stable IDs. The unified
        // selection path formerly synthesized a generic hash for every
        // non-Kiutaku album; BuonDua then looked for /photos/<hash>/
        // instead of /photos/<real-id>/ and found no originals.
        val selected=KyoraSelectedGalleryIdentity.canonicalUrl(
            entity.source,rawUrl)
        require(KyoraSelectedGalleryIdentity.owns(entity, selected)){
            "The album URL must belong to its own registered provider"
        }
        val id=KyoraSelectedGalleryIdentity.galleryId(entity.source,selected)
        val ref=GalleryRef(entity.source,id,entity.entityId,selected,
            title?.take(160)?.ifBlank{rawUrl}.orEmpty().ifBlank{rawUrl})
        val adapter=AdapterRegistry.forSource(entity.source,context)
        check(adapter.enabled){adapter.statusLabel}
        check(db.current(entity,true,SyncMode.BACKFILL)){"The selected gallery registration changed."}
        if(db.editionHeld(ref)){
            stats.incompleteGalleries++
            stats.editionReview=true
            stats.reviewHandoff=true
            progress(EditionReview.MESSAGE)
            return
        }
        // An exact owner selection is the only action allowed to override a
        // previously cancelled gallery and its unsaved media identities.
        db.rearmCancelledSelectedAlbum(entity.source,selected)
        db.rearmSelectedRetry(ref)
        progress("Resolving selected media: "+ref.title)
        if(processGallery(entity,ref,adapter,db,files,flow,stats,progress,
                exactSelection=true)){
            db.clearRetry(ref)
        }else{
            db.queueRetry(ref,"Exact selected album incomplete")
            stats.reviewHandoff=stats.editionReview&&db.editionHeld(ref)
            stats.incompleteGalleries++
        }
    }

    private fun runLive(
        db: GalleryDb,
        files: MediaStoreFiles,
        flow: FlowLinkEmitter,
        stats: Stats,
        progress: (String) -> Unit,
        targetEntityId: String? = null,
        targetSiteHost: String? = null,
        targetSiteSource: String? = null
    ) {
        val targeted=targetEntityId!=null || targetSiteHost!=null || targetSiteSource!=null
        val entities=GalleryRequestScope.select(db.listEntities(),targetEntityId,
            targetSiteHost,targetSiteSource){
            it.liveEnabled&&com.azrael.pixivdumpsync.SiteControls.sync(context,it.canonicalUrl)
        }
        stats.entities = maxOf(stats.entities, entities.size)
        for ((entityIndex, entity) in entities.withIndex()) {
            if (!SyncControl.checkpoint()) return
            // Manual Check New must work independently from the automatic
            // Sync toggle; scheduled Live runs still require opt-in.
            if(!targeted &&
                !com.azrael.pixivdumpsync.SiteControls.sync(context,entity.canonicalUrl))
                continue
            val adapter = AdapterRegistry.forSource(entity.source,context)
            val exactAlbumRequest=entity.source==SourceId.COSPLAYTELE &&
                CosplayTeleVideoCompleteness.exactEntitySelection(
                    targetEntityId,entity.entityId,entity.kind)
            if (!adapter.enabled) {
                stats.errors++
                db.setEntityError(entity.source, entity.entityId, adapter.statusLabel)
                continue
            }
            val message = "Live • " + (entityIndex + 1) + "/" + entities.size + " • " + entity.displayName
            SyncControl.updateMessage(message)
            progress(message)
            fun current()=authorized(db,entity,SyncMode.LIVE,targeted)
            val paged=adapter as? PagedGallerySource
            val history=try{paged?.let{GalleryHistory(db,entity,it,::current)}}catch(t:Exception){
                stats.errors++
                db.setEntityError(entity.source,entity.entityId,"Could not open the saved gallery registration")
                continue
            }
            var issue:String?=null
            val branches:List<GalleryHistory.Branch?> = history?.branches()?:listOf(null)
            for(branch in branches)try{
                if(!SyncControl.checkpoint())return
                check(current()){"Gallery registration changed"}
                val cursor=if(branch!=null)branch.liveCursor else entity.liveCursor
                val stream=if(branch==null)adapter.enumerateGalleries(entity.toSourceEntity())
                    else GalleryListing.stream(requireNotNull(paged),entity.toSourceEntity(),branch.root,::current)
                // A new feed retrieves its latest original. Subsequent scans
                // must encounter the saved boundary, including empty runs.
                val galleries=GalleryRequestScope.checkedHead(stream,cursor){
                    if(branch!=null)requireNotNull(history).lostBoundary(branch)
                }
                if(cursor.isNullOrBlank()&&galleries.isEmpty())
                    throw AdapterException("No original gallery was returned")
                var owned=branch
                for(gallery in galleries.asReversed()){
                    if(!SyncControl.checkpoint())return
                    check(current()){"Gallery registration changed"}
                    val completed=processGallery(entity,gallery,adapter,db,files,flow,stats,progress,
                        exactSelection=exactAlbumRequest,
                        manuallyRequestedSite=targeted&&entity.source==SourceId.COSPLAYTELE)
                    if(!SyncControl.checkpoint())return
                    check(current()){"Gallery registration changed"}
                    if(!completed&&!db.editionHeld(gallery)){
                        issue="Album incomplete. Its position and retry were saved."
                        db.queueRetry(gallery,"Live album incomplete")
                        stats.incompleteGalleries++
                        break
                    }
                    if(!completed)stats.incompleteGalleries++
                    db.clearRetry(gallery)
                    if(owned==null)db.setLiveCursor(entity.source,entity.entityId,gallery.stableId)
                    else {
                        val ledger=requireNotNull(history)
                        val previous=requireNotNull(owned)
                        ledger.saveLive(previous,gallery.stableId)
                        owned=ledger.branches().single{it.root==previous.root}
                    }
                }
            }catch(t:Exception){
                if(SyncControl.isStopping()||Thread.currentThread().isInterrupted||t is SyncCancelledException){
                    stats.interrupted=true
                    return
                }
                stats.errors++
                issue=if(t is AdapterException)t.message else "Could not finish this gallery check. Reopen the source to retry."
            }
            if(current())db.setEntityError(entity.source,entity.entityId,
                if(entity.source==SourceId.ADAPTIVE&&db.editionReviews(entity.entityId)>0)
                    EditionReview.MESSAGE else issue)
        }
    }

    /** Nonblocking authority check usable inside an SQLite commit too. */
    private fun authorized(db:GalleryDb,entity:EntityRecord,mode:SyncMode,targeted:Boolean):Boolean=
        !SyncControl.isStopping()&&!Thread.currentThread().isInterrupted&&
            com.azrael.pixivdumpsync.AppPower.enabled(context)&&db.current(entity,targeted,mode)&&
            (targeted||if(mode==SyncMode.LIVE)
                com.azrael.pixivdumpsync.SiteControls.sync(context,entity.canonicalUrl)
                else com.azrael.pixivdumpsync.SiteControls.backfill(context,entity.canonicalUrl))

    private fun runBackfill(
        db: GalleryDb,
        files: MediaStoreFiles,
        flow: FlowLinkEmitter,
        stats: Stats,
        progress: (String) -> Unit,
        targetEntityId: String? = null,
        targetSiteHost: String? = null,
        targetSiteSource: String? = null
    ) {
        // A user-initiated exact gallery or site BACKFILL is an explicit
        // command, independent of the provider's automatic-history switch.
        // The switch still controls untargeted scheduled background passes.
        val targeted = targetEntityId != null || targetSiteHost != null ||
            targetSiteSource != null
        val entities=GalleryRequestScope.select(db.listEntities(),targetEntityId,
            targetSiteHost,targetSiteSource){
            com.azrael.pixivdumpsync.SiteControls.backfill(context,it.canonicalUrl)
        }
        stats.entities = maxOf(stats.entities, entities.size)
        for ((entityIndex, entity) in entities.withIndex()) {
            if (!SyncControl.checkpoint()) return
            if(!targeted &&
                !com.azrael.pixivdumpsync.SiteControls.backfill(context,entity.canonicalUrl))
                continue
            val adapter = AdapterRegistry.forSource(entity.source,context)
            if (!adapter.enabled) {
                stats.errors++
                db.setEntityError(entity.source, entity.entityId, adapter.statusLabel)
                continue
            }
            val selectedAlbum=entity.kind=="selected_album" ||
                (targetEntityId!=null && entity.kind=="gallery_only")
            val exactAlbumRequest=entity.source==SourceId.COSPLAYTELE &&
                CosplayTeleVideoCompleteness.exactEntitySelection(
                    targetEntityId,entity.entityId,entity.kind)
            val prefix=if(selectedAlbum)
                "Selected album • "+entity.displayName
                else "Backfill • " + (entityIndex + 1) + "/" + entities.size + " • " + entity.displayName
            SyncControl.updateMessage(prefix)
            progress(prefix)
            try {
                if(entity.source==SourceId.ADAPTIVE){
                    runAdaptiveBackfill(entity,adapter,db,files,flow,stats,progress,targeted)
                    continue
                }
                val native=adapter as? PagedGallerySource
                    ?:throw AdapterException("This gallery provider has no resumable listing")
                runNativeBackfill(entity,native,db,files,flow,stats,progress,targeted,
                    exactAlbumRequest,selectedAlbum,prefix)
            } catch (t: Throwable) {
                if (SyncControl.isStopping() || t is SyncCancelledException || Thread.currentThread().isInterrupted){
                    stats.interrupted=true
                    return
                }
                stats.errors++
                val reason = if(t is AdapterException)t.message?:"Publisher listing unavailable"
                    else "Backfill paused. Check the saved provider and retry."
                db.setEntityError(entity.source, entity.entityId, reason)
                SyncControl.updateMessage(reason)
                progress(reason)
            }
        }
    }

    private fun runNativeBackfill(
        entity:EntityRecord,adapter:PagedGallerySource,db:GalleryDb,files:MediaStoreFiles,
        flow:FlowLinkEmitter,stats:Stats,progress:(String)->Unit,targeted:Boolean,
        exactAlbumRequest:Boolean,selectedAlbum:Boolean,prefix:String
    ){
        fun current()=authorized(db,entity,SyncMode.BACKFILL,targeted)
        fun checkpoint(){
            if(!SyncControl.checkpoint())throw SyncCancelledException()
            check(current()){"Gallery authorization changed"}
        }
        fun receive(gallery:GalleryRef):Boolean {
            checkpoint()
            val message=if(selectedAlbum)"Selected album • "+gallery.title+
                " • "+stats.mediaDownloaded+" original files received"
                else entity.displayName+" / "+stats.mediaDownloaded+" new originals"
            SyncControl.updateMessage(message)
            progress(message)
            val completed=processGallery(entity,gallery,adapter,db,files,flow,stats,progress,
                exactSelection=exactAlbumRequest,
                manuallyRequestedSite=targeted&&entity.source==SourceId.COSPLAYTELE)
            checkpoint()
            return completed
        }
        stats.nativeHistoryUsed=true
        checkpoint()
        val ledger=GalleryHistory(db,entity,adapter,::current)
        val tried=mutableMapOf<String,Pair<String,Boolean>>()
        var retryFailed=false
        var newFailure=false
        var progressed=false
        // Existing retry inventory is independent of newly staged work.
        for(retry in db.pendingRetries(entity,GalleryBackfillBudget.PRIOR_RETRIES)){
            val ok=receive(retry)
            tried[retry.stableId]=retry.canonicalUrl to ok
            if(ok)db.clearRetry(retry) else {
                retryFailed=true
                db.queueRetry(retry,"Gallery still incomplete")
            }
        }
        var batch=ledger.pending(GalleryBackfillBudget.NEW_GALLERIES_PER_PASS)
        if(batch.isEmpty()){
            // One page, rotating between branches. Do not probe the
            // already-saved page again just to consume its next four rows.
            val branch=ledger.branches().filter{it.address!=null}
                .minWithOrNull(compareBy<GalleryHistory.Branch>{it.blocked}.thenBy{it.serviced})
            if(branch!=null){
                checkpoint()
                val page=GalleryListing.read(adapter,entity.toSourceEntity(),branch.root,requireNotNull(branch.address))
                checkpoint()
                progressed=ledger.stage(branch,page)
                batch=ledger.pending(GalleryBackfillBudget.NEW_GALLERIES_PER_PASS)
            }
        }
        var inspected=0
        for(work in batch){
            if(GalleryBackfillBudget.hasMore(inspected,retryFailed||newFailure))break
            checkpoint()
            if(!ledger.due(work))continue
            val ref=work.gallery
            val earlier=tried[ref.stableId]
            when{
                earlier!=null->{
                    check(earlier.first==ref.canonicalUrl){"Gallery retry identity changed"}
                    ledger.acknowledge(work,earlier.second)
                }
                // Do not turn a restart into another transfer before the
                // saved retry delay. The exact retry is already durable.
                db.ownsRetry(ref)->ledger.acknowledge(work,false)
                receive(ref)->ledger.acknowledge(work,true)
                else->{
                    ledger.acknowledge(work,false,"Incomplete album or download error")
                    newFailure=true
                }
            }
            inspected++
            progressed=true
            if(!targeted&&serviceQueuedLive(db,files,flow,stats,progress)){
                SyncControl.setMode(SyncMode.BACKFILL)
                SyncControl.updateMessage(prefix)
                progress("Resuming "+prefix)
            }
        }
        checkpoint()
        val branches=ledger.branches()
        val pending=ledger.pending(1).isNotEmpty()
        val more=pending||branches.any{it.address!=null&&!it.blocked}
        val blocked=branches.any{it.blocked}
        val retries=db.retryCount(entity.source,entity.entityId)
        if(more||blocked||retries>0||newFailure||retryFailed){
            stats.incompleteGalleries++
            if(GalleryBackfillBudget.continueAdaptive(targeted,more,progressed,newFailure))
                stats.nativeContinuation=true
            val reason=when{
                blocked->"The next gallery page could not be verified. Current originals and page retained."
                retries>0->"$retries galleries still need retry. Other pages were preserved."
                else->"Gallery history checkpoint saved. More originals remain."
            }
            db.setEntityError(entity.source,entity.entityId,reason)
            progress(reason)
        }else{
            ledger.finish()
            stats.nativeBackfillComplete=true
            db.setEntityError(entity.source,entity.entityId,null)
        }
    }

    /**
     * Adaptive catalogues already have an atomic page ledger. Consume its
     * stable URL worklist instead of enumerating from the homepage and
     * dropping a mutable offset on EVERY four-file transfer slice.
     */
    private fun runAdaptiveBackfill(
        entity:EntityRecord,adapter:SourceAdapter,db:GalleryDb,files:MediaStoreFiles,
        flow:FlowLinkEmitter,stats:Stats,progress:(String)->Unit,targeted:Boolean
    ){
        val source=entity.canonicalUrl
        fun registration()=com.azrael.pixivdumpsync.SourceIndexDb(context).use{index->
            index.sources().singleOrNull{it.url==source&&it.adapter==
                com.azrael.pixivdumpsync.AdaptiveProviderActions.ADAPTER}
        }?:throw AdapterException("Adaptive provider is not registered")
        fun pending(limit:Int)=com.azrael.pixivdumpsync.SourceIndexDb(context).use{
            it.pendingAdaptiveAcquisition(source,limit)
        }
        fun allowed():Boolean{
            if(!SyncControl.checkpoint())return false
            check(authorized(db,entity,SyncMode.BACKFILL,targeted)){"Gallery authorization changed"}
            return true
        }
        var state=registration()
        var failed=false
        var newFailure=false
        var progressed=false
        var attempted=0
        val visited=hashSetOf<String>()
        // Existing retry obligations remain in their original ledger.
        for(retry in db.pendingRetries(entity,GalleryBackfillBudget.PRIOR_RETRIES)){
            if(!allowed())return
            visited+=retry.stableId
            val completed=processGallery(entity,retry,adapter,db,files,flow,stats,progress)
            if(!SyncControl.checkpoint())return
            if(completed)db.clearRetry(retry) else if(!db.editionHeld(retry)){
                db.queueRetry(retry,"Original retry remains incomplete")
                failed=true
            }
        }
        var batch=pending(GalleryBackfillBudget.NEW_GALLERIES_PER_PASS)
        if(batch.isEmpty()&&!state.historyComplete){
            if(!allowed())return
            val prior=state
            // One provider page per transfer slice; the catalogue cursor
            // advances atomically with the registered URLs.
            // Wait for pause only outside SQLite. A stop still invalidates
            // the pending catalogue transaction before it commits.
            com.azrael.pixivdumpsync.AdaptiveProviderActions.scan(context,state,
                stop={!SyncControl.checkpoint()},manual=targeted,previewOnly=false,maxPages=1,
                commitAllowed={authorized(db,entity,SyncMode.BACKFILL,targeted)})
            if(!SyncControl.checkpoint())return
            state=registration()
            progressed=state.historyComplete||state.cursor!=prior.cursor
            if(!progressed)throw AdapterException("Provider history cursor did not advance")
            batch=pending(GalleryBackfillBudget.NEW_GALLERIES_PER_PASS)
        }
        for(row in batch){
            if(!allowed())return
            if(GalleryBackfillBudget.hasMore(attempted,failed))break
            val ref=GalleryRef(SourceId.ADAPTIVE,
                KyoraSelectedGalleryIdentity.galleryId(SourceId.ADAPTIVE,row.url),
                entity.entityId,row.url,row.title)
            if(visited.add(ref.stableId)){
                val completed=processGallery(entity,ref,adapter,db,files,flow,stats,progress)
                if(!SyncControl.checkpoint())return
                if(completed)db.clearRetry(ref) else if(!db.editionHeld(ref)){
                    // Retry MUST be durable before acknowledging the worklist.
                    db.queueRetry(ref,"Selected originals remain incomplete")
                    failed=true;newFailure=true
                }
            }
            if(!allowed())return
            // A retry already processed above may also be the first
            // unacknowledged work item after a process death. Its persisted
            // result suffices; do not skip it forever or transfer twice.
            check(com.azrael.pixivdumpsync.SourceIndexDb(context).use{
                it.acknowledgeAdaptiveAcquisition(source,row)
            }){"Adaptive acquisition worklist changed during transfer"}
            attempted++
            progressed=true
        }
        state=registration()
        val more=pending(1).isNotEmpty()||!state.historyComplete
        val retries=db.retryCount(SourceId.ADAPTIVE,entity.entityId)
        val reviews=db.editionReviews(entity.entityId)
        if(reviews>0){
            stats.editionReview=true
            stats.reviewHandoff=targeted&&!more&&retries==0
        }
        if(more||retries>0||failed||reviews>0){
            stats.incompleteGalleries++
            // Requeue useful bounded work at the tail of the foreground
            // queue. Do not immediately spin on a failed or rate-limited
            // original, and never turn a manual job into automatic sync.
            if(GalleryBackfillBudget.continueAdaptive(targeted,more,progressed,newFailure))stats.adaptiveContinuation=true
            db.setEntityError(SourceId.ADAPTIVE,entity.entityId,when{
                reviews>0->EditionReview.MESSAGE
                retries>0->"$retries original selections need retry"
                more->"Provider history acquisition pending"
                else->"Provider acquisition incomplete"
            })
            progress(if(reviews>0)EditionReview.MESSAGE
                else if(more)"Provider acquisition checkpoint saved; more originals remain"
                else "Provider acquisition has outstanding retries")
        }else{
            stats.adaptiveBackfillComplete=true
            db.setEntityError(SourceId.ADAPTIVE,entity.entityId,null)
        }
    }

    private fun serviceQueuedLive(
        db: GalleryDb,
        files: MediaStoreFiles,
        flow: FlowLinkEmitter,
        stats: Stats,
        progress: (String) -> Unit
    ): Boolean {
        if (!SyncControl.takePendingLive()) return false
        SyncControl.setMode(SyncMode.LIVE)
        progress("Backfill yielded to queued Live Sync")
        runLive(db, files, flow, stats, progress)
        return true
    }

    private fun processGallery(
        entity: EntityRecord,
        ref: GalleryRef,
        adapter: SourceAdapter,
        db: GalleryDb,
        files: MediaStoreFiles,
        flow: FlowLinkEmitter,
        stats: Stats,
        progress: (String) -> Unit,
        exactSelection:Boolean=false,
        manuallyRequestedSite:Boolean=false
    ): Boolean {
        stats.galleriesSeen++
        // Cancel All must not be undone by an automatic sync or rescan. Do
        // not touch the gallery, its retry inventory, or any owner files.
        if(!exactSelection && db.galleryCancelled(ref.source,ref.stableId)){
            progress("Owner-cancelled gallery skipped • "+ref.title)
            return true
        }
        if(db.editionHeld(ref)){
            // The retry inventory already owns this unresolved selection.
            // Continue scanning siblings without crediting a completion.
            stats.editionReview=true
            stats.incompleteGalleries++
            progress(EditionReview.MESSAGE)
            return true
        }
        db.upsertGallery(ref, TransferState.PENDING)
        return try {
            SyncControl.updateMessage("Reading album manifest · "+ref.title.take(90))
            val (meta, selectedOriginals) = adapter.fetchGallery(ref)
            val mediaItems=IllustratedBookPlan.pack(meta,selectedOriginals)
            // The original 37-photo Cosplay selection had 54 media rows
            // because recommendation thumbnails were assigned to the album.
            // Reconcile only if the publisher's explicit image count agrees
            // with the exact, scoped original list. Existing files are kept.
            if(SelectedAlbumScope.owns(meta.canonicalUrl)){
                val declared=SelectedAlbumScope.advertisedCount(
                    ref.title,meta.title)
                // Image counts must ignore legitimate embedded videos and
                // video-only archives; publisher full-size archives are
                // verified separately using expectedArchivePhotos.
                val photoSetVerified=SelectedAlbumScope.verifySelectedPhotos(
                    declared,mediaItems)
                if(photoSetVerified){
                    val moved=db.detachUnverifiedSelectedAlbumMedia(
                        meta.source,meta.stableId,
                        GalleryOriginalSetPolicy.retainedIds(mediaItems,
                            db.galleryMedia(meta.source,meta.stableId)))
                    if(moved>0)progress(
                        "Separated $moved unrelated saved files from "+
                            meta.title+" without deleting originals")
                }
            }
            db.updateGalleryMeta(meta, mediaItems.size)
            // Metadata is read before downloading any gallery image.
            val excluded = TagExclusions.firstBlocked(meta.tags, Prefs.effectiveExcludedTags(context, entity))
            if (excluded != null) {
                db.setGalleryState(meta.source, meta.stableId, TransferState.SKIPPED, "Excluded tag: $excluded")
                stats.galleriesSkippedTags++
                progress("Skipped tag '$excluded' • " + meta.title)
                return true // Advance Live cursor without downloading any files.
            }
            require(mediaItems.isNotEmpty()||meta.expectedVideoCount?.let{it>0}==true){
                "No original media returned by the album"
            }
            var allComplete = true
            var transferError:String?=null
            val selectedById=mediaItems.associateBy{it.stableId}
            if(meta.source==SourceId.ADAPTIVE){
                for(record in db.galleryMedia(meta.source,meta.stableId)){
                    if(record.state!=TransferState.COMPLETE)continue
                    selectedById[record.mediaId]?.let{files.requireSavedEdition(record,it)}
                }
            }
            // Network transfers and exact staged revision stamps are
            // independent; final receipt and dedup commits are not. Transfer
            // three originals in bounded batches, then commit on this thread.
            // This avoids racing the shared GalleryDb/MediaStore dedup ledger
            // and prevents queues containing thousands of scheduled futures.
            fun commitSaved(entries:List<ExtractedDownload>,archive:MediaRef?=null,archiveHash:String?=null){
                val committed=db.commitVerifiedReceipts(entity.entityId,entries,archive,archiveHash)
                if(committed.held.isNotEmpty()){
                    allComplete=false
                    progress("Owner-held receipt preserved; gallery remains incomplete")
                }
                for(accepted in committed.accepted){
                    if(!accepted.newlyRecorded)continue
                    if(accepted.duplicateOf!=null)stats.mediaDeduped++
                    else{
                        stats.mediaDownloaded++
                        flow.mediaDownloaded(entity,meta,accepted.entry.media,accepted.entry.result)
                    }
                }
            }
            val workers = java.util.concurrent.Executors.newFixedThreadPool(3)
            try {
                for (batch in mediaItems.withIndex().chunked(3)) {
                    if (!SyncControl.checkpoint()) return false
                    val scheduled = mutableListOf<Pair<MediaRef,
                        java.util.concurrent.Future<DownloadOutcome>>>()
                    for ((position, media) in batch) {
                        if (!SyncControl.checkpoint()) return false
                        db.upsertMedia(entity.entityId, media)
                        val exclusions = Prefs.effectiveExcludedTags(context,entity)
                        val blockedPost = TagExclusions.firstBlocked(media.tags,exclusions)
                            ?:TagExclusions.firstBlocked(meta.tags,exclusions)
                        if (blockedPost != null) {
                            val saved = db.media(media.source, media.stableId)
                            if (saved?.state != TransferState.COMPLETE ||
                                !files.hasSavedReceipt(saved,media)) {
                                db.setMediaState(media.source, media.stableId,
                                    TransferState.SKIPPED)
                            }
                            continue
                        }
                        val existing = db.media(media.source, media.stableId)
                        // User cancellation persists across backfill and live
                        // rescans. upsertMedia updates metadata, not state.
                        // Never restart a deliberately discarded original.
                        if (existing?.state == TransferState.CANCELLED) {
                            allComplete=false
                            continue
                        }
                        if (existing != null && existing.state == TransferState.COMPLETE &&
                            files.hasSavedReceipt(existing,media)) {
                            // A saved archive and its extracted member receipts
                            // are distinct. Repair missing members from the
                            // existing verified local archive, never download a
                            // second copy or remove the owner's original.
                            if(media.kind==MediaKind.ARCHIVE){
                                val records=db.galleryMedia(meta.source,meta.stableId)
                                val valid=records.filter{
                                    it.state==TransferState.COMPLETE &&
                                        files.hasSavedReceipt(it,selectedById[it.mediaId])
                                }.map{it.mediaId}.toSet()
                                val manifest=db.archiveReceipt(media,existing.sha256)
                                val currentMembers=if(manifest==null)records else records.filter{it.mediaId in manifest}
                                if(GalleryOriginalSetPolicy.archiveRecoveryHeld(media,currentMembers)){
                                    allComplete=false
                                    progress("Archive contains an owner-held member; saved files retained")
                                }else if(!GalleryOriginalSetPolicy.archiveReceiptComplete(media,manifest,records,valid)||
                                        GalleryOriginalSetPolicy.archiveNeedsRecovery(media,currentMembers,valid)){
                                    try{
                                        val recovered=files.recoverArchiveMembers(media,existing)
                                        commitSaved(recovered,media,requireNotNull(existing.sha256))
                                        progress("Recovered archive member receipts from saved original")
                                    }catch(e:Exception){
                                        if(e is SyncCancelledException ||
                                            e is InterruptedException) return false
                                        allComplete=false
                                        progress("Saved archive recovery failed: "+
                                            (e.message?:e.javaClass.simpleName).take(160))
                                    }
                                }
                            }
                            continue
                        }
                        // A completed record reached here only if its own
                        // durable receipt is missing or no longer matches.
                        // Do not open the remote file a second time before
                        // entering the existing retained-original recovery.
                        SyncControl.updateMessage(meta.title + " • " +
                            (position + 1) + "/" + mediaItems.size)
                        db.markMediaDownloading(media)
                        scheduled += media to workers.submit<DownloadOutcome> {
                            downloadWithRetry(files, meta, media)
                        }
                    }
                    var rateLimited = false
                    var review=false
                    for ((media, future) in scheduled) {
                        try {
                            val outcome = future.get()
                            // The source archive can yield additional genuine
                            // images and videos. Preserve all of its receipts.
                            val receipts=listOf(ExtractedDownload(media,outcome.primary))+outcome.extracted
                            if(media.kind==MediaKind.ARCHIVE)
                                commitSaved(receipts,media,outcome.primary.sha256)
                            else commitSaved(receipts)
                        } catch (failure: Throwable) {
                            val cause = if (failure is java.util.concurrent.ExecutionException)
                                failure.cause ?: failure else failure
                            if (cause is VirtualMachineError || cause is ThreadDeath)
                                throw cause
                            if (SyncControl.isStopping() ||
                                cause is SyncCancelledException ||
                                cause is InterruptedException) return false
                            allComplete = false
                            val detail=when(cause){
                                is HttpStatusException->"Publisher returned HTTP "+cause.code
                                is InteractiveProviderRequiredException->
                                    // Preserve the publisher's concrete reason for the
                                    // owner's 4KHD original-resolution failures.
                                    // Do not leak share URLs, tokens or access cookies.
                                    (cause.provider+": "+
                                        cause.message.orEmpty()
                                            .substringBefore("https://")
                                            .substringBefore("http://")
                                            .take(135)).take(150)
                                else->(cause.message?:cause.javaClass.simpleName).substringBefore("https://").take(150)
                            }
                            transferError=detail
                            progress("Original transfer failed · "+detail)
                            if(cause is EditionReview){
                                review=true
                                db.markEditionReview(media)
                            }else if (cause is HttpStatusException) {
                                val state = when (cause.code) {
                                    401, 403, 404, 410 -> TransferState.INACCESSIBLE
                                    429, 500, 502, 503, 504 -> TransferState.RETRYING
                                    else -> TransferState.PARTIAL
                                }
                                db.setMediaState(media.source, media.stableId, state)
                                if (cause.code == 429) rateLimited = true
                            } else if(cause is com.asterion.nexus.GalleryDestinationDeferred){
                                db.setMediaState(media.source,media.stableId,TransferState.RETRYING)
                                // Destination/authorization backpressure applies
                                // to further originals in this batch's gallery.
                                rateLimited=true
                            } else if(cause is InteractiveProviderRequiredException){
                                db.setMediaState(media.source,media.stableId,
                                    TransferState.INACCESSIBLE)
                                progress("Original requires normal provider access: "+
                                    cause.provider)
                            } else {
                                db.setMediaState(media.source, media.stableId,
                                    TransferState.RETRYING)
                            }
                        }
                    }
                    // Stop scheduling new batches when a publisher rate-limits.
                    // Already-started files retain their individual receipts.
                    if(review)throw EditionReview()
                    if (rateLimited) break
                }
            } finally {
                workers.shutdownNow()
            }

            var officialArchiveComplete=true
            val officialArchive=mediaItems.singleOrNull {
                it.expectedArchivePhotos!=null
            }
            val expected=officialArchive?.expectedArchivePhotos
            if(officialArchive!=null && expected!=null){
                val memberPrefix="archive:"+officialArchive.normalizedUrl+"#"
                val archiveRows=db.galleryMedia(meta.source,meta.stableId)
                val primary=archiveRows.firstOrNull{it.mediaId==officialArchive.stableId}
                val memberManifest=db.archiveReceipt(officialArchive,primary?.sha256).orEmpty()
                val extracted=archiveRows.filter{record->
                        record.mediaId in memberManifest && record.sha256==memberManifest[record.mediaId] &&
                        record.url.startsWith(memberPrefix) &&
                        record.filename.orEmpty().matches(
                            Regex("""(?i)^.*\.(?:jpg|jpeg|png|gif|webp|avif)$""")) &&
                        record.state==TransferState.COMPLETE &&
                        files.hasSavedReceipt(record,selectedById[record.mediaId])
                    }
                if(extracted.size!=expected){
                    officialArchiveComplete=false
                    progress("4KHD full-HD archive incomplete: "+
                        extracted.size+" extracted photos, expected "+expected)
                }else{
                    // Only a verified original archive of exactly the
                    // advertised size can displace old webpage previews.
                    db.detachUnverifiedSelectedAlbumMedia(
                        meta.source,meta.stableId,
                        memberManifest.keys+officialArchive.stableId)
                    db.updateGalleryMeta(meta,expected)
                }
            }
            val records = db.galleryMedia(meta.source, meta.stableId)
            // The installed DB contains old unrelated/gallery-wide media
            // rows. They are inventory, not members of the authoritative
            // selected original list. Keep every historical record intact,
            // but do not let unrelated failed rows veto correct originals.
            val validIds=records.asSequence().filter {
                it.state==TransferState.SKIPPED ||
                    (it.state==TransferState.COMPLETE &&
                        files.hasSavedReceipt(it,selectedById[it.mediaId]))
            }.map{it.mediaId}.toSet()
            val requiredIds=mediaItems.map{it.stableId}.toSet()
            val missingVideos=if(meta.source==SourceId.COSPLAYTELE){
                val audit=CosplayTeleVideoCompleteness.audit(meta.expectedVideoCount,
                    mediaItems,records,validIds)
                // Reconcile the existing VideoFlow job after its verified
                // local original has completed. Previously Kyora queued
                // that exact article but never consumed its saved receipt.
                if(!audit.complete && audit.expectedVideos==1 &&
                    mediaItems.none{it.kind==MediaKind.VIDEO}){
                    val verified=runCatching{
                        com.asterion.videoflow.VideoDb(context).use{
                            it.hasPublishedNexusOriginal(context,meta.canonicalUrl)
                        }
                    }.getOrDefault(false)
                    CosplayTeleVideoCompleteness.audit(meta.expectedVideoCount,
                        mediaItems,records,validIds,verified)
                }else audit
            }else null
            if(missingVideos!=null && !missingVideos.complete){
                stats.incompleteGalleries++
                progress("CosplayTele video originals incomplete: "+
                    missingVideos.verifiedVideos+" saved, "+
                    missingVideos.expectedVideos+" advertised; "+
                    "photos retained, no preview counted as a video")
            }
            if(meta.source==SourceId.COSPLAYTELE &&
                CosplayTeleVideoCompleteness.queueVideoFallback(
                    exactSelection,missingVideos,
                    mediaItems.any{it.kind==MediaKind.ARCHIVE},
                    manuallyRequestedSite=manuallyRequestedSite) &&
                com.azrael.pixivdumpsync.AppPower.enabled(context) &&
                com.asterion.videoflow.VideoSiteProfiles.isVideoPage(
                    meta.canonicalUrl)){
                // The owner's explicitly selected album stays in Kyora for
                // its photos. A missing declared VIDEO is queued once as the
                // very same selected article in VideoFlow; no other source
                // or unrelated scene is substituted. Schedule after the
                // gallery worker releases media buffers, not immediately.
                val queued=runCatching{
                    com.asterion.videoflow.VideoDb(context).use{db->
                        db.addVideo(meta.canonicalUrl,
                            "CosplayTele video: "+meta.title,
                            origin=if(exactSelection)"user" else "website")
                    }
                }.getOrDefault(false)
                if(queued){
                    com.asterion.videoflow.Scheduling.requestRetry(
                        context,90_000L)
                    progress("CosplayTele video queued separately in Videos"+
                        " after selected gallery; photos preserved")
                }
            }
            val archivesComplete=mediaItems.filter{it.kind==MediaKind.ARCHIVE}.all{archive->
                val record=records.firstOrNull{it.mediaId==archive.stableId}
                record?.state==TransferState.SKIPPED||
                    GalleryOriginalSetPolicy.archiveReceiptComplete(archive,
                        db.archiveReceipt(archive,record?.sha256),records,validIds)
            }
            val diskComplete=officialArchiveComplete && archivesComplete &&
                GalleryOriginalSetPolicy.complete(requiredIds,validIds,
                    verifiedIndependentMember=missingVideos?.let{it.expectedVideos>0&&it.complete}==true) &&
                (missingVideos?.complete!=false)

            if (!SyncControl.checkpoint()) {
                stats.interrupted=true
                db.setGalleryState(meta.source,meta.stableId,TransferState.PARTIAL,"Transfer interrupted; receipts retained")
                return false
            }
            if (allComplete && diskComplete) {
                db.setGalleryState(meta.source, meta.stableId, TransferState.COMPLETE)
                stats.galleriesCompleted++
                flow.galleryDownloaded(entity, meta)
                progress("Complete • " + meta.title)
                true
            } else {
                db.setGalleryState(meta.source, meta.stableId, TransferState.PARTIAL,
                    transferError?:"Original files or verified archive members remain incomplete")
                false
            }
        } catch (e: EditionReview) {
            if(!SyncControl.isStopping()&&db.holdEdition(ref)){
                stats.editionReview=true
                progress(EditionReview.MESSAGE)
            }
            false
        } catch (e: HttpStatusException) {
            stats.errors++
            val state = if (e.code in listOf(401,403,404,410)) TransferState.INACCESSIBLE else TransferState.RETRYING
            db.setGalleryState(ref.source, ref.stableId, state, e.message)
            false
        } catch (t: Throwable) {
            if (SyncControl.isStopping() || t is SyncCancelledException) return false
            stats.errors++
            db.setGalleryState(ref.source, ref.stableId, TransferState.RETRYING, t.message ?: t.javaClass.simpleName)
            false
        }
    }

    private fun downloadWithRetry(files: MediaStoreFiles,
                                  meta: GalleryMeta, media: MediaRef): DownloadOutcome {
        var last: Throwable? = null
        for (attempt in 0..3) {
            if (!SyncControl.checkpoint()) throw SyncCancelledException()
            try {
                return files.download(meta, media)
            } catch(e:com.asterion.nexus.GalleryDestinationDeferred){
                // Mapping, authorization and durable outbox recovery are not
                // publisher failures; retrying the original four times is wrong.
                throw e
            } catch(e:GalleryMetadataTimeoutException){
                // The full bounded metadata attempt is already exhausted.
                // Repeating it four times only hides the failed stage.
                throw e
            } catch (e: HttpStatusException) {
                if (e.code !in listOf(408, 429, 500, 502, 503, 504)) throw e
                last = e
            } catch (e: java.io.IOException) {
                last = e
            }
            if (attempt < 3) {
                val pauseMs = if (last is HttpStatusException &&
                    (last as HttpStatusException).code == 429) 5000L
                    else 1200L * (attempt + 1)
                var slept = 0L
                while (slept < pauseMs) {
                    if (!SyncControl.checkpoint()) throw SyncCancelledException()
                    Thread.sleep(200L)
                    slept += 200L
                }
            }
        }
        throw (last ?: java.io.IOException("Transfer retry exhausted"))
    }

    private fun EntityRecord.toSourceEntity() =
        SourceEntity(source, entityId, displayName, canonicalUrl, kind)
}
