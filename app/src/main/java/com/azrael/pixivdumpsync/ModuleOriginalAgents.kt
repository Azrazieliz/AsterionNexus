package com.azrael.pixivdumpsync

import android.content.Context
import android.app.DownloadManager
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Two real asynchronous original-file dispatch agents per media module.
 *
 * Each agent exclusively claims one durable source-index entry in SQLite,
 * routes it to VideoFlow, the book/comic engines or Android DownloadManager,
 * and releases the claim. For HTTP originals DownloadManager owns the byte
 * transfer; enqueued is not counted as a completed file. VideoFlow itself
 * has two native-process transfer agents with independent Python runtimes.
 *
 * Lazy per-module pools avoid unnecessary idle foreground services.
 */
internal object ModuleOriginalAgents {
    const val AGENTS_PER_MODULE=2
    // Two independently running OS-owned direct originals across all modules,
    // rather than two PER module (which spawned dozens at once).
    const val MAX_GLOBAL_DIRECT_DOWNLOADS=2
    private val globalDirectAdmission=Any()
    private val moduleRoundRobin=AtomicInteger(0)
    val MODULES=setOf(
        "ADULT","HENTAI","VIDEOS","CREATORS","COSPLAY","ARTWORK",
        "BOOKS","COMICS","GAMES","ASSETS","STUDIO","MMD",
        "LIVE2D","ANIMATION","MODS","VOICE","AUDIO","PIXIV","X","REFERENCE","STUDY"
    )
    private class Lane(area:String){
        val requested=AtomicBoolean(false)
        val active=AtomicBoolean(false)
        val remaining=AtomicInteger(0)
        // These two threads execute real user-selected transfers. Never
        // occupy them with DownloadManager status polling: a pair of lengthy
        // downloads previously starved every manual request in this module.
        val executor:ExecutorService=Executors.newFixedThreadPool(
            AGENTS_PER_MODULE){r->
                Thread(r,"asterion-"+area.lowercase()+"-original-agent").apply{
                    isDaemon=true
                }
            }
        // Independent, bounded observers only track OS-owned HTTP transfers.
        // They do not fetch bytes or count as download agents.
        val monitorExecutor:ExecutorService=Executors.newFixedThreadPool(
            AGENTS_PER_MODULE){r->
                Thread(r,"asterion-"+area.lowercase()+"-receipt-monitor").apply{
                    isDaemon=true
                }
            }
    }
    private val lanes=ConcurrentHashMap<String,Lane>()
    private val userRequests=ConcurrentHashMap.newKeySet<String>()
    /** Explicit user-requested original retrieval shares the same pair of
     * workers as automated requests in that module, never spawning a third
     * unbounded ad-hoc downloader thread on every repeated tap.
     */
    fun submitUser(context:Context,area:String,identity:String,
                   operation:()->Unit):Boolean{
        if(area !in MODULES || !AppPower.enabled(context))return false
        val key=area+":"+identity
        if(!userRequests.add(key))return false
        val lane=lanes.computeIfAbsent(area){Lane(area)}
        return try{
            lane.executor.submit{
                try{operation()}
                finally{userRequests.remove(key)}
            }
            true
        }catch(_:java.util.concurrent.RejectedExecutionException){
            userRequests.remove(key)
            false
        }
    }
    private val PREF="asterion_module_original_agents_v1"
    private fun status(context:Context,area:String,slot:Int,value:String){
        context.getSharedPreferences(PREF,Context.MODE_PRIVATE).edit()
            .putString(area+":"+slot,
                System.currentTimeMillis().toString()+"|"+value).apply()
    }
    fun states(context:Context):Map<String,String>{
        val prefs=context.getSharedPreferences(PREF,Context.MODE_PRIVATE)
        return MODULES.flatMap{area->
            (0 until AGENTS_PER_MODULE).map{slot->
                val key=area+":"+slot
                key to prefs.getString(key,"IDLE").orEmpty()
            }
        }.toMap()
    }
    /** Distinct file destinations double as independent two-transfer quotas.
     * Never let PIXIV, X, HENTAI and unrelated modules collide under "Assets".
     */
    internal fun folder(area:String):String=when(area){
        "BOOKS"->"Books";"COMICS"->"Comics";"GAMES"->"Games"
        "CREATORS"->"Creators";"COSPLAY"->"Cosplay";"ARTWORK"->"Artwork";"KOIKATSU"->"Koikatsu"
        "STUDIO"->"Assets/Koikatsu Studio";"MMD"->"Assets/MMD"
        "LIVE2D"->"Assets/Live2D";"ANIMATION"->"Assets/Animation"
        "MODS"->"Games/Mods";"VOICE"->"Audio/Doujin Voice";"AUDIO"->"Audio"
        "ADULT"->"Porn";"HENTAI"->"Hentai";"VIDEOS"->"Videos"
        "PIXIV"->"Pixiv";"X"->"X";"REFERENCE"->"Reference"
        "STUDY"->"Study";else->"Assets"

    }
    /** Only pending/running OS transfers consume a live transfer quota.
     * Paused transfers keep their durable queue rows for explicit recovery.
     */
    internal fun occupiesActiveSlot(status:Int):Boolean=
        status==DownloadManager.STATUS_PENDING ||
        status==DownloadManager.STATUS_RUNNING

