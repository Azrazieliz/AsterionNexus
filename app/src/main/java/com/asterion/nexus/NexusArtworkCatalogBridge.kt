package com.asterion.nexus

import com.ailm.android.runtime.NexusAutomationPolicy
import com.ailm.android.runtime.NexusAutomationPolicy.Feature

import android.content.Context
import com.ailm.android.runtime.NexusArtworkCatalogEntry
import com.ailm.android.runtime.NexusArtworkCatalogStore
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.InterruptedIOException

/** Supplies the canonical Core Start action with its existing connected Nexus
 * library. This consumes directory metadata only: no acquisition, hashing,
 * thumbnails, original downloads, inference or moves are performed here. */
object NexusArtworkCatalogBridge {
    const val EVIDENCE_PREFS = "nexus_artwork_catalog_intake_v1"

    fun install(context: Context) {
        val app = context.applicationContext
        StandaloneRuntime.installDuplicateRetention(NexusDuplicateRetention(app))
        StandaloneRuntime.installNexusExactCloudRatingAuthority{pin->
            // This bridge is a read-only effective-rating authority for
            // candidate projection/Review and final policy, not owner-event
            // ingress. Verified equivalent lineage retains the real prior
            // personal rating without creating another training feedback.
            NexusRegistry(app).galleryRatingDecisions(pin.sha256,checkNotNull(pin.account),checkNotNull(pin.remoteId),
                checkNotNull(pin.bytes),checkNotNull(pin.modified),checkNotNull(pin.checksum).lowercase(java.util.Locale.ROOT))
                .map{com.ailm.android.runtime.PersonalRating.Decision(it.score,it.observedAt)}+
                listOfNotNull(pin.sha256?.let{NexusGalleryEditionFacts.retained(app,it)?.decision})
        }
        fun existingRatingProof(pin:StandaloneRuntime.NexusRatingSource):StandaloneRuntime.NexusExactRatingProof?{
            val account=pin.account?:return null
            val path=pin.path?:return null
            val fsId=pin.remoteId?:return null
            val bytes=pin.bytes?:return null
            val modified=pin.modified?:return null
            val checksum=pin.checksum?.lowercase(java.util.Locale.ROOT)?:return null
            if(fsId<=0||bytes<=0||modified<=0||!checksum.matches(Regex("[0-9a-f]{32}")))return null
            val registry=NexusRegistry(app)
            val original=registry.remote(account,fsId)?:return null
            if(original.path!=path||original.length!=bytes||original.md5!=checksum||original.verifiedAt<=0||
                !registry.hasVerifiedCloudLocation(original))return null
            return StandaloneRuntime.NexusExactRatingProof(original.sha256,
                registry.verifiedCloudReadbackAt(account,fsId,path,bytes,checksum,original.sha256))
        }
        fun confirmedRatingDeparture(pin:StandaloneRuntime.NexusRatingSource):Boolean{
            val account=pin.account?:return false
            val fsId=pin.remoteId?:return false
            val bytes=pin.bytes?:return false
            val modified=pin.modified?:return false
            val md5=pin.checksum?.lowercase(java.util.Locale.ROOT)?:return false
            if(fsId<=0||bytes<=0||modified<=0||!md5.matches(Regex("[0-9a-f]{32}")))return false
            return NexusCloudOperations.confirmedRatingDeparture(app,account,fsId,bytes,md5,modified)
        }
        fun restoredRatingException(pin:StandaloneRuntime.NexusRatingSource):Boolean{
            val account=pin.account?:return false;val fsId=pin.remoteId?:return false;val bytes=pin.bytes?:return false
            val md5=pin.checksum?.lowercase(java.util.Locale.ROOT)?:return false
            if(fsId<=0||bytes<=0||!md5.matches(Regex("[0-9a-f]{32}")))return false
            return NexusDownloadV11Store(app).use{it.ratingRestoreException(account,fsId,bytes,md5)}
        }
        StandaloneRuntime.installNexusExactCloudRatingProof(::existingRatingProof,::confirmedRatingDeparture,::restoredRatingException){pin,keepGoing,current->
            if(!keepGoing()||!current())null
            else existingRatingProof(pin)?:run{
                val account=checkNotNull(pin.account);val path=checkNotNull(pin.path)
                val fsId=checkNotNull(pin.remoteId);val bytes=checkNotNull(pin.bytes)
                val modified=checkNotNull(pin.modified);val md5=checkNotNull(pin.checksum).lowercase(java.util.Locale.ROOT)
                val registry=NexusRegistry(app);val prior=registry.remote(account,fsId)
                // Existing contradictory custody or explicit pin is not a
                // reason to fetch another source or try a destructive route.
                if(!FgTeraboxClient.scopeActive(app,account)||NexusAsterionPackage.supports(path,null)||
                    prior!=null&&(prior.pinned||prior.path!=path||prior.length!=bytes||prior.md5.isNotBlank()&&prior.md5!=md5||
                        registry.retainedResultIndex().use{h->h.readableDatabase.rawQuery("SELECT 1 FROM publication_staging WHERE sha256=?",
                            arrayOf(prior.sha256)).use{it.moveToFirst()}})||
                    !NexusDownloadV11Store(app).use{it.ratingDeletionAllowed(account,fsId,bytes,md5,false)})null
                else{
                    val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,fsId.toString(),modified,md5)
                    val expected=NexusCloudOperations.Remote(account,fsId,path,bytes,md5)
                    var checkedAt=android.os.SystemClock.elapsedRealtime()
                    // Core/Registry ownership checks are not per-buffer IO.
                    // Recheck regularly during long reads, and always again
                    // from the new SHA at candidate admission/dispatch.
                    fun stop():Boolean{
                        if(!keepGoing()||Thread.currentThread().isInterrupted)return true
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(now-checkedAt<500L)return false
                        checkedAt=now
                        return !current()
                    }
                    val item=NexusCloudIdentity.verifySelected(app,uri,path.substringAfterLast('/'),
                        FgTeraboxClient.mime(path),expected,::stop){_,_->}
                    existingRatingProof(pin)?.takeIf{it.sha256==item.sha256}
                }
            }
        }
        StandaloneRuntime.installNativeJunkDelete{activity,pin,confirm,finish,changed->
            val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(checkNotNull(pin.account),checkNotNull(pin.path),
                checkNotNull(pin.bytes),checkNotNull(pin.remoteId).toString(),checkNotNull(pin.modified),checkNotNull(pin.checksum))
            NexusCloudActions.deleteReviewed(activity,uri,confirm,{receipt->
                val original=receipt.original
                check(receipt.kind=="DELETE"&&original.account==pin.account&&original.path==pin.path&&
                    original.fsId==pin.remoteId&&original.bytes==pin.bytes&&original.md5==pin.checksum)
                finish(receipt.state,receipt.id)
            },changed)
        }
        StandaloneRuntime.installNativeArtworkRanker { query,signal,visit ->
            NexusPhoneReview.rankDescriptions(app,query,signal,visit)
        }
        StandaloneRuntime.installNexusOriginalReader { imageId, uri ->
            if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY) null
            else NexusCloudIdentity.openForAnalysis(app,imageId,uri)
        }
        StandaloneRuntime.installNexusOriginalRecoveryReader { imageId,uri ->
            if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY||
                FgTeraboxDocumentsProvider.sizeHint(uri) <= 0L) null
            else NexusCloudIdentity.openForAnalysis(app,imageId,uri,parts=true)
        }
        StandaloneRuntime.installNexusLibraryDuplicateDiscovery { checked, keepGoing ->
            val scopes=StandaloneRuntime.nexusArtworkCatalogStore().retainedReadableAccounts(
                FgTeraboxClient.independentlyReadableScopes(app)).filter{checked==null||it in checked}
            val excluded: (String) -> List<String> = {account->StandaloneRuntime.nexusArtworkCatalogStore().duplicateExcludedPaths(account)}
            fun <T> gated(feature:Feature,idle:T,run:(()->Boolean)->T):T{
                fun current()=keepGoing()&&NexusAutomationPolicy.enabled(app,feature)
                if(!current())return idle
                return try{run(::current)}catch(failure:Exception){
                    if(keepGoing()&&!NexusAutomationPolicy.enabled(app,feature)&&!Thread.currentThread().isInterrupted)idle
                    else throw failure
                }
            }
            // Each worker keeps its own durable frontier when switched off.
            // A feature pause must not cancel unrelated enabled workers.
            val copies=gated(Feature.DUPLICATES,NexusLibraryDuplicateDiscovery.Slice(false)){
                NexusLibraryDuplicateDiscovery.run(app,scopes,it,excluded)
            }
            val rated=gated(Feature.LOW_RATING,StandaloneRuntime.LibraryDuplicateSlice(false)){ratingActive->
              StandaloneRuntime.runAutomaticArtworkRatingDeletion(app,scopes.toSet(),ratingActive){pin,proof,current->
                val account=checkNotNull(pin.account)
                val path=checkNotNull(pin.path)
                val bytes=checkNotNull(pin.bytes)
                val fsId=checkNotNull(pin.remoteId)
                val checksum=checkNotNull(pin.checksum).lowercase(java.util.Locale.ROOT)
                val sha=checkNotNull(pin.sha256)
                val assessment=org.json.JSONObject(proof)
                val suggested=assessment.getString("source")=="prediction"
                check(assessment.getString("sha256")==sha)
                val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,fsId.toString(),
                    checkNotNull(pin.modified),checksum)
                val expected=NexusCloudOperations.Remote(account,fsId,path,bytes,checksum)
                val registry=NexusRegistry(app)
                // A deliberate exact Restore is current owner Keep, not a
                // transient protection or a new rating. Finish this pending
                // decision without claiming any deletion.
                if(NexusDownloadV11Store(app).use{it.ratingRestoreException(account,fsId,bytes,checksum)})
                    return@runAutomaticArtworkRatingDeletion true
                // A manual Keep may predate SHA proof or native Core
                // registration. Reuse its exact current decision witness
                // at admission and again before dispatch; no rating is added.
                fun earlierKeep()=!suggested&&NexusFilePreferenceReview.hasExactManualKeep(app,sha,account,fsId,bytes,
                    checkNotNull(pin.modified),checksum,assessment.getInt("score"),assessment.optLong("ownerTime",-1L))
                if(earlierKeep())return@runAutomaticArtworkRatingDeletion true
                fun protected():Boolean{
                    if(earlierKeep())return true
                    if(!ratingActive()||!FgTeraboxClient.scopeActive(app,account)||NexusAsterionPackage.supports(path,null))return true
                    val original=registry.remote(account,fsId)
                    if(original!=null&&(original.pinned||original.length!=bytes||original.md5.isNotBlank()&&original.md5!=checksum||original.sha256!=sha))return true
                    if(registry.retainedResultIndex().use{h->
                        h.readableDatabase.rawQuery("SELECT 1 FROM publication_staging WHERE sha256=?",arrayOf(sha)).use{it.moveToFirst()}
                    })return true
                    return !NexusDownloadV11Store(app).use{it.ratingDeletionAllowed(account,fsId,bytes,checksum,suggested)}
                }
                // Older Core fingerprints did not preserve an independent
                // provider MD5/readback receipt. Do not invent one from the
                // fingerprint. Verify only such a still-low exact original,
                // once, with the ordinary no-retention cloud readback route.
                if(!protected()&&current()){
                    var existing=registry.remote(account,fsId)
                    if(existing!=null&&existing.path!=path&&registry.hasVerifiedCloudLocation(existing)){
                        check(NexusCloudOperations.inspectSelected(app,uri)==expected){"Current verified original changed"}
                        existing=NexusCloudRegisteredRelocation.recovered(app,registry,existing,path)
                    }
                    if(existing==null||!registry.hasVerifiedCloudLocation(existing)){
                        val verified=NexusCloudIdentity.verifySelected(app,uri,path.substringAfterLast('/'),
                            android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT))?:"application/octet-stream",
                            expected,{!ratingActive()},{_,_->})
                        check(verified.sha256==sha){"Verified original differs from retained Core fingerprint"}
                    }
                }
                fun allowed():Boolean{
                    if(protected())return false
                    val original=registry.remote(account,fsId)?:return false
                    return original.path==path&&registry.hasVerifiedCloudLocation(original)
                }
                if(!allowed())false else{
                    val digest=NexusCorpusProtocol.digest(assessment.put("account",account).put("object",fsId)
                        .put("modified",pin.modified).put("bytes",bytes).put("md5",checksum))
                    NexusCloudOperations.deleteAutomaticallyRated(app,uri,
                        expected,
                        digest,{!ratingActive()}){allowed()&&current()}.state in setOf("DELETED","RESTORED")
                }
            }
            }
            val mediaCopies=gated(Feature.DUPLICATES,NexusMediaDuplicateDiscovery.Slice(false)){
                NexusMediaDuplicateDiscovery.run(app,scopes,it,excluded)
            }
            val visual=gated(Feature.DUPLICATES,StandaloneRuntime.LibraryDuplicateSlice(false)){duplicateActive->
                StandaloneRuntime.runVisualDuplicateCandidates(app,scopes.toSet(),duplicateActive,
                    publisherPeers={pin,after,limit->
                        val account=pin.account;val id=pin.remoteId;val bytes=pin.bytes;val checksum=pin.checksum
                        if(account==null||id==null||bytes==null||checksum.isNullOrBlank())emptyList()
                        else NexusDownloadV11Store(app).use{it.mediaDuplicatePeers(account,id,bytes,checksum.lowercase(java.util.Locale.ROOT),after,limit)}
                    }){first,second,current->
                    NexusVisualDuplicateDiscovery.compare(app,first,second,current)
                }
            }
            val junkDiscovery=gated(Feature.JUNK,StandaloneRuntime.LibraryDuplicateSlice(false)){junkActive->
                StandaloneRuntime.runJunkOnlyArtwork(app,scopes.toSet(),junkActive)
            }
            val junk=gated(Feature.JUNK,StandaloneRuntime.LibraryDuplicateSlice(false)){junkActive->
              StandaloneRuntime.runAutomaticArtworkJunkDeletion(app,scopes.toSet(),junkActive){pin,proof,current->
                val account=checkNotNull(pin.account);val path=checkNotNull(pin.path);val id=checkNotNull(pin.remoteId)
                val bytes=checkNotNull(pin.bytes);val modified=checkNotNull(pin.modified);val md5=checkNotNull(pin.checksum).lowercase(java.util.Locale.ROOT)
                val sha=checkNotNull(pin.sha256)
                val expected=NexusCloudOperations.Remote(account,id,path,bytes,md5)
                val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,id.toString(),modified,md5)
                if(NexusCloudIdentity.verifiedRegistration(app,expected)?.sha256!=sha){
                    val original=NexusCloudIdentity.verifySelectedResumable(app,uri,path.substringAfterLast('/'),FgTeraboxClient.mime(path),
                        expected,{!junkActive()||!current()}){_,_->}
                    check(original.sha256==sha)
                }
                if(!current())false else NexusCloudOperations.deleteAutomaticallyVerified(app,uri,expected,proof,
                    NexusCloudOperations.Cleanup("junk",sha),{!junkActive()},current).state=="DELETED"
            }
            }
            // Separately admitted signed E08 frame observations; old image
            // editions make this branch immediately unavailable.
            val frames=NexusVideoFrameAutomation.run(app,scopes,keepGoing,excluded)
            val audio=gated(Feature.RECOGNITION,NexusOrdinaryAcousticObservation.Slice(false)){
                NexusOrdinaryAcousticObservation.run(app,scopes,it,excluded)
            }
            val retry=listOf(copies.retryAt,frames.retryAt,audio.retryAt,rated.retryAt,junkDiscovery.retryAt,junk.retryAt,visual.retryAt,mediaCopies.retryAt).filter{it>0}.minOrNull()?:0L
            StandaloneRuntime.LibraryDuplicateSlice(copies.more||frames.more||audio.more||rated.more||junkDiscovery.more||junk.more||visual.more||mediaCopies.more,retry)
        }
        StandaloneRuntime.installNexusArtworkCatalogPreparation { keepGoing -> prepare(app, keepGoing) }
        StandaloneRuntime.installNexusArtworkCatalogReconciliationProbe { checkFrontier, keepGoing ->
            needsReconciliation(app, checkFrontier, keepGoing)
        }
    }

    /** Verified renewal wakes only this account's recorded Core source hold.
     * The worker checks its existing generation, owner Stop and cursor.
     * No new discovery or remapping is authorized by the renewal itself. */
    internal fun onVerifiedBrowseRenewal(context:Context,scope:String) {
        val app=context.applicationContext
        val holds=app.getSharedPreferences("nexus_automation_session_holds_v1",Context.MODE_PRIVATE)
        if(scope !in holds.getStringSet("scopes",emptySet()).orEmpty())return
        kotlin.concurrent.thread(name="core-terabox-session-wake",isDaemon=true){
            runCatching{kotlinx.coroutines.runBlocking{
                com.ailm.android.workers.LibraryAutomationWorker.resumeVerifiedTeraBoxSource(app)
            }}
        }
    }

    /** Check the saved account directory and scoped host frontier against
     * Core's applied snapshot. Observation never grants access or reads an original. */
    private fun needsReconciliation(context: Context, checkFrontier: Boolean, keepGoing: () -> Boolean): Boolean {
        fun current() = keepGoing() && !Thread.currentThread().isInterrupted
        fun <T> observe(block: () -> T): T? = try {
            block()
        } catch (failure: Exception) {
            if (!current() || failure is InterruptedException || failure is InterruptedIOException ||
                failure is java.util.concurrent.CancellationException) throw failure
            null // An unavailable account is not evidence that a different one changed.
        }
        if (!current()) return false
        val accounts = observe { FgTeraboxClient.checkedAccounts(context) } ?: return current()
        val store = StandaloneRuntime.nexusArtworkCatalogStore()
        // Incomplete settings need the existing account-directory hold. A
        // definite directory change must also be applied, even when no
        // artwork was committed and an old scope is no longer listed.
        if (!store.matchesConnectedAccounts(accounts.map { it.scope }.toSet())) return current()
        if (!checkFrontier) return false
        for (account in accounts) {
            if (!current()) return false
            val advanced = observe {
                val client = FgTeraboxClient.forScope(context, account.scope)
                FgTeraboxSearchIndex(context, client, account.scope, null).use { index ->
                    val frontier = index.artworkIntakeFrontier()
                    if (frontier.generation <= 0) return@use false
                    val saved = store.stableDeltaProbe(account.scope, frontier.generation, frontier.revision)
                        ?: return@use false // Intake never grants saved catalogue authorization.
                    if (saved.cursor.revision > frontier.revision) return@use false
                    val changed = if (frontier.complete) saved.finalizationPending else {
                        // This catalogue clock covers non-artwork edits too. Only an
                        // actual upsert/removal after the exact revision AND path can
                        // wake an incomplete intake, not merely complete=0.
                        index.artworkMetadataChangesPage(frontier.generation,
                            saved.cursor.revision, saved.cursor.path, 1)
                            .firstOrNull()?.revision?.let { it <= frontier.revision } == true
                    }
                    if (!changed || !current()) return@use false
                    val after = index.artworkIntakeFrontier()
                    client.requireScope(account.scope)
                    after.generation == frontier.generation && after.revision >= frontier.revision &&
                        (!frontier.complete || after.complete)
                }
            }
            if (advanced == true && current()) return true
        }
        return false
    }

    /** An unreadable saved account is not a disconnect. Apply the definite
     * account set only after all of its locally stored slots were checked. */
    internal fun reconcileAccountDirectory(context: Context, store: NexusArtworkCatalogStore,
                                           keepGoing: () -> Boolean): List<String>? {
        if (!keepGoing() || Thread.currentThread().isInterrupted)
            throw InterruptedIOException("Catalogue preparation interrupted")
        val scopes = try {
            FgTeraboxClient.checkedAccounts(context).map { it.scope }
        } catch (failure: Exception) {
            if (!keepGoing() || Thread.currentThread().isInterrupted ||
                failure is InterruptedException || failure is java.util.concurrent.CancellationException)
                throw failure
            return null
        }
        store.connectedAccounts(scopes, keepGoing)
        return scopes
    }

    private fun prepare(context: Context, keepGoing: () -> Boolean): Map<String, Any> {
        // Keep catalogue/index progress independent of native package recovery.
        if(keepGoing())NexusCoreRecognitionReadiness.request(context)
        val evidence = context.getSharedPreferences(EVIDENCE_PREFS, Context.MODE_PRIVATE)
        val sessionHolds = context.getSharedPreferences("nexus_automation_session_holds_v1", Context.MODE_PRIVATE)
        val store = StandaloneRuntime.nexusArtworkCatalogStore()
        var registered = 0L
        var changed = 0L
        var excluded = 0L
        var conflicts = 0L
        var visited = 0L
        var completed = 0L
        var generation = 0L
        var lastSaved = 0L
        var continuationReady=false
        var earliestScanRetryAt=0L
        var fullRosterChecked=false
        var holdsReadable=false
        var provenSessionHold=false
        val failures = mutableListOf<String>()
        fun save(status: String, force: Boolean = false, error: String = "") {
            val now = System.currentTimeMillis()
            if (!force && now - lastSaved < 1000L) return
            val edit = evidence.edit().putString("status", status).putLong("updated_at_ms", now)
                .putLong("registered_rows", registered).putLong("changed_rows", changed)
                .putLong("excluded_rows", excluded).putLong("visited_rows", visited)
                .putLong("conflict_rows_this_run", conflicts)
                .putLong("completed_accounts_this_run", completed).putLong("catalogue_generation", generation)
                .putString("error_type", error)
            // Aggregate COUNTs over a huge library are not part of intake
            // authority. Never recount unchanged metadata on every wake.
            val lastStatistics=evidence.getLong("statistics_at_ms",0L)
            if(force&&(registered+changed+excluded+conflicts>0L)&&
                (lastStatistics<=0L||now-lastStatistics>=5L*60_000L)){
                for((key,value) in store.statistics())if(value is Number)edit.putLong(key,value.toLong())
                edit.putLong("statistics_at_ms",now)
            }
            check(edit.commit()) { "Catalogue preparation evidence could not be saved" }
            lastSaved = now
        }
        return try {
            if (!keepGoing()) throw InterruptedIOException("Catalogue preparation interrupted")
            val fullRoster = reconcileAccountDirectory(context, store, keepGoing)
            fullRosterChecked = fullRoster != null
            // Do not call connectedAccounts() on a partial list. Both the
            // owner's grants and the unread accounts' cursors remain intact.
            val partialScopes: List<String> = if(fullRoster==null) try {
                store.retainedReadableAccounts(FgTeraboxClient.independentlyReadableScopes(context))
            } catch (failure: Exception) {
                if(!keepGoing() || Thread.currentThread().isInterrupted) throw failure
                emptyList()
            } else emptyList()
            val accounts=fullRoster ?: partialScopes
            if (fullRoster == null && partialScopes.isEmpty()) {
                save("partial", true, "AccountDirectoryUnavailable")
                return mapOf("ok" to false, "status" to "catalogue_accounts_unavailable",
                    "message" to "Saved TeraBox account settings could not be checked. Cloud catalogue and progress were kept.")
            }
            // A typed provider refusal survives a worker handoff. This
            // private set never grants an account or changes its source rows.
            val held = sessionHolds.getStringSet("scopes", emptySet()).orEmpty().toMutableSet()
            holdsReadable=true
            fun saveHolds() {
                check(sessionHolds.edit().putStringSet("scopes", held.toSet()).commit()) {
                    "Could not retain the account session hold"
                }
            }
            if (fullRoster != null && held.retainAll(fullRoster.toSet())) saveHolds()
            provenSessionHold = accounts.any { it in held }
            save("preparing", true)
            for (account in accounts) {
                if (!keepGoing()) throw InterruptedIOException("Catalogue preparation interrupted")
                try {
                val client = FgTeraboxClient.forScope(context, account)
                fun allowed(): Boolean = keepGoing() && !Thread.currentThread().isInterrupted &&
                    runCatching { client.requireScope(account); true }.getOrDefault(false)
                FgTeraboxSearchIndex(context, client, account, null).use { index ->
                    val slice = index.prepareArtworkCatalogSlice(account in held) { allowed() }
                    continuationReady=continuationReady||slice.continuationReady
                    if(!slice.complete&&!slice.sessionRequired&&slice.retryAtMs>0L)
                        earliestScanRetryAt=if(earliestScanRetryAt==0L)slice.retryAtMs
                            else minOf(earliestScanRetryAt,slice.retryAtMs)
                    val snapshot = slice.generation
                    if (slice.sessionRequired && held.add(account)) {
                        provenSessionHold = true
                        saveHolds()
                    } else if (account in held && slice.sessionVerified && allowed()) {
                        // Only a live, accepted provider page releases this
                        // hold. Cached completeness or an empty slice cannot.
                        held.remove(account)
                        saveHolds()
                        provenSessionHold = accounts.any { it in held }
                    }
                    if(snapshot<=0){
                        failures += slice.reason.ifBlank { "No committed cloud metadata yet" }
                        save("preparing", true, failures.last())
                        return@use
                    }
                    generation = snapshot.toLong()
                    if(slice.complete&&store.stableDeltaAlreadyComplete(account,snapshot,slice.revision)&&
                        index.artworkCatalogComplete(snapshot,slice.revision)){
                        completed++
                        return@use
                    }
                    var delta = store.beginStableDeltaAccount(account,snapshot)
                    // Bound Core intake independently from provider scanning.
                    // A previously committed large catalogue cannot consume
                    // the entire automation worker before any inference.
                    val intakeDeadline=android.os.SystemClock.elapsedRealtime()+12_000L
                    var pages=0
                    var exhausted=false
                    while (pages<16&&android.os.SystemClock.elapsedRealtime()<intakeDeadline) {
                        if (!allowed()) throw InterruptedIOException("Catalogue preparation interrupted or account disconnected")
                        if(slice.complete&&!index.artworkCatalogComplete(snapshot,slice.revision))break
                        val page = index.artworkMetadataChangesPage(snapshot,delta.revision,delta.path,256)
                        if (page.isEmpty()){exhausted=true;break}
                        val entries = page.map { item ->
                            NexusArtworkCatalogEntry(account, item.path, item.fsId,
                                FgTeraboxDocumentsProvider.uriForAccount(account, item.path, item.size).toString(),
                                FgTeraboxDocumentsProvider.folderUriForAccount(account, "/").toString(),
                                FgTeraboxDocumentsProvider.folderUriForAccount(account, item.parent).toString(),
                                item.name, FgTeraboxClient.mime(item.name), item.size, item.modified, item.checksum,
                                NexusFolderPolicy.visible("Gallery", item.path, FgTeraboxClient.mime(item.name), false),item.revision,item.removed)
                        }
                        val result = store.importDeltaPage(account,snapshot,delta,entries,::allowed)
                        delta=NexusArtworkCatalogStore.DeltaCursor.parse(result.cursor)
                        pages++
                        registered += result.registered
                        changed += result.changed
                        excluded += result.excluded
                        conflicts += result.conflicts
                        visited += entries.size
                        save("preparing")
                    }
                    if (!allowed()) throw InterruptedIOException("Catalogue preparation interrupted or account disconnected")
                    if(slice.complete && exhausted && index.finalizeArtworkCatalog(snapshot,slice.revision) {
                            if(!allowed())throw InterruptedIOException("Catalogue preparation interrupted")
                            store.finishStableDeltaAccount(account,snapshot,slice.revision)
                        }){
                        completed++
                    }else{
                        continuationReady=continuationReady||(!exhausted&&pages>0)
                        failures += slice.reason.ifBlank {
                            if(!exhausted&&pages>0)"Committed artwork metadata intake checkpoint retained; more rows remain"
                            else "Catalogue changed during intake; reconciliation pending"
                        }
                    }
                    save("preparing")
                }
                } catch (error: Exception) {
                    if (!keepGoing() || Thread.currentThread().isInterrupted || error is InterruptedException) throw error
                    // Preserve the account's committed cursor. Never call
                    // finishAccount for a failed or incomplete enumeration.
                    // Do not suppress processing of the other accounts.
                    val problem=when(error){
                        is FgTeraboxClient.MetadataFailure -> error.message.orEmpty()
                        is com.openlocal.office.core.FgProviderRateGate.RateLimitedException -> error.message.orEmpty()
                        else -> error.javaClass.simpleName
                    }
                    failures += problem
                    save("preparing", true, problem)
                }
            }
            if (!keepGoing()) throw InterruptedIOException("Catalogue preparation interrupted")
            // A slot can be revoked while another account is being indexed.
            // Narrow again before handing a positive mask to the worker.
            val sessionMissing = accounts.count { it in held }
            val runnable = if (fullRoster == null || sessionMissing > 0) try {
                (accounts.intersect(FgTeraboxClient.independentlyReadableScopes(context)) - held).toList()
            } catch (failure: Exception) {
                if(!keepGoing() || Thread.currentThread().isInterrupted) throw failure
                emptyList()
            } else emptyList()
            val complete = fullRoster != null && sessionMissing == 0 && failures.isEmpty()
            save(if (complete) "completed" else "partial", true, failures.distinct().joinToString(","))
            mapOf("ok" to complete, "continuation_ready" to (!complete&&continuationReady),
                "catalogue_retry_at_ms" to (if(!complete&&fullRosterChecked&&sessionMissing==0)earliestScanRetryAt else 0L),
                "status" to when {
                    fullRoster==null -> "catalogue_accounts_unavailable"
                    sessionMissing>0 -> "catalogue_session_required"
                    complete -> "catalogue_prepared"
                    else -> "catalogue_partial"
                },
                "already_authorized_scopes" to runnable,
                "registered" to registered, "changed" to changed, "excluded" to excluded,
                "conflicts" to conflicts, "accounts" to completed, "failed_accounts" to failures.size,
                "message" to when {
                    fullRoster==null -> "A saved account could not be checked. Its originals and checkpoint are held; ${runnable.size} previously authorized account(s) can be checked independently."
                    sessionMissing>0 -> "$sessionMissing saved TeraBox account(s) require source access to be restored in Sources. Their originals and progress are retained."
                    !complete -> "$completed account(s) fully prepared; ${failures.size} incomplete account(s), $visited committed artwork rows inspected. ${failures.distinct().joinToString("; ")}. Remaining metadata will resume."
                    conflicts > 0 -> "$conflicts replaced or ambiguous original(s) excluded; previous recognition retained."
                    else -> "Connected library metadata is ready."
                })
        } catch (error: Exception) {
            val interrupted = error is InterruptedException || error is InterruptedIOException || !keepGoing()
            runCatching { save(if (interrupted) "interrupted" else "failed", true, error.javaClass.simpleName) }
            mapOf("ok" to false, "status" to if (!fullRosterChecked || !holdsReadable) "catalogue_accounts_unavailable"
                else if (provenSessionHold) "catalogue_session_required"
                else if (interrupted) "interrupted" else "catalogue_unavailable",
                "message" to if (interrupted) "Library preparation interrupted; committed metadata will resume."
                else "Connected library metadata could not be prepared: " + (error.message ?: error.javaClass.simpleName).take(160))
        }
    }
}
