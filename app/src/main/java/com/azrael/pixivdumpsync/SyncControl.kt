package com.azrael.pixivdumpsync

enum class SyncMode {
    LIVE,
    BACKFILL,
    DIRECT,
    CLOUD
}

object SyncControl {
    data class Snapshot(
        val running: Boolean,
        val paused: Boolean,
        val stopping: Boolean,
        val pendingLive: Boolean,
        val mode: SyncMode?,
        val message: String
    )

    private val lock = Any()
    // The address is the identity of one displayed pause/resume action. Unlike
    // a process-local counter it cannot target another run after a cold start.
    private var ticket:String?=null
    private fun rotateTicket(){ ticket="nexus-sync-command:"+java.util.UUID.randomUUID() }

    internal fun notice():Pair<Snapshot,String?> = synchronized(lock){
        snapshot() to ticket?.takeIf{active&&!stopRequested}
    }

    private fun visibleTo(verified:String?,includeCloud:Boolean):Boolean=
        if(mode==SyncMode.CLOUD)includeCloud else !verified.isNullOrBlank()&&accountScope==verified

    /** Following has no cloud controls. Neither screen discloses messages
     * about a run belonging to a previously attached account. */
    internal fun noticeFor(verified:String?,includeCloud:Boolean=false):Pair<Snapshot,String?> = synchronized(lock){
        when{
            !active->Snapshot(false,false,false,false,null,"Idle") to null
            !visibleTo(verified,includeCloud)->Snapshot(true,false,false,false,null,"A separate download is running") to null
            else->notice()
        }
    }

    internal data class DownloadNotice(val state:String,val detail:String)

    /** Downloads can show the same current run as the Pixiv notification
     * before its first original is saved. This is intentionally view-only. */
    internal fun downloadNotice(verified:String?):DownloadNotice?{
        val (shown,_)=noticeFor(verified)
        if(!shown.running||shown.mode==null||shown.mode==SyncMode.CLOUD)return null
        return when{
            shown.stopping->DownloadNotice("HELD","Stopping Pixiv sync safely…")
            shown.paused->DownloadNotice("PAUSED","Pixiv sync paused")
            else->DownloadNotice("ACTIVE",shown.message.take(180).ifBlank{"Preparing the selected Pixiv originals"})
        }
    }

    internal fun stopVisible(address:String,verified:String?):SyncMode? = synchronized(lock){
        if(!active||stopRequested||ticket!=address||!visibleTo(verified,true))return@synchronized null
        val stopped=mode
        stop()
        stopped
    }

    internal fun applyNotice(address:String,wantPause:Boolean,verified:String?):Boolean = synchronized(lock){
        if(!active||stopRequested||ticket!=address||paused==wantPause)return@synchronized false
        if(!visibleTo(verified,true))return@synchronized false
        if(wantPause)pause() else resume()
        true
    }

    @Volatile private var active = false
    private var accountScope:String?=null
    private var leaseSequence=0L
    @Volatile private var paused = false
    @Volatile private var stopRequested = false
    @Volatile private var pendingLive = false
    @Volatile private var mode: SyncMode? = null
    @Volatile private var message = "Idle"

    fun tryStart(
        newMode: SyncMode,
        queueLiveIfBusy: Boolean = true,
        scope:String?=null
    ): Boolean = tryStartLease(newMode,queueLiveIfBusy,scope)!=null

    internal fun tryStartLease(newMode:SyncMode,queueLiveIfBusy:Boolean,scope:String?):Long?=synchronized(lock){
        if(active){
            if (queueLiveIfBusy && newMode == SyncMode.LIVE && !stopRequested && scope==accountScope) {
                pendingLive = true
            }
            return@synchronized null
        }

        leaseSequence++
        rotateTicket()
        active = true
        accountScope=scope
        paused = false
        stopRequested = false
        mode = newMode
        message = when (newMode) {
            SyncMode.LIVE -> "Checking for new works…"
            SyncMode.BACKFILL -> "Backfill starting…"
            SyncMode.DIRECT -> "Preparing download…"
            SyncMode.CLOUD -> "Uploading to TeraBox…"
        }
        leaseSequence
    }
    /** An account screen's button never controls an unrelated/cloud run or
     * the replacement that happens to be current when Android delivers it. */
    internal fun activeFor(owner:String):Pair<Long,Snapshot>?=synchronized(lock){
        if(active&&owner.isNotBlank()&&accountScope==owner)leaseSequence to snapshot() else null
    }
    internal fun controlIfCurrent(owner:String,lease:Long,action:()->Unit):Boolean=synchronized(lock){
        if(!active||stopRequested||owner.isBlank()||accountScope!=owner||leaseSequence!=lease)return@synchronized false
        action()
        true
    }
    internal fun finishLease(lease:Long,message:String)=synchronized(lock){
        if(active&&lease==leaseSequence)forceFinish(message)
    }
    internal fun stopLease(lease:Long)=synchronized(lock){
        if(active&&lease==leaseSequence)stop()
    }

    fun checkpoint(): Boolean {
        if (Thread.currentThread().isInterrupted) return false
        while (paused && !stopRequested) {
            try {
                Thread.sleep(200L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return !stopRequested && !Thread.currentThread().isInterrupted
    }

    fun takePendingLive(): Boolean = synchronized(lock) {
        if (!active || stopRequested || !pendingLive) {
            false
        } else {
            pendingLive = false
            rotateTicket()
            true
        }
    }

    fun completeOrContinueWithQueuedLive(finalMessage: String,lease:Long?=null): Boolean =
        synchronized(lock) {
            if(lease!=null&&(!active||lease!=leaseSequence))return@synchronized false
            if (active && !stopRequested && pendingLive) {
                pendingLive = false
                paused = false
                rotateTicket()
                mode = SyncMode.LIVE
                message = "Queued Live Sync starting…"
                true
            } else {
                message = finalMessage
                paused = false
                stopRequested = false
                pendingLive = false
                mode = null
                active = false
                ticket=null
                accountScope=null
                false
            }
        }

    fun setMode(value: SyncMode):Unit = synchronized(lock) {
        if (active && !stopRequested && mode!=value) {
            rotateTicket()
            mode=value
        }
    }

    fun pause():Unit = synchronized(lock) {
        if (active && !stopRequested && !paused) {
            rotateTicket()
            paused = true
            message = "Paused"
        }
    }

    fun resume():Unit = synchronized(lock) {
        if (active && !stopRequested && paused) {
            rotateTicket()
            paused = false
            message = "Resuming…"
        }
    }

    fun stop() {
        synchronized(lock) {
            if (active) {
                stopRequested = true
                ticket=null
                pendingLive = false
                paused = false
                message = "Stopping…"
            }
        }
        NetworkRequestRegistry.cancelAll()
    }

    fun isStopping(): Boolean = stopRequested

    fun updateMessage(value: String) {
        if (active) message = value
    }

    fun forceFinish(finalMessage: String = "Idle") = synchronized(lock) {
        message = finalMessage
        paused = false
        stopRequested = false
        pendingLive = false
        mode = null
        active = false
        ticket=null
        accountScope=null
    }

    fun snapshot(): Snapshot = Snapshot(
        running = active,
        paused = paused,
        stopping = stopRequested,
        pendingLive = pendingLive,
        mode = mode,
        message = message
    )
}
