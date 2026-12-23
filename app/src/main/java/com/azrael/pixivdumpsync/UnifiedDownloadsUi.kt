package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.DownloadManager
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.*
import com.asterion.nexus.NexusDownloadBoardPolicy
import com.asterion.nexus.NexusSavedOriginal
import com.asterion.nexus.NexusSavedOriginalAccess
import com.azrael.galleryflow.GallerySavedOriginal
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.SavedVideoEvidence
import com.asterion.videoflow.DirectTransferIndex
import com.asterion.videoflow.Video
import com.asterion.videoflow.VideoHistory
import com.asterion.videoflow.VideoPublication
import com.asterion.videoflow.VideoDownloadRemedy
import com.asterion.videoflow.VideoEngine
import com.asterion.videoflow.VideoRuntimeState
import com.asterion.videoflow.VideoTransferJournal
import java.util.concurrent.Executors

/** The only general-purpose download queue UI. Each row is a real file/job,
 * not a provider shortcut or a cloud-handoff indicator.
 */
object UnifiedDownloadsUi {
    private val ui=NocturneDesign
    private val thumbnails=Executors.newFixedThreadPool(2)
    // Recovery cooldowns are per download module. A newly idle EPUB queue
    // must not wait three minutes merely because Video was rearmed first.
    private val lastQueueRecovery=java.util.concurrent.ConcurrentHashMap<String,Long>()
    private const val RECOVERY_INTERVAL_MS=25_000L
    private const val RECONCILE_REFRESH_MS=20_000L
    private const val EVENT_COALESCE_MS=240L
    private fun rowId(row:Row):String =
        row.key ?: (row.source+"|"+(row.saved ?: row.filename))
    private fun hiddenPrefs(a:Activity)=a.getSharedPreferences(
        "asterion_downloads_hidden_v1",0)
    private fun hideRow(a:Activity,row:Row) {
        val prefs=hiddenPrefs(a)
        val old=prefs.getStringSet("keys",emptySet()).orEmpty()
        prefs.edit().putStringSet("keys",(old+rowId(row)).toSet()).apply()
    }
    /** Auto-rearm ONLY due, persisted queues. Reading the Downloads screen
     * cannot rescan the internet, reset a retry cooldown or restart downloads
     * on every 3-second UI refresh. Work is already persisted in each DB.
     */
    private fun recoverIdleQueues(a:Activity,rows:List<Row>) {
        if(!AppPower.enabled(a))return
        // An Android low-memory/service kill can leave a leased video shown
        // as "Connecting to source" after its process is gone. The normal
        // queue recovery below excludes a module with an ACTIVE row and
        // therefore never wakes the missing worker. Inspect only expired
        // leases, on a bounded background cadence, and rearm the same engine.
        // VideoDb.recover() checks live heartbeat_at atomically and leaves
        // saved files, paused jobs and resumable .part bytes untouched.
        if(rows.any{it.source=="Video" && it.video?.status=="running"}){
            val now=android.os.SystemClock.elapsedRealtime()
            val permitted=synchronized(lastQueueRecovery){
                val prior=lastQueueRecovery["Video:stale"]?:0L
                if(prior>0L && now-prior<RECOVERY_INTERVAL_MS)false
                else{
                    lastQueueRecovery["Video:stale"]=now
                    true
                }
            }
            if(permitted){
                val app=a.applicationContext
                kotlin.concurrent.thread(name="asterion-video-stale-lease-recovery"){
                    val reclaimed=runCatching{
                        VideoDb(app).use{it.recover()}
                    }.getOrDefault(0)
                    if(reclaimed>0){
                        DownloadStateSignals.changed(app)
                        runCatching{VideoEngine.launch(app,false)}
                    }
                }
            }
        }
        // A VIDEO extractor may be resolving for minutes while X, comics or
        // books have queued work. Never let that unrelated active row starve
        // their persisted queues. Equally, never start a second worker for a
        // module already running a job (especially a native torrent worker).
        val queued=DownloadQueueRecoveryPolicy.eligibleSources(
            rows.filter{it.state==State.QUEUED&&it.transferStage!="comic_publication_pending"}.map{it.source}.toSet(),
            rows.filter{it.state==State.ACTIVE}.map{it.source}.toSet())
        if(queued.isEmpty())return
        val now=android.os.SystemClock.elapsedRealtime()
        val due=synchronized(lastQueueRecovery) {
            queued.filter { source->
                val previous=lastQueueRecovery[source]?:0L
                if(previous>0L && now-previous<RECOVERY_INTERVAL_MS)false
                else {
                    lastQueueRecovery[source]=now
                    true
                }
            }.toSet()
        }
        if(due.isEmpty())return
        kotlin.concurrent.thread(name="asterion-queued-worker-rearm"){
            val app=a.applicationContext
            if("Video" in due){
                runCatching{VideoEngine.launch(app,false)}
            }
            if("X" in due)runCatching{XPhotoEngine.start(app)}
            if("Comic ZIP" in due)runCatching{ChapterArchives.start(app)}
            if("EPUB" in due || "Novel ZIP" in due)
                runCatching{NovelEpubService.schedule(app)}
            if(due.any{it !in setOf("Video","X","Comic ZIP","EPUB","Novel ZIP")})
                runCatching{DirectDownloadRetry.ensure(app);DirectDownloadRetry.wakeRetained(app)}
        }
    }
    private enum class State { ACTIVE, QUEUED, PAUSED, HELD, FAILED, DONE }
    private enum class Filter(val label:String) {
        ALL("Unfinished"),ACTIVE("Transferring"),QUEUED("Queued"),
        PAUSED("Paused"),HELD("Needs action"),FAILED("Failed"),DONE("Saved")
    }
    /** View-only filters; they never mutate the underlying transfer queue. */
    private fun selectedFilter(
        prefs:android.content.SharedPreferences,source:String
    ):Filter=Filter.entries.firstOrNull{
        it.name==prefs.getString("filter:"+source,"ALL")
    }?:Filter.ALL
    private fun matchesFilter(state:State,filter:Filter):Boolean =
        if(filter==Filter.ALL)state!=State.DONE else state.name==filter.name
    private fun clearFailedJob(a:Activity,job:Row){
        if(job.source=="Video"){
            job.video?.let{item->
                VideoDb(a).use{db->
                    if(item.status=="done")db.acknowledgeMissingSaved(item.id,item)
                    else db.changeDisplayed(item){clearTerminalFailure(item.id)}
                }
            }
        }else{
            // Use existing durable dismissals to remove real failure totals
            // instead of concealing an item while leaving the alert inflated.
            job.onRemove?.invoke() ?: hideRow(a,job)
        }
        DownloadStateSignals.changed(a)
    }
    private data class Row(
        val source:String,val filename:String,val info:String,val state:State,
        val percent:Int?,val updated:Long,val action:()->Unit,
        val saved:String?=null,val image:String?=null,val mime:String="*/*",
        val actionText:String?=null,
        val receivedBytes:Long=0L,
        val onRemove:(()->Unit)?=null,
        val hasPrimaryAction:Boolean=true,
        val key:String?=null,
        val transferStage:String?=null,
        val transferUpdated:Long=0L,
        val totalBytes:Long=-1L,
        val posterPage:String?=null,
        val reportedProgress:Int?=null,
        val receivingOriginal:Boolean=false,
        val routeSite:String?=null,
        val video:com.asterion.videoflow.Video?=null,
        val exactReceipt:Boolean=false,
        val downloadReceipt:Long?=null
    )
    private fun open(a:Activity,uri:String,mime:String,title:String){
        runCatching{
            com.asterion.nexus.NexusFileOpen.openSaved(a,Uri.parse(uri),mime,title)
        }.onFailure{
            Toast.makeText(a,"Cannot open saved original: "+(it.message?:"native viewer unavailable"),Toast.LENGTH_LONG).show()
        }
    }
    /** A database 'done' field alone does not prove the local media still exists. */
    private fun readable(a:Activity,value:String?):Boolean{
        if(value.isNullOrBlank())return false
        return runCatching{
            val uri=Uri.parse(value)
            when(uri.scheme){
                "content"->a.contentResolver.openFileDescriptor(uri,"r")?.use {
                    it.statSize>0L
                }?:false
                "file"->java.io.File(uri.path.orEmpty()).let{it.isFile&&it.length()>0L}
                else->false
            }
        }.getOrDefault(false)
    }
    private fun fileName(a:Activity,value:String?,fallback:String):String{
        if(value.isNullOrBlank())return fallback.substringAfterLast('/').take(130)
        val uri=Uri.parse(value)
        val name=runCatching{
            a.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),
                null,null,null)?.use{c->if(c.moveToFirst())c.getString(0)else null}
        }.getOrNull()
        return name?.takeIf{it.isNotBlank()}?.take(130)
            ?:fallback.substringAfterLast('/').substringBefore('?').take(130)
    }
    private fun MutableList<Row>.addVideoRows(a:Activity,db:VideoDb,videos:Collection<Video>,liveLeases:Set<Long>,
                                              savedChanged:()->Unit={}){
        val rows=this
        for(item in videos){
            // The owner has explicitly deleted these providers. Retain
            // previously saved bytes and diagnostic history, but do not
            // recreate their failed, paused or saved cards in Downloads.
            if(ProviderRetirement.isRetired(item.url))continue
            val receipt=if(item.status=="done")SavedVideoEvidence.selection(a,db,item.id,item.url,item.lease,item.savedUri)else null
            val missing=receipt?.state==NexusSavedOriginal.State.MISSING
            val uncertain=receipt!=null&&!receipt.openable&&!missing
            val present=receipt?.openable==true
            // A failed HLS extraction must not make received original
            // bytes disappear from the UI. The durable stage journal
            // survives both retry_wait and user pause.
            val journal=if(item.status in setOf(
                "running","paused","queued","retry_wait","error","full_only_hold"))
                VideoTransferJournal.current(a,item.id) else null
            val bytes=journal?.verifiedBytes?.coerceAtLeast(0L)?:0L
            val received=if(bytes>0)
                String.format(java.util.Locale.US,"%.1f MiB",
                    bytes.toDouble()/1_048_576.0) else ""
            val hlsFragments=journal?.takeIf{it.stage=="fragments"}
                ?.detail?.takeIf{
                    Regex("""[1-9][0-9]{0,6}/[1-9][0-9]{0,6} fragments""")
                        .matches(it)
                }
            val hlsCompletion=DownloadOverviewPolicy.hlsCompletion(
                hlsFragments)
            val state=when{
                item.status=="done" && present->State.DONE
                uncertain->State.HELD
                item.status=="done" || item.status=="error"->State.FAILED
                item.status in setOf("full_only_hold","retry_wait")->State.HELD
                item.status=="paused"->State.PAUSED
                item.status=="running"&&item.id in liveLeases->State.ACTIVE
                item.status=="running"->State.HELD
                else->State.QUEUED
            }
            val retired=ProviderRetirement.isRetired(item.url)
            val publishing=item.status=="publication_pending"||item.status=="cloud_pending"
            val videoAccountHold=VideoPublication.reconnectHold(db,item)
            val unboundDestination=state==State.FAILED&&!missing&&VideoDownloadRemedy.missingDestination(item.error)
            val retainedDestination=unboundDestination&&VideoDownloadRemedy.retainedDestination(item.error)
            val mayChoose=unboundDestination&&runCatching{VideoPublication.mayChooseDestination(a,db,item)}.getOrDefault(false)
            val selectedDestination=if(mayChoose)runCatching{VideoPublication.selectedDestination(a)}.getOrNull() else null
            val destinationReady=selectedDestination!=null
            val unverifiedDestination=(unboundDestination&&!mayChoose)||
                (VideoPublication.hasReconnectError(item.error)&&videoAccountHold==null)
            // Older versions could put an actionable route error in
            // automatic backoff. Preserve its partial bytes and expose the
            // same exact-site remedy as a terminal route hold.
            val routeFailure=if((state==State.FAILED||item.status=="retry_wait")&&
                !missing&&!unboundDestination&&videoAccountHold==null)
                VideoDownloadRemedy.routeFailure(item.error) else null
            val routeSite=if(routeFailure!=null)
                com.asterion.videoflow.NetworkRoute.siteKey(item.url).takeIf{it.isNotBlank()} else null
            val routeReady=routeSite!=null&&runCatching{
                val route=com.asterion.videoflow.NetworkRoute.acquisitionRoute(a,item.url)
                if(routeFailure==VideoDownloadRemedy.RouteFailure.PROXY_UNSUPPORTED)
                    com.asterion.videoflow.NetworkRoute.requireSystemTransport(route)
                Unit
            }.isSuccess
            val verifySelectedHoster=
                com.asterion.videoflow.NetworkRoute.siteKey(item.url)=="mp4hentai.com" &&
                item.error.orEmpty().let{reason->
                    reason.contains("CAPTCHA",ignoreCase=true) ||
                    reason.contains("host did not expose a verified download",
                        ignoreCase=true) ||
                    reason.contains("interactive verification",
                        ignoreCase=true) ||
                    reason.contains("file hoster",ignoreCase=true)
                }
            val info=when(state){
                State.DONE->"Video · "+checkNotNull(receipt).detail
                State.FAILED->"Video · "+when{
                    missing->receipt?.detail.orEmpty()
                    unverifiedDestination->"The original TeraBox destination could not be verified. No different account will be used."
                    retainedDestination&&destinationReady->"Download account selected. Verify and save this retained original; no publisher download is needed."
                    retainedDestination->"This original is retained. Choose its TeraBox download destination to save it."
                    destinationReady->"Download account selected. Retry to verify its access and folder for this video."
                    unboundDestination->VideoDownloadRemedy.MISSING_DESTINATION
                    videoAccountHold!=null->"Reconnect this video’s original TeraBox download account."
                    routeFailure!=null->routeFailure.guidance
                    else->item.error.orEmpty().ifBlank{"Transfer failed"}
                }
                State.HELD->{
                    val reason=if(uncertain)checkNotNull(receipt).detail
                    else if(item.status=="running")
                        "Worker stopped or lease expired · retry this retained job"
                    else if(routeFailure!=null)routeFailure.guidance
                    else if(item.status=="retry_wait")
                        "Retry scheduled: "+item.error.orEmpty().take(95)
                    else item.error.orEmpty().ifBlank{
                        "Previous source verification inconclusive; retry available"
                    }.take(95)
                    "Video · "+reason+
                        if(bytes>0L)" · $received retained" else ""
                }
                State.PAUSED->if(retired)"Video · Source retired"
                    else if(item.error==PerformerQueueGrant.HELD)"Video · Creator source paused. Resume the source or request this video separately."
                    else if(item.error?.startsWith("Source ")==true)"Video · "+item.error.orEmpty().take(119)
                    else "Video · Paused by user; "+
                        if(bytes>0L)"$received original retained"
                        else "progress retained"
                State.QUEUED->if(publishing)"Video · Awaiting TeraBox verification"
                    else if(journal?.stage in setOf("worker_interrupted","resume_pending")||item.error?.startsWith("Source worker stopped")==true)
                        "Video · Waiting to resume original"+(if(bytes>0)" · $received previously verified" else "")
                    else "Video · Waiting for transfer worker"
                State.ACTIVE->"Video · "+when {
                    bytes>0L && hlsFragments!=null->
                        "Receiving original · "+received+" · "+hlsFragments
                    bytes>0L && item.progress>0->
                        "Receiving original · "+received+" · total size unknown"
                    bytes>0L->"Receiving original · "+received+
                        " · measuring HLS completion"
                    item.progress>0->"Engine reports "+item.progress+
                        "% · checking written bytes"
                    journal?.stage=="transfer"->"Connecting to original"
                    journal?.stage=="python_fallback"->"Switching extractor"
                    else->"Inspecting / preparing original"
                }
            }
            val publicName=item.title.substringBefore('?').substringBefore('#').trimEnd('/')
                .substringAfterLast('/').ifBlank{"Video job "+item.id}
            val thumb=receipt?.local?.uri?.takeIf{it.authority==android.provider.MediaStore.AUTHORITY}?.toString()
            val displayName=receipt?.publication?.name?:fileName(a,receipt?.local?.uri?.toString(),publicName)
            rows+=Row("Video",displayName,
                com.asterion.videoflow.VideoDiagnosticsReport.sanitize(info),state,
                if(state==State.ACTIVE)hlsCompletion else null,item.updated,{
                    if(receipt!=null&&!missing){
                        val app=a.applicationContext
                        NexusSavedOriginalAccess.show(a,displayName,"video/*"){
                            VideoDb(app).use{current->
                                val exact=try{VideoHistory.reopen(current,item)}catch(_:IllegalStateException){
                                    throw NexusSavedOriginal.Changed()
                                }
                                if(("video:"+item.id) in hiddenPrefs(a).getStringSet("keys",emptySet()).orEmpty())
                                    throw NexusSavedOriginal.Changed()
                                SavedVideoEvidence.selection(app,current,exact.id,exact.url,exact.lease,exact.savedUri)
                            }
                        }
                    }else if(!retired)when(state){
                        State.DONE->Unit
                        State.FAILED,State.HELD->{
                            if(videoAccountHold!=null){
                                com.asterion.nexus.showVideoAccountAccess(a,item,videoAccountHold)
                            }else if(unverifiedDestination){
                                Unit
                            }else if(unboundDestination&&!destinationReady){
                                com.asterion.nexus.showVideoDownloadDestination(a,item)
                            }else if(unboundDestination){
                                // Selecting an account in the sheet does not
                                // retry. Recheck the exact settings shown at
                                // the later explicit retry; bindMissing is
                                // still limited to unbound requests.
                                val result=synchronized(com.asterion.nexus.NexusCloudPublication){
                                    if(VideoPublication.selectedDestination(a)!=selectedDestination)
                                        VideoEngine.RetryResult.UNCHANGED
                                    else VideoEngine.retrySelectedVideo(a,item)
                                }
                                val notice=when(result){
                                    VideoEngine.RetryResult.UNCHANGED->"The video or download destination changed. Refresh Downloads."
                                    VideoEngine.RetryResult.QUEUED->"Original queued. No worker start confirmed. Check download power."
                                    VideoEngine.RetryResult.REQUESTED->null
                                }
                                notice?.let{Toast.makeText(a,it,Toast.LENGTH_LONG).show()}
                            }else if(routeFailure!=null&&!routeReady){
                                if(routeSite!=null)com.asterion.nexus.NexusNetworkRouteDialog.show(a,routeSite)
                            }else if(missing){
                                kotlin.concurrent.thread(name="nexus-recheck-video-location"){
                                    val app=a.applicationContext
                                    val accepted=runCatching{VideoDb(app).use{it.retryMissingSaved(item)}}.getOrDefault(false)
                                    val started=accepted&&runCatching{VideoEngine.launch(app,false)}.getOrDefault(false)
                                    if(accepted)DownloadStateSignals.changed(app)
                                    a.runOnUiThread{
                                        if(!a.isFinishing&&!a.isDestroyed){
                                            val message=when{
                                                !accepted->"Saved file changed; check the location again."
                                                !started->"Original queued. Check download power."
                                                else->"Original queued."
                                            }
                                            Toast.makeText(a,message,Toast.LENGTH_LONG).show()
                                            savedChanged()
                                        }
                                    }
                                }
                            }else if(verifySelectedHoster){
                                // Reopen the exact selected publisher post.
                                // The owner follows the publisher's Mirror
                                // into the genuine file host and completes
                                // its own interactive verification; no
                                // challenge is bypassed or wrong file used.
                                a.startActivity(Intent(a,
                                    com.azrael.galleryflow.SiteLoginActivity::class.java)
                                    .putExtra(
                                        com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,
                                        item.url)
                                    .putExtra(
                                        com.azrael.galleryflow.SiteLoginActivity.EXTRA_RETRY_VIDEO_ID,
                                        item.id))
                            }else{
                                when(VideoEngine.retrySelectedVideo(a,item)){
                                    VideoEngine.RetryResult.UNCHANGED->Toast.makeText(a,
                                        "No retry started. The job changed or is still active.",
                                        Toast.LENGTH_LONG).show()
                                    VideoEngine.RetryResult.QUEUED->Toast.makeText(a,
                                        "Original queued. No worker start confirmed. Check download power.",
                                        Toast.LENGTH_LONG).show()
                                    VideoEngine.RetryResult.REQUESTED->Unit
                                }
                            }
                        }
                        State.ACTIVE,State.QUEUED->if(!publishing)VideoEngine.pauseVideo(a,item)
                        State.PAUSED->VideoEngine.resumeVideo(a,item)
                    }
                },thumb,mime="video/*",
                receivedBytes=bytes,video=item,
                actionText=when(state){
                    State.ACTIVE->"PAUSE"
                    State.QUEUED->if(publishing)null else "HOLD"
                    State.PAUSED->if(item.error==PerformerQueueGrant.HELD)"REQUEST THIS VIDEO" else "RESUME"
                    State.HELD->when{
                        uncertain->"Check access"
                        routeFailure!=null->if(routeReady)"Retry original" else routeSite?.let{"Network route"}
                        verifySelectedHoster->"VERIFY FILE HOST"
                        else->"RETRY"
                    }
                    State.FAILED->when{
                        videoAccountHold!=null->"Reconnect original account"
                        unverifiedDestination->null
                        unboundDestination->when{
                            !destinationReady->"Choose download destination"
                            retainedDestination->"Retry saving original"
                            else->"Retry original"
                        }
                        routeFailure!=null->if(routeReady)"Retry original" else routeSite?.let{"Network route"}
                        missing->"Retry original"
                        verifySelectedHoster->"VERIFY FILE HOST"
                        else->"RETRY"
                    }
                    State.DONE->"Open"
                },
                onRemove=if(publishing||uncertain)null else if(state==State.DONE) ({
                    android.app.AlertDialog.Builder(a)
                        .setTitle("Saved video")
                        .setItems(arrayOf(
                            "Remove from download list (keep file)",
                            "Report wrong original (retain evidence)")){_,choice->
                            kotlin.concurrent.thread(name="nexus-video-history-choice"){
                                val changed=runCatching{VideoDb(a.applicationContext).use{db->
                                    val accepted=db.changeDisplayed(item){
                                        if(choice==0){
                                            hideRow(a,Row("Video",publicName,"",State.DONE,null,0L,{},key="video:"+item.id))
                                            true
                                        }else flagWrongOriginal(item.id)
                                    }
                                    if(accepted&&choice!=0)VideoTransferJournal.record(a,item.id,
                                        "wrong_media","Owner reported incorrect selected video")
                                    accepted
                                }}.getOrDefault(false)
                                if(changed)DownloadStateSignals.changed(a.applicationContext)
                                a.runOnUiThread{
                                    if(!a.isDestroyed&&!a.isFinishing){
                                        if(!changed)Toast.makeText(a,"The saved job changed. Refresh before trying again.",Toast.LENGTH_LONG).show()
                                        savedChanged()
                                    }
                                }
                            }
                        }.show()
                }) else ({
                    if(missing){
                        kotlin.concurrent.thread(name="nexus-dismiss-video-location"){
                            val app=a.applicationContext
                            val changed=runCatching{VideoDb(app).use{it.acknowledgeMissingSaved(item.id,item)}}.getOrDefault(false)
                            if(changed)DownloadStateSignals.changed(app)
                            a.runOnUiThread{
                                if(!a.isFinishing&&!a.isDestroyed){
                                    if(!changed)Toast.makeText(a,"Storage evidence changed. Receipt kept.",Toast.LENGTH_LONG).show()
                                    savedChanged()
                                }
                            }
                        }
                    }else VideoEngine.cancelVideo(a.applicationContext,item)
                }),hasPrimaryAction=!publishing&&(!retired || state==State.DONE),
                key="video:"+item.id,
                transferStage=journal?.stage,
                transferUpdated=journal?.updated?:0L,
                posterPage=item.url.takeUnless{receipt!=null},exactReceipt=receipt!=null&&!missing,
                downloadReceipt=receipt?.publication?.ledgerId,
                // Project only the publisher key, never the signed address.
                routeSite=routeSite.takeIf{routeReady},
                reportedProgress=if(state==State.ACTIVE)
                    item.progress.coerceIn(0,100) else null,
                receivingOriginal=DownloadOverviewPolicy.videoReceiving(state.name,
                    item.id in liveLeases,journal?.stage,bytes,journal?.updated?:0L,System.currentTimeMillis()))
        }
    }

    internal data class VideoRecord(val shown:Video,val entry:NexusQueueEntry,val stage:String?)
    internal data class VideoWindow(val records:List<VideoRecord>,val previous:VideoHistory.Anchor?,val next:VideoHistory.Anchor?)

    /** One source ledger, one projection and the same job-specific controls.
     * The larger archive is not an extra backlog or a worker start signal. */
    internal fun videoWindow(a:Activity,group:VideoHistory.Group,after:VideoHistory.Anchor?):VideoWindow=
        VideoDb(a).use{db->
            val hidden=hiddenPrefs(a).getStringSet("keys",emptySet()).orEmpty()
            val page=VideoHistory.page(db,group,after,hidden)
            val rows=mutableListOf<Row>()
            rows.addVideoRows(a,db,page.rows,db.liveRunningIds())
            VideoWindow(rows.map{VideoRecord(checkNotNull(it.video),project(it),it.transferStage)},page.previous,page.next)
        }

    internal fun currentVideo(a:Activity,expected:VideoRecord,savedChanged:()->Unit):NexusQueueEntry=VideoDb(a).use{db->
        val record=VideoHistory.reopen(db,expected.shown)
        val rows=mutableListOf<Row>()
        rows.addVideoRows(a,db,listOf(record),db.liveRunningIds(),savedChanged)
        val current=project(rows.single())
        check(current.sameSubject(expected.entry))
        if(current.state in setOf("DONE","FAILED","PAUSED","HELD"))
            check(current.key !in hiddenPrefs(a).getStringSet("keys",emptySet()).orEmpty())
        current
    }

    private fun collect(a:Activity,sources:NexusDownloadBoardPolicy.Sources?=null):List<Row>{
        val rows=ArrayList<Row>()
        val recordedGalleryUris=hashSetOf<String>()
        fun source(name:String,optional:Boolean=false,block:()->Unit){
            when{
                sources!=null->sources.append(name,rows,block)
                // Keep the legacy all-or-nothing reader, except its two
                // optional Gallery / MediaStore preview reads.
                optional->NexusDownloadBoardPolicy.Sources().append(name,rows,block)
                else->block()
            }
        }
        source("Video"){
            VideoRuntimeState.failure(a)?.let{failure->
                rows+=Row("Video engine","Video engine unavailable",
                    "Embedded Python startup failed · "+failure.take(160),
                    State.FAILED,null,System.currentTimeMillis(),{
                        Toast.makeText(a,"Runtime diagnostics: "+failure.take(180),
                            Toast.LENGTH_LONG).show()
                    })
            }
            VideoDb(a).use{db->
                // Always load each durable state separately: the old first-180
                // global query sorted queued before saved/failed/retrying, so a
                // transfer vanished as soon as it left the active state.
                // Bounded status slices keep the gallery responsive with 1,000+
                // records while never hiding every error or completed receipt.
                val liveLeases=db.liveRunningIds()
                val tracked=LinkedHashMap<Long,com.asterion.videoflow.Video>()
                for((tab,count) in listOf(
                    "Active" to 25, "Failed" to 70, "Held" to 70,
                    "Saved" to 50, "Paused" to 30, "Queued" to 100)){
                    for(video in db.listVideosForTab(tab,count))
                        tracked.putIfAbsent(video.id,video)
                }
                rows.addVideoRows(a,db,tracked.values,liveLeases)
            }
        }
        source("Comic ZIP"){ChapterQueue(a).use{db->
            val tracked=listOf(listOf("working"),listOf("queued","retry"),listOf("publication_pending"),
                listOf("error"),listOf("paused"),listOf("done"))
                .flatMap{states->db.listForDownloads(states,if(states==listOf("working"))100 else 60)}
                .distinctBy{it.id}
            for(item in tracked){
                val publishing=item.state=="publication_pending"
                val receipt=if(item.state=="done")runCatching{
                    ChapterPublication.evidence(a.applicationContext,db,item)
                }.getOrDefault(NexusSavedOriginal.unavailable) else null
                val state=when{
                    receipt!=null->State.DONE
                    item.state=="error"->State.FAILED
                    item.state=="paused"->State.PAUSED
                    item.state=="working"->State.ACTIVE
                    else->State.QUEUED
                }
                val title=receipt?.publication?.name?:item.title+".cbz"
                val mime="application/vnd.comicbook+zip"
                val key="comic:"+item.id+":"+item.edition.orEmpty()
                rows+=Row("Comic ZIP",title,"Comic · "+when(state){
                        State.DONE->checkNotNull(receipt).detail
                        State.FAILED->item.error?:"Archive reference missing · retry this title"
                        State.PAUSED->item.error?:"Paused · cached pages retained"
                        State.ACTIVE->"Downloading ordered chapter images"
                        State.HELD->"Check storage or reconnect TeraBox · original reference kept"
                        State.QUEUED->if(publishing)"Archive verified · awaiting TeraBox confirmation" else "Waiting for chapter downloader"
                    },state,if(item.state=="working"||publishing)item.progress else null,item.updated,{
                    when(state){
                        State.DONE->{
                            val app=a.applicationContext
                            NexusSavedOriginalAccess.show(a,title,mime){
                                ChapterQueue(app).use{ChapterPublication.evidence(app,it,item)}
                            }
                        }
                        State.FAILED,State.PAUSED->ChapterArchives.resume(a,item.id,item)
                        State.ACTIVE,State.QUEUED->ChapterArchives.pause(a,item.id,item)
                        State.HELD->{}
                    }
                },receipt?.local?.uri?.toString(),mime=mime,exactReceipt=receipt!=null,downloadReceipt=receipt?.publication?.ledgerId,
                    actionText=when(state){
                        State.DONE->if(receipt?.openable==true)"Open" else "Check access"
                        State.ACTIVE->"PAUSE"
                        State.QUEUED->"HOLD"
                        State.PAUSED->"RESUME"
                        State.FAILED->"RETRY"
                        else->null
                    },
                    onRemove=if(state==State.ACTIVE||state==State.HELD)null else ({
                        if(state==State.DONE)hideRow(a,Row(
                            "Comic ZIP",item.title,"",state,null,0L,{},key=key))
                        else ChapterQueue(a).use{it.dismiss(item.id,item)}
                        Unit
                    }),hasPrimaryAction=state!=State.HELD,key=key,
                    transferStage=if(publishing)"comic_publication_pending" else null)
            }
        }}
        source("Novels"){NovelEpubQueue(a).use{db->
            val tracked=listOf(listOf("WORKING"),listOf("PENDING"),listOf("RETRY"),listOf("WAIT_LOGIN"),
                listOf("WAIT_ROUTE"),listOf("WAIT_STORAGE"),listOf("PUBLISHING"),listOf("ERROR"),listOf("PAUSED"),listOf("DONE"))
                .flatMap{states->db.listForDownloads(states,if(states==listOf("WORKING"))100 else 60)}
                .distinctBy{it.url}
            for(item in tracked){
                val zip=NovelEpubParser.readableZipSeries(item.url)
                val mime=if(zip)"application/zip" else "application/epub+zip"
                val receipt=if(item.state=="DONE")runCatching{
                    NovelPublication.evidence(a.applicationContext,db,item)
                }.getOrDefault(NexusSavedOriginal.unavailable) else null
                val state=when{
                    receipt!=null->State.DONE
                    item.state in setOf("WAIT_LOGIN","WAIT_ROUTE","WAIT_STORAGE")->State.HELD
                    item.state=="ERROR"->State.FAILED
                    item.state=="RETRY" && (item.error.isNullOrBlank() ||
                        item.error.startsWith("Chapter extraction continuing:"))->
                        State.QUEUED
                    item.state=="RETRY"->State.HELD
                    item.state=="PAUSED"->State.PAUSED
                    item.state=="WORKING"->State.ACTIVE
                    else->State.QUEUED
                }
                val type=if(zip)"Novel ZIP" else "EPUB"
                val name=receipt?.publication?.name?:item.title+if(zip)".zip" else ".epub"
                val cached=if(receipt!=null||item.pending!=null)0 else NovelEpubService.cachedCount(a,item.url,item.selection)
                val key="novel:"+(item.selection?:com.asterion.nexus.NexusOriginalStore.sourceKey(item.url))+
                    ":"+item.signature.orEmpty()
                val providerCooling=item.state=="RETRY" &&
                    item.error.orEmpty().contains("HTTP 429") &&
                    item.retryAfter>System.currentTimeMillis()
                rows+=Row(type,name,
                    type+" · "+when(state){
                        State.DONE->checkNotNull(receipt).detail
                        State.FAILED->item.error?:"Saved archive is missing"
                        State.HELD->if(item.state=="WAIT_LOGIN")
                            "Account sign-in required"
                            else if(item.state=="WAIT_ROUTE")NovelEpubQueue.ROUTE_GUIDANCE
                            else if(item.state=="WAIT_STORAGE")NovelPublication.DestinationIssue().message.orEmpty()
                            else if(providerCooling)
                                "Publisher rate limit · automatically resumes at "+
                                    java.text.DateFormat.getDateTimeInstance()
                                        .format(java.util.Date(item.retryAfter))+
                                    " · $cached chapters safely cached"
                            else "Automatic retry scheduled · "+item.error.orEmpty().take(90)
                        State.ACTIVE->"$cached chapters cached · Extracting"
                        State.PAUSED->"$cached chapters cached · Paused"
                        State.QUEUED->if(item.state=="PUBLISHING")
                            "EPUB verified · waiting for TeraBox readback"
                            else if(item.state=="RETRY")
                            "$cached chapters cached · next chapter retrieval scheduled"
                            else "$cached chapters cached · Waiting for original"
                        else->"$cached chapters cached · Continuing"
                    },state,null,item.updated,{
                    when(state){
                        State.DONE->NovelPublication.open(a,item)
                        State.HELD->if(item.state=="WAIT_LOGIN"){
                            a.startActivity(Intent(a,
                                com.azrael.galleryflow.SiteLoginActivity::class.java)
                                .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,item.url))
                        }else if(providerCooling){
                            android.widget.Toast.makeText(a,
                                "The novel site requested a cooldown. Saved chapters "+
                                    "will resume automatically afterward.",
                                android.widget.Toast.LENGTH_LONG).show()
                        }else{
                            NovelEpubQueue(a).use{it.retryNow(item.url)}
                            NovelEpubService.schedule(a)
                        }
                        State.FAILED->{
                            NovelEpubQueue(a).use{it.retryNow(item.url)}
                            NovelEpubService.schedule(a)
                        }
                        State.ACTIVE,State.QUEUED->NovelEpubQueue(a).use{
                            it.pause(item.url)
                        }
                        State.PAUSED->{
                            NovelEpubQueue(a).use{it.resumePaused(item.url)}
                            NovelEpubService.schedule(a)
                        }
                        else->{}
                    }
                },receipt?.local?.uri?.toString(),mime=mime,exactReceipt=receipt!=null,downloadReceipt=receipt?.publication?.ledgerId,
                    actionText=when{
                        receipt!=null->if(receipt.openable)"Open" else "Check access"
                        state==State.ACTIVE->"PAUSE"
                        state==State.QUEUED->"HOLD"
                        state==State.PAUSED->"RESUME"
                        providerCooling->"COOLDOWN"
                        state==State.HELD && item.state=="WAIT_LOGIN"->"CONNECT ACCOUNT"
                        state==State.HELD->"RETRY"
                        state==State.FAILED->"RETRY"
                        else->null
                    },
                    onRemove={
                        if(state==State.DONE)hideRow(a,Row(type,name,"",state,
                            null,0L,{},key=key))
                        else NovelEpubQueue(a).use{it.cancel(item.url)}
                    },key=key,transferStage=if(item.pending!=null)"epub_publication_pending" else null,
                    routeSite=if(item.state=="WAIT_ROUTE")com.asterion.videoflow.NetworkRoute.siteKey(item.url) else null)
            }
        }}
        source("X"){XPhotoQueue(a).use{db->
            db.reconcilePublications()
            val tracked=listOf(listOf("running"),listOf("queued","retry_wait","publication_pending"),
                listOf("error"),listOf("paused"),listOf("done"))
                .flatMap{states->db.listForDownloads(states,if(states==listOf("running"))100 else 60)}
                .distinctBy{it.id}
            for(item in tracked){
                val receipt=if(item.state=="done")db.savedEvidence(item)else null
                val state=when{
                    receipt!=null->State.DONE
                    item.state=="error"->State.FAILED
                    item.state=="paused"->State.PAUSED
                    item.state=="running"->State.ACTIVE
                    else->State.QUEUED
                }
                val name=receipt?.publication?.name?:item.photo.substringBefore('?').substringAfterLast('/').ifBlank{"X image"}
                rows+=Row("X",name,"X image · "+when(state){
                    State.DONE->checkNotNull(receipt).detail
                    State.FAILED->item.error?:"Original transfer failed"
                    State.PAUSED->"Photo paused by user"
                    State.ACTIVE->"Transferring X image"
                    else->if(item.state=="publication_pending")"Awaiting verified TeraBox publication" else item.error?:"Waiting for photo worker"
                },state,null,item.updated,{
                    when(state){
                        State.DONE->{
                            val app=a.applicationContext
                            NexusSavedOriginalAccess.show(a,name,"image/*"){
                                XPhotoQueue(app).use{it.savedEvidence(item,recheck=true)}
                            }
                        }
                        State.FAILED->XPhotoEngine.resume(a,item.id)
                        State.ACTIVE,State.QUEUED->if(item.state!="publication_pending")XPhotoEngine.pause(a,item.id)
                        State.PAUSED->XPhotoEngine.resume(a,item.id)
                        else->{}
                    }
                },receipt?.local?.uri?.toString(),image=item.photo.takeIf{receipt==null},mime="image/*",
                    exactReceipt=receipt!=null,downloadReceipt=receipt?.publication?.ledgerId,
                    actionText=when(state){
                        State.ACTIVE->"PAUSE"
                        State.QUEUED->if(item.state=="publication_pending")null else "HOLD"
                        State.PAUSED->"RESUME"
                        State.FAILED->"RETRY"
                        State.DONE->if(receipt?.openable==true)"Open" else "Check access"
                        else->null
                    },
                    onRemove={
                        if(state==State.DONE)hideRow(a,Row(
                            "X",name,"",state,null,0L,{},key="x:"+item.id))
                        else{
                            if(state==State.ACTIVE)XPhotoEngine.pause(a,item.id)
                            XPhotoQueue(a).use{it.dismiss(item.id)}
                        }
                    },key="x:"+item.id)
            }
        }}
        // Display only real active Gallery transfers and terminal failures.
        // Pending/retrying records are unscheduled inventory (often thousands
        // after site backfill), not user-visible active download jobs. Keep
        // every record in GalleryDb and its retry subsystem.
        source("Gallery",optional=true){
            val kept=com.azrael.galleryflow.GalleryRequestLedger.pending(a.applicationContext)
            for(shown in kept.filter{it.accountHoldAt>0L&&it.destination!=null}){
                val key=shown.boundPermit()?:continue
                rows+=Row("Gallery",shown.albumTitle?.take(160)?.takeUnless{it.isBlank()}?:"Selected original",
                    "Reconnect the original TeraBox account, then retry. The saved destination stays the same.",
                    State.HELD,null,shown.accountHoldAt,{
                        com.asterion.nexus.showGalleryAccountAccess(a,shown)
                    },actionText="Check account",key="gallery-account:"+key)
            }
            com.azrael.galleryflow.GalleryDb(a.applicationContext).use { store ->
                val streams=com.azrael.galleryflow.GalleryTransferActivity.snapshot()
                val running=com.azrael.galleryflow.SyncControl.snapshot()
                for((selection,limit) in listOf("m.state='downloading'" to "100",
                    "m.state IN ('permanent_error','inaccessible')" to "80")){
                    store.readableDatabase.rawQuery("""SELECT m.source,m.media_id,m.filename,m.url,m.state,
                        m.updated_at,m.media_index,m.mime_type,g.title,g.last_error,e.display_name
                        FROM media m LEFT JOIN galleries g ON g.source=m.source AND g.gallery_id=m.gallery_id
                        LEFT JOIN entities e ON e.source=m.source AND e.entity_id=m.entity_id
                        WHERE $selection AND (m.content_uri IS NULL OR COALESCE(m.bytes,0)<=0)
                        ORDER BY m.updated_at DESC LIMIT $limit""",null).use{cursor->
                        while(cursor.moveToNext()){
                            val publisher=cursor.getString(0).orEmpty()
                            val mediaId=cursor.getString(1).orEmpty()
                            val raw=cursor.getString(4).orEmpty()
                            val title=cursor.getString(8).orEmpty().ifBlank{"Selected original"}
                            val host=cursor.getString(10).orEmpty().ifBlank{publisher}
                            val file=cursor.getString(2).orEmpty().ifBlank{
                                title+" · File "+(cursor.getInt(6)+1)
                            }
                            val mime=cursor.getString(7).orEmpty().ifBlank{"*/*"}
                            val transfer=streams[com.azrael.galleryflow.GalleryTransferActivity.key(publisher,mediaId)]
                            val state=when{
                                raw!="downloading"->State.FAILED
                                transfer!=null->State.ACTIVE
                                running.running&&running.paused->State.PAUSED
                                running.running&&!running.stopping->State.ACTIVE
                                else->State.HELD
                            }
                            val detail=when{
                                transfer!=null->"Receiving original bytes"
                                state==State.ACTIVE->"Preparing or verifying original"
                                state==State.PAUSED->"Transfer paused"
                                state==State.HELD->"Worker interrupted; retry retained"
                                else->cursor.getString(9).orEmpty().ifBlank{"Original unavailable; saved files kept"}
                            }
                            rows+=Row("Gallery",file,host+" · "+detail,state,null,cursor.getLong(5),{
                                (a as? AsterionHomeActivity)?.openDownloadsModule("Gallery")
                            },mime=mime,hasPrimaryAction=false,
                                onRemove=if(state==State.FAILED||state==State.HELD)({
                                    com.azrael.galleryflow.GalleryDb(a.applicationContext).use{db->
                                        db.cancelUnfinishedMedia(publisher,mediaId)
                                    }
                                })else null,
                                receivedBytes=transfer?.received?:0L,totalBytes=transfer?.expected?:-1L,
                                key="gallery:"+publisher+":"+mediaId,receivingOriginal=transfer!=null)
                        }
                    }
                }
                // Show the exact device or verified cloud receipt instead
                // of probing an unscoped digest through a proxy on scroll.
                for(saved in GallerySavedOriginal.recent(store)){
                    recordedGalleryUris+=saved.uri
                    val receipt=GallerySavedOriginal.inspect(a.applicationContext,saved)
                    rows+=Row("Gallery",saved.name,"Gallery · "+saved.publisher+" · "+receipt.detail,
                        if(receipt.openable)State.DONE else State.HELD,null,saved.at,{
                            val app=a.applicationContext
                            NexusSavedOriginalAccess.show(a,saved.name,saved.mime){GallerySavedOriginal.current(app,saved)}
                        },receipt.local?.uri?.toString(),mime=saved.mime,
                        actionText=if(receipt.openable)"Open" else "Check access",
                        receivedBytes=if(receipt.openable)saved.bytes else 0L,
                        key="gallery:"+saved.publisher+":"+saved.mediaId,exactReceipt=true,
                        downloadReceipt=receipt.publication?.ledgerId.takeIf{receipt.openable})
                }
            }
        }
        // Pixiv and Kyora store successful originals in MediaStore rather
        // than the smaller transfer-job queues. Include recent native media
        // without loading the entire archive into memory.
        val projection=arrayOf(android.provider.BaseColumns._ID,
            android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
            android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
            android.provider.MediaStore.MediaColumns.SIZE,
            android.provider.MediaStore.MediaColumns.DATE_ADDED)
        val folders=listOf("Kuroha","PixiFlow","NocturnePixiv",
            "GalleryFlow","NocturneGallery")
        val where=folders.joinToString(" OR "){
            android.provider.MediaStore.MediaColumns.RELATIVE_PATH+" LIKE ?"
        }
        source("Pixiv and Gallery device files",optional=true){
            a.contentResolver.query(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,"("+where+") AND "+
                    android.provider.MediaStore.MediaColumns.SIZE+">0",
                folders.map{"%/"+it+"/%"}.toTypedArray(),
                android.provider.MediaStore.MediaColumns.DATE_ADDED+" DESC"
            )?.use{c->
                var found=0
                while(c.moveToNext() && found<70){
                    val name=c.getString(1).orEmpty()
                    val path=c.getString(2).orEmpty()
                    if(!name.endsWith(".jpg",true) &&
                        !name.endsWith(".png",true) &&
                        !name.endsWith(".webp",true) &&
                        !name.endsWith(".gif",true) &&
                        !name.endsWith(".jpeg",true))continue
                    val uri=android.content.ContentUris.withAppendedId(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        c.getLong(0)).toString()
                    val source=if(path.contains("gallery",true))"Gallery" else "Pixiv"
                    if(uri in recordedGalleryUris||rows.any{it.saved==uri})continue
                    rows+=Row(source,name,source+" · Saved on device",
                        State.DONE,null,c.getLong(4)*1000L,{
                            open(a,uri,"image/*",name)
                        },uri,mime="image/*")
                    found++
                }
            }?:throw java.io.IOException("No device media cursor")
        }
        source("Android downloads"){
        val dm=a.getSystemService(DownloadManager::class.java)
        for(item in DirectDownloadTracker.allStates(a)){
            val cachedReceipt=OriginalReceiptState.get(a,item.job.id)
            if(cachedReceipt in setOf("STAGED","DISMISSED"))continue
            val chooseDestination=cachedReceipt=="SELECT_DESTINATION"
            val checkRelease=cachedReceipt=="CLEANUP_RETRY"
            val readRetry=cachedReceipt=="READ_RETRY"
            val storageRetry=cachedReceipt=="STORAGE_RETRY"
            val awaitingPublication=item.job.requiresPublication && !checkRelease &&
                item.status==DownloadManager.STATUS_SUCCESSFUL && cachedReceipt !in setOf("INVALID","STORAGE_RETRY","SELECT_DESTINATION","READ_RETRY")
            val original=if(item.status==DownloadManager.STATUS_SUCCESSFUL &&
                    !item.job.requiresPublication)
                runCatching{dm.getUriForDownloadedFile(item.job.id)?.toString()}.getOrNull()
                else null
            val present=readable(a,original)
            // DownloadManager can save a provider login page, redirect notice
            // or truncated archive and still report STATUS_SUCCESSFUL. Check
            // persisted bytes before showing a saved original in the queue.
            // Successful files are checked once at receipt time, not
            // re-read in full on EVERY 3-second screen refresh. An invalid
            // receipt stays invalid until a new real transfer is completed.
            val receipt=if(item.status==DownloadManager.STATUS_SUCCESSFUL &&
                present && cachedReceipt !in setOf("VERIFIED","INVALID"))
                OriginalFileReceipt.verify(a,dm,item.job.id,
                    item.job.filename,item.total)
                else null
            if(receipt!=null)OriginalReceiptState.set(a,item.job.id,
                if(receipt.valid)"VERIFIED" else if(receipt.retryRead)"READ_RETRY" else "INVALID")
            val validReceipt=present && when{
                cachedReceipt=="VERIFIED"->true
                cachedReceipt=="INVALID"->false
                else->receipt?.valid==true
            }
            val state=when {
                chooseDestination||checkRelease||storageRetry||readRetry -> State.HELD
                item.status==DownloadManager.STATUS_FAILED -> State.FAILED
                awaitingPublication -> State.QUEUED
                item.status==DownloadManager.STATUS_SUCCESSFUL &&
                    validReceipt -> State.DONE
                item.status==DownloadManager.STATUS_SUCCESSFUL&&present&&cachedReceipt!="INVALID"&&receipt==null -> State.HELD
                item.status==DownloadManager.STATUS_SUCCESSFUL -> State.FAILED
                item.status==DownloadManager.STATUS_RUNNING->State.ACTIVE
                item.status==DownloadManager.STATUS_PAUSED->State.HELD
                else->State.QUEUED
            }
            val percent=if(state==State.ACTIVE && item.total>0)
                (item.bytes*100L/item.total).toInt().coerceIn(0,100) else null
            val retryBlock=if(!chooseDestination&&!checkRelease&&cachedReceipt!="NEEDS_GALLERY"&&
                state in setOf(State.FAILED,State.HELD))OriginalReceiptState.retryBlock(a,item.job.id) else null
            val remedy=when(retryBlock){
                com.asterion.nexus.NexusDownloadRequirement.ACCOUNT->
                    "Reconnect the original TeraBox account, then retry. The destination stays the same."
                com.asterion.nexus.NexusDownloadRequirement.ANDROID->
                    "No new Android request was confirmed. Refresh Downloads and retry the retained original."
                else->retryBlock?.guidance
            }?.let{if(storageRetry)"Original received and verified · "+it else it}
            val routeSite=if(retryBlock?.needsNetwork==true)
                runCatching{DirectDownloadRetry.retryRouteSite(a,item.job.id)}.getOrNull() else null
            rows+=Row(item.job.folder,item.job.filename,
                item.job.sourceHost+" · "+(remedy?:when(state){
                    State.DONE->"Saved on device"
                    State.FAILED->when {
                        OriginalReceiptState.get(a,item.job.id)=="STALLED" ->
                            "No bytes received for 150s · Stopped stalled OS request · Retry"
                        OriginalReceiptState.get(a,item.job.id)=="MISSING" ->
                            "Android request disappeared · Original unverified · Manual retry"
                        cachedReceipt=="INVALID" || receipt?.valid==false ->
                            "Rejected invalid original · "+
                                (receipt?.reason?.take(100)?:"Original integrity failed")
                        item.reason in 400..599->
                            "Provider HTTP "+item.reason+" · Connect account or retry"
                        item.reason>0 ->
                            "Android transfer failed · reason "+item.reason
                        else->"No accessible original file · retry or inspect source"
                    }
                    State.ACTIVE->"Android DownloadManager · "+item.bytes+
                        " bytes received"+if(item.total>0) " / "+item.total else ""
                    State.HELD->if(chooseDestination)"Earlier request · choose a TeraBox destination for this original"
                        else if(checkRelease)"Temporary copy retained · recheck Library and the publication receipt before cleanup"
                        else if(readRetry)"Android file temporarily unavailable · Retry verification"
                        else if(storageRetry)"Original received and verified · saving failed · Retry saving"
                        else "Waiting for Android network / retry · "+item.bytes+" bytes received"
                    else->if(awaitingPublication)
                        "Android transfer finished · verification pending"
                        else "Queued with Android DownloadManager"
                }),state,percent,item.job.created,{
                    when(state){
                        State.DONE->original?.let{open(a,it,"*/*",item.job.filename)}
                        State.FAILED,State.HELD->{
                            if(chooseDestination)DirectDownloadRetry.chooseDestination(a,item.job.id)
                            else kotlin.concurrent.thread(name="nexus-review-android-retry"){
                                val requested=runCatching{
                                    DirectDownloadRetry.retryNow(a.applicationContext,item.job.id,localOnly=readRetry||storageRetry)
                                }.getOrDefault(false)
                                a.runOnUiThread{
                                    if(!a.isFinishing&&!a.isDestroyed){
                                        val message=when{
                                            !requested->"Retry unavailable. Check the account and connection."
                                            checkRelease->"Rechecking the saved copy"
                                            readRetry->"Reopening the retained Android original"
                                            storageRetry->"Retrying save of the retained original"
                                            else->"Checking this retry. Downloads will show whether Android accepted it."
                                        }
                                        Toast.makeText(a,message,Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        }
                        else->{}
                    }
                },if(state==State.DONE)original else null,
                    actionText=if(chooseDestination)"Choose TeraBox" else if(checkRelease||readRetry)"Recheck" else if(storageRetry)"Retry saving" else if(item.status!=DownloadManager.STATUS_PAUSED&&state in setOf(State.FAILED,State.HELD))
                        "RETRY" else null,
                    onRemove=if(awaitingPublication||storageRetry||readRetry||chooseDestination||checkRelease)null else when(state){
                        State.ACTIVE,State.QUEUED,State.HELD->({
                            // OS DownloadManager owns this job; use its
                            // existing tracked cancel path so only this
                            // selected request is stopped and any verified
                            // completed original remains untouched.
                            val cancelled=DirectDownloadRetry.cancel(a,item.job.id)
                            if(cancelled)DownloadStateSignals.changed(a)
                            else Toast.makeText(a,
                                "Download changed; refresh before cancelling",
                                Toast.LENGTH_LONG).show()
                        })
                        State.FAILED->({
                            // Acknowledgement is durable across app restarts
                            // and stops automatic retries. Existing partial
                            // bytes and any completed original are not erased.
                            if(!DirectDownloadRetry.clearFailed(a,item.job.id))
                                Toast.makeText(a,
                                    "Transfer changed; refresh before clearing",
                                    Toast.LENGTH_LONG).show()
                        })
                        else->null
                    },
                    receivedBytes=item.bytes,totalBytes=item.total,
                    key="android:"+item.job.id,receivingOriginal=state==State.ACTIVE&&item.bytes>0L,
                    routeSite=routeSite)
        }
        }
        // Integrate the existing isolated BitTorrent engine into the ONE
        // Downloads manager. The main process reads only its atomic receipts;
        // it never creates another libtorrent engine or fake file success.
        source("Torrents"){for(torrent in TorrentTransfers.snapshots(a,200)){
            if(torrent.stage=="CANCELLED")continue
            val state=when(torrent.stage){
                "TRANSFERRING","EXPORTING"->State.ACTIVE
                "EXPORTED"->State.DONE
                "FAILED"->State.FAILED
                "PAUSED"->State.PAUSED
                "QUARANTINED"->State.HELD
                else->State.QUEUED
            }
            val info=when(torrent.stage){
                "TRANSFERRING"->"Verified torrent pieces · "+
                    torrent.verifiedBytes+" / "+torrent.wantedBytes+
                    " bytes · "+torrent.peers+" peers"
                "EXPORTING"->"Copying piece-verified selected files to Downloads"
                "EXPORTED"->"Selected originals available in Downloads"
                "WAITING_PEERS"->"Waiting for peers · "+
                    torrent.peers+" connected; partial pieces preserved"
                "VERIFYING"->"Checking selected pieces in quarantine"
                "QUARANTINED"->"Pieces downloaded and hash-verified in private "+
                    "storage · NOT malware-scanned · review and export if trusted"
                else->torrent.text.substringAfter(" · ",torrent.text)
                    .take(250)
            }
            val onAction:()->Unit={
                if(torrent.stage=="QUARANTINED"){
                    TorrentVerifiedExport.request(a,torrent.id)
                }else if(torrent.stage=="EXPORTED"){
                    TorrentVerifiedExport.open(a,torrent.id)
                }else if(torrent.stage in setOf("QUEUED","WAITING_PEERS") &&
                    TorrentSafetyGate.incidentHold(a)){
                    // Only an actual previous reboot requires a separate
                    // owner-reviewed recovery dialog.
                    TorrentTransfers.showQueue(a)
                }else{
                val action=when(torrent.stage){
                    "TRANSFERRING"->TorrentTransferService.PAUSE
                    "PAUSED","FAILED","QUEUED","WAITING_PEERS"->
                        TorrentTransferService.RESUME
                    else->null
                }
                if(action!=null){
                    runCatching{
                        a.startForegroundService(
                            Intent(a,TorrentTransferService::class.java)
                                .setAction(action)
                                .putExtra("job",torrent.id))
                    }.onFailure{
                        Toast.makeText(a,"Torrent worker: "+
                            (it.message?:"Unable to start").take(120),
                            Toast.LENGTH_LONG).show()
                    }
                }
                }
            }
            rows+=Row("Torrents","Torrent "+torrent.id.take(8),
                info,state,
                if(torrent.wantedBytes>0L)
                    ((torrent.verifiedBytes.toDouble()/
                        torrent.wantedBytes)*100).toInt().coerceIn(0,100)
                else null,
                torrent.updated,onAction,
                mime="application/x-bittorrent",
                actionText=when(torrent.stage){
                    "TRANSFERRING"->"PAUSE"
                    "PAUSED","FAILED"->"RESUME"
                    "QUEUED","WAITING_PEERS"->"RESUME"
                    "QUARANTINED"->"REVIEW & EXPORT FILES"
                    "EXPORTED"->"OPEN"
                    else->null
                },
                receivedBytes=torrent.verifiedBytes,
                totalBytes=torrent.wantedBytes,
                hasPrimaryAction=torrent.stage in setOf(
                    "TRANSFERRING","PAUSED","FAILED","QUEUED","WAITING_PEERS",
                    "QUARANTINED","EXPORTED"),
                key="torrent:"+torrent.id,
                onRemove=if(torrent.stage in setOf(
                    "QUEUED","WAITING_PEERS","TRANSFERRING",
                    "PAUSED","FAILED","VERIFYING")) ({
                    // Persist the existing cross-process tombstone BEFORE
                    // dispatching Android's foreground-service signal. The
                    // service may reject a start after OOM/FGS restrictions;
                    // active native workers also inspect this marker directly.
                    // Never erase original files or quarantined pieces.
                    if(!TorrentTransfers.markCancelled(a,torrent.id)){
                        Toast.makeText(a,"Could not save torrent cancellation",
                            Toast.LENGTH_LONG).show()
                    }else{
                        runCatching{
                            a.startForegroundService(
                                Intent(a,TorrentTransferService::class.java)
                                    .setAction(TorrentTransferService.CANCEL)
                                    .putExtra("job",torrent.id))
                        }.onFailure{
                            android.util.Log.w("AsterionTorrent",
                                "Cancellation marker saved; service signal unavailable",it)
                        }
                        DownloadStateSignals.changed(a)
                    }
                }) else null,
                transferStage=torrent.stage,
                transferUpdated=torrent.updated,
                receivingOriginal=torrent.stage=="TRANSFERRING"&&torrent.peers>0)
        }}
        // Server-side cloud originals are native download jobs, not a
        // second local-download list. Expose only safe filenames, counts
        // and real cloud proof states. Never expose an encrypted URL.
        source("TeraBox downloads"){TeraBoxRemoteQueue(a).use{cloudQueue->
            val nexus=a.packageName.startsWith("com.asterion.nexus")
            val accounts=NduSettings.uploadAccounts(a).associateBy{it.scope}
            val labels=com.openlocal.office.core.FgTeraboxClient.accounts(a).associate{it.scope to it.label}
            val tracked=listOf(listOf("QUEUED","SUBMITTED"),listOf("PAUSED"),listOf("ERROR"),listOf("VERIFIED"),listOf("HELD"))
                .flatMap{states->cloudQueue.listForDownloads(states,60)}
                .distinctBy{it.accountScope to it.id}
            for(record in tracked){
                val source=when(record.category){
                    "videos"->"Video";"kyora"->"Gallery"
                    "x"->"X";"kuroha"->"Pixiv"
                    "comics"->"Comic ZIP";"books"->"EPUB"
                    "assets","koikatsu"->"Assets"
                    "games"->"Games";"torrents"->"Torrents"
                    "audio"->"Audio";"creators"->"Creators"
                    "images"->"Images";else->"Other files"
                }
                val account=accounts[record.accountScope]
                val loginHeld=record.state=="HELD"&&record.loginRecovery!=0
                val mappingNeeded=nexus&&record.state=="HELD"&&record.storedState!="VERIFIED"&&
                    record.destination.isBlank()&&record.error!=null&&!loginHeld
                val browser=account?.browserScope
                val saved=if(nexus&&browser!=null)record.exactRevision(browser)?.let{revision->
                    com.openlocal.office.core.FgTeraboxDocumentsProvider.uriForAccountSelection(browser,revision).toString()
                }else null
                val mime=com.openlocal.office.core.FgTeraboxClient.mime(record.filename)
                val shown=if(nexus&&record.state=="VERIFIED"&&saved==null)"HELD" else record.state
                val state=when(shown){
                    "VERIFIED"->State.DONE
                    "ERROR"->State.FAILED
                    "PAUSED"->State.PAUSED
                    "HELD"->State.HELD
                    else->State.QUEUED
                }
                val info=when(shown){
                    "VERIFIED"->"TeraBox remote file confirmed"
                    "SUBMITTED"->"TeraBox remote import accepted; verification pending"
                    "ERROR"->record.error?:"Cloud import failed"
                    "PAUSED"->"Cloud request paused"
                    "HELD"->when{
                        loginHeld&&record.loginRecovery==1->"Reconnect the original account. This import stays on hold until you choose to retry."
                        loginHeld&&record.storedState=="SUBMITTED"->"Account verified. Check this existing import without submitting it again."
                        loginHeld->"Account verified. Retry this exact request when ready."
                        mappingNeeded->record.error.orEmpty()
                        record.storedState=="VERIFIED"&&record.receiptBrowser==null->
                            "Import history kept. The exact original revision was not recorded."
                        record.storedState=="VERIFIED"->"The exact original can’t be reopened for this account. Import history kept."
                        else->"Recorded completion lacks matching destination evidence"
                    }
                    else->record.error?:"Queued for direct TeraBox import"
                }
                val actionText=when{
                    saved!=null->"OPEN"
                    mappingNeeded&&account!=null->"MAP DESTINATION"
                    loginHeld&&record.loginRecovery==2&&account!=null->if(record.storedState=="SUBMITTED")"CHECK AGAIN" else "RETRY"
                    loginHeld&&record.loginRecovery==1&&account!=null->"Reconnect TeraBox"
                    loginHeld->null
                    record.taskId!=null->null
                    record.state=="ERROR"->"RETRY"
                    record.state=="PAUSED"->"RESUME"
                    record.state=="QUEUED"->"PAUSE"
                    else->null
                }
                val detail="Remote "+source+" · "+info+
                    (if(nexus&&account!=null)" · "+(labels[account.browserScope]?:"Download account") else "")+
                    (if(nexus)" · "+(record.receiptPath?:record.destination.ifBlank{"Destination not mapped"}) else "")
                rows+=Row(if(nexus)"TeraBox downloads" else "TeraBox",record.filename,
                    detail,state,if(state==State.DONE)100 else null,
                    record.updatedAt,{
                        when(actionText){
                            "OPEN"->if(saved!=null)open(a,saved,mime,record.filename)
                            "MAP DESTINATION"->if(account!=null)com.asterion.nexus.NexusPublicationFolders.showMappings(a,account.browserScope)
                            "Reconnect TeraBox"->if(account!=null)com.asterion.nexus.showRemoteImportReconnect(a,record,account.browserScope)
                            "RETRY","RESUME","CHECK AGAIN"->{
                                if(TeraBoxRemoteQueue(a).use{
                                    if(loginHeld)it.retryAfterReconnect(record) else it.resumeScoped(record.id,record.accountScope)
                                })NduCloudScheduler.requestImmediate(a)
                            }
                            "PAUSE"->TeraBoxRemoteQueue(a).use{it.pauseQueuedScoped(record.id,record.accountScope)}
                        }
                        DownloadStateSignals.changed(a)
                    },saved=saved,mime=mime,actionText=actionText,
                    hasPrimaryAction=actionText!=null,
                    receivedBytes=if(state==State.DONE)record.receiptSize else 0L,
                    onRemove=if(record.taskId==null&&(record.state in setOf("QUEUED","PAUSED","ERROR")||loginHeld&&record.storedState=="QUEUED"))({
                        TeraBoxRemoteQueue(a).use{it.cancelUnsubmittedScoped(record.id,record.accountScope)}
                        DownloadStateSignals.changed(a)
                    }) else null,
                    key=if(nexus)"remote-acquisition:"+record.accountScope+":"+record.id else "terabox:"+record.id)
            }
        }}
        val hidden=hiddenPrefs(a).getStringSet("keys",emptySet()).orEmpty()
        return rows.filterNot{it.state in setOf(State.DONE,State.PAUSED,
            State.FAILED,State.HELD) &&
            rowId(it) in hidden}.sortedWith(compareBy<Row>{
            when(it.state){
                State.ACTIVE->0;State.FAILED->1;State.HELD->2
                State.QUEUED->3;State.PAUSED->4;State.DONE->5
            }
        }.thenByDescending{it.updated})
    }
    /**
     * Full database counters are deliberately distinct from the bounded
     * "recent jobs" detail slice. A device with 750 failures cannot display
     * 70 as though 70 were the total. Keep the SQLite reads off the UI
     * thread. Older heterogeneous providers without a reliable total remain
     * visibly labelled "recent", not silently overcounted.
     */
    private data class Totals(val saved:Int=0,val failed:Int=0,
                              val queued:Int=0,val active:Int=0,
                              val paused:Int=0,val held:Int=0) {
        operator fun plus(other:Totals)=Totals(
            saved+other.saved,failed+other.failed,
            queued+other.queued,active+other.active,paused+other.paused,held+other.held)
    }
    private fun exactModuleTotals(a:Activity,unavailable:MutableSet<String>?=null,
                                  recheckStorage:Boolean=true):Map<String,Totals>{
        val counts=LinkedHashMap<String,Totals>()
        // Never let one unavailable source masquerade as an empty ledger.
        // Legacy consumers still require the whole read or an exception.
        fun source(name:String,read:()->Unit){
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            try{read()}
            catch(cancel:java.util.concurrent.CancellationException){throw cancel}
            catch(interrupted:InterruptedException){throw interrupted}
            catch(error:Exception){
                if(unavailable==null)throw error
                unavailable.add(name)
                if(name=="Novels"){counts.remove("Novel ZIP");counts.remove("EPUB")}
                else counts.remove(name)
            }
        }
        source("Direct original"){
            val direct=com.asterion.videoflow.NexusDirectAcquisitionWorker.totals(a)
            counts["Direct original"]=Totals(direct["DONE"]?:0,direct["FAILED"]?:0,
                direct["QUEUED"]?:0,direct["ACTIVE"]?:0,direct["PAUSED"]?:0,direct["HELD"]?:0)
        }
        fun aggregate(count:Map<String,Int>, saved:Set<String>,
                      failed:Set<String>,queued:Set<String>,
                      active:Set<String>,paused:Set<String>,held:Set<String> = emptySet()):Totals=
            Totals(saved.sumOf{count[it]?:0},failed.sumOf{count[it]?:0},
                queued.sumOf{count[it]?:0},active.sumOf{count[it]?:0},
                paused.sumOf{count[it]?:0},held.sumOf{count[it]?:0})
        fun query(db:android.database.sqlite.SQLiteDatabase,table:String,
                  column:String):Map<String,Int>{
            val items=LinkedHashMap<String,Int>()
            db.rawQuery("SELECT "+column+",COUNT(*) FROM "+table+
                " GROUP BY "+column,null).use{c->
                while(c.moveToNext())items[c.getString(0).orEmpty()]=c.getInt(1)
            }
            return items
        }
        source("Video"){
            VideoDb(a).use{db->
                val found=query(db.readableDatabase,"videos","state")
                val listed=aggregate(found,
                    setOf("done"),setOf("error"),
                    setOf("queued","publication_pending","cloud_pending"),setOf("running"),setOf("paused"),
                    setOf("full_only_hold","retry_wait"))
                // Full persisted count, not the 50 newest video rows. A former
                // DONE without readable positive bytes is a missing original,
                // never both Saved and Failed or a silently successful job.
                // Opening every recorded video descriptor is an explicit storage
                // check, never an incidental consequence of a progress update.
                val corrected=DownloadOverviewPolicy.reconciledVideoCounts(
                    listed.saved,listed.failed,if(recheckStorage)db.missingSavedCount() else 0)
                counts["Video"]=listed.copy(
                    saved=corrected.saved,failed=corrected.failed)
            }
        }
        source("X"){
            XPhotoQueue(a).use{db->
                counts["X"]=aggregate(db.counts(),setOf("done"),
                    setOf("error"),setOf("queued","retry_wait","publication_pending"),
                    setOf("running"),setOf("paused"))
            }
        }
        source("Comic ZIP"){
            ChapterQueue(a).use{db->
                val found=query(db.readableDatabase,"tasks","state")
                counts["Comic ZIP"]=aggregate(found,setOf("done"),
                    setOf("error"),setOf("queued","retry","publication_pending"),
                    setOf("working"),setOf("paused"))
            }
        }
        source("Novels"){
            NovelEpubQueue(a).use{db->
                val byType=LinkedHashMap<String,MutableMap<String,Int>>()
                db.readableDatabase.rawQuery(
                    "SELECT url,state,last_error FROM novels",null).use{c->
                    while(c.moveToNext()){
                        if(Thread.currentThread().isInterrupted)throw InterruptedException()
                        val kind=if(NovelEpubParser.readableZipSeries(
                            c.getString(0)))"Novel ZIP" else "EPUB"
                        val rawState=c.getString(1).orEmpty()
                        val error=c.getString(2)
                        val state=if(rawState=="RETRY"&&!error.isNullOrBlank()&&
                            !error.startsWith("Chapter extraction continuing:"))"HELD" else rawState
                        val values=byType.getOrPut(kind){LinkedHashMap()}
                        values[state]=(values[state]?:0)+1
                    }
                }
                counts["EPUB"]=Totals()
                counts["Novel ZIP"]=Totals()
                for((kind,values) in byType){
                    counts[kind]=aggregate(values,setOf("DONE"),
                        setOf("ERROR"),setOf("PENDING","RETRY","PUBLISHING"),
                        setOf("WORKING"),setOf("PAUSED"),setOf("HELD","WAIT_LOGIN","WAIT_STORAGE"))
                }
            }
        }
        // Authoritative Pixiv page receipts and Kyora media ledger.
        // The 70 newest MediaStore images in collect() are PREVIEW ROWS,
        // not a total. Never promote that bounded slice to a "Saved" count.
        source("Pixiv"){
            AppDb(a).use{db->
                val sql=db.readableDatabase
                fun count(q:String):Int=android.database.DatabaseUtils.longForQuery(
                    sql,q,null).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val sync=SyncControl.snapshot()
                counts["Pixiv"]=Totals(
                    saved=count("SELECT COUNT(*) FROM pages WHERE saved=1"),
                    failed=count("SELECT COUNT(*) FROM works "+
                        "WHERE state IN ('ERROR','FAILED')"),
                    // Unsaved Pixiv pages are inventory, NOT queued transfers.
                    // Only the existing SyncEngine owns acquisition; it has no
                    // independently persisted per-page queue to count as jobs.
                    // Reporting pages.saved=0 as "queued" fabricated thousands of
                    // stuck downloads when sync was idle or disabled.
                    queued=0,
                    active=if(sync.running && !sync.paused &&
                        sync.mode!=SyncMode.CLOUD)1 else 0,
                    paused=if(sync.running && sync.paused)1 else 0)
            }
        }
        source("Gallery"){
            com.azrael.galleryflow.GalleryDb(a).use{db->
                val sql=db.readableDatabase
                fun count(q:String):Int=android.database.DatabaseUtils.longForQuery(
                    sql,q,null).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val retained=com.azrael.galleryflow.GalleryRequestLedger.pending(a.applicationContext)
                counts["Gallery"]=Totals(
                    held=retained.count{it.accountHoldAt>0L},
                    saved=count("SELECT COUNT(*) FROM media WHERE "+
                        "state='complete' AND content_uri IS NOT NULL "+
                        "AND bytes>0"),
                    failed=count("SELECT COUNT(*) FROM media WHERE "+
                        "state IN ('permanent_error','inaccessible')"),
                    // A Gallery media row is catalogue inventory, NOT an actual
                    // OS transfer. Only durable selected/site requests count
                    // as queued Gallery work (no more phantom 350 pending).
                    queued=retained.count{it.accountHoldAt==0L},
                    active=if(com.azrael.galleryflow.SyncControl.snapshot().let{it.running&&!it.paused&&!it.stopping})
                        count("SELECT COUNT(*) FROM media WHERE state='downloading'") else 0)
            }
        }
        // Include ALL server-side cloud records, not only the 200 newest
        // rows shown in Manage. Count submitted work as pending receipt,
        // never as a verified save.
        source("TeraBox downloads"){
            TeraBoxRemoteQueue(a).use{remote->
                counts[if(unavailable!=null||a.packageName.startsWith("com.asterion.nexus"))"TeraBox downloads" else "TeraBox"]=aggregate(remote.downloadStateCounts(),
                    setOf("VERIFIED"),setOf("ERROR"),setOf("QUEUED","SUBMITTED"),
                    emptySet(),setOf("PAUSED"),setOf("HELD"))
            }
            // These engines have separate durable ledgers. Count their retained
            // records, not the UI's recent subset; an unverified OS success is
            // not a verified acquisition. Publication remains a separate phase.
        }
        source("Direct downloads (retained)"){
            val manager=a.getSystemService(DownloadManager::class.java)
            val retainedDirect=DirectDownloadTracker.allStates(a)
            val directStates=retainedDirect.mapNotNull{item->
                val receipt=OriginalReceiptState.get(a,item.job.id)
                when{
                    receipt in setOf("STAGED","DISMISSED")->null
                    receipt in setOf("SELECT_DESTINATION","CLEANUP_RETRY")||
                        DirectRetryPolicy.retainsReceivedOriginal(receipt)->"HELD"
                    item.status==DownloadManager.STATUS_FAILED->"FAILED"
                    item.status==DownloadManager.STATUS_RUNNING->"ACTIVE"
                    item.status==DownloadManager.STATUS_PAUSED->"HELD"
                    item.status==DownloadManager.STATUS_SUCCESSFUL&&receipt=="INVALID"->"FAILED"
                    item.status==DownloadManager.STATUS_SUCCESSFUL&&item.job.requiresPublication->"QUEUED"
                    item.status==DownloadManager.STATUS_SUCCESSFUL&&receipt=="VERIFIED"->{
                        if(!recheckStorage)"DONE" else{
                            val uri=runCatching{manager.getUriForDownloadedFile(item.job.id)?.toString()}.getOrNull()
                            if(readable(a,uri))"DONE" else "FAILED"
                        }
                    }
                    item.status==DownloadManager.STATUS_SUCCESSFUL->"HELD"
                    else->"QUEUED"
                }
            }.groupingBy{it}.eachCount()
            counts["Direct downloads (retained)"]=aggregate(directStates,setOf("DONE"),
                setOf("FAILED"),setOf("QUEUED"),setOf("ACTIVE"),setOf("PAUSED"),setOf("HELD"))
        }
        source("Torrents"){
            val torrentStates=TorrentTransfers.allSnapshots(a).mapNotNull{item->
                when(item.stage){
                    "CANCELLED"->null
                    "TRANSFERRING","EXPORTING"->"ACTIVE"
                    "EXPORTED"->"DONE"
                    "FAILED"->"FAILED"
                    "PAUSED"->"PAUSED"
                    "QUARANTINED"->"HELD"
                    else->"QUEUED"
                }
            }.groupingBy{it}.eachCount()
            counts["Torrents"]=aggregate(torrentStates,setOf("DONE"),
                setOf("FAILED"),setOf("QUEUED"),setOf("ACTIVE"),setOf("PAUSED"),setOf("HELD"))
        }
        return counts
    }

    /** Structural states determine when buttons/actions must be rebound.
     * Bytes, speed, percentages and Saved counters do NOT change structure.
     * Preserve the actual View instances on every normal progress event
     * instead of rebuilding a static screenshot every few seconds.
     */
    private fun renderStructure(rows:List<Row>,counts:Map<String,Totals>,
                                expanded:String?):String=buildString {
        append(expanded.orEmpty())
        for(row in rows){
            if(row.state==State.DONE)continue
            append('|').append(rowId(row)).append(':')
                .append(row.state.name).append(':')
                .append(row.actionText).append(':')
                .append(row.hasPrimaryAction).append(':')
                .append(row.onRemove!=null)
        }
        for((source,stat) in counts.toSortedMap()){
            append('|').append(source).append('=')
                .append(stat.active).append(',')
                .append(stat.queued).append(',')
                .append(stat.failed).append(',')
                .append(stat.paused).append(',').append(stat.held)
        }
    }

    private fun sameVisualTree(old:View,fresh:View):Boolean{
        if(old.javaClass!=fresh.javaClass)return false
        // A selected video's poster identity can change without changing
        // the number or shape of Downloads controls. Keeping the old view
        // would leave its image/callback bound to another selected item.
        if(old is ImageView && fresh is ImageView && old.tag!=fresh.tag)
            return false
        if(old is android.view.ViewGroup &&
            fresh is android.view.ViewGroup){
            if(old.childCount!=fresh.childCount)return false
            for(index in 0 until old.childCount)
                if(!sameVisualTree(old.getChildAt(index),
                        fresh.getChildAt(index)))return false
        }
        return true
    }

    private fun updateVisualValues(old:View,fresh:View){
        // A background poster loaded into the shared thumbnail cache must
        // become visible even when the Downloads card structure is unchanged.
        // Never replace an already-loaded original with a pending placeholder.
        if(old is ImageView && fresh is ImageView &&
            old.tag==fresh.tag &&
            fresh.contentDescription?.toString()=="Video thumbnail" &&
            old.contentDescription?.toString()!="Video thumbnail"){
            old.setImageDrawable(fresh.drawable)
            old.scaleType=fresh.scaleType
            old.contentDescription=fresh.contentDescription
        }
        if(old is TextView && fresh is TextView){
            if(old.text!=fresh.text)old.text=fresh.text
            if(old.currentTextColor!=fresh.currentTextColor)
                old.setTextColor(fresh.currentTextColor)
            old.contentDescription=fresh.contentDescription
            old.isEnabled=fresh.isEnabled
        }
        if(old is ProgressBar && fresh is ProgressBar){
            old.max=fresh.max
            old.isIndeterminate=fresh.isIndeterminate
            if(!fresh.isIndeterminate)old.progress=fresh.progress
        }
        if(old is android.view.ViewGroup &&
            fresh is android.view.ViewGroup){
            for(index in 0 until old.childCount)
                updateVisualValues(old.getChildAt(index),
                    fresh.getChildAt(index))
        }
    }

    /** Refresh the Downloads content in place. The Activity, its global
     * navigation, scroll view and the existing cards remain alive while the
     * database is read. A refresh must never restart transfers or remove the
     * entire screen; stale results from a previous page are discarded.
     */
    @Suppress("UNUSED_PARAMETER")
    /** Read-only Nexus projection of the SAME durable cross-module queues.
     * Calls to original queue controls are intentionally unchanged.
     */
    data class NexusQueueEntry(
        val key:String,val source:String,val title:String,val detail:String,
        val state:String,val progress:Int?,val transferred:Long,val expected:Long,
        val actionLabel:String?,val perform:(()->Unit)?,val remove:(()->Unit)?,
        val savedUri:String?,val mime:String,val receivingOriginal:Boolean=false,
        val routeSite:String?=null,val routeBlocked:Boolean=false,
        val destination:String?=null,val revision:Long=0L,
        val publicationId:Long?=null,val publicationBrowser:String?=null,val cleanupRetryAt:Long?=null,
        val reconnectPublication:Boolean=false,val recordedAt:Long=0L,val exactReceipt:Boolean=false,
        val publicationGeneration:Long=0L,val publicationApproval:Long=0L,val publicationEdition:Long?=null,
        val downloadReceipt:Long?=null,val acquisitionPublication:Boolean=false,
        val publicationLocations:Set<Long> = emptySet()
    ) {
        /** Row keys and byte progress alone do not authorize a click from a
         * previous render. Rebind actions to the latest identical subject. */
        fun sameSubject(other:NexusQueueEntry):Boolean =
            key==other.key && revision==other.revision && state==other.state && savedUri==other.savedUri &&
                publicationId==other.publicationId && publicationBrowser==other.publicationBrowser && cleanupRetryAt==other.cleanupRetryAt &&
                reconnectPublication==other.reconnectPublication && exactReceipt==other.exactReceipt &&
                publicationGeneration==other.publicationGeneration&&publicationApproval==other.publicationApproval&&
                publicationEdition==other.publicationEdition&&
                downloadReceipt==other.downloadReceipt&&acquisitionPublication==other.acquisitionPublication&&
                publicationLocations==other.publicationLocations&&
                source==other.source && title==other.title && mime==other.mime &&
                destination==other.destination && routeBlocked==other.routeBlocked &&
                routeSite==other.routeSite && actionLabel==other.actionLabel
        /** Cooldown expiry changes the shown action, not the saved account
         * or publication being renewed. Never use this for file or queue actions. */
        fun sameReconnectSubject(other:NexusQueueEntry):Boolean =
            reconnectPublication&&publicationId!=null&&publicationBrowser!=null&&
                sameSubject(other.copy(state=state,actionLabel=actionLabel))
        val canOpenPublication:Boolean get()=state=="DONE"&&publicationId!=null&&publicationBrowser!=null
        val isPublication:Boolean get()=NexusQueueRowLimiter.isPublication(key)
        // Direct TeraBox imports are downloads themselves. Other storage
        // records represent a stage of an already selected download.
        val isStorageStage:Boolean get()=isPublication
        fun downloadLocations(packageName:String):Set<Long>{
            if(isStorageStage)return publicationLocations
            if(!exactReceipt)return emptySet()
            val uri=savedUri?.let(Uri::parse)?:return emptySet()
            if(uri.scheme!="content"||uri.authority!=packageName+".library")return emptySet()
            val exact=uri.getQueryParameter("location")?.toLongOrNull()?.takeIf{it>0L}?:return emptySet()
            return setOf(exact)
        }
        val isDownloading:Boolean get()=!isStorageStage&&state=="ACTIVE"&&receivingOriginal
    }
    /** Shared projection for both the small Downloads board and the full
     * saving archive. Keep only opaque scope identities in display callbacks;
     * merely refreshing the list must not restore or decrypt an account. */
    internal fun publicationEntries(activity:Activity,publications:List<NduCloudQueue.NexusPublication>):List<NexusQueueEntry>{
        val labels=com.openlocal.office.core.FgTeraboxClient.accounts(activity).associate{it.scope to it.label}
        val browsers=publications.map{it.scope}.distinct().associateWith{NduSettings.browserForReceipt(activity,it)}
        val hashes=publications.filter{it.state=="VERIFIED"&&it.receiptValid}.mapNotNull{it.sha256}
        val registry=com.asterion.nexus.NexusRegistry(activity)
        val cleanup=registry.publicationCleanups(hashes).associateBy{it.sha256}
        val automatic=NduSettings.enabled(activity)
        val epoch=NduSettings.policyEpoch(activity)
        val powered=AppPower.enabled(activity)
        return publications.map{row->
            val complete=row.state=="VERIFIED"&&row.receiptValid
            val phone=row.obligationKey.startsWith("phone-upload:")&&row.folderId!=null&&row.destination!=null
            val manual=phone&&!automatic
            val permissionNeeded=phone&&row.oneOffEpoch!=epoch
            val browser=com.asterion.nexus.NexusPublicationSelection.boundBrowser(
                activity,row,browsers[row.scope],registry)?.takeIf{it in labels}
            val acquisitionLocations=try{
                com.asterion.nexus.NexusPublicationSelection.acquisitionLocations(activity,registry,row,browser)
            }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
            catch(interrupted:InterruptedException){throw interrupted}
            catch(_:Exception){emptySet()}
            val reconnect=NexusPublicationIssue.mayReconnectPublication(browser!=null,row.state,row.error)
            val pendingCleanup=row.sha256?.let{cleanup[it]}?.takeIf{it.account==browser&&it.fsId==row.fsId}
            val mappingNeeded=browser!=null&&row.destination==null&&row.error?.startsWith("Download destination:")==true&&row.state in setOf("PENDING","VERIFY_PENDING")
            val providerHold=row.providerHold>System.currentTimeMillis()
            val editionHeld=row.error==NduCloudQueue.EDITION_HOLD
            val nameHeld=phone&&row.error==NduCloudQueue.PHONE_NAME_HOLD
            val held=row.state in setOf("PAUSED","CANCELLED")||mappingNeeded||providerHold||permissionNeeded||phone&&!powered||editionHeld||nameHeld
            val state=if(complete)"DONE" else if(browser==null||held||row.error=="Waiting for source authorization")"HELD" else if(row.error!=null)"FAILED" else "QUEUED"
            val action=when{
                complete&&browser!=null&&pendingCleanup!=null&&(!phone||powered)->"Retry temporary cleanup"
                complete||row.state=="CANCELLED"->null
                nameHeld&&(browser==null||!powered||providerHold)->null
                nameHeld->if(permissionNeeded)"Approve retry" else "Retry this name"
                browser==null->if(row.state in setOf("PENDING","VERIFY_PENDING"))"Pause saving" else null
                phone&&!powered->if(row.state in setOf("PENDING","VERIFY_PENDING"))"Pause saving" else null
                row.state=="PAUSED"->"Resume saving"
                mappingNeeded->"Map destination"
                providerHold||row.error=="Waiting for source authorization"->"Pause saving"
                permissionNeeded->"Upload once"
                editionHeld->"Retry after approval"
                row.error!=null||row.state=="VERIFIED"->"Retry saving"
                else->"Pause saving"
            }
            val detail=when{
                row.state=="CANCELLED"->if(row.receiptValid)"Cancelled · a remote receipt was retained" else "Cancelled · no original was deleted"
                row.state=="PAUSED"->if(row.receiptValid)"Paused · receipt retained for checking" else "Saving paused"
                browser==null->"Original TeraBox account unavailable. Reconnect it to continue."
                complete&&pendingCleanup!=null->"Saved to TeraBox · temporary copy retained"
                complete->"Verified at last readback. Open checks the saved copy again."
                phone&&!powered->"Nexus is powered off. The request is retained."
                nameHeld->NexusPublicationIssue.explain(NduCloudQueue.PHONE_NAME_HOLD)+
                    if(permissionNeeded)" Retrying renews one-time permission for this file only." else ""
                editionHeld&&phone&&row.editionLocation==null->
                    "The original selection could not be verified. Reopen the original and choose a different TeraBox filename. Drafts stay local."
                editionHeld->"On hold. "+NexusPublicationIssue.explain(NduCloudQueue.EDITION_HOLD)
                permissionNeeded->"Upload permission expired. Approve only this request to continue."
                manual&&row.error==null&&row.state=="PENDING"->"One-time upload queued · automatic saving stays off"
                providerHold->"TeraBox asked Nexus to wait before trying again."
                mappingNeeded->"Choose an existing TeraBox folder for this category."
                row.error=="Waiting for source authorization"->if(row.obligationKey.startsWith("kuroha:"))
                    "Waiting for Pixiv source authorization · restore its source settings or retry this work from Pixiv"
                    else "This source is paused or no longer authorized."
                row.state=="VERIFIED"&&!row.receiptValid->"Saved copy requires verification"
                row.error!=null->NexusPublicationIssue.explain(row.error)
                row.state=="VERIFY_PENDING"->"Waiting to check the existing TeraBox copy"
                else->"Original retained · waiting to save to TeraBox"
            }
            fun requireAccount(){
                val id=checkNotNull(browser)
                check(com.asterion.nexus.NexusPublicationSelection.boundBrowser(
                    activity,row,NduSettings.browserForReceipt(activity,row.scope),registry)==id)
                val account=checkNotNull(NduSettings.uploadAccount(activity,id))
                check(account.scope==row.scope&&NduSettings.stillAuthorized(activity,account))
            }
            NexusQueueEntry("nexus-publication:"+row.scope+":"+row.uri+":"+row.obligationKey,
                "TeraBox · "+(browser?.let{labels[it]}?:"Account unavailable"),row.name,detail,
                state,if(complete)100 else null,if(complete)row.size else 0L,row.size,
                action,if(action=="Retry temporary cleanup"&&pendingCleanup!=null)({
                    requireAccount()
                    NduCloudQueue(activity).use{
                        check(if(phone)it.renewPhoneCleanup(row,epoch) else it.publication(row.ledgerId)==row)
                    }
                    check(com.asterion.nexus.NexusRegistry(activity).retryCleanup(pendingCleanup))
                    NduCloudScheduler.requestImmediate(activity);Unit
                }) else if(action==null)null else if(action=="Map destination"&&browser!=null)({
                    com.asterion.nexus.NexusPublicationFolders.showMappings(activity,browser)
                }) else ({
                    val command=when(action){
                        "Pause saving"->NduCloudQueue.PublicationAction.PAUSE
                        "Resume saving"->NduCloudQueue.PublicationAction.RESUME
                        else->NduCloudQueue.PublicationAction.RETRY
                    }
                    if(action!="Pause saving")requireAccount()
                    val approval=if(phone&&action!="Pause saving")epoch else 0L
                    NduCloudQueue(activity).use{queue->check(queue.command(row,command,approval)){"Saving changed. Refresh and try again."}}
                    if(action!="Pause saving")NduCloudScheduler.requestImmediate(activity);Unit
                }),if(complete||row.state !in setOf("PENDING","VERIFY_PENDING","PAUSED"))null else ({
                    NduCloudQueue(activity).use{check(it.command(row,NduCloudQueue.PublicationAction.CANCEL)){"Saving changed. Refresh and try again."}};Unit
                }),null,com.openlocal.office.core.FgTeraboxClient.mime(row.name),
                destination=if(browser==null)null else if(complete)row.path else row.destination,revision=row.revision,
                publicationId=row.ledgerId,publicationBrowser=browser,cleanupRetryAt=pendingCleanup?.retryAfter,
                publicationGeneration=row.authorityGeneration,publicationApproval=row.oneOffEpoch,
                publicationEdition=row.editionLocation,
                reconnectPublication=reconnect,recordedAt=row.verifiedAt,downloadReceipt=row.ledgerId,
                acquisitionPublication=acquisitionLocations.isNotEmpty(),publicationLocations=acquisitionLocations)
        }
    }
    @JvmStatic
    internal fun snapshotForNexus(activity:Activity):NexusDownloadBoardPolicy.Read<NexusQueueEntry> {
        val sources=NexusDownloadBoardPolicy.Sources()
        val saving=sources.read("Saving to TeraBox"){
            val (publications,unassigned)=NduCloudQueue(activity).use{queue->
                queue.nexusPublications() to
                    com.asterion.nexus.NexusRegistry(activity).publicationStaging(64).mapNotNull{item->
                        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(activity,item.sha256).toString()
                        if(queue.hasAnyPublication(uri))null else item
                    }
            }
            val staged=publicationEntries(activity,publications)
            val waiting=unassigned.map{item->
                NexusQueueEntry("nexus-staging:"+item.sha256,"TeraBox",item.displayName,
                    "Original verified · waiting for a TeraBox upload account",
                    "HELD",null,item.length,item.length,null,null,null,null,item.mime)
            }
            staged+waiting
        }.orEmpty()
        val openPlatform=sources.read("TeraBox Open Platform"){CloudUploadQueue(activity).use{queue->
            val session=TeraboxSettings.session(activity)
            queue.visibleRows().map{row->
                val complete=row.state=="VERIFIED"&&row.receiptValid
                val authorized=session!=null&&row.accountScope==session.scope&&row.destination==session.directory&&queue.authorized(row.accountScope,row.destination)
                val cancelled=row.state=="CANCELLED"
                val action=if(complete||cancelled||session==null)null else if(authorized)"Retry upload" else "Authorize target"
                NexusQueueEntry("open-platform:"+row.accountScope+":"+row.destination+":"+row.filename,
                    "TeraBox Open Platform",row.filename,
                    if(complete)"Original hash verified · "+row.remotePath else if(cancelled)"Upload cancelled; owner file preserved" else if(!authorized)
                        if(session==null)"Held · connect and enable the original Open Platform account and folder" else "Held · authorize the retained file for the connected account in "+session.directory
                    else row.error?:"Queued for "+row.destination,
                    if(complete)"DONE" else if(!authorized||cancelled)"HELD" else if(row.error!=null)"FAILED" else "QUEUED",
                    if(complete)100 else null,0L,0L,action,if(action==null)null else ({
                        CloudUploadQueue(activity).use{current->
                            if(authorized)current.retry(row)
                            else current.enqueueAuthorized(row.filename,requireNotNull(session).scope,session.directory)
                        }
                        activity.startForegroundService(android.content.Intent(activity,SyncForegroundService::class.java)
                            .setAction(SyncForegroundService.ACTION_START).putExtra(SyncForegroundService.EXTRA_MODE,SyncMode.CLOUD.name))
                        Unit
                    }),if(complete||cancelled)null else ({CloudUploadQueue(activity).use{it.cancel(row)};Unit}),null,
                    com.openlocal.office.core.FgTeraboxClient.mime(row.filename),
                    destination=if(authorized)row.destination else null)
            }
        }}.orEmpty()
        // Keep the explicitly opened UUID inside the existing per-state,
        // per-source sample. An old job must not disappear behind newer
        // completions; still read each queue exactly once.
        val pinned=(activity as? com.asterion.nexus.NexusPremiumHomeActivity)?.focusedDirectDownload
        val direct=sources.read("Direct original"){
            val records=com.asterion.videoflow.NexusDirectAcquisitionWorker.history(activity,pinned)
            val sets=DirectTransferIndex(activity).use{it.selections(records)}
            records.map{directEntry(activity,it,sets[it.root])}
        }.orEmpty()
        val pixivRun=sources.read("Pixiv sync"){
            val app=activity.applicationContext
            val owner=SessionStore.verifiedAccount(app)
            val notice=SyncControl.downloadNotice(owner)?.takeIf{SessionStore.verifiedAccount(app)==owner}
            listOfNotNull(notice?.let{
                // A running sync is not an individual original, a byte
                // count, or permission to restart a download from this view.
                NexusQueueEntry("pixiv-run","Pixiv","Pixiv sync",it.detail,
                    it.state,null,0L,-1L,null,null,null,null,"*/*")
            })
        }.orEmpty()
        val other=collect(activity,sources).map(::project)
        return sources.finish((direct+saving+openPlatform+pixivRun+other).distinctBy{it.key}.let(::boundedNexusRows))
    }

    /** The board and the deep archive resolve identical controls. Even
     * after rotation a command is bound to one UUID, never a row number. */
    internal fun directEntry(activity:Activity,job:DirectTransferIndex.Record,
                             selection:DirectTransferIndex.Selection?=null,
                             changed:()->Unit={}):NexusQueueEntry{
        val worker=com.asterion.videoflow.NexusDirectAcquisitionWorker
        val app=activity.applicationContext
        val phase=job.phase
        val detail=when(phase){
            "DONE"->job.detail?:"Original verified"
            "FAILED"->job.detail?:"Direct download failed"
            "HELD"->if(!job.finished)"Awaiting creator permission. Resume this source under Saved creators."
                else job.detail?:"Cancelled"
            "PAUSED"->"Paused. Resume checks saved bytes against the selected original."
            "ACTIVE"->if(job.receiving)"Receiving the selected original" else "Preparing or verifying the selected original"
            else->"Waiting to download the selected original"
        }
        val exact=phase=="DONE"&&(selection!=null||job.uri?.let{
            Uri.parse(it).let{uri->uri.isHierarchical&&uri.getQueryParameter("location")!=null}
        }==true)
        val label=when{
            exact->if(selection!=null)"Open originals · "+selection.count else "Open"
            phase=="PAUSED"->"Resume"
            job.retry->"Retry selected original"
            phase in setOf("ACTIVE","QUEUED")&&job.canPause->"Pause"
            else->null
        }
        fun submitAction(remove:Boolean){
            val host=activity as? com.asterion.nexus.NexusPremiumHomeActivity
            val shown=host?.claimDirectRetry()
            kotlin.concurrent.thread(name="nexus-direct-command"){
                val (target,note)=try{
                    when{
                        remove->{
                            worker.dismiss(app,job.id,phase)
                            null to if(phase=="DONE")"Hidden from Downloads. The original is unchanged."
                                else "Request removed. Saved originals were kept."
                        }
                        phase=="PAUSED"->worker.resume(app,job.id).toString() to "Resume requested."
                        job.retry->worker.retry(app,job.id).toString() to "Retry requested."
                        else->{
                            worker.pause(app,job.id)
                            null to "Pause requested. Check Downloads for the saved state."
                        }
                    }
                }catch(e:com.asterion.videoflow.NexusDirectAcquisitionWorker.Unconfirmed){
                    e.job.toString() to "Submission not confirmed. Refresh before retrying."
                }catch(_:Exception){null to "The download changed or could not be updated. Refresh and try again."}
                activity.runOnUiThread{
                    if(!activity.isFinishing&&!activity.isDestroyed){
                        if(target!=null&&shown!=null)host?.followDirectRetry(target,shown)
                        Toast.makeText(activity,note,Toast.LENGTH_LONG).show()
                        changed()
                    }
                }
            }
        }
        // The meter's subject includes the title. Changing original/page
        // resets the rate baseline even when sizes happen to match.
        val unit=if(phase=="ACTIVE")job.unit else job.seen?.unit
        val subject=unit?.let{job.name+" · "+it}?:job.name
        val last=job.seen?.takeIf{it.bytes>0L}?.let{
            com.asterion.nexus.NexusDownloadMeter.describe(it.bytes,it.total,null)
        }
        val destination=when{
            phase=="DONE"&&job.uri!=null->"Library"
            job.publication==true->"Library · TeraBox requested"
            job.publication==false->"Library · on device"
            else->null
        }
        return NexusQueueEntry("nexus-direct:"+job.id,"Direct original",subject,
            if(last==null)detail else "$detail · Last seen: $last",phase,job.percent,job.received,job.expected,
            label,if(label==null)null else ({
                if(!exact)submitAction(false)
                else if(selection!=null)com.asterion.nexus.showDirectMembers(activity,job)
                else com.asterion.nexus.NexusSavedOriginalAccess.show(activity,job.name,job.mime?:"video/*"){
                    com.asterion.nexus.NexusDirectOriginal.evidence(app,job)
                }
            }),{submitAction(true)},
            job.uri,job.mime?:"video/*",phase=="ACTIVE"&&job.receiving,
            routeBlocked=phase=="HELD"&&job.blocked,destination=destination,recordedAt=job.stamp,exactReceipt=exact)
    }

    private fun project(row:Row):NexusQueueEntry=
            NexusQueueEntry(
                rowId(row),row.source,row.filename,
                row.info,row.state.name,
                row.percent,row.receivedBytes,row.totalBytes,
                row.actionText?.takeUnless{it=="COOLDOWN"},
                if(row.hasPrimaryAction && row.actionText!=null &&
                    row.actionText!="COOLDOWN")row.action else null,
                row.onRemove,row.saved,row.mime,row.receivingOriginal,routeSite=row.routeSite,
                revision=if(row.key?.startsWith("remote-acquisition:")==true)row.updated else 0L,
                recordedAt=maxOf(row.updated,row.transferUpdated),exactReceipt=row.exactReceipt,
                downloadReceipt=row.downloadReceipt
            )

    /** Preserve each state's recent records independently. A large saved
     * history or cloud publication queue must not hide failed/active jobs. */
    internal fun boundedNexusRows(rows:List<NexusQueueEntry>):List<NexusQueueEntry> =
        NexusQueueRowLimiter.boundedByPhaseAndSource(rows, { it.key }, { it.state }, { it.source })

    data class NexusQueueTotals(val saved:Int,val failed:Int,val queued:Int,val active:Int,val paused:Int,val held:Int=0)

    data class NexusLedgerRead(
        val counts:Map<String,NexusQueueTotals>,val unavailable:Set<String>,val at:Long,
        val checkedStorage:Boolean
    ){
        // Public acquisition jobs only. A cloud publication is not another
        // original. These are retained states, not unique files or bytes.
        val acquisitions get()=counts.filterKeys{it!="TeraBox"}
        val downloaded get()=acquisitions.values.sumOf{it.saved.toLong()}
        val failed get()=acquisitions.values.sumOf{it.failed.toLong()}
        val queued get()=acquisitions.values.sumOf{it.queued.toLong()}
    }

    fun sourceLedgerForNexus(activity:Activity,checkStorage:Boolean=false):NexusLedgerRead{
        val unavailable=linkedSetOf<String>()
        val counts=exactModuleTotals(activity,unavailable,checkStorage).mapValues{(_,t)->
            NexusQueueTotals(t.saved,t.failed,t.queued,t.active,t.paused,t.held)
        }
        return NexusLedgerRead(counts,unavailable,System.currentTimeMillis(),checkStorage)
    }

    /** Full source-ledger counters are independent of recent row limits.
     * They are NOT summed across local receipts and remote publications. */
    fun totalsForNexus(activity:Activity):Map<String,NexusQueueTotals> =
        exactModuleTotals(activity).mapValues{(_,t)->NexusQueueTotals(t.saved,t.failed,t.queued,t.active,t.paused,t.held)}

    fun render(a:Activity,parent:LinearLayout,refresh:()->Unit){
        val surface=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        parent.addView(surface)
        val loading=ui.text(a,"Loading downloads…",13f,ui.secondary)
        surface.addView(loading,ui.lp(a,8))
        val inFlight=java.util.concurrent.atomic.AtomicBoolean(false)
        val missed=java.util.concurrent.atomic.AtomicBoolean(false)
        var previousStructure:String?=null
        lateinit var reload:()->Unit
        reload=reload@{
            if(a.isFinishing || a.isDestroyed || surface.parent!==parent)
                return@reload
            if(!inFlight.compareAndSet(false,true)){
                missed.set(true)
                return@reload
            }
            kotlin.concurrent.thread(name="asterion-downloads-read"){
                // A visual refresh is read-only: it must not reconcile or
                // restart queue agents merely because a user taps Refresh.
                val result=runCatching{
                    val rows=collect(a)
                    Triple(rows,exactModuleTotals(a),
                        NduCloudQueue(a).use{it.status()})
                }
                a.runOnUiThread{
                    inFlight.set(false)
                    if(a.isFinishing || a.isDestroyed || surface.parent!==parent)
                        return@runOnUiThread
                    if(missed.getAndSet(false))
                        surface.postDelayed({reload()},EVENT_COALESCE_MS)
                    result.onSuccess{snapshot->
                        val(rows,totals,cloud)=snapshot
                        recoverIdleQueues(a,rows)
                        val next=LinearLayout(a).apply{
                            orientation=LinearLayout.VERTICAL
                        }
                        show(a,next,reload,rows,totals,cloud)
                        val structure=renderStructure(rows,totals,
                            a.getSharedPreferences("asterion_downloads_ui",0)
                                .getString("module",null))
                        val previous=surface.getChildAt(0)
                        if(structure==previousStructure &&
                            previous!=null &&
                            sameVisualTree(previous,next)){
                            // Structural buttons and their listeners are still
                            // valid. Update text and progress IN PLACE;
                            // this is a continuously updating control panel,
                            // not a 3-second slideshow of replacement views.
                            updateVisualValues(previous,next)
                        }else{
                            surface.removeAllViews()
                            surface.addView(next)
                        }
                        previousStructure=structure
                    }.onFailure{error->
                        if(loading.parent===surface)
                            loading.text="Unable to load downloads: "+
                                error.message.orEmpty().take(140)
                        else Toast.makeText(a,"Refresh failed: "+
                            error.message.orEmpty().take(120),Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        reload()
        // Real transfer engines signal ContentService only AFTER durable
        // journal/database writes. A ContentObserver follows those events
        // across :videoflow_primary, :videoflow_secondary and :torrent
        // process boundaries. No static 3-second UI snapshot polling.
        //
        // Coalesce bursty byte events without starving busy transfers;
        // a 20-second reconciliation is ONLY a fallback for external
        // DownloadManager, Gallery or other sources lacking event hooks.
        val generation=java.util.concurrent.atomic.AtomicLong(0L)
        val listening=java.util.concurrent.atomic.AtomicBoolean(false)
        val eventScheduled=java.util.concurrent.atomic.AtomicBoolean(false)
        val pump=Runnable{
            eventScheduled.set(false)
            if(surface.parent===parent && surface.isAttachedToWindow)reload()
        }
        val observer=object:android.database.ContentObserver(
            android.os.Handler(android.os.Looper.getMainLooper())){
            override fun onChange(selfChange:Boolean){
                if(!a.isFinishing && !a.isDestroyed &&
                    surface.parent===parent && surface.isAttachedToWindow &&
                    eventScheduled.compareAndSet(false,true))
                    surface.postDelayed(pump,EVENT_COALESCE_MS)
            }
        }
        fun reconcile(token:Long){
            if(token!=generation.get() || a.isFinishing ||
                a.isDestroyed || surface.parent!==parent ||
                !surface.isAttachedToWindow)return
            reload()
            surface.postDelayed({reconcile(token)},RECONCILE_REFRESH_MS)
        }
        fun arm(){
            if(!listening.compareAndSet(false,true))return
            // This observer uses only a wake-up URI, no content is queried
            // from a provider or sent across process boundaries.
            runCatching {
                a.contentResolver.registerContentObserver(
                    DownloadStateSignals.uri(a),false,observer)
            }.onFailure{
                listening.set(false)
                android.util.Log.w("AsterionDownloads",
                    "Live observer registration failed; reconciliation retained",
                    it)
            }
            val token=generation.incrementAndGet()
            surface.postDelayed({reconcile(token)},RECONCILE_REFRESH_MS)
        }
        fun disarm(){
            generation.incrementAndGet()
            surface.removeCallbacks(pump)
            eventScheduled.set(false)
            if(listening.getAndSet(false))runCatching{
                a.contentResolver.unregisterContentObserver(observer)
            }
        }
        surface.addOnAttachStateChangeListener(
            object:View.OnAttachStateChangeListener{
                override fun onViewAttachedToWindow(v:View){arm();reload()}
                override fun onViewDetachedFromWindow(v:View){disarm()}
            })
        // Listener may be installed after this view was attached. Unlike
        // the old on-attach-only polling loop, no event can be missed.
        surface.post{
            if(surface.isAttachedToWindow && surface.parent===parent)arm()
        }
    }
    private fun thumbnail(a:Activity,view:ImageView,row:Row){
        val uri=row.saved
        if(uri?.startsWith("content:")==true && Build.VERSION.SDK_INT>=29 &&
            (row.mime=="image/*" || row.mime=="video/*")){
            thumbnails.execute{
                val bitmap=runCatching{
                    a.contentResolver.loadThumbnail(Uri.parse(uri),Size(160,160),null)
                }.getOrNull()
                if(bitmap!=null)a.runOnUiThread{
                    if(!a.isFinishing && !a.isDestroyed && view.isAttachedToWindow)
                        view.setImageBitmap(bitmap)
                }
            }
        } else if(row.image?.startsWith("https://")==true &&
                  ui.showPreviews(a)){
            RemoteImageLoader.load(a,view,row.image,row.image)
        }
    }
    /** A single module summary replaces repetitive per-file card matrices.
     * Item controls are available only after opening their own module.
     * Saved originals are excluded from bulk cancellation.
     */
    // Actual byte deltas between visible refreshes. Speed and ETA are never
    // invented from a progress percentage, file title, or expected bitrate.
    private val liveSamples=java.util.concurrent.ConcurrentHashMap<
        String,DownloadLiveRate.Sample>()

    private fun providerLabel(item:Row):String {
        if(item.source!="Video")return item.source
        val host=item.posterPage?.let{url->
            runCatching{java.net.URI(url).host.orEmpty().lowercase(
                java.util.Locale.ROOT).removePrefix("www.")}.getOrDefault("")
        }.orEmpty()
        return when(host){
            "jav.guru"->"JAV Guru"
            "javideo.net"->"JAVideo"
            "pornhub.com"->"Pornhub"
            "avple.tv"->"Avple"
            "pimpbunny.com"->"PimpBunny"
            "en.xchina.co","xchina.co"->"xChina"
            "bubblecum.lol"->"Bubblecum"
            "pornavhd.com"->"PornAVHD"
            "camstreams.tv"->"CamStreams"
            "livecamrips.to"->"LiveCamRips"
            "taiav.com"->"TaiAV"
            "porneec.com"->"Porneec"
            "archivebate.com"->"Archivebate"
            "uncensoredhentai.xxx"->"UncensoredHentai"
            "pornbuz.com"->"PornBuz"
            else->host.ifBlank{"Video"}
        }
    }
    private fun sizeLabel(bytes:Long):String {
        if(bytes<1_024L)return bytes.toString()+" B"
        val unit=when{
            bytes>=1_073_741_824L->1_073_741_824.0 to "GiB"
            bytes>=1_048_576L->1_048_576.0 to "MiB"
            else->1_024.0 to "KiB"
        }
        return String.format(java.util.Locale.US,"%.1f %s",
            bytes/unit.first,unit.second)
    }

    private fun speedLabel(item:Row):String? {
        val key=rowId(item)
        if(item.receivedBytes<=0L){
            liveSamples.remove(key)
            return null
        }
        if(liveSamples.size>80)liveSamples.clear()
        val now=android.os.SystemClock.elapsedRealtime()
        // Preserve the baseline through 240 ms ContentObserver events.
        // Replacing it on EVERY event made elapsed<600 ms indefinitely,
        // suppressing real transfer speeds and parallel-progress evidence.
        val next=DownloadLiveRate.measure(
            liveSamples[key],item.receivedBytes,now)
        liveSamples[key]=next
        return next.rateBytesPerSecond?.let{sizeLabel(it)+"/s"}
    }

    /** Perform queue commands on the Activity thread in bounded batches.
     * Some legacy callbacks interact with Android UI/foreground services,
     * and invoking those on a raw background Thread causes crashes.
     */
    private fun applyModuleActions(a:Activity,actions:List<()->Unit>,
                                   refresh:()->Unit){
        val iterator=actions.iterator()
        fun nextBatch(){
            if(a.isFinishing || a.isDestroyed)return
            repeat(4){
                if(iterator.hasNext())runCatching{iterator.next().invoke()}
            }
            if(iterator.hasNext())
                a.window.decorView.post{nextBatch()}
            else refresh()
        }
        nextBatch()
    }

    private fun metric(a:Activity,label:String,count:Int,
                       warning:Boolean=false):LinearLayout =
        LinearLayout(a).apply {
            orientation=LinearLayout.VERTICAL
            background=ui.shape(a,ui.raised,16,ui.border)
            setPadding(ui.px(a,15),ui.px(a,12),
                ui.px(a,10),ui.px(a,13))
            addView(ui.text(a,count.toString(),24f,
                if(warning && count>0)ui.danger else ui.white,true))
            addView(ui.text(a,label,12f,ui.secondary),ui.lp(a,2))
            contentDescription=label+": "+count
        }

    /** Merged Control Center and Live Queue. Only active non-image files
     * receive an individual live row. Images, saved files, queued files and
     * failures remain aggregate module counts, not a scrolling file matrix.
     */
    private fun show(a:Activity,parent:LinearLayout,refresh:()->Unit,
                     rows:List<Row>,exact:Map<String,Totals>,
                     cloud:NduCloudQueue.Status){
        val prefs=a.getSharedPreferences("asterion_downloads_ui",0)
        val expanded=prefs.getString("module",null)
        val grouped=rows.groupBy{it.source}
        fun totalsFor(source:String):Totals=exact[source]?:run {
            val items=grouped[source].orEmpty()
            Totals(
                saved=items.count{it.state==State.DONE},
                failed=items.count{it.state==State.FAILED},
                queued=items.count{it.state==State.QUEUED},
                active=items.count{it.state==State.ACTIVE},
                paused=items.count{it.state==State.PAUSED},
                held=items.count{it.state==State.HELD})
        }
        fun nonEmpty(t:Totals)=t.saved+t.failed+t.queued+t.active+t.paused+t.held>0
        // Source rows are capped for performance. The overview MUST still
        // include modules whose full-database counters exceed that slice.
        val sources=(grouped.keys+exact.keys).distinct()
            .filter{nonEmpty(totalsFor(it))}
            .sortedWith(compareByDescending<String>{totalsFor(it).active}
                .thenByDescending{totalsFor(it).failed}
                .thenByDescending{totalsFor(it).queued}
                .thenBy{it.lowercase()})
        // Never count a remote cloud proof twice as an original stored
        // locally. TeraBox has its own module counters and progress.
        val all=sources.filter{it!="TeraBox"}.map{totalsFor(it)}
            .fold(Totals()){acc,next->acc+next}

        parent.addView(ui.text(a,"Downloads",23f,ui.white,true),
            ui.lp(a,8))
        val metrics=ui.row(a).apply{gravity=Gravity.TOP}
        // A claimed video can be resolving a publisher, not transferring.
        // The overview reports work; the live panel requires actual bytes.
        val topLeft=metric(a,"In progress",all.active)
        val topRight=metric(a,"Queued",all.queued)
        metrics.addView(topLeft,LinearLayout.LayoutParams(0,-2,1f).apply{
            rightMargin=ui.px(a,5)
        })
        metrics.addView(topRight,LinearLayout.LayoutParams(0,-2,1f).apply{
            leftMargin=ui.px(a,5)
        })
        parent.addView(metrics,ui.lp(a,5))
        val second=ui.row(a).apply{gravity=Gravity.TOP}
        second.addView(metric(a,"Needs attention",all.failed+all.held,true),
            LinearLayout.LayoutParams(0,-2,1f).apply{
                rightMargin=ui.px(a,5)
            })
        second.addView(metric(a,"Saved",all.saved),
            LinearLayout.LayoutParams(0,-2,1f).apply{
                leftMargin=ui.px(a,5)
            })
        parent.addView(second,ui.lp(a,5))
        if(!AppPower.enabled(a))parent.addView(
            ui.action(a,"RESUME DOWNLOADS",true){
                AppPower.set(a,true);refresh()
            },ui.lp(a,9))

        // A truly live file (not an image, not an incomplete cloud handoff,
        // not a paused/queued item) is the only individual row shown by default.
        // All active non-image originals remain visible from preparation to
        // verification, even when the peer/server is idle or speed is unknown.
        // 'Flowing' below is a STRICT measured byte delta, never inferred
        // from a running state, progress stage or number of worker threads.
        val live=rows.filter{row->
            DownloadOverviewPolicy.isLiveFile(
                row.state.name,row.source,row.filename,row.mime)
        }.sortedByDescending{it.updated}
        val resolving=live.count{row->
            row.source=="Video" &&
                row.transferStage !in setOf("receiving","fragments")
        }
        // A concurrent-thread count is not proof of parallel downloads.
        // Only two independent IDs whose actual byte counters advanced
        // since the preceding refresh count as measured parallel transfers.
        val observedRates=live.associate{row->
            rowId(row) to speedLabel(row)
        }
        val byteAdvancing=observedRates.values.count{it!=null}
        val liveHeader=ui.row(a)
        liveHeader.addView(ui.text(a,"Live transfers",16f,ui.white,true),
            LinearLayout.LayoutParams(0,-2,1f))
        liveHeader.addView(ui.text(a,byteAdvancing.toString()+" flowing"+
            (if(resolving>0)" · $resolving resolving" else ""),
            11f,ui.secondary),LinearLayout.LayoutParams(-2,-2))
        parent.addView(liveHeader,ui.lp(a,16,8))
        if(byteAdvancing>=2)
            parent.addView(ui.text(a,
                "Parallel confirmed · "+byteAdvancing+
                    " independent files gaining bytes",11f,ui.primary),
                ui.lp(a,0,4))
        val livePanel=ui.card(a,14)
        if(live.isEmpty()){
            livePanel.addView(ui.text(a,"No file downloads running",
                13f,ui.secondary))
        }else{
            for((index,item) in live.withIndex()){
                if(index>0){
                    val line=View(a).apply{
                        setBackgroundColor(ui.border)
                    }
                    livePanel.addView(line,ui.lp(a,11,11).apply{
                        height=ui.px(a,1)
                    })
                }
                val heading=ui.row(a)
                // Load only the selected publisher page's real OG poster.
                // Never use random search images or the video URL as an image.
                item.posterPage?.let{page->
                    val preview=ImageView(a).apply{
                        scaleType=ImageView.ScaleType.CENTER_INSIDE
                        setBackgroundColor(ui.raised)
                    }
                    heading.addView(preview,LinearLayout.LayoutParams(
                        ui.px(a,64),ui.px(a,64)).apply{
                        rightMargin=ui.px(a,9)
                    })
                    VideoSearchPreviews.display(a,preview,null,page)
                }
                val name=LinearLayout(a).apply{
                    orientation=LinearLayout.VERTICAL
                }
                name.addView(ui.text(a,providerLabel(item),11f,ui.secondary,true))
                name.addView(ui.text(a,item.filename,14f,ui.white,true).apply{
                    maxLines=2
                    ellipsize=android.text.TextUtils.TruncateAt.END
                },ui.lp(a,2))
                heading.addView(name,LinearLayout.LayoutParams(0,-2,1f))
                val canPause=item.hasPrimaryAction &&
                    item.actionText=="PAUSE"
                val canCancel=item.onRemove!=null
                if(canPause || canCancel){
                    heading.addView(ui.action(a,"⋮",false){
                        val choices=ArrayList<String>()
                        if(canPause)choices.add("Pause transfer")
                        if(canCancel)choices.add("Cancel transfer")
                        android.app.AlertDialog.Builder(a)
                            .setTitle(item.filename.take(80))
                            .setItems(choices.toTypedArray()){_,selected->
                                when(choices[selected]){
                                    "Pause transfer"->{
                                        item.action()
                                        refresh()
                                    }
                                    "Cancel transfer"->{
                                        android.app.AlertDialog.Builder(a)
                                            .setTitle("Cancel this transfer?")
                                            .setMessage("Saved originals are preserved.")
                                            .setNegativeButton("Keep",null)
                                            .setPositiveButton("Cancel"){_,_->
                                                item.onRemove?.invoke()
                                                refresh()
                                            }.show()
                                    }
                                }
                            }.show()
                    },LinearLayout.LayoutParams(
                        ui.px(a,48),-2).apply{
                        leftMargin=ui.px(a,8)
                    })
                }
                livePanel.addView(heading)
                // A video percentage is shown ONLY when it has an
                // authoritative HLS fragment denominator; the extractor's
                // stage percentage is never mistaken for transfer completion.
                // Files with unknown total size stay indeterminate.
                val validProgress=item.percent?.coerceIn(0,100)
                val bar=ProgressBar(a,null,
                    android.R.attr.progressBarStyleHorizontal).apply{
                    max=100
                    isIndeterminate=validProgress==null
                    if(validProgress!=null)progress=validProgress
                    progressTintList=ColorStateList.valueOf(ui.primary)
                    indeterminateTintList=ColorStateList.valueOf(ui.primary)
                    progressBackgroundTintList=ColorStateList.valueOf(ui.border)
                }
                livePanel.addView(bar,ui.lp(a,9).apply{
                    height=ui.px(a,5)
                })
                val speed=observedRates[rowId(item)]
                val details=ArrayList<String>()
                if(validProgress!=null)
                    details.add(validProgress.toString()+"% of known file")
                else if(item.reportedProgress!=null &&
                    item.reportedProgress>0)
                    details.add(item.reportedProgress.toString()+
                        "% reported by extractor · final size unknown")
                if(item.receivedBytes>0L)
                    details.add(sizeLabel(item.receivedBytes)+" received")
                if(speed!=null){
                    details.add(speed)
                    // Only an advancing rate and a genuine declared byte
                    // total permit an ETA. Never derive this from publisher
                    // bitrates, extractor stage percents or unknown HLS size.
                    val eta=DownloadLiveRate.etaSeconds(
                        item.receivedBytes,item.totalBytes,
                        liveSamples[rowId(item)]?.rateBytesPerSecond)
                    if(eta!=null)details.add("~"+DownloadLiveRate.etaLabel(eta)+
                        " remaining")
                }
                if(item.source=="Video"){
                    val stage=when(item.transferStage){
                        "receiving","fragments"->"Receiving original"
                        "verification","verifying"->"Verifying media"
                        "transfer"->"Connecting to source"
                        "python_fallback"->"Trying alternate extractor"
                        "native_deferred"->"Waiting for primary extractor"
                        else->"Resolving selected publisher"
                    }
                    details.add(0,stage)
                }
                if(details.isEmpty())
                    details.add(item.info.substringAfter(" · ",item.info)
                        .ifBlank{"Connecting to original"}.take(110))
                livePanel.addView(ui.text(a,details.joinToString(" · "),
                    11f,ui.secondary),ui.lp(a,6))
            }
        }
        parent.addView(livePanel,ui.lp(a,0,7))
        parent.addView(ui.text(a,"Modules",16f,ui.white,true),
            ui.lp(a,15,7))
        if(sources.isEmpty()){
            parent.addView(ui.text(a,"No tracked downloads",
                12f,ui.secondary),ui.lp(a,5))
            return
        }
        for(source in sources){
            val items=grouped[source].orEmpty()
            val totals=totalsFor(source)
            val opened=source==expanded
            val card=ui.card(a,12)
            val header=ui.row(a)
            val title=LinearLayout(a).apply{
                orientation=LinearLayout.VERTICAL
            }
            title.addView(ui.text(a,source,15f,ui.white,true))
            val counts=ArrayList<String>()
            counts.add(totals.saved.toString()+" saved")
            if(totals.active>0)counts.add(totals.active.toString()+" active")
            if(totals.queued>0)counts.add(totals.queued.toString()+" queued")
            if(totals.failed>0)counts.add(totals.failed.toString()+" failed")
            if(totals.paused>0)counts.add(totals.paused.toString()+" paused")
            if(totals.held>0)counts.add(totals.held.toString()+" held")
            title.addView(ui.text(a,counts.joinToString(" · "),
                11f,if(totals.failed>0)ui.danger else ui.secondary)
                .apply{
                    maxLines=2
                    ellipsize=android.text.TextUtils.TruncateAt.END
                },ui.lp(a,3))
            header.addView(title,LinearLayout.LayoutParams(0,-2,1f))
            header.addView(ui.action(a,if(opened)"CLOSE" else "MANAGE",
                false){
                prefs.edit().putString("module",
                    if(opened)null else source).apply()
                refresh()
            },LinearLayout.LayoutParams(-2,-2).apply{
                leftMargin=ui.px(a,7)
            })
            card.addView(header)
            if(opened){
                if(source in setOf("Pixiv","Gallery","X","Torrents",
                    "Video","Comic ZIP","EPUB","Novel ZIP","Assets","Creators")){
                    card.addView(ui.action(a,
                        "OPEN "+source.uppercase(java.util.Locale.ROOT)+
                            " MODULE",false){
                        (a as? AsterionHomeActivity)
                            ?.openDownloadsModule(source)
                    },ui.lp(a,9))
                }
                if(source=="Gallery"){
                    val waiting=runCatching{
                        com.azrael.galleryflow.GalleryDb(a).use{db->
                            val sql=db.readableDatabase
                            val retry=android.database.DatabaseUtils.longForQuery(
                                sql,"SELECT COUNT(*) FROM backfill_retries",null)
                            val media=android.database.DatabaseUtils.longForQuery(
                                sql,"SELECT COUNT(*) FROM media WHERE "+
                                    "content_uri IS NULL AND state IN "+
                                    "('pending','retrying','permanent_error','inaccessible')",
                                null)
                            (retry+media).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        }
                    }.getOrDefault(totals.queued+totals.failed)
                    if(waiting>0){
                        card.addView(ui.action(a,"CANCEL ALL WAITING GALLERY JOBS",false){
                            android.app.AlertDialog.Builder(a)
                                .setTitle("Cancel waiting Gallery jobs?")
                                .setMessage("Cancel all "+waiting+
                                    " queued or failed Gallery originals, not only "+
                                    "the most recent 80 displayed. Stop the current "+
                                    "Gallery scan first. Existing saved files, "+
                                    "previews and historical records are preserved.")
                                .setNegativeButton("Keep jobs",null)
                                .setPositiveButton("Cancel waiting"){_,_->
                                    com.azrael.galleryflow.SyncControl.stop()
                                    com.azrael.galleryflow.GalleryRequestLedger.clear(
                                        a.applicationContext)
                                    runCatching{
                                        a.startForegroundService(
                                            Intent(a,com.azrael.galleryflow
                                                .SyncForegroundService::class.java)
                                                .setAction(com.azrael.galleryflow
                                                    .SyncForegroundService.ACTION_STOP))
                                    }
                                    val cancelled=runCatching{
                                        com.azrael.galleryflow.GalleryDb(
                                            a.applicationContext).use{
                                            it.cancelAllWaitingMedia()
                                        }
                                    }.getOrDefault(0)
                                    Toast.makeText(a,
                                        cancelled.toString()+" waiting Gallery "+
                                            "retry/inventory records cancelled; saved files kept",
                                        Toast.LENGTH_LONG).show()
                                    refresh()
                                }.show()
                        },ui.lp(a,8))
                    }
                }
                if(source=="Gallery"){
                    val sync=com.azrael.galleryflow.SyncControl.snapshot()
                    if(sync.running && !sync.stopping){
                        card.addView(ui.action(a,"STOP GALLERY SYNC",false){
                            android.app.AlertDialog.Builder(a)
                                .setTitle("Stop Gallery downloads?")
                                .setMessage("Stop the current Gallery sync. "+
                                    "Already saved originals remain intact; "+
                                    "unfinished gallery entries may be resumed "+
                                    "through their creator or website.")
                                .setNegativeButton("Keep running",null)
                                .setPositiveButton("Stop sync"){_,_->
                                    com.azrael.galleryflow.SyncControl.stop()
                                    DownloadStateSignals.changed(a)
                                    refresh()
                                }.show()
                        },ui.lp(a,8))
                    }
                }
                if(source=="Pixiv"){
                    val (sync,address)=SyncControl.noticeFor(SessionStore.verifiedAccount(a))
                    if(address!=null && sync.mode!=SyncMode.CLOUD){
                        card.addView(ui.action(a,
                            if(sync.paused)"RESUME PIXIV SYNC" else
                                "PAUSE PIXIV SYNC",false){
                            runCatching{a.startService(Intent(a,SyncForegroundService::class.java)
                                .setAction(if(sync.paused)SyncForegroundService.ACTION_RESUME else SyncForegroundService.ACTION_PAUSE)
                                .setData(android.net.Uri.parse(address)))}
                                .onFailure{Toast.makeText(a,"Could not reach this sync. Try again.",Toast.LENGTH_LONG).show()}
                        },ui.lp(a,7))
                    }
                }
                // 'Manage' must perform actual operations. Show the selected
                // module's unfinished durable jobs and contextual actions
                // rather than merely toggling its heading to 'Close'.
                val failures=items.filter{
                    it.state in setOf(State.FAILED,State.HELD)
                }
                val chosenFilter=selectedFilter(prefs,source)
                val available=items.filter{matchesFilter(it.state,chosenFilter)}
                val stateCounts=items.groupingBy{it.state}.eachCount()
                // One compact filter selector replaces six full-size
                // horizontal chips while keeping every existing state.
                val availableFilters=Filter.entries.filter{filter->
                    filter==chosenFilter || filter==Filter.ALL || when(filter){
                        Filter.DONE->totals.saved>0
                        Filter.FAILED->totals.failed>0
                        Filter.HELD->totals.held>0
                        Filter.ACTIVE->totals.active>0
                        Filter.QUEUED->totals.queued>0
                        Filter.PAUSED->totals.paused>0
                        else->false
                    } || (filter!=Filter.ALL&&(stateCounts[State.valueOf(filter.name)]?:0)>0)
                }
                card.addView(ui.action(a,
                    "SHOW: "+chosenFilter.label.uppercase(java.util.Locale.ROOT)+
                    " · CHANGE FILTER",false){
                    android.app.AlertDialog.Builder(a)
                        .setTitle(source+" downloads")
                        .setSingleChoiceItems(
                            availableFilters.map{it.label}.toTypedArray(),
                            availableFilters.indexOf(chosenFilter)){dialog,index->
                            prefs.edit().putString("filter:"+source,
                                availableFilters[index].name).apply()
                            dialog.dismiss()
                            refresh()
                        }.setNegativeButton("Close",null).show()
                },ui.lp(a,5))
                val pageKey="page:"+source+":"+chosenFilter.name
                val pageSize=prefs.getInt(pageKey,8).coerceIn(6,180)
                val managed=available.take(pageSize)
                if(source=="Video" && totals.failed>0){
                    card.addView(ui.action(a,
                        "CLEAR "+totals.failed+" FAILED · KEEP FILES",false){
                        android.app.AlertDialog.Builder(a)
                            .setTitle("Clear failed video jobs?")
                            .setMessage("This acknowledges terminal failures "+
                                "and removes their red download alerts. "+
                                "Saved originals and the original error "+
                                "records remain on the phone. "+
                                "Queued, active and paused jobs are not touched.")
                            .setNegativeButton("Keep",null)
                            .setPositiveButton("Clear failures"){_,_->
                                kotlin.concurrent.thread(
                                    name="asterion-clear-failed-video-receipts"){
                                    val cleaned=runCatching{
                                        VideoDb(a.applicationContext).use{db->
                                            db.clearTerminalFailures()+
                                                db.acknowledgeAllMissingSaved()
                                        }
                                    }
                                    a.runOnUiThread{
                                        if(a.isFinishing || a.isDestroyed)
                                            return@runOnUiThread
                                        cleaned.onFailure{
                                            Toast.makeText(a,
                                                "Could not clear every failed job",
                                                Toast.LENGTH_LONG).show()
                                        }
                                        DownloadStateSignals.changed(a)
                                        refresh()
                                    }
                                }
                            }.show()
                    },ui.lp(a,9))
                }
                if(source!="Video"){
                    val recentFailures=items.filter{it.state==State.FAILED}
                    if(recentFailures.isNotEmpty()){
                        card.addView(ui.action(a,
                            "CLEAR "+recentFailures.size+
                                " RECENT FAILED · KEEP SAVED FILES",false){
                            android.app.AlertDialog.Builder(a)
                                .setTitle("Clear "+source+" failures?")
                                .setMessage("Dismiss "+recentFailures.size+
                                    " recent failed jobs. Saved files and "+
                                    "downloaded chapters are retained; "+
                                    "additional older failures may remain.")
                                .setNegativeButton("Keep",null)
                                .setPositiveButton("Clear failures"){_,_->
                                    applyModuleActions(a,
                                        recentFailures.map{job->
                                            {clearFailedJob(a,job)}
                                        },refresh)
                                }.show()
                        },ui.lp(a,8))
                    }
                }
                if(managed.isNotEmpty()){
                    card.addView(ui.text(a,
                        chosenFilter.label+" · "+managed.size+" of "+
                            available.size+" recent tracked jobs",
                        12f,ui.secondary,true),ui.lp(a,10,4))
                    for(job in managed){
                        val panel=LinearLayout(a).apply{
                            orientation=LinearLayout.VERTICAL
                            setPadding(0,ui.px(a,8),0,ui.px(a,8))
                        }
                        val name=ui.text(a,job.filename.take(95),
                            13f,ui.white,true).apply{
                            maxLines=2
                            ellipsize=android.text.TextUtils.TruncateAt.END
                        }
                        val poster=job.posterPage
                        if(poster!=null){
                            val heading=ui.row(a).apply{
                                gravity=Gravity.CENTER_VERTICAL
                            }
                            val thumbnail=ImageView(a).apply{
                                scaleType=ImageView.ScaleType.CENTER_INSIDE
                                setBackgroundColor(ui.raised)
                            }
                            heading.addView(thumbnail,LinearLayout.LayoutParams(
                                ui.px(a,58),ui.px(a,58)).apply{
                                rightMargin=ui.px(a,8)
                            })
                            val identity=LinearLayout(a).apply{
                                orientation=LinearLayout.VERTICAL
                                addView(ui.text(a,providerLabel(job),
                                    11f,ui.secondary,true))
                                addView(name,ui.lp(a,2))
                            }
                            heading.addView(identity,LinearLayout.LayoutParams(0,-2,1f))
                            panel.addView(heading)
                            VideoSearchPreviews.display(a,thumbnail,null,poster)
                        }else{
                            panel.addView(ui.text(a,providerLabel(job),
                                11f,ui.secondary,true))
                            panel.addView(name)
                        }
                        val stateDescription=when(job.state){
                            State.ACTIVE->"Working"
                            State.QUEUED->"Queued"
                            State.PAUSED->"Paused"
                            State.FAILED->"Failed"
                            State.HELD->"Needs action"
                            State.DONE->"Saved"
                        }
                        val progress=job.percent?.let{" · $it% original" }
                            ?:job.reportedProgress?.takeIf{it>0}
                                ?.let{" · $it% extractor progress"}
                            ?:if(job.source=="Torrents" &&
                                job.totalBytes>0L)
                                " · "+((job.receivedBytes.toDouble()/
                                    job.totalBytes)*100).toInt()
                                    .coerceIn(0,100)+"% verified"
                            else ""
                        val bytes=if(job.receivedBytes>0)
                            " · "+sizeLabel(job.receivedBytes) else ""
                        panel.addView(ui.text(a,
                            stateDescription+progress+bytes+" · "+
                                job.info.substringAfter(" · ",job.info).take(105),
                            11f,if(job.state in setOf(State.FAILED,State.HELD))
                                ui.danger else ui.secondary),ui.lp(a,5))
                        val actions=ui.row(a)
                        if(job.hasPrimaryAction && job.actionText!=null &&
                            job.actionText !in setOf("COOLDOWN")){
                            actions.addView(ui.action(a,job.actionText,
                                job.actionText=="RESUME"){
                                job.action();refresh()
                            },LinearLayout.LayoutParams(0,-2,1f))
                        }
                        if(job.state==State.FAILED){
                            actions.addView(ui.action(a,"CLEAR",false){
                                clearFailedJob(a,job)
                                refresh()
                            },LinearLayout.LayoutParams(0,-2,1f))
                        }else if(job.onRemove!=null &&
                            job.state in setOf(State.ACTIVE,State.QUEUED,
                                State.PAUSED,State.HELD,State.DONE)){
                            actions.addView(ui.action(a,
                                if(job.state==State.DONE)"HIDE"
                                else if(job.state==State.ACTIVE)"CANCEL"
                                else "DISCARD",false){
                                if(job.state==State.ACTIVE){
                                    android.app.AlertDialog.Builder(a)
                                        .setTitle("Cancel this transfer?")
                                        .setMessage("Completed originals and "+
                                            "saved partials are retained.")
                                        .setNegativeButton("Keep",null)
                                        .setPositiveButton("Cancel"){_,_->
                                            job.onRemove.invoke()
                                            refresh()
                                        }.show()
                                }else{
                                    job.onRemove.invoke()
                                    refresh()
                                }
                            },LinearLayout.LayoutParams(0,-2,1f))
                        }
                        if(actions.childCount>0)
                            panel.addView(actions,ui.lp(a,6))
                        card.addView(panel,ui.lp(a,5))
                    }
                }else{
                    card.addView(ui.text(a,
                        "No "+chosenFilter.label.lowercase()+
                            " jobs in the recent queue sample. "+
                            "Module totals include durable history.",
                        12f,ui.secondary),ui.lp(a,10))
                }
                if(available.size>managed.size){
                    card.addView(ui.action(a,
                        "SHOW MORE · "+(available.size-managed.size)+
                            " additional tracked jobs",false){
                        prefs.edit().putInt(pageKey,
                            (pageSize+24).coerceAtMost(180)).apply()
                        refresh()
                    },ui.lp(a,7))
                }else if(pageSize>16){
                    card.addView(ui.action(a,"SHOW FEWER",false){
                        prefs.edit().putInt(pageKey,16).apply()
                        refresh()
                    },ui.lp(a,7))
                }
                // Scoped bulk controls retain the existing engine operations.
                val pausable=items.filter{
                    it.state in setOf(State.ACTIVE,State.QUEUED) &&
                    it.actionText in setOf("PAUSE","HOLD")
                }
                val resumable=items.filter{
                    it.state==State.PAUSED && it.actionText=="RESUME"
                }
                val cancellable=items.filter{
                    it.state in setOf(State.ACTIVE,State.QUEUED,State.PAUSED) &&
                        it.onRemove!=null
                }
                // A single visible job already exposes RESUME on its row.
                // Rendering the same operation again as a full-width bulk
                // button caused the duplicated Torrent RESUME in the report.
                val bulkResumable=resumable.size>1
                if(pausable.isNotEmpty() || bulkResumable ||
                    cancellable.isNotEmpty()){
                    val actions=ui.row(a)
                    if(pausable.isNotEmpty())
                        actions.addView(ui.action(a,"PAUSE",false){
                            // Callbacks are UI-facing (some launch Activities
                            // or notifications). Never invoke them from an
                            // unsafe raw worker thread.
                            applyModuleActions(a,pausable.map{it.action},refresh)
                        },LinearLayout.LayoutParams(0,-2,1f))
                    if(bulkResumable)
                        actions.addView(ui.action(a,"RESUME",true){
                            if(source=="Video"){
                                val resumed=VideoDb(a).use{db->
                                    resumable.mapNotNull{it.video}.count{item->
                                        db.changeDisplayed(item){retry(item.id)}
                                    }
                                }
                                if(resumed>0)VideoEngine.launch(a.applicationContext,false)
                                refresh()
                            }else applyModuleActions(
                                a,resumable.map{it.action},refresh)
                        },LinearLayout.LayoutParams(0,-2,1f))
                    if(cancellable.isNotEmpty())
                        actions.addView(ui.action(a,"CANCEL",false){
                            android.app.AlertDialog.Builder(a)
                                .setTitle("Cancel "+source+" unfinished jobs?")
                                .setMessage(cancellable.size.toString()+
                                    " tracked jobs will be cancelled. "+
                                    "Saved originals are preserved.")
                                .setNegativeButton("Keep",null)
                                .setPositiveButton("Cancel jobs"){_,_->
                                    applyModuleActions(a,
                                        cancellable.mapNotNull{it.onRemove},
                                        refresh)
                                }.show()
                        },LinearLayout.LayoutParams(0,-2,1f))
                    card.addView(actions,ui.lp(a,9))
                }
                if(failures.isNotEmpty()){
                    card.addView(ui.action(a,
                        "ATTENTION · "+failures.size+" SHOWN",true){
                        val options=failures.map{item->
                            item.filename.take(70)+" · "+
                                item.info.substringAfter(" · ",item.info).take(75)
                        }.toTypedArray()
                        android.app.AlertDialog.Builder(a)
                            .setTitle(source+" · needs attention")
                            .setItems(options){_,selected->
                                val failure=failures[selected]
                                val reason=failure.info.substringAfter(" · ",
                                    failure.info).take(2000)
                                val choices=ArrayList<String>()
                                if(failure.hasPrimaryAction)choices.add(
                                    failure.actionText?:"Retry original")
                                choices.add("Keep for later")
                                choices.add("Clear failure · keep saved files")
                                if(failure.onRemove!=null)
                                    choices.add("Discard failed job")
                                android.app.AlertDialog.Builder(a)
                                    .setTitle(failure.filename.take(110))
                                    .setMessage(reason)
                                    .setItems(choices.toTypedArray()){_,i->
                                        when(choices[i]){
                                            "Discard failed job"->{
                                                failure.onRemove?.invoke()
                                                refresh()
                                            }
                                            "Clear failure · keep saved files"->{
                                                clearFailedJob(a,failure)
                                                refresh()
                                            }
                                            "Keep for later"->{}
                                            else->{failure.action();refresh()}
                                        }
                                    }.setNegativeButton("Close",null).show()
                            }.setNegativeButton("Close",null).show()
                    },ui.lp(a,9))
                }
            }
            parent.addView(card,ui.lp(a,0,7))
        }
        if(NduSettings.cloudOnly(a) &&
            (cloud.pending>0 || cloud.completed>0)){
            parent.addView(ui.text(a,
                "TeraBox · "+cloud.completed+" verified · "+
                    cloud.pending+" awaiting proof",
                11f,ui.secondary),ui.lp(a,8))
        }
    }
}

/** Pure byte-rate sampler for the existing event-driven Downloads screen.
 * Sub-second observer bursts must not reset its measurement window.
 * A stalled, restarted or rolled-back transfer cannot display stale speed.
 */
internal object DownloadLiveRate {
    fun etaSeconds(receivedBytes:Long,totalBytes:Long,
                   rateBytesPerSecond:Long?):Long? {
        val rate=rateBytesPerSecond?:return null
        if(receivedBytes<=0L || totalBytes<=receivedBytes ||
            rate<=0L || totalBytes<=0L)return null
        val remaining=totalBytes-receivedBytes
        val seconds=remaining/rate+if(remaining%rate>0L)1L else 0L
        // A week-long projection from a burst is too uncertain to display.
        return seconds.takeIf{it in 1L..604_800L}
    }

    fun etaLabel(seconds:Long):String = when {
        seconds<60L->"${seconds}s"
        seconds<3600L->"${seconds/60}m ${seconds%60}s"
        seconds<86400L->"${seconds/3600}h ${seconds%3600/60}m"
        else->"${seconds/86400}d ${seconds%86400/3600}h"
    }
    data class Sample(
        val bytes:Long,
        val baselineTimeMs:Long,
        val rateBytesPerSecond:Long?=null,
        val rateMeasuredAtMs:Long=0L
    )
    internal fun measure(previous:Sample?,bytes:Long,nowMs:Long):Sample {
        require(bytes>=0L && nowMs>=0L)
        if(previous==null || bytes<previous.bytes ||
            nowMs<previous.baselineTimeMs)
            return Sample(bytes,nowMs)
        val elapsed=nowMs-previous.baselineTimeMs
        if(elapsed<800L) {
            // An already measured rate can remain visible between UI
            // frames, but expires if the download stops advancing.
            return if(previous.rateBytesPerSecond!=null &&
                nowMs-previous.rateMeasuredAtMs>2_000L)
                previous.copy(rateBytesPerSecond=null)
            else previous
        }
        val gained=bytes-previous.bytes
        if(gained<=0L || elapsed>30_000L)
            return Sample(bytes,nowMs)
        val rate=(gained.toDouble()*1_000.0/elapsed).toLong()
        return if(rate>0L) Sample(bytes,nowMs,rate,nowMs)
            else Sample(bytes,nowMs)
    }
}