    private fun activeDirect(context:Context,area:String):Int{
        val category=folder(area)
        return DirectDownloadTracker.allStates(context).count{state->
            state.job.folder==category && occupiesActiveSlot(state.status)
        }
    }
    private fun activeDirectGlobal(context:Context):Int=
        DirectDownloadTracker.allStates(context).count{
            occupiesActiveSlot(it.status)
        }
    private fun monitor(context:Context,area:String,slot:Int,id:Long){
        val manager=context.getSystemService(DownloadManager::class.java)
        val startTick=SystemClock.elapsedRealtime()
        val deadline=startTick+15L*60_000L
        while(AppPower.enabled(context) &&
            !Thread.currentThread().isInterrupted &&
            SystemClock.elapsedRealtime()<deadline){
            val system=manager.query(
                DownloadManager.Query().setFilterById(id))?.use{cursor->
                if(cursor.moveToFirst()){
                    val statusIndex=cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    val bytesIndex=cursor.getColumnIndex(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    if(statusIndex>=0)Pair(cursor.getInt(statusIndex),
                        if(bytesIndex>=0)cursor.getLong(bytesIndex) else -1L)
                    else null
                }else null
            }
            val statusValue=system?.first
            // The monitor owns no byte transfers. It does own liveness:
            // release a genuinely zero-byte OS stall even when the user is
            // not keeping the Downloads page open on the phone.
            if((statusValue==DownloadManager.STATUS_PENDING ||
                    statusValue==DownloadManager.STATUS_RUNNING) &&
                system?.second==0L &&
                SystemClock.elapsedRealtime()-startTick>=
                    DirectTransferStallPolicy.ZERO_BYTE_TIMEOUT_MS){
                val recovered=DirectDownloadRetry.reconcileStalled(context)
                if(recovered>0){
                    status(context,area,slot,"ZERO_BYTE_STALL_NEEDS_RETRY")
                    return
                }
            }
            if(statusValue==DownloadManager.STATUS_FAILED){
                status(context,area,slot,"SYSTEM_FAILED")
                return
            }
            if(statusValue==DownloadManager.STATUS_SUCCESSFUL){
                if(OriginalReceiptState.get(context,id)=="STAGED"){
                    status(context,area,slot,"PUBLICATION_PENDING")
                    return
                }
                val tracked=DirectDownloadTracker.state(context,id)
                    ?:return status(context,area,slot,"RECEIPT_FILE_NOT_TRACKED")
                if(tracked.job.requiresPublication){
                    DirectDownloadRetry.validateCompleted(context,id)
                    status(context,area,slot,when(OriginalReceiptState.get(context,id)){
                        "STAGED"->"PUBLICATION_PENDING"
                        "INVALID"->"BAD_RECEIPT"
                        "STORAGE_RETRY","CLEANUP_RETRY","READ_RETRY","SELECT_DESTINATION"->"ORIGINAL_HELD"
                        else->"VERIFICATION_PENDING"
                    })
                    return
                }
                val result=OriginalFileReceipt.verify(context,manager,id,
                    tracked.job.filename,tracked.total)
                OriginalReceiptState.set(context,id,
                    if(result.valid)"VERIFIED" else if(result.retryRead)"READ_RETRY" else "INVALID")
                status(context,area,slot,
                    if(result.valid)"SAVED_RECEIPT" else "BAD_RECEIPT")
                // The durable encrypted retry request remains owned by
                // DirectDownloadRetry until it verifies and commits, not when
                // DownloadManager merely reports HTTP/transport success.
                return
            }
            if(statusValue==null){
                // A newly queued Android request can be temporarily absent
                // from DownloadProvider. Keep observing during its grace period
                // instead of silently losing the only receipt monitor.
                if(SystemClock.elapsedRealtime()-startTick<60_000L){
                    Thread.sleep(2_500L)
                    continue
                }
                DirectDownloadTracker.state(context,id) // persist MISSING state
                status(context,area,slot,"SYSTEM_REQUEST_NOT_FOUND")
                return
            }
            status(context,area,slot,"TRANSFER_IN_FLIGHT")
            Thread.sleep(2_500L)
        }
        status(context,area,slot,"SYSTEM_TRANSFER_CONTINUES")
    }

    fun start(context:Context,area:String){
        if(area !in MODULES || !AppPower.enabled(context))return
        val app=context.applicationContext
        val lane=lanes.computeIfAbsent(area){Lane(area)}
        lane.requested.set(true)
        if(!lane.active.compareAndSet(false,true))return
        lane.requested.set(false)
        lane.remaining.set(AGENTS_PER_MODULE)
        repeat(AGENTS_PER_MODULE){slot->
            lane.executor.submit {
                // The module must release its active flag even if Android
                // rejects thread-priority initialization or status logging.
                try {
                    BackfillPerformance.backgroundWorker()
                    status(app,area,slot,"STARTED")
                    var handled=0
                    while(AppPower.enabled(app) && handled<40 &&
                        !Thread.currentThread().isInterrupted){
                        // The indexed reader applies source and item
                        // permission before limiting. Never advance by a
                        // changing offset or stop after 24,000 ineligible rows.
                        val due=SourceIndexDb(app).use{db->db.pendingDirect(60,area)}
                        if(due.isEmpty())break
                        fun libraryRequest(item:IndexedItem)=com.asterion.nexus.NexusLibraryOwnership.Request(item.area,item.url,
                            runCatching{SourceIndexParser.stagingFilename(item)}.getOrDefault(""),item.title)
                        val ownership=com.asterion.nexus.NexusLibraryOwnership.states(app,due.map(::libraryRequest))
                        var acquired=false
                        for(item in due){
                            if(!AppPower.enabled(app))break
                            val claim=SourceIndexDb(app).use{it.claimDirect(item)}?:continue
                            acquired=true
                            handled++
                            var downloadId:Long?=null
                            var accepted=false
                            try {
                                val state=ownership[libraryRequest(item)]
                                // A matching filename alone is not ownership.
                                // Distinct publisher URLs can legitimately
                                // return different bytes under the same name.
                                if(state in setOf(com.asterion.nexus.NexusLibraryOwnership.State.OWNED,
                                        com.asterion.nexus.NexusLibraryOwnership.State.UNKNOWN)){
                                    SourceIndexDb(app).use{it.deferLibraryOwnership(claim,
                                        state!=com.asterion.nexus.NexusLibraryOwnership.State.UNKNOWN)}
                                    continue
                                }
                                val ordinary=SourceIndex.originalRequested(app,item)
                                val eligible=SourceIndex.continuationCandidate(app,item)
                                val continuation=if(!ordinary&&eligible)
                                    com.asterion.nexus.NexusLibraryOwnership.releaseState(app,libraryRequest(item))
                                    else com.asterion.nexus.NexusLibraryOwnership.ReleaseState.UNRELATED
                                if(!ordinary&&continuation!=com.asterion.nexus.NexusLibraryOwnership.ReleaseState.MISSING_CONTINUATION){
                                    // Unrelated series and uncertain evidence are
                                    // not failures or permission to bulk download.
                                    SourceIndexDb(app).use{it.deferLibraryOwnership(claim,
                                        continuation!=com.asterion.nexus.NexusLibraryOwnership.ReleaseState.UNKNOWN)}
                                    continue
                                }
                                // Enforce at most two active DownloadManager
                                // HTTP transfers per module. The media SDK may
                                // use its own scheduler; we do not overfill it.
                                // One admission lock for all media modules:
                                // newly queued OS transfers count as real work.
                                // VideoFlow has its own two process-isolated
                                // original agents and is not a DownloadManager job.
                                synchronized(globalDirectAdmission){
                                    if(!AppPower.enabled(app)||Thread.currentThread().isInterrupted||
                                        !SourceIndexDb(app).use{it.owns(claim,manual=false,continuation=!ordinary)})return@synchronized
                                    if(activeDirect(app,area)<AGENTS_PER_MODULE&&
                                         activeDirectGlobal(app)<MAX_GLOBAL_DIRECT_DOWNLOADS){
                                        if(!ordinary){
                                            val key=com.asterion.nexus.NexusLibraryOwnership.continuationKey(libraryRequest(item))
                                            if(key==null||!SourceIndexDb(app).use{it.reserveContinuation(claim,key)}){
                                                SourceIndexDb(app).use{it.deferLibraryOwnership(claim,true)}
                                                return@synchronized
                                            }
                                        }
                                        accepted=SourceIndex.submitOriginal(app,item,continuation=!ordinary){id->
                                            downloadId=id
                                        }
                                        if(accepted)SourceIndexDb(app).use{
                                            it.markQueued(claim)
                                        }else SourceIndexDb(app).use{
                                            it.defer(claim)
                                        }
                                    }
                                    // A full slot is not a failed transfer.
                                    // Release this claim for the observer wake.
                                }
                            }catch(_:Exception){
                                SourceIndexDb(app).use{it.defer(claim)}
                            }finally{
                                SourceIndexDb(app).use{it.releaseDirect(claim)}
                            }
                            if(accepted && downloadId!=null){
                                // HTTP work already runs inside DownloadManager.
                                // Observe its result off the dispatch executor;
                                // otherwise two long-lived monitor() calls block
                                // all subsequent explicit original requests.
                                val trackedId=downloadId!!
                                lane.monitorExecutor.execute {
                                    try {
                                        monitor(app,area,slot,trackedId)
                                    }catch(_:InterruptedException){
                                        Thread.currentThread().interrupt()
                                    }catch(_:Exception){
                                        status(app,area,slot,"RECEIPT_MONITOR_ERROR")
                                    }finally{
                                        // Wake the durable queue when a slot
                                        // becomes available, rather than waiting
                                        // for another periodic background scan.
                                        if(AppPower.enabled(app)) startAll(app)
                                    }
                                }
                            }else if(!accepted && downloadId==null &&
                                (activeDirect(app,area)>=AGENTS_PER_MODULE ||
                                    activeDirectGlobal(app)>=MAX_GLOBAL_DIRECT_DOWNLOADS)){
                                status(app,area,slot,"GLOBAL_DIRECT_LIMIT_REACHED")
                                SourceIndex.scheduleCatchup(app,delayMs=30_000L)
                                break
                            }
                            if(handled>=40)break
                        }
                        if(!acquired)break
                    }
                }finally{
                    status(app,area,slot,"IDLE")
                    if(lane.remaining.decrementAndGet()==0){
                        lane.active.set(false)
                        if(AppPower.enabled(app))runCatching{
                            SourceIndexDb(app).use{it.nextDirectRetryMs()}?.let{
                                SourceIndex.scheduleCatchup(app,delayMs=it)
                            }
                        }
                        if(lane.requested.getAndSet(false) &&
                            AppPower.enabled(app))start(app,area)
                    }
                }
            }
        }
    }

    fun startAll(context:Context,area:String?=null){
        if(area!=null){start(context,area);return}
        val areas=SourceIndexDb(context).use{db->
            MODULES.filter{m->db.pendingDirect(1,m).isNotEmpty()}
        }
        if(areas.isEmpty())return
        // Fairly rotate candidates. At most two modules are activated per
        // pass, rather than constructing 2 x N worker and monitor pools.
        val start=(moduleRoundRobin.getAndIncrement() and Int.MAX_VALUE)%areas.size
        val targets=(0 until minOf(2,areas.size)).map{
            areas[(start+it)%areas.size]
        }
        for(m in targets)start(context,m)
    }
}
