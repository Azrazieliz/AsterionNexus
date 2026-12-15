package com.azrael.galleryflow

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

    internal fun stopVisible(address:String):Boolean = synchronized(lock){
        if(!active||stopRequested||ticket!=address)return@synchronized false
        stop()
        true
    }

    internal fun applyNotice(address:String,wantPause:Boolean):Boolean = synchronized(lock){
        if(!active||stopRequested||ticket!=address||paused==wantPause)return@synchronized false
        if(wantPause)pause() else resume()
        true
    }
    @Volatile private var active = false
    private var owner:Thread?=null
    @Volatile private var paused = false
    @Volatile private var stopRequested = false
    @Volatile private var pendingLive = false
    @Volatile private var mode: SyncMode? = null
    @Volatile private var message = "Idle"

    fun tryStart(newMode: SyncMode, queueLiveIfBusy: Boolean = true): Boolean = synchronized(lock) {
        if (active) {
            if (queueLiveIfBusy && newMode == SyncMode.LIVE && !stopRequested) pendingLive = true
            return@synchronized false
        }
        rotateTicket()
        active = true
        owner=Thread.currentThread()
        paused = false
        stopRequested = false
        pendingLive = false
        mode = newMode
        message = if (newMode == SyncMode.LIVE) "Live Sync starting…" else "Archive Backfill starting…"
        true
    }

    fun checkpoint(): Boolean {
        if (Thread.currentThread().isInterrupted) return false
        while (paused && !stopRequested) {
            try { Thread.sleep(200L) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt(); return false
            }
        }
        return !stopRequested && !Thread.currentThread().isInterrupted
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
    /** A scheduled lease ending must not stop a foreground transfer that
     * took over between the scheduled Live and History passes. */
    internal fun stopScheduled(worker:Thread?)=synchronized(lock){
        if(worker!=null&&owner===worker&&active)stop()
    }
    fun isStopping(): Boolean = stopRequested
    fun updateMessage(value: String) { if (active) message = value }
    fun takePendingLive(): Boolean = synchronized(lock) {
        if (!active || stopRequested || !pendingLive) false else { pendingLive = false; rotateTicket(); true }
    }
    fun finish(finalMessage: String = "Idle") = synchronized(lock) {
        ticket=null
        owner=null
        active = false; paused = false; stopRequested = false; pendingLive = false; mode = null; message = finalMessage
    }
    fun snapshot(): Snapshot = Snapshot(active, paused, stopRequested, pendingLive, mode, message)
}


/** Only an open original stream which has delivered bytes is represented
 * on Downloads. Resolver, extraction and publication phases have no entry.
 * This engine and its UI share a process. */
internal object GalleryTransferActivity {
    data class Bytes(val received:Long,val expected:Long,val lastProgress:Long)
    private val streams=java.util.concurrent.ConcurrentHashMap<String,Bytes>()
    fun key(source:String,mediaId:String)=source+":"+mediaId
    fun received(media:MediaRef,bytes:Long,total:Long){
        streams[key(media.source.wireName,media.stableId)]=Bytes(
            bytes,total,android.os.SystemClock.elapsedRealtime())
    }
    fun finished(media:MediaRef){streams.remove(key(media.source.wireName,media.stableId))}
    fun snapshot():Map<String,Bytes>{
        val sync=SyncControl.snapshot()
        if(!sync.running||sync.paused||sync.stopping)return emptyMap()
        val now=android.os.SystemClock.elapsedRealtime()
        return streams.filterValues{it.received>0&&now-it.lastProgress in 0L..30_000L}
    }
}
