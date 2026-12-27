package com.azrael.pixivdumpsync

import android.content.Context
import java.net.UnknownHostException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class SyncEngine @JvmOverloads constructor(private val context:Context,private val expectedAccount:String?=null,
    private val cancelled:()->Boolean={false}) {
    internal var manualBackfillId:String?=null
    @Volatile private var activeLease:Long?=null
    internal fun cancelOwned(){activeLease?.let{SyncControl.stopLease(it)}}
    private var automaticRun=false
    private var pixivSourceAccount=""
    data class Stats(
        var artists: Int = 0,
        var worksSeen: Int = 0,
        var worksCompleted: Int = 0,
        var pagesDownloaded: Int = 0,
        var skippedDone: Int = 0,
        var skippedUgoira: Int = 0,
        var skippedTags: Int = 0,
        var cloudUploaded: Int = 0,
        var cloudErrors: Int = 0,
        var errors: Int = 0,
        var backfillPassCompleted:Boolean=false,
        var started:Boolean=false,
        var backfillRetryPublication:Boolean=false
    )

    private val artworkDeferred=AtomicReference<String?>(null)
    private val publicationWaiting=AtomicBoolean(false)
    private val publicationBackpressure=AtomicBoolean(false)
    @Volatile private var historyScope:String?=null

    private enum class WorkResult {
        DONE,
        SKIPPED,
        PUBLICATION_PENDING,
        STOPPED
    }

    private data class WorkTask(
        val artistId: String,
        val id: String,
        val origin:PixivSourceOrigin
    )

    private data class ParallelBatchResult(
        val hadError: Boolean,
        val terminalCount:Int
    )


    fun run(
        mode: SyncMode,
        selectedOnly: Boolean = false,
        targetArtistId: String? = null,
        targetArtworkId: String? = null,
        feedOnly: Boolean = false,
        maxArtists: Int? = null,
        artistOffset: Int = 0,
        queueLiveIfBusy: Boolean = true,
        automatic:Boolean=false,
        progress: (String) -> Unit = {}
    ): Stats {
        val stats = Stats()
        if(cancelled())return stats
        val account=if(mode==SyncMode.CLOUD)"" else SessionStore.verifiedAccount(context)
            ?:throw java.io.IOException("Pixiv account is not connected")
        check(mode==SyncMode.CLOUD||expectedAccount==null||expectedAccount==account){"Pixiv account changed before request execution"}
        pixivSourceAccount=account

        val lease=SyncControl.tryStartLease(mode,queueLiveIfBusy,account)
        if (lease==null) {
            val s = SyncControl.snapshot()
            progress(
                if (mode == SyncMode.LIVE && s.pendingLive) {
                    "Live check queued behind the active sync."
                } else {
                    "Another sync is already running."
                }
            )
            return stats
        }

        activeLease=lease
        stats.started=true
        if(cancelled()){
            SyncControl.finishLease(lease,"Stopped")
            activeLease=null
            return stats
        }
        artworkDeferred.set(null)
        publicationWaiting.set(false)
        publicationBackpressure.set(false)
        historyScope=null
        // Historical Kuroha file scanning has been superseded by the
        // planned Nexus Fusion inventory. Pixiv runs immediately against
        // its own durable work/page database; never delay Backfill on SAF.
        // The sync lease is already acquired above. Any failure while opening
        // the database or restoring Pixiv authentication MUST release that lease;
        // otherwise every subsequent Sync now / backfill reports "already running".
        val (db, api) = try {
            NetworkCookies.install(context)
            val opened = AppDb(context,pixivSourceAccount)
            try {
                check(mode==SyncMode.CLOUD||opened.currentPixivAccount()==pixivSourceAccount){"Pixiv account changed"}
                opened.clearTransientNetworkErrors()
                opened to (if (mode == SyncMode.CLOUD) null else PixivApi(context,pixivSourceAccount))
            } catch (failure: Throwable) {
                opened.close()
                throw failure
            }
        } catch (failure: Throwable) {
            SyncControl.finishLease(lease,"Pixiv initialization failed")
            activeLease=null
            throw failure
        }
        var finalMessage = "Idle"
        var released = false
        automaticRun=automatic
        // The source account was pinned before acquiring the sync lease.

        try {
            when (mode) {
                SyncMode.CLOUD -> drainCloudQueue(stats, progress, 10000)
                SyncMode.LIVE -> runLivePass(
                    db = db,
                    api = requireNotNull(api),
                    selectedOnly = selectedOnly,
                    targetArtistId = targetArtistId,
                    feedOnly = feedOnly,
                    maxArtists = maxArtists,
                    artistOffset = artistOffset,
                    stats = stats,
                    progress = progress
                )
                SyncMode.BACKFILL -> runBackfillPass(
                    db = db,
                    api = requireNotNull(api),
                    requestedSelectedOnly=selectedOnly,
                    targetArtistId = targetArtistId,
                    stats = stats,
                    progress = progress
                )
                SyncMode.DIRECT -> runDirectPass(
                    db = db,
                    api = requireNotNull(api),
                    targetArtistId = requireNotNull(targetArtistId) {
                        "Direct download requires an artist ID"
                    },
                    targetArtworkId = requireNotNull(targetArtworkId) {
                        "Direct download requires an artwork ID"
                    },
                    stats = stats,
                    progress = progress
                )
            }

            stats.backfillRetryPublication=mode==SyncMode.BACKFILL&&!stats.backfillPassCompleted&&
                !cancelled()&&!Thread.currentThread().isInterrupted&&stats.errors==0&&
                SessionStore.verifiedAccount(context)==pixivSourceAccount&&AppPower.enabled(context)&&
                (historyScope==null||historyScope==NduSettings.currentAccountScope(context))&&
                (publicationBackpressure.get()||(publicationWaiting.get()&&artworkDeferred.get()==null&&!SyncControl.isStopping()))
            if(stats.backfillRetryPublication)NduCloudScheduler.requestImmediate(context)
            finalMessage = artworkDeferred.get() ?: if (SyncControl.snapshot().stopping) {
                "Stopped"
            } else if(mode==SyncMode.BACKFILL&&!stats.backfillPassCompleted){
                if(stats.backfillRetryPublication)"Pixiv backfill waiting for verified publication · retry retained" else "Pixiv backfill incomplete · retained for recovery"
            } else {
                "${modeLabel(mode)} complete"
            }

            if (mode != SyncMode.CLOUD && !SyncControl.snapshot().stopping) {
                drainCloudQueue(stats, progress, 20)
            }

            while (
                !SyncControl.snapshot().stopping &&
                SyncControl.completeOrContinueWithQueuedLive(finalMessage,lease)
            ) {
                progress("Running queued Live Sync…")
                runLivePass(
                    db = db,
                    api = requireNotNull(api),
                    selectedOnly = false,
                    targetArtistId = null,
                    feedOnly = false,
                    maxArtists = null,
                    artistOffset = 0,
                    stats = stats,
                    progress = progress
                )
                if (!SyncControl.snapshot().stopping) {
                    drainCloudQueue(stats, progress, 20)
                }
                finalMessage = "Live sync complete"
            }

            if(cancelled()||SyncControl.isStopping()||Thread.currentThread().isInterrupted||
                artworkDeferred.get()!=null||stats.errors>0)stats.backfillPassCompleted=false
            SyncControl.finishLease(lease,finalMessage)
            released = true
            if (stats.pagesDownloaded > 0 && mode != SyncMode.CLOUD &&
                NduSettings.configured(context) && finalMessage != "Stopped") {
                runCatching { NduUploadService.launch(context) }
                    .onFailure { progress("NDUS upload queued; open Cloud backup to retry") }
            }
            return finish(stats, mode)
        } finally {
            db.close()
            if(!released)SyncControl.finishLease(lease,finalMessage)
            activeLease=null
        }
    }

    private fun runLivePass(
        db: AppDb,
        api: PixivApi,
        selectedOnly: Boolean,
        targetArtistId: String?,
        feedOnly: Boolean,
        maxArtists: Int?,
        artistOffset: Int,
        stats: Stats,
        progress: (String) -> Unit
    ) {
        SyncControl.setMode(SyncMode.LIVE)

        if (
            targetArtistId == null &&
            (feedOnly || SessionStore.followingFeedEnabled(context))
        ) {
            val feedMessage = "Following feed • checking newest works"
            SyncControl.updateMessage(feedMessage)
            progress(feedMessage)
            try {
                syncFollowingFeed(db, api, stats, progress)
            } catch (t: Throwable) {
                if (SyncControl.isStopping()) return
                stats.errors++
                progress("Following feed error: ${t.message}")
                if (isGlobalNetworkError(t)) return
                if (t is HttpStatusException && t.code == 429) {
                    progress("Pixiv rate-limited this run; it will retry later.")
                    return
                }
            }
        }

        if (feedOnly) {
            return
        }

        val allArtists = when {
            targetArtistId != null -> listOfNotNull(db.artist(targetArtistId))
            selectedOnly -> db.listSelectedLiveArtists()
            else -> db.listLiveArtists()
        }
        val artists = if (
            maxArtists != null &&
            maxArtists > 0 &&
            allArtists.size > maxArtists
        ) {
            val start = artistOffset % allArtists.size
            List(maxArtists.coerceAtMost(allArtists.size)) { index ->
                allArtists[(start + index) % allArtists.size]
            }
        } else {
            allArtists
        }

        stats.artists = maxOf(stats.artists, artists.size)

        for ((artistIndex, artist) in artists.withIndex()) {
            if (!SyncControl.checkpoint()) return

            val name = artist.label ?: "Pixiv user ${artist.userId}"
            val message =
                "Live sync • ${artistIndex + 1}/${artists.size} • $name"

            SyncControl.updateMessage(message)
            progress(message)

            try {
                syncLiveArtist(db, api, artist, stats, progress,selectedOnly)
            } catch (t: Throwable) {
                if (SyncControl.isStopping()) return
                stats.errors++
                db.setArtistError(
                    artist.userId,
                    t.message ?: "Unknown error"
                )
                progress("Error for $name: ${t.message}")

                if (isGlobalNetworkError(t)) return
                if (t is HttpStatusException && t.code == 429) {
                    progress("Pixiv rate-limited this run; it will retry later.")
                    return
                }
            }
        }
    }

    private fun syncFollowingFeed(
        db: AppDb,
        api: PixivApi,
        stats: Stats,
        progress: (String) -> Unit
    ) {
        val cursor = SessionStore.followingFeedCursor(context,pixivSourceAccount)
        val allItems = mutableListOf<PixivApi.ArtworkPreview>()
        val seen=HashSet<String>()
        var newestId: String? = null
        var pageNumber = 1
        val feedGrant=PixivSourceGrant("",PixivSourceOrigin.FOLLOWING,pixivSourceAccount,automaticRun)

        while (true) {
            if (!SyncControl.checkpoint()) return
            if(!authorize(db,feedGrant))return
            val page = api.followingFeedPage(pageNumber)
            if(!authorize(db,feedGrant))return
            if (newestId == null) newestId = page.items.firstOrNull()?.id

            val previousSize = allItems.size
            allItems += page.items.filter{seen.add(it.id)}
            if(PixivFeedBoundary.reachedBoundary(cursor,page.items.map{it.id},page.isLastPage,
                    allItems.size-previousSize))break
            pageNumber=Math.addExact(pageNumber,1)
        }

        if (cursor.isNullOrBlank()) {
            val pendingFromEarlierRun = allItems.filter { item ->
                db.hasWorkRecord(item.id) && !isCompleteOnDisk(db, item.id)
            }

            if (pendingFromEarlierRun.isNotEmpty()) {
                progress(
                    "Following feed • resuming ${pendingFromEarlierRun.size} incomplete work(s)"
                )

                val resumeResult = syncWorkTasksParallel(
                    tasks = pendingFromEarlierRun.asReversed().map {
                        WorkTask(it.userId, it.id,PixivSourceOrigin.FOLLOWING)
                    },
                    stats = stats,
                    progressLabel = "Following feed resume",
                    progress = progress
                )

                if (resumeResult.hadError || SyncControl.isStopping()) {
                    progress("Following feed • incomplete work(s) still pending")
                    return
                }
            }

            if (newestId != null && authorize(db,feedGrant)) {
                SessionStore.setFollowingFeedCursor(context,newestId,pixivSourceAccount)
                progress("Following feed ready • baseline established")
            } else {
                progress("Following feed • no works returned")
            }
            return
        }

        val newItems = allItems.takeWhile { it.id != cursor }

        if (newItems.isEmpty()) {
            progress("Following feed • no new works")
            return
        }

        val feedResult = syncWorkTasksParallel(
            tasks = newItems.asReversed().map {
                WorkTask(it.userId, it.id,PixivSourceOrigin.FOLLOWING)
            },
            stats = stats,
            progressLabel = "Following feed",
            progress = progress
        )

        if (!feedResult.hadError && !SyncControl.isStopping() && newestId != null && authorize(db,feedGrant)) {
            SessionStore.setFollowingFeedCursor(context,newestId,pixivSourceAccount)
        }
    }

    private fun runDirectPass(
        db: AppDb,
        api: PixivApi,
        targetArtistId: String,
        targetArtworkId: String,
        stats: Stats,
        progress: (String) -> Unit
    ) {
        SyncControl.setMode(SyncMode.DIRECT)

        if (!SyncControl.checkpoint()) return

        stats.artists = maxOf(stats.artists, 1)
        stats.worksSeen++

        if (isCompleteOnDisk(db, targetArtworkId)) {
            stats.skippedDone++
            val message = "Artwork $targetArtworkId is already downloaded"
            SyncControl.updateMessage(message)
            progress(message)
            return
        }

        val message = "Downloading artwork $targetArtworkId…"
        SyncControl.updateMessage(message)
        progress(message)

        when (syncWork(db, api, targetArtistId, targetArtworkId, stats,PixivSourceOrigin.DIRECT)) {
            WorkResult.DONE -> {
                val done = "Artwork $targetArtworkId downloaded"
                SyncControl.updateMessage(done)
                progress(done)
            }
            WorkResult.SKIPPED -> {
                val skipped = "Artwork $targetArtworkId was skipped"
                SyncControl.updateMessage(skipped)
                progress(skipped)
            }
            WorkResult.PUBLICATION_PENDING, WorkResult.STOPPED -> Unit
        }
    }

    private fun runBackfillPass(
        db: AppDb,
        api: PixivApi,
        requestedSelectedOnly:Boolean,
        targetArtistId: String?,
        stats: Stats,
        progress: (String) -> Unit
    ) {
        SyncControl.setMode(SyncMode.BACKFILL)

        val requestAt=System.currentTimeMillis()
        val enumeration="Pixiv backfill · loading selected artist index"
        SyncControl.updateMessage(enumeration)
        progress(enumeration)
        val candidates = if (targetArtistId != null) {
            listOfNotNull(db.artist(targetArtistId))
        } else {
            db.listSelectedArtists()
        }
        val plan=manualBackfillId?.let{request->
            val scope=com.asterion.nexus.NexusCloudPublication.uploadScope(context)
            if(scope==null){
                artworkDeferred.compareAndSet(null,"Pixiv history waiting for its publication account")
                SyncControl.stop()
                return
            }
            historyScope=scope
            PixivBackfillPlan.open(db,request,pixivSourceAccount,scope,targetArtistId,
                requestedSelectedOnly,candidates.map{it.userId}){
                check(!cancelled()&&!SyncControl.isStopping()&&
                    SessionStore.verifiedAccount(context)==pixivSourceAccount&&
                    NduSettings.currentAccountScope(context)==scope&&
                    PixivBackfillRequests.isRunning(context,request,pixivSourceAccount)){
                    "Pixiv history request or its account authorization changed"
                }
            }
        }
        val artistIds=plan?.artists?:candidates.map{it.userId}
        require(artistIds.isNotEmpty()) {
            if (targetArtistId==null) "No selected Pixiv artists for backfill"
            else "Pixiv artist is not present in the watched list"
        }
        stats.artists = maxOf(stats.artists, artistIds.size)
        val initial="Pixiv backfill · ${artistIds.size} artists · first request pending ("+
            (System.currentTimeMillis()-requestAt)+"ms to enumerate)"
        SyncControl.updateMessage(initial)
        progress(initial)

        for ((artistIndex, artistId) in artistIds.withIndex()) {
            if (!SyncControl.checkpoint()) return
            val previous=plan?.completedCount(artistId)
            if(previous!=null){
                if(db.artist(artistId)!=null)db.setArchiveMeta(artistId,"COMPLETE",previous,null)
                progress("Pixiv artist $artistId · retained completed history")
                continue
            }
            val artist=db.artist(artistId)?:run{
                artworkDeferred.compareAndSet(null,"Pixiv history waiting for its original artist authorization")
                SyncControl.stop()
                return
            }
            val name = artist.label ?: "Pixiv user ${artist.userId}"
            val message =
                "Archive backfill • ${artistIndex + 1}/${artistIds.size} • $name"

            SyncControl.updateMessage(message)
            progress(message)

            try {
                syncBackfillArtist(db, api, artist, stats, progress,targetArtistId==null,plan)
            } catch (t: Throwable) {
                if (SyncControl.isStopping()) return
                stats.errors++
                db.setArtistError(
                    artist.userId,
                    t.message ?: "Unknown error"
                )
                progress("Error for $name: ${t.message}")

                if (isGlobalNetworkError(t)) return
                if (t is HttpStatusException && t.code == 429) {
                    progress("Pixiv rate-limited this run; it will retry later.")
                    return
                }
            }

            serviceQueuedLiveDuringBackfill(db, api, stats, progress)
        }
        // A returned pass is not necessarily a completed history request.
        // Partial archives and deferred publication remain held in the journal.
        stats.backfillPassCompleted=!SyncControl.isStopping()&&!Thread.currentThread().isInterrupted&&
            artworkDeferred.get()==null&&stats.errors==0&&(plan?.allComplete()?:artistIds.all{db.artist(it)?.archiveStatus=="COMPLETE"})
    }

    private fun serviceQueuedLiveDuringBackfill(
        db: AppDb,
        api: PixivApi,
        stats: Stats,
        progress: (String) -> Unit
    ) {
        while (SyncControl.takePendingLive()) {
            if (!SyncControl.checkpoint()) return

            progress("Backfill paused for queued Live Sync…")
            runLivePass(
                db = db,
                api = api,
                selectedOnly = false,
                targetArtistId = null,
                feedOnly = false,
                maxArtists = null,
                artistOffset = 0,
                stats = stats,
                progress = progress
            )

            if (!SyncControl.checkpoint()) return
            SyncControl.setMode(SyncMode.BACKFILL)
            progress("Resuming archive backfill…")
        }
    }

    private fun syncLiveArtist(
        db: AppDb,
        api: PixivApi,
        artist: ArtistRecord,
        stats: Stats,
        progress: (String) -> Unit,
        selectedOnly:Boolean
    ) {
        val origin=if(selectedOnly)PixivSourceOrigin.SELECTED_LIVE else PixivSourceOrigin.LIVE
        if(!authorize(db,PixivSourceGrant(artist.userId,origin,pixivSourceAccount,automaticRun)))return
        val snapshot = api.userArtworkSnapshot(
            artist.userId,
            previewLimit = 5,
            resolveMissingPreviews = true
        )
        val ids = snapshot.ids
        val newest = ids.firstOrNull()

        if (snapshot.previews.any { !it.thumbnailUrl.isNullOrBlank() }) {
            db.updateArtistPresentation(
                artist.userId,
                previewJson = ArtworkPreviewCodec.encode(snapshot.previews)
            )
        }

        if (artist.liveCursor.isNullOrBlank()) {
            db.setLiveCursor(artist.userId, newest)
            db.markArtistChecked(artist.userId)

            progress(
                if (newest == null) {
                    "${artist.label ?: artist.userId}: live watch ready; no illustrations yet."
                } else {
                    "${artist.label ?: artist.userId}: live watch baseline established."
                }
            )
            return
        }

        val newIds = LiveCursorLogic.processingOrder(ids, artist.liveCursor)

        if (newIds.isNotEmpty()) {
            val refreshedPreviews = runCatching {
                api.userArtworkSnapshot(
                    artist.userId,
                    previewLimit = 5,
                    resolveMissingPreviews = true
                ).previews
            }.getOrDefault(emptyList())

            if (refreshedPreviews.any { !it.thumbnailUrl.isNullOrBlank() }) {
                db.updateArtistPresentation(
                    artist.userId,
                    previewJson = ArtworkPreviewCodec.encode(refreshedPreviews)
                )
            }
        }

        if (newIds.isEmpty()) {
            db.markArtistChecked(artist.userId)
            progress("${artist.label ?: artist.userId}: no new illustrations.")
            return
        }

        for ((index, id) in newIds.withIndex()) {
            if (!SyncControl.checkpoint()) return

            stats.worksSeen++
            val message =
                "Live • ${artist.label ?: artist.userId} • ${index + 1}/${newIds.size}"

            SyncControl.updateMessage(message)
            progress(message)

            try {
                if (isCompleteOnDisk(db, id)) {
                    stats.skippedDone++
                    db.setLiveCursor(artist.userId, id)
                    continue
                }

                when (syncWork(db, api, artist.userId, id, stats,origin)) {
                    WorkResult.DONE, WorkResult.SKIPPED -> {
                        db.setLiveCursor(artist.userId, id)
                        db.setArtistError(artist.userId, null)
                    }
                    WorkResult.PUBLICATION_PENDING, WorkResult.STOPPED -> return
                }
            } catch (t: Throwable) {
                if (SyncControl.isStopping()) return
                db.setArtistError(
                    artist.userId,
                    t.message ?: "Unknown error"
                )
                stats.errors++

                if (t is HttpStatusException && t.code == 429) {
                    throw t
                }
                return
            }
        }

        db.markArtistChecked(artist.userId)
    }

    private fun syncBackfillArtist(
        db: AppDb,
        api: PixivApi,
        artist: ArtistRecord,
        stats: Stats,
        progress: (String) -> Unit,
        selectedOnly:Boolean,
        plan:PixivBackfillPlan?=null
    ) {
        val origin=if(selectedOnly)PixivSourceOrigin.SELECTED_BACKFILL else PixivSourceOrigin.BACKFILL
        if(!authorize(db,PixivSourceGrant(artist.userId,origin,pixivSourceAccount,automaticRun)))return
        val indexStarted=System.currentTimeMillis()
        val retained=plan?.manifest(artist.userId)
        progress("Pixiv artist ${artist.userId} · "+if(retained==null)"fetching artwork IDs" else "resuming retained artwork IDs")
        val snapshot = if(retained==null)api.userArtworkSnapshot(
            artist.userId,
            previewLimit = 5,
            resolveMissingPreviews = false
        )else null
        val ids = retained?:checkNotNull(snapshot).ids.also{plan?.recordManifest(artist.userId,it)}
        progress("Pixiv artist ${artist.userId} · ${ids.size} works indexed in "+
            (System.currentTimeMillis()-indexStarted)+"ms · beginning originals")

        if (snapshot!=null&&snapshot.previews.isNotEmpty()) {
            db.updateArtistPresentation(
                artist.userId,
                previewJson = ArtworkPreviewCodec.encode(snapshot.previews)
            )
        }

        db.setArchiveMeta(
            artist.userId,
            status = "RUNNING",
            knownTotal = ids.size,
            error = null
        )

        if (!SyncControl.checkpoint()) {
            db.setArchiveMeta(
                artist.userId,
                "PARTIAL",
                ids.size,
                null
            )
            return
        }

        val errorsBefore = stats.errors
        val batch=syncWorkTasksParallel(
            tasks = ids.map { WorkTask(artist.userId, it,origin) },
            stats = stats,
            progressLabel = "Backfill • ${artist.label ?: artist.userId}",
            progress = progress
        )
        val artistErrors = stats.errors - errorsBefore

        if (SyncControl.isStopping()) {
            db.setArchiveMeta(
                artist.userId,
                "PARTIAL",
                ids.size,
                null
            )
            return
        }

        val p = db.artistProgress(artist.userId, ids.size)
        // The global historical work total may include deleted or different
        // works. Completion requires an actual terminal result for every ID
        // in this exact authorized provider enumeration.
        val complete = !batch.hadError&&batch.terminalCount==ids.size
        if(complete)plan?.finishArtist(artist.userId,batch.terminalCount)

        val status = when {
            complete -> "COMPLETE"
            artistErrors > 0 && p.done == 0 -> "ERROR"
            else -> "PARTIAL"
        }

        db.setArchiveMeta(
            artist.userId,
            status = status,
            knownTotal = ids.size,
            error = if (complete) null else artist.lastError
        )
    }

    private fun syncWorkTasksParallel(
        tasks: List<WorkTask>,
        stats: Stats,
        progressLabel: String,
        progress: (String) -> Unit
    ): ParallelBatchResult {
        if (tasks.isEmpty()) return ParallelBatchResult(hadError = false,terminalCount=0)

        val workerCount = minOf(MAX_PARALLEL_WORKS, tasks.size)
        val nextIndex = AtomicInteger(0)
        val completedCount = AtomicInteger(0)
        val terminalCount=AtomicInteger(0)
        val progressPublisher=MonotonicProgressPublisher()
        val hadError = AtomicBoolean(false)
        val fatal = AtomicReference<Throwable?>(null)
        val executor = Executors.newFixedThreadPool(workerCount)

        try {
            val futures = List(workerCount) {
                executor.submit {
                    val localStats = Stats()
                    AppDb(context,pixivSourceAccount).use { workerDb ->
                        check(SessionStore.verifiedAccount(context)==pixivSourceAccount){"Pixiv account changed"}
                        val workerApi = PixivApi(context,pixivSourceAccount)

                        while (
                            fatal.get() == null &&
                            SyncControl.checkpoint()
                        ) {
                            val index = nextIndex.getAndIncrement()
                            if (index >= tasks.size) break

                            val task = tasks[index]
                            localStats.worksSeen++

                            try {
                                if(!authorize(workerDb,PixivSourceGrant(task.artistId,task.origin,pixivSourceAccount,automaticRun)))break
                                if (isCompleteOnDisk(workerDb, task.id)) {
                                    localStats.skippedDone++
                                } else {
                                    when (
                                        syncWork(
                                            db = workerDb,
                                            api = workerApi,
                                            expectedArtistId = task.artistId,
                                            id = task.id,
                                            stats = localStats,
                                            origin=task.origin
                                        )
                                    ) {
                                        WorkResult.DONE,
                                        WorkResult.SKIPPED -> Unit
                                        WorkResult.PUBLICATION_PENDING -> continue
                                        WorkResult.STOPPED -> break
                                    }
                                }
                                terminalCount.incrementAndGet()
                            } catch (t: Throwable) {
                                if (SyncControl.isStopping()) break
                                hadError.set(true)
                                localStats.errors++
                                workerDb.setArtistError(
                                    task.artistId,
                                    t.message ?: "Unknown error"
                                )
                                progress(
                                    "$progressLabel error ${task.id}: ${t.message ?: t.javaClass.simpleName}"
                                )

                                if (
                                    t is HttpStatusException && t.code == 429 ||
                                    isGlobalNetworkError(t)
                                ) {
                                    fatal.compareAndSet(null, t)
                                }
                            } finally {
                                val done = completedCount.incrementAndGet()
                                // Publish in completed-count order even if a
                                // worker is preempted before its callback.
                                progressPublisher.publish(done){visible->
                                    val message="$progressLabel • $visible/${tasks.size}"
                                    SyncControl.updateMessage(message)
                                    progress(message)
                                }
                            }
                        }
                    }

                    synchronized(stats) {
                        stats.worksSeen += localStats.worksSeen
                        stats.worksCompleted += localStats.worksCompleted
                        stats.pagesDownloaded += localStats.pagesDownloaded
                        stats.skippedDone += localStats.skippedDone
                        stats.skippedUgoira += localStats.skippedUgoira
                        stats.skippedTags += localStats.skippedTags
                        stats.errors += localStats.errors
                    }
                }
            }

            futures.forEach { future ->
                runCatching { future.get() }
                    .onFailure { error ->
                        hadError.set(true)
                        fatal.compareAndSet(null, error.cause ?: error)
                    }
            }
        } finally {
            executor.shutdownNow()
        }

        fatal.get()?.let { throw it }
        return ParallelBatchResult(hadError = hadError.get(),terminalCount=terminalCount.get())
    }

    private fun authorize(db:AppDb,grant:PixivSourceGrant):Boolean{
        if(db.sourceAllowed(grant)&&!SyncControl.isStopping()&&
            !cancelled()&&(historyScope==null||historyScope==NduSettings.currentAccountScope(context))&&
            (manualBackfillId==null||PixivBackfillRequests.isRunning(context,manualBackfillId!!,pixivSourceAccount)))return true
        artworkDeferred.compareAndSet(null,"Pixiv work waiting for its source authorization")
        SyncControl.stop()
        return false
    }
    private fun syncWork(
        db: AppDb,
        api: PixivApi,
        expectedArtistId: String,
        id: String,
        stats: Stats,
        origin:PixivSourceOrigin
    ): WorkResult {
        val grant=PixivSourceGrant(expectedArtistId,origin,pixivSourceAccount,automaticRun)
        val history=origin==PixivSourceOrigin.BACKFILL||origin==PixivSourceOrigin.SELECTED_BACKFILL
        if(!authorize(db,grant))return WorkResult.STOPPED
        if (!SyncControl.checkpoint()) {
            return WorkResult.STOPPED
        }

        val detail = api.artworkDetail(id)
        if(!authorize(db,grant))return WorkResult.STOPPED

        if (detail.id!=id||detail.userId != expectedArtistId) {
            throw java.io.IOException("Pixiv work does not match the requested artwork and artist identity")
        }

        val blockedTag = TagExclusionPolicy.firstBlockedTag(
            detail.tags,
            SessionStore.excludedTags(context)
        )
        if (blockedTag != null) {
            db.upsertWork(id, expectedArtistId, detail.title, "SKIPPED_TAG", 0)
            stats.skippedTags++
            return WorkResult.SKIPPED
        }

        if (detail.illustType == 2) {
            db.upsertWork(
                id,
                expectedArtistId,
                detail.title,
                "SKIPPED_UGOIRA",
                0
            )
            stats.skippedUgoira++
            return WorkResult.SKIPPED
        }

        val urls = if (
            detail.pageCount == 1 &&
            !detail.originalUrl.isNullOrBlank()
        ) {
            listOf(requireNotNull(detail.originalUrl))
        } else {
            api.pageOriginalUrls(id)
        }
        check(detail.pageCount>0&&urls.size==detail.pageCount&&urls.distinct().size==urls.size&&
            urls.withIndex().all{(page,url)->PixivOriginalSelection.isOriginal(url,id,page)}){"Pixiv original page enumeration is incomplete or inconsistent"}
        if(!authorize(db,grant))return WorkResult.STOPPED

        db.upsertWork(
            id,
            expectedArtistId,
            detail.title,
            "DOWNLOADING",
            urls.size
        )

        val scope=com.asterion.nexus.NexusCloudPublication.uploadScope(context)
        if(scope==null||(historyScope!=null&&historyScope!=scope)){
            artworkDeferred.compareAndSet(null,"Artwork sync waiting for its original TeraBox publication account")
            SyncControl.stop()
            return WorkResult.STOPPED
        }
        val alreadyOwned=FileStore.libraryPages(context,urls.mapIndexed{page,url->
            "${id}_p${page}.${FileStore.extensionFromUrl(url)}"
        },scope)
        for ((pageIndex, imageUrl) in urls.withIndex()) {
            if (!SyncControl.checkpoint()) {
                return WorkResult.STOPPED
            }
            if(!authorize(db,grant))return WorkResult.STOPPED

            val ext = FileStore.extensionFromUrl(imageUrl)
            val filename = "${id}_p${pageIndex}.$ext"
            val savedHere = runCatching{FileStore.findUriForScope(context,filename,scope)!=null}
                .getOrDefault(false)
            val onDisk = savedHere

            if(NduSettings.currentAccountScope(context)!=scope){
                artworkDeferred.compareAndSet(null,"Artwork account changed during synchronisation")
                SyncControl.stop();return WorkResult.STOPPED
            }
            if(filename in alreadyOwned||FileStore.publicationVerified(context,filename,scope)){
                db.markPageSaved(id,pageIndex,filename)
                continue
            }
            // Staged originals are not saved pages. Reconcile old flags against
            // the selected account's actual verified receipt before reporting progress.
            db.markPagePending(id,pageIndex,filename)
            if(FileStore.publicationState(context,filename,scope) in setOf("PAUSED","CANCELLED")){
                artworkDeferred.compareAndSet(null,"Artwork publication was paused or cancelled; explicit recovery required")
                SyncControl.stop();return WorkResult.STOPPED
            }

            if (!onDisk) {
                try{
                    FileStore.saveImage(
                        context = context,
                        imageUrl = imageUrl,
                        filename = filename,
                        referer = "https://www.pixiv.net/artworks/$id",
                        knownMissing = true,
                        requestedUploadScope = scope,
                        grant=grant
                    )
                    stats.pagesDownloaded++
                }catch(deferred:com.asterion.nexus.ArtworkIngressDeferred){
                    if(history&&deferred.retryAfterPublication)publicationBackpressure.set(true)
                    artworkDeferred.compareAndSet(null,deferred.message)
                    SyncControl.stop()
                    return WorkResult.STOPPED
                }
            }

            // Modern acquisitions already use the account-scoped outbox.
            // Legacy local originals may be published there, but not via a second uploader.
            try{FileStore.ensureLegacyPublication(context,filename,scope,grant)}catch(deferred:com.asterion.nexus.ArtworkIngressDeferred){
                if(history&&deferred.retryAfterPublication)publicationBackpressure.set(true)
                artworkDeferred.compareAndSet(null,deferred.message);SyncControl.stop();return WorkResult.STOPPED
            }
            if(NduSettings.currentAccountScope(context)!=scope){
                artworkDeferred.compareAndSet(null,"Artwork account changed during synchronisation")
                SyncControl.stop();return WorkResult.STOPPED
            }
            if(FileStore.publicationVerified(context,filename,scope))db.markPageSaved(id,pageIndex,filename)
        }

        if (!SyncControl.checkpoint()) {
            return WorkResult.STOPPED
        }
        if(!authorize(db,grant))return WorkResult.STOPPED

        if(NduSettings.currentAccountScope(context)!=scope){
            artworkDeferred.compareAndSet(null,"Artwork account changed during synchronisation")
            SyncControl.stop();return WorkResult.STOPPED
        }
        if(!db.savedPageFilenames(id).let{names->names.size==urls.size && names.all{it in alreadyOwned||FileStore.publicationVerified(context,it,scope)}}){
            db.setWorkState(id,"PUBLICATION_PENDING")
            if(publicationWaiting.compareAndSet(false,true))NduCloudScheduler.requestImmediate(context)
            // A history batch can admit further originals within the existing
            // staging budget. This work is nonterminal until every receipt is verified.
            if(history)return WorkResult.PUBLICATION_PENDING
            artworkDeferred.compareAndSet(null,"Artwork received; waiting for verified TeraBox publication")
            // Preserve the live/feed cursor and retry this work on the next sync.
            SyncControl.stop()
            return WorkResult.STOPPED
        }
        db.setWorkState(
            id,
            "DOWNLOADED_UNBOOKMARKED"
        )

        if (!detail.isBookmarked) {
            api.bookmark(id)
        }

        db.setWorkState(
            id,
            "DONE",
            bookmarkedMarked = true
        )

        stats.worksCompleted++
        return WorkResult.DONE
    }

    private fun isCompleteOnDisk(
        db: AppDb,
        illustId: String
    ): Boolean = db.isWorkBookmarked(illustId)&&FileStore.workPublicationVerified(context,db,illustId)

    private fun drainCloudQueue(
        stats: Stats,
        progress: (String) -> Unit,
        maxItems: Int
    ) = runRetained(stats,progress,maxItems,true)

    internal fun resumeRetainedUploads(){
        runRetained(Stats(),{},4,false)
    }
    // A provider sync and a connectivity wake cannot send the same retained
    // file concurrently. Reuse the sandbox transport only for its own rows.
    private fun runRetained(stats:Stats,progress:(String)->Unit,maxItems:Int,foreground:Boolean){
        if(!NduSettings.configured(context)||cancelled()||!retainedDrain.compareAndSet(false,true))return
        try{sendRetained(stats,progress,maxItems,foreground)}
        finally{retainedDrain.set(false)}
    }
    private fun sendRetained(stats:Stats,progress:(String)->Unit,maxItems:Int,foreground:Boolean){
        val session=TeraboxSettings.session(context)?:return
        CloudUploadQueue(context).use { queue ->
            val uploads = queue.nextBatch(maxItems, System.currentTimeMillis(),session)
            if (uploads.isEmpty()){
                queue.summary().lastError?.let(progress)
                return
            }
            for ((index, item) in uploads.withIndex()) {
                if (cancelled()||!SyncControl.checkpoint()) return
                if(!TeraboxSettings.stillAuthorized(context,session))return
                if(!queue.isRunnable(item))continue
                val client = TeraboxUploader(context,session){cancelled()||!queue.isRunnable(item)}
                val message = "TeraBox upload ${index + 1}/${uploads.size}"
                if(foreground)SyncControl.updateMessage(message)
                progress(message)
                try {
                    val proof=if(item.state=="VERIFY_PENDING")
                        client.verifyHistoricalArtwork(item.filename,item.remotePath)
                    else client.uploadArtwork(item.filename)
                    queue.uploaded(item,proof)
                    if(item.state!="VERIFY_PENDING")stats.cloudUploaded++
                } catch (t: Throwable) {
                    if(!queue.isRunnable(item)&&!SyncControl.isStopping()&&TeraboxSettings.stillAuthorized(context,session))continue
                    if (SyncControl.isStopping() ||
                        t is SyncCancelledException || t is InterruptedException
                    ) return
                    val message = t.message ?: "Cloud upload failed"
                    queue.failed(item, NexusPublicationIssue.storable(message))
                    stats.cloudErrors++
                    progress("TeraBox: $message")
                    if (message.contains("identity unresolved")||message.contains("token", ignoreCase = true) ||
                        message.contains("HTTP 401") ||
                        message.contains("HTTP 403") ||
                        message.contains("domain", ignoreCase = true)) break
                }
            }
        }
    }

    private fun finish(
        stats: Stats,
        mode: SyncMode
    ): Stats {
        val stamp =
            DateFormat.getDateTimeInstance(
                DateFormat.SHORT,
                DateFormat.SHORT
            ).format(Date())

        val summary =
            "$stamp — ${modeLabel(mode)}: " +
                "${stats.worksCompleted} completed, " +
                "${stats.pagesDownloaded} images, " +
                "${stats.skippedTags} tag-filtered, " +
                "${stats.cloudUploaded} cloud uploaded, " +
                "${stats.cloudErrors} cloud errors, " +
                "${stats.errors} errors"

        SessionStore.setLastSyncSummary(
            context,
            summary,pixivSourceAccount.takeIf{it.isNotBlank()}
        )

        return stats
    }

    private fun isGlobalNetworkError(t: Throwable): Boolean {
        var current: Throwable? = t
        while (current != null) {
            if (current is UnknownHostException) return true
            current = current.cause
        }
        return t.message?.contains("Unable to resolve host", ignoreCase = true) == true
    }

    private fun modeLabel(mode: SyncMode): String =
        when (mode) {
            SyncMode.LIVE -> "Live sync"
            SyncMode.BACKFILL -> "Archive backfill"
            SyncMode.DIRECT -> "Direct download"
        SyncMode.CLOUD -> "TeraBox upload"
        }

    companion object {
        private val retainedDrain=AtomicBoolean(false)
        private const val MAX_PARALLEL_WORKS = 3
    }
}
