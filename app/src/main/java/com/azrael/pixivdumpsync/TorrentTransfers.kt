package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** Native peer transfers using libtorrent4j. Only verified, selected files are published
 * to public Downloads; in-progress pieces remain in app-private external storage.
 * Supports both magnet metadata retrieval and .torrent descriptors. */
object TorrentTransfers {
    // Never instantiate the native engine in the main Android process.
    // Metadata and download calls are routed to :torrent via a service.
    // A stopped JNI session is disposable. Retaining the same native-backed
    // manager through every torrent operation can re-enter a partially closed
    // alerts loop after a previous transfer or metadata timeout.
    @Volatile private var engine:SessionManager?=null
    private var connectivity:android.net.ConnectivityManager?=null
    private var priorNetwork:android.net.Network?=null
    private var sessionNetwork:android.net.Network?=null
    private var sessionEpoch:String?=null
    private var shutdownUncertain=false
    private var routeInvalid=false
    private var routeWatcher:java.util.concurrent.ScheduledFuture<*>?=null
    private val routeExecutor=java.util.concurrent.ScheduledThreadPoolExecutor(1){r->
        Thread(r,"nexus-native-torrent-route").apply{isDaemon=true}
    }.apply{removeOnCancelPolicy=true}
    /** A native metadata call can block while libtorrent owns peer sockets.
     * Pause that exact session on route loss without unbinding its process;
     * its ordinary owner still performs final JNI shutdown and piece recovery. */
    @Synchronized private fun watchRoute(context:Context,expected:SessionManager){
        if(engine!==expected||routeInvalid)return
        try{checkRoute(context)}catch(_:Exception){
            routeInvalid=true
            runCatching{expected.pause()}
        }
    }

    /** Peer discovery and peer sockets share one Android network, including
     * magnet metadata. Never bind the Activity/main process; the native
     * engine is owned exclusively by the dedicated :torrent process.
     * Always use the app's Android network, including a VPN when Android
     * routes the app through one. Keep that network pinned until shutdown. */
    @Synchronized internal fun session(context:Context,expectedHandle:Long?=null,expectedEpoch:String?=null):SessionManager {
        check(android.app.Application.getProcessName() in listOf(context.packageName+":torrent",context.packageName+":torrent_v11a",context.packageName+":torrent_v11b")){
            "Native torrent networking must run in its dedicated process"
        }
        check(!shutdownUncertain){"Previous native session did not shut down cleanly"}
        engine?.let{
            checkRoute(context)
            if(expectedHandle!=null&&sessionNetwork?.networkHandle!=expectedHandle||expectedEpoch!=null&&sessionEpoch!=expectedEpoch)
                throw com.asterion.nexus.NexusDownloadBlocked(com.asterion.nexus.NexusDownloadRequirement.ROUTE_CHANGED)
            return it
        }
        val cm=context.getSystemService(android.net.ConnectivityManager::class.java)
            ?:error("Android network service unavailable")
        val network=com.asterion.videoflow.NetworkRoute.androidNetwork(context)
        com.asterion.nexus.NexusControlRouteObservation.requireTorrent(context,network)
        val epoch=com.asterion.videoflow.NetworkRoute.ownerEpoch(context,network)
        if(expectedHandle!=null&&network.networkHandle!=expectedHandle||expectedEpoch!=null&&epoch!=expectedEpoch)
            throw com.asterion.nexus.NexusDownloadBlocked(com.asterion.nexus.NexusDownloadRequirement.ROUTE_CHANGED)
        val prior=cm.boundNetworkForProcess
        check(cm.bindProcessToNetwork(network)){"Unable to bind torrent engine to Android’s connection"}
        connectivity=cm
        priorNetwork=prior
        sessionNetwork=network
        sessionEpoch=epoch
        routeInvalid=false
        try{
            checkRoute(context)
            val fresh=SessionManager()
            engine=fresh
            fresh.start()
            routeWatcher=routeExecutor.scheduleWithFixedDelay({watchRoute(context.applicationContext,fresh)},0,500,java.util.concurrent.TimeUnit.MILLISECONDS)
            return fresh
        }catch(failure:Throwable){
            try{stopSessionWhenIdle()}catch(cleanup:Throwable){failure.addSuppressed(cleanup)}
            throw failure
        }
    }

    @Synchronized internal fun checkRoute(context:Context) {
        if(routeInvalid)throw com.asterion.nexus.NexusDownloadBlocked(com.asterion.nexus.NexusDownloadRequirement.ROUTE_CHANGED)
        val pinned=sessionNetwork?:error("Native torrent route has not been admitted")
        val epoch=checkNotNull(sessionEpoch){"Native torrent Control receipt has not been admitted"}
        com.asterion.videoflow.NetworkRoute.requireBoundNetwork(context,pinned,epoch)
        com.asterion.nexus.NexusControlRouteObservation.requireTorrent(context,pinned)
        check(connectivity?.boundNetworkForProcess==pinned){
            "Android network changed; pause and resume retained torrent pieces"
        }
    }
    /** libtorrent owns native threads, sockets and piece buffers. Android
     * does not reclaim them just because the foreground service stops.
     * Release the session only after the FINAL metadata/transfer worker has
     * returned from JNI, and never from the Activity main thread.
     */
    @Synchronized internal fun stopSessionWhenIdle() {
        routeWatcher?.cancel(false);routeWatcher=null
        try{
            engine?.stop()
            engine=null
        }catch(failure:Throwable){
            // Do not unbind a process that may still own live native sockets.
            shutdownUncertain=true
            throw failure
        }
        val cm=connectivity
        if(cm!=null && cm.boundNetworkForProcess==sessionNetwork){
            check(cm.bindProcessToNetwork(priorNetwork)){"Unable to release torrent network binding"}
        }
        connectivity=null
        priorNetwork=null
        sessionNetwork=null
        sessionEpoch=null
        routeInvalid=false
    }
    private fun statusDir(context:Context)=
        File(context.filesDir,"torrent-jobs").apply{mkdirs()}
    private fun validJob(id:String)=id.matches(Regex("[a-f0-9]{24}"))
    private fun cancellationFile(c:Context,id:String):File {
        require(validJob(id)){"Invalid torrent job id"}
        return File(statusDir(c),"$id.cancelled")
    }
    /** A durable, cross-process cancellation marker. SharedPreferences is
     * cached separately in the UI and :torrent process and cannot by itself
     * stop a worker when Android refuses to deliver a service command.
     * This marker is never a request to start native/JNI torrent work.
     */
    internal fun isMarkedCancelled(c:Context,id:String):Boolean =
        validJob(id) && (cancellationFile(c,id).isFile ||
            c.getSharedPreferences("torrent_transfers",Context.MODE_PRIVATE)
                .getBoolean("job_cancelled_$id",false))

    internal fun cancellationStamp(c:Context,id:String):String {
        val file=cancellationFile(c,id)
        if(!file.exists())return "none"
        check(file.isFile && file.length() in 1L..64L){"Cancellation must be reviewed in Downloads"}
        return file.readText()
    }

    internal fun markCancelled(c:Context,id:String):Boolean {
        if(!validJob(id))return false
        val marker=android.util.AtomicFile(cancellationFile(c,id))
        val output=marker.startWrite()
        try {
            // A later discard invalidates a delayed ADD even if the user
            // had already discarded this descriptor at least once.
            output.write(java.util.UUID.randomUUID().toString().toByteArray(Charsets.UTF_8))
            marker.finishWrite(output)
        }catch(t:Throwable){
            marker.failWrite(output)
            return false
        }
        val persisted=c.getSharedPreferences("torrent_transfers",
            Context.MODE_PRIVATE).edit()
            .putBoolean("job_cancelled_$id",true)
            .putBoolean("job_paused_$id",true)
            .remove("job_deferred_$id")
            .commit()
        record(c,"job_$id",
            "Cancelled · selected torrent removed from queue; "+
            "unverified private pieces retained for security review")
        return persisted
    }
    internal fun clearCancellationForExplicitSelection(c:Context,choice:TorrentSelectionReceipt):Boolean {
        val id=choice.id
        if(!validJob(id) || cancellationStamp(c,id)!=choice.cancellation)return false
        if(choice.cancellation!="none" && !cancellationFile(c,id).delete())return false
        return !cancellationFile(c,id).exists()
    }
    private fun statusFile(context:Context,id:String):File {
        require(validJob(id)){"Invalid torrent job id"}
        return File(statusDir(context),"$id.status")
    }
    private fun metricsFile(context:Context,id:String):File {
        require(validJob(id)){"Invalid torrent job id"}
        return File(statusDir(context),"$id.metrics")
    }
    data class Snapshot(val id:String,val text:String,val stage:String,
        val verifiedBytes:Long=0L,val wantedBytes:Long=0L,
        val speedBytesPerSec:Long=0L,val peers:Int=0,val updated:Long=0L)
    /** An explicit cancellation always wins over incidental text such as
     * "security review" in the cancellation receipt.
     */
    private fun stateText(text:String):String =
        text.trim().replaceFirst(Regex("^[a-fA-F0-9]{8,24}\\s+·\\s+"),"")
            .lowercase(java.util.Locale.ROOT)

    internal fun classifyStatus(text:String,updated:Long,
                                speedBytesPerSec:Long,now:Long):String {
        val raw=stateText(text)
        val age=now-updated
        return when {
            raw.startsWith("cancelled")->"CANCELLED"
            raw.startsWith("failed:") || raw.startsWith("stalled:")->"FAILED"
            raw.startsWith("paused")->"PAUSED"
            raw.startsWith("exported")->"EXPORTED"
            raw.startsWith("exporting") ||
                raw.startsWith("quarantined · exporting")->"EXPORTING"
            raw.startsWith("quarantined")->"QUARANTINED"
            raw.startsWith("verifying") ||
                raw.startsWith("private quarantine · reviewed")->"VERIFYING"
            raw.startsWith("queued") || raw.startsWith("resuming")->"QUEUED"
            updated>0L && age in 0..15_000L && speedBytesPerSec>0L->"TRANSFERRING"
            updated>0L && age in 0..15_000L->"WAITING_PEERS"
            else->"QUEUED"
        }
    }
    /** Cross-process authoritative original bytes from the native torrent
     * engine. Never treat torrent metadata or unchecked partial pieces as
     * verified saved media; this file is an observation only.
     */
    internal fun recordMetrics(c:Context,id:String,verified:Long,
        wanted:Long,rate:Long,peers:Int) {
        val file=metricsFile(c,id)
        val atomic=android.util.AtomicFile(file)
        val out=atomic.startWrite()
        try{
            out.write(listOf(System.currentTimeMillis(),
                verified.coerceAtLeast(0L),wanted.coerceAtLeast(0L),
                rate.coerceAtLeast(0L),peers.coerceAtLeast(0)
            ).joinToString("|").toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
            DownloadStateSignals.changed(c)
        }catch(t:Throwable){atomic.failWrite(out);throw t}
    }
    /** Invalid observations are unavailable. Dropping one malformed field
     * would shift wanted bytes into verified bytes or peers into speed. */
    internal fun metricValues(text:String):List<Long>{
        if(text.length !in 1..128)return emptyList()
        val fields=text.split('|',limit=6)
        if(fields.size!=5)return emptyList()
        val values=fields.map{it.toLongOrNull()?.takeIf{n->n>=0L}?:return emptyList()}
        if(values[0]==0L || values[1]>values[2] || values[4]>Int.MAX_VALUE)return emptyList()
        return values
    }
    internal fun recentJobs(ids:List<String>,times:Map<String,Long>,limit:Int)=
        ids.sortedByDescending{times[it]?:0L}.take(limit)

    // The title is display text, never an exported/quarantined status.
    internal fun progressText(name:String,detail:String)="Progress · "+detail+" · "+name.take(32)

    /** Read ONLY existing isolated torrent ledger; do not create/launch
     * another native torrent engine from the main Android process.
     */
    fun snapshots(c:Context,limit:Int=100):List<Snapshot> = readSnapshots(c,limit.coerceIn(1,200))
    internal fun allSnapshots(c:Context):List<Snapshot> = readSnapshots(c,null)
    private fun readSnapshots(c:Context,limit:Int?):List<Snapshot> {
        val prefs=c.getSharedPreferences("torrent_transfers",Context.MODE_PRIVATE)
        val entries=statusDir(c).listFiles().orEmpty()
        val times=entries.asSequence().filter{it.name.endsWith(".status") && it.isFile}
            .map{it.name.removeSuffix(".status") to it.lastModified()}
            .filter{validJob(it.first)}.toMap()
        val ids=(prefs.all.keys.asSequence()
            .filter{it.startsWith("job_")}.map{it.removePrefix("job_")}
            .filter(::validJob).toList()+times.keys).distinct()
        // A newly admitted job has a status but no first peer sample. Rank
        // before truncating, without inventing a fresh speed observation.
        return (if(limit==null)ids else recentJobs(ids,times,limit)).map{id->
            val value=status(c,id,prefs)
            val values=runCatching{
                val file=metricsFile(c,id)
                if(!file.isFile || file.length() !in 1L..128L)return@runCatching emptyList<Long>()
                metricValues(String(android.util.AtomicFile(file).readFully(),Charsets.UTF_8))
            }.getOrDefault(emptyList())
            val updated=values.getOrNull(0)?:0L
            val stage=classifyStatus(value,updated,values.getOrNull(3)?:0L,
                System.currentTimeMillis())
            Snapshot(id,value,stage,values.getOrNull(1)?:0L,
                values.getOrNull(2)?:0L,values.getOrNull(3)?:0L,
                values.getOrNull(4)?.toInt()?:0,maxOf(updated,times[id]?:0L))
        }
    }
    /** SharedPreferences is cached per Android process and is NOT a reliable
     * interprocess progress ledger. A small atomic status file is shared
     * across the main UI and isolated libtorrent engine processes.
     */
    internal fun record(c: Context, id: String, value: String) {
        val hash=id.removePrefix("job_")
        if(id.startsWith("job_") && validJob(hash) &&
            isMarkedCancelled(c,hash) && !stateText(value).startsWith("cancelled"))
            return // A stale isolated worker must not revive a discarded job.
        c.getSharedPreferences("torrent_transfers", Context.MODE_PRIVATE)
            .edit().putString(id, value).apply()
        if(!id.startsWith("job_") || !validJob(hash))return
        runCatching{
            val file=statusFile(c,hash)
            val tmp=File(file.parentFile,hash+".status.tmp")
            tmp.writeText(value.take(350))
            check(tmp.renameTo(file) || run{
                file.delete()
                tmp.renameTo(file)
            }){"Cannot update torrent status"}
            DownloadStateSignals.changed(c)
        }
    }
    private fun status(c:Context,id:String,prefs:android.content.SharedPreferences):String {
        val stored=runCatching{
            val file=statusFile(c,id)
            if(!file.isFile)return@runCatching null
            val value=file.readText().take(350)
            val phase=classifyStatus(value,0L,0L,System.currentTimeMillis())
            if(phase in setOf("QUARANTINED","VERIFYING","EXPORTING")&&!TorrentWorkLease.busy(c,id)){
                if(file.readText().take(350)!=value)return@runCatching file.readText().take(350)
                if(phase=="VERIFYING"||!TorrentRelease.exists(c,id))return@runCatching "$id · Paused · Resume to verify the exact private selection before export"
                if(phase=="EXPORTING")return@runCatching "$id · QUARANTINED · Export interrupted. Review and resume the recorded files."
            }
            val interrupted=System.currentTimeMillis()-file.lastModified()>15L*60_000L &&
                value.contains('%') &&
                classifyStatus(value,0L,0L,System.currentTimeMillis())=="QUEUED"
            if(interrupted)"$id · Last transfer progress is stale; resume to check peers"
            else value
        }.getOrNull()
        return stored ?: prefs.getString("job_$id","").orEmpty()
    }
    /** Only relevant controls for the job's durable state. Never present
     * Pause and Resume together, and always allow safe queue dismissal.
     * Discard is a tombstone, NOT deletion of saved originals or private
     * unverified pieces. Only TorrentTransferService may stop active JNI work.
     */
    internal fun queueActionLabels(value:String):List<String> {
        val state=classifyStatus(value,0L,0L,System.currentTimeMillis())
        val exported=state=="EXPORTED"
        val quarantined=state=="QUARANTINED"
        val cancelled=state=="CANCELLED"
        val normalized=stateText(value)
        val paused=state in setOf("PAUSED","FAILED") ||
            normalized.startsWith("queued") || normalized.contains("progress is stale")
        return buildList {
            if(!exported && !quarantined && !cancelled &&
                state !in setOf("VERIFYING","EXPORTING"))
                add(if(paused)"Resume transfer" else "Pause transfer")
            add("Show current status")
            add("Quarantine security report")
            if(quarantined)add("Review & export selected files")
            if(exported)add("Open exported originals")
            if(!cancelled)add("Discard from queue")
        }
    }

    fun showQueue(a: Activity) {
        val prefs = a.getSharedPreferences("torrent_transfers", Context.MODE_PRIVATE)
        val existing=prefs.all.keys.filter{
            it.startsWith("job_") && validJob(it.removePrefix("job_"))
        }.map{it.removePrefix("job_")}
        val fileIds=statusDir(a).listFiles().orEmpty()
            .filter{it.isFile && it.name.endsWith(".status")}
            .map{it.name.removeSuffix(".status")}
            .filter(::validJob)
        val keys=(existing+fileIds).distinct().sortedDescending()
            .filterNot{stateText(status(a,it,prefs)).startsWith("cancelled")}
        if(keys.isEmpty()){
            Toast.makeText(a,"No torrent transfers yet",Toast.LENGTH_LONG).show()
            return
        }
        val labels=keys.map{status(a,it,prefs)}.toTypedArray()
        AlertDialog.Builder(a).setTitle("BitTorrent transfers")
            .setItems(labels){_,index->
                val id=keys[index]
                val controls=queueActionLabels(labels[index]).toTypedArray()
                AlertDialog.Builder(a).setTitle(labels[index])
                    .setItems(controls){_,which->
                        when(val control=controls[which]){
                            "Review & export selected files"->
                                TorrentVerifiedExport.request(a,id)
                            "Open exported originals"->
                                TorrentVerifiedExport.open(a,id)
                            "Show current status","Quarantine security report"->{
                                val details=if(control=="Quarantine security report")
                                    runCatching{
                                        val report=File(statusDir(a),
                                            "$id.security-review.txt")
                                        if(report.isFile)report.readText().take(3500)
                                        else "No completed security review. All unverified "+
                                            "torrent pieces remain in private storage."
                                    }.getOrDefault("Security review unavailable. Keep quarantined.")
                                else status(a,id,prefs)
                                AlertDialog.Builder(a).setTitle(
                                    if(control=="Quarantine security report")
                                        "Quarantine: "+id.take(8)
                                    else "Torrent "+id.take(8))
                                    .setMessage(details)
                                    .setPositiveButton("Close",null).show()
                            }
                            "Discard from queue"->{
                                AlertDialog.Builder(a)
                                    .setTitle("Discard this torrent from the queue?")
                                    .setMessage("Stop this job and hide its queue entry. "+
                                        "Already exported original files are preserved. "+
                                        "Unverified private pieces are retained for security review.")
                                    .setNegativeButton("Keep job",null)
                                    .setPositiveButton("Discard"){_,_->
                                        if(!markCancelled(a,id)){
                                            Toast.makeText(a,
                                                "Could not save torrent cancellation",
                                                Toast.LENGTH_LONG).show()
                                        }else{
                                            // Persist the cancellation even if Android
                                            // rejects a new foreground service. Active
                                            // workers inspect the marker directly.
                                            runCatching{
                                                a.startForegroundService(
                                                    Intent(a,TorrentTransferService::class.java).apply{
                                                        action=TorrentTransferService.CANCEL
                                                        putExtra("job",id)
                                                    })
                                            }.onFailure{
                                                android.util.Log.w("AsterionTorrent",
                                                    "Cancellation marker saved; service signal unavailable",it)
                                            }
                                            Toast.makeText(a,
                                                "Torrent discarded; originals and private pieces preserved",
                                                Toast.LENGTH_LONG).show()
                                        }
                                    }.show()
                            }
                            "Pause transfer","Resume transfer"->{
                                val resuming=control=="Resume transfer"
                                fun dispatch(reviewed:Boolean){
                                    runCatching{
                                        a.startForegroundService(
                                            Intent(a,TorrentTransferService::class.java).apply{
                                                action=if(resuming)
                                                    TorrentTransferService.RESUME
                                                    else TorrentTransferService.PAUSE
                                                putExtra("job",id)
                                                putExtra(
                                                    TorrentTransferService.OWNER_REVIEWED_RETRY,
                                                    reviewed)
                                            })
                                    }.onFailure{
                                        Toast.makeText(a,
                                            "Torrent service unavailable: "+
                                                it.message.orEmpty().take(90),
                                            Toast.LENGTH_LONG).show()
                                    }
                                }
                                if(resuming && TorrentSafetyGate.incidentHold(a)){
                                    AlertDialog.Builder(a)
                                        .setTitle("Resume isolated torrent?")
                                        .setMessage("A previous native request "+
                                            "may have interrupted the phone. "+
                                            "Only this torrent's isolated worker "+
                                            "will retry; existing pieces are kept.")
                                        .setNegativeButton("Keep paused",null)
                                        .setPositiveButton("Retry"){_,_->
                                            val admitted=runCatching{
                                                TorrentSafetyGate.ownerReviewedRetry(a)
                                            }.getOrElse{TorrentSafetyGate.Admission(
                                                false,it.message?:"Recovery failed")}
                                            if(admitted.allowed)dispatch(true)
                                            else Toast.makeText(a,
                                                admitted.reason,Toast.LENGTH_LONG).show()
                                        }.show()
                                }else dispatch(false)
                            }
                        }
                    }.setNegativeButton("Close",null).show()
            }.setPositiveButton("Refresh"){_,_->showQueue(a)}
            .setNegativeButton("Close",null).show()
    }
    fun prepareMagnet(a: Activity, magnet: String, folder: String) {
        TorrentMetadataBridge.prepareMagnet(a,magnet,folder)
    }
    fun prepareDescriptor(a: Activity, bytes: ByteArray, folder: String) {
        TorrentMetadataBridge.prepareDescriptor(a,bytes,folder)
    }
}

/** Foreground torrent transfer, progress reporting, file integrity and public export. */
class TorrentTransferService : Service() {
    companion object {
        const val ADD = "asterion.torrent.ADD"
        const val PAUSE = "asterion.torrent.PAUSE"
        const val RESUME = "asterion.torrent.RESUME"
        const val CANCEL = "asterion.torrent.CANCEL"
        const val PREPARE_MAGNET = "asterion.torrent.PREPARE_MAGNET"
        const val PREPARE_DESCRIPTOR = "asterion.torrent.PREPARE_DESCRIPTOR"
        const val EXPORT = "asterion.torrent.EXPORT"
        // Accepted only after the user explicitly acknowledges an incident
        // dialog; the isolated service rechecks admission in its own process.
        const val OWNER_REVIEWED_RETRY="asterion.torrent.owner_reviewed_retry"
        private const val CHANNEL = "asterion_peer_transfers"
        private const val NOTIFICATION = 56823
        private val inFlight = ConcurrentHashMap.newKeySet<String>()
        private val paused = ConcurrentHashMap.newKeySet<String>()
        // A foreground-service expiry must interrupt the running native
        // worker; otherwise the process can continue after Android revokes
        // its dataSync foreground allowance.
        private val stopRequests = ConcurrentHashMap.newKeySet<String>()
        private val workers = ConcurrentHashMap<String,Thread>()
        private val exportWorkers = ConcurrentHashMap.newKeySet<Thread>()
        // Process-wide, like the native SessionManager and transfer workers.
        // Android can recreate the Service object before old JNI calls exit.
        private val metadataWorkers=ConcurrentHashMap.newKeySet<Thread>()
        // Worker sets become empty BEFORE SessionManager.stop() returns.
        // Maintain this nonblocking guard across Service recreations.
        private val nativeCleanup=java.util.concurrent.atomic.AtomicInteger(0)
    }
    // An ADD may reach the isolated service while the metadata callback is
    // still unwinding its native worker. Preserve the selected job instead
    // of falsely pausing it and leaving VIEW TRANSFERS without an engine.
    private val deferredJobs=java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val mainHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private var latestStartId=0
    private var destroyed=false
    // All stop/admission decisions run on the Service main thread. A worker
    // finishing concurrently with a new onStartCommand must never call the
    // unqualified stopSelf() and kill that newer command.
    private fun settleAfterWorker(){
        mainHandler.post {
            if(!destroyed)stopIfIdle(latestStartId)
        }
    }
    /** A second UI command must never stop the :torrent service while the
     * first command still owns a native JNI metadata/transfer operation.
     * stopSelfResult(latest startId) otherwise tears down ALL earlier starts.
     */
    @Synchronized private fun stopIfIdle(startId:Int) {
        if(!TorrentServiceLifetimePolicy.mayStop(
                inFlight.size,metadataWorkers.size,exportWorkers.size,
                nativeCleanup.get()))return
        // Preserve owner-selected jobs that arrived while JNI was unwinding.
        if(startDeferredIfIdle())return
        if(!TorrentServiceLifetimePolicy.mayStop(
                inFlight.size,metadataWorkers.size,exportWorkers.size,
                nativeCleanup.get()))return
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }
    override fun onBind(intent: Intent?): IBinder? = null
    private fun notification(message: String, percent: Int? = null): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Torrent transfers", NotificationManager.IMPORTANCE_LOW))
        }
        val open = com.asterion.nexus.NexusDownloadNotice.source(this,com.asterion.nexus.NexusNoticeSource.TORRENTS)
        return Notification.Builder(this, CHANNEL).setContentTitle("Nexus · Torrent transfers")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentText(message.take(100)).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(open).setOnlyAlertOnce(true)
            .apply{if(percent!=null&&percent in 0..100)setProgress(100,percent,false)}.build()
    }
    @Synchronized private fun startJob(id:String,folder:String,indices:String):Boolean {
        if(TorrentTransfers.isMarkedCancelled(this,id)){
            update(id,"Cancelled · user removed torrent from queue")
            return false
        }
        if(indices.isBlank()) {
            update(id,"FAILED: Previously selected files are unavailable")
            return false
        }
        // One native torrent operation at a time on the device after an
        // owner-observed full-device crash; no competing metadata session.
        if(inFlight.contains(id))return true
        if(!TorrentServiceLifetimePolicy.mayStartNative(
                inFlight.size,metadataWorkers.size,exportWorkers.size,nativeCleanup.get())){
            // Do not acknowledge a waiting slot unless durable recovery
            // actually recorded it, even when native cleanup takes time.
            if(!getSharedPreferences("torrent_transfers",MODE_PRIVATE)
                .edit().putBoolean("job_deferred_$id",true).commit()){
                update(id,"FAILED: Could not retain selected files for deferred work")
                return false
            }
            if(id !in deferredJobs)deferredJobs.add(id)
            update(id,"QUEUED · waiting for native metadata or current transfer to finish")
            return false
        }
        // A direct Resume can win the main-thread race with the previous
        // worker's settlement callback. Consume BOTH queue representations
        // before granting native ownership; never run on a failed commit.
        deferredJobs.remove(id)
        val prefs=getSharedPreferences("torrent_transfers",MODE_PRIVATE)
        if(prefs.contains("job_deferred_$id") &&
            !prefs.edit().remove("job_deferred_$id").commit()){
            update(id,"FAILED: Could not claim the queued selection. Resume to retry.")
            return false
        }
        if(!inFlight.add(id))return false
        stopRequests.remove(id)
        val worker=thread(start=false,name="asterion-torrent-$id"){
            var admittedNative=false
            try {
                val admitted=TorrentSafetyGate.begin(applicationContext)
                if(!admitted.allowed)throw java.io.IOException(admitted.reason)
                admittedNative=true
                TorrentWorkLease.run(this,id){transfer(id,folder,indices)}
                // A completed transfer is QUARANTINED until an actual scanner
                // clears it. Keep its selected file indices and target
                // category for the later authorized scan/release workflow.
                getSharedPreferences("torrent_transfers",MODE_PRIVATE).edit()
                    .remove("job_paused_$id").apply()
            }catch(e:Throwable){
                if(e is VirtualMachineError || e is ThreadDeath)throw e
                if(TorrentTransfers.isMarkedCancelled(this,id)){
                    update(id,"Cancelled · selected torrent removed from queue; "+
                        "private pieces retained for explicit security review")
                }else if(e is InterruptedException || stopRequests.contains(id))
                    update(id,"Paused · original pieces preserved; resume to continue")
                else if(e is java.io.IOException &&
                    e.message.orEmpty().contains("torrent stalled"))
                    update(id,"STALLED: "+e.message+" · Resume keeps verified pieces")
                else
                    update(id,"FAILED: "+(e.message?:e.javaClass.simpleName))
            }finally {
                nativeCleanup.incrementAndGet()
                try{
                    workers.remove(id)
                    inFlight.remove(id)
                    if(inFlight.isEmpty() && metadataWorkers.isEmpty() &&
                        exportWorkers.isEmpty()){
                        // JNI shutdown may block. Keep the cleanup lease so
                        // another command cannot mistake the process for idle.
                        runCatching{
                            TorrentServiceLifetimePolicy.completeNativeRequest(
                                {TorrentTransfers.stopSessionWhenIdle()},
                                {if(admittedNative)TorrentSafetyGate.finished(applicationContext)})
                        }
                            .onFailure{android.util.Log.e("AsterionTorrent",
                                "Native session shutdown failed",it)}
                    }
                }finally{nativeCleanup.decrementAndGet()}
                // Start only a previously selected deferred job, after the
                // last native operation has actually released its session.
                settleAfterWorker()
            }
        }
        workers[id]=worker
        worker.start()
        return true
    }
    /** Reopen only jobs explicitly selected earlier and durably deferred by
     * this very service. This is not unsolicited auto-download discovery.
     */
    @Synchronized private fun restoreDeferredSelections(){
        val prefs=getSharedPreferences("torrent_transfers",MODE_PRIVATE)
        val plan=TorrentDeferredSelection.recovery(prefs.all)
        if(plan.damaged.isNotEmpty()||plan.inactive.isNotEmpty()){
            val repair=prefs.edit()
            for(id in plan.inactive+plan.damaged){
                deferredJobs.remove(id)
                repair.remove("job_deferred_$id")
            }
            // Publish the failure before releasing the slot, so a process
            // stop between those writes cannot leave a phantom queued item.
            // Never replace a live worker's notification or a cancellation.
            for(id in plan.damaged)if(id !in inFlight&&!TorrentTransfers.isMarkedCancelled(this,id))
                TorrentTransfers.record(this,"job_$id",
                    "${id.take(8)} · FAILED: Saved file selection damaged. Select files and destination again.")
            if(!repair.commit())
                android.util.Log.w("TorrentTransfer","Could not persist deferred selection repair")
        }
        plan.ready.forEach{id->if(id !in deferredJobs)deferredJobs.add(id)}
    }
    /** Begin the next owner-selected torrent only after the previous JNI
     * session has fully returned. One native torrent worker at a time remains
     * mandatory. Saved file indices/targets are not reconstructed or guessed.
     */
    @Synchronized private fun startDeferredIfIdle():Boolean {
        if(!TorrentServiceLifetimePolicy.mayStartNative(
                inFlight.size,metadataWorkers.size,exportWorkers.size,nativeCleanup.get()))
            return false
        val prefs=getSharedPreferences("torrent_transfers",MODE_PRIVATE)
        restoreDeferredSelections()
        while(true){
            val id=deferredJobs.poll()?:return false
            if(TorrentTransfers.isMarkedCancelled(this,id) ||
               prefs.getBoolean("job_paused_$id",false)){
                prefs.edit().remove("job_deferred_$id").commit()
                continue
            }
            val snapshot=prefs.all
            if(snapshot["job_deferred_$id"]!=true)continue
            val selected=TorrentDeferredSelection.read(id,snapshot,deferred=true)
            if(selected==null){
                prefs.edit().remove("job_deferred_$id").commit()
                update(id,"FAILED: Review the saved file selection and destination")
                continue
            }
            if(startJob(id,selected.folder,selected.indices))return true
            // A concurrent explicit selection may have taken the native
            // engine first. startJob re-enqueues our exact selection.
            if(inFlight.isNotEmpty() || metadataWorkers.isNotEmpty())return true
        }
    }

    @Suppress("DEPRECATION")
    private fun selectionReply(intent:Intent?):android.os.ResultReceiver? {
        if(intent?.action!=ADD)return null
        return if(Build.VERSION.SDK_INT>=33)
            intent.getParcelableExtra(TorrentMetadataBridge.RECEIVER,android.os.ResultReceiver::class.java)
        else intent.getParcelableExtra<android.os.ResultReceiver>(TorrentMetadataBridge.RECEIVER)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredDirectWorker()){
            stopSelf(startId);return START_NOT_STICKY
        }

        latestStartId=startId
        try { startForeground(NOTIFICATION, notification("Preparing torrent…")) }
        catch(t:Exception){
            android.util.Log.w("AsterionTorrent",
                "Foreground promotion denied; preserving active native workers",t)
            selectionReply(intent)?.send(0,android.os.Bundle().apply{
                putString("error","Foreground transfer was not admitted. Check Android permissions.")
            })
            // A denied fresh foreground start must not launch deferred JNI.
            // Conversely, a denied second command must not kill the first.
            if(TorrentServiceLifetimePolicy.mayStop(
                    inFlight.size,metadataWorkers.size,exportWorkers.size,
                nativeCleanup.get()))
                stopSelfResult(startId)
            return START_NOT_STICKY
        }
        // A process restart must not drop owner-selected jobs which were
        // deferred while a metadata/transfer JNI session was unwinding.
        restoreDeferredSelections()
        if(intent?.action==EXPORT){
            val target=intent.getStringExtra("job").orEmpty()
            if(!target.matches(Regex("[a-f0-9]{24}"))){
                stopIfIdle(startId)
                return START_NOT_STICKY
            }
            // Export never initializes libtorrent, but simultaneous disk
            // copies and native peer traffic could again overload this phone.
            if(!TorrentServiceLifetimePolicy.mayStartNative(
                    inFlight.size,metadataWorkers.size,exportWorkers.size,nativeCleanup.get())){
                Toast.makeText(this,"Export not started. Retry after the active job finishes.",
                    Toast.LENGTH_LONG).show()
                stopIfIdle(startId)
                return START_NOT_STICKY
            }
            val confirmation=intent.getStringExtra("release")
            if(confirmation==null||!confirmation.matches(Regex("[a-f0-9]{64}"))){
                stopIfIdle(startId);return START_NOT_STICKY
            }
            val worker=thread(start=false,name="asterion-torrent-export"){
                var accepted=false
                try{
                    TorrentWorkLease.run(applicationContext,target){
                        val total=TorrentVerifiedExport.publish(
                            applicationContext,target,confirmation){done,count->
                            accepted=true
                            update(target,"QUARANTINED · Exporting verified file $done/$count")
                        }
                        update(target,
                            "EXPORTED · $total selected originals saved to Downloads")
                    }
                }catch(t:Throwable){
                    if(t is VirtualMachineError || t is ThreadDeath)throw t
                    // A stale dialog must never relabel a replacement transfer.
                    if(accepted)update(target,"QUARANTINED · Export stopped: "+
                        (t.message?:t.javaClass.simpleName).take(130))
                    else android.os.Handler(mainLooper).post{
                        Toast.makeText(applicationContext,
                            "File selection changed or unavailable. Review Downloads before exporting.",
                            Toast.LENGTH_LONG).show()
                    }
                }finally{
                    exportWorkers.remove(Thread.currentThread())
                    settleAfterWorker()
                }
            }
            exportWorkers.add(worker)
            worker.start()
            return START_NOT_STICKY
        }
        // Cancellation is never a fresh native libtorrent request. It MUST
        // remain available even after an Android OOM/quarantine incident.
        if(intent?.action!=PAUSE && intent?.action!=CANCEL){
            val admitted=runCatching {
                if(intent?.getBooleanExtra(OWNER_REVIEWED_RETRY,false)==true)
                    TorrentSafetyGate.ownerReviewedRetry(applicationContext)
                else TorrentSafetyGate.assess(applicationContext)
            }.getOrElse {
                TorrentSafetyGate.Admission(false,
                    "Torrent recovery unavailable: "+
                    (it.message?:it.javaClass.simpleName))
            }
            if(!admitted.allowed){
                @Suppress("DEPRECATION")
                val receiver=if(Build.VERSION.SDK_INT>=33)
                    intent?.getParcelableExtra(
                        TorrentMetadataBridge.RECEIVER,
                        android.os.ResultReceiver::class.java)
                else intent?.getParcelableExtra<android.os.ResultReceiver>(
                    TorrentMetadataBridge.RECEIVER)
                receiver?.send(0,android.os.Bundle().apply{
                    putString("error",admitted.reason)
                })
                if(intent?.action!=ADD)intent?.getStringExtra("job")
                    ?.takeIf{it.matches(Regex("[a-f0-9]{24}"))}
                    ?.let{update(it,"Paused · "+admitted.reason)}
                stopIfIdle(startId)
                return START_NOT_STICKY
            }
        }
        if(intent?.action==PREPARE_MAGNET || intent?.action==PREPARE_DESCRIPTOR){
            val action=intent.action.orEmpty()
            val chosen=intent.getStringExtra("folder").orEmpty()
            @Suppress("DEPRECATION")
            val receiver=if(Build.VERSION.SDK_INT>=33)
                intent.getParcelableExtra(TorrentMetadataBridge.RECEIVER,
                    android.os.ResultReceiver::class.java)
                else intent.getParcelableExtra<android.os.ResultReceiver>(
                    TorrentMetadataBridge.RECEIVER)
            if(!TorrentServiceLifetimePolicy.mayStartNative(
                    inFlight.size,metadataWorkers.size,exportWorkers.size,nativeCleanup.get())){
                receiver?.send(0,android.os.Bundle().apply{
                    putString("error","Native torrent worker already busy; "+
                        "no parallel metadata JNI will be started")
                })
                stopIfIdle(startId)
                return START_NOT_STICKY
            }
            val worker=thread(start=false,name="asterion-torrent-metadata"){
                var admittedNative=false
                try{
                    val admitted=TorrentSafetyGate.begin(applicationContext)
                    if(!admitted.allowed)
                        throw java.io.IOException(admitted.reason)
                    admittedNative=true
                    val hash=TorrentMetadataBridge.prepareInTorrentProcess(
                        applicationContext,action,intent,chosen)
                    receiver?.send(1,android.os.Bundle().apply{putString("job",hash)})
                }catch(t:Throwable){
                    if(t is VirtualMachineError || t is ThreadDeath)throw t
                    receiver?.send(0,android.os.Bundle().apply{
                        putString("error",t.message?:t.javaClass.simpleName)})
                }finally{
                    nativeCleanup.incrementAndGet()
                    try{
                        metadataWorkers.remove(Thread.currentThread())
                        if(metadataWorkers.isEmpty() && inFlight.isEmpty() &&
                            exportWorkers.isEmpty()){
                            runCatching{
                                TorrentServiceLifetimePolicy.completeNativeRequest(
                                    {TorrentTransfers.stopSessionWhenIdle()},
                                    {if(admittedNative)TorrentSafetyGate.finished(applicationContext)})
                            }
                                .onFailure{android.util.Log.e("AsterionTorrent",
                                    "Native session shutdown failed",it)}
                        }
                    }finally{nativeCleanup.decrementAndGet()}
                    // The selected transfer may have arrived during metadata
                    // cleanup. Re-arm only AFTER the old JNI session stopped.
                    settleAfterWorker()
                }
            }
            metadataWorkers.add(worker)
            worker.start()
            return START_NOT_STICKY
        }
        val id=intent?.getStringExtra("job")
        if(id.isNullOrBlank()){
            stopIfIdle(startId)
            return START_NOT_STICKY
        }
        val prefs=getSharedPreferences("torrent_transfers",MODE_PRIVATE)
        if(!id.matches(Regex("[a-f0-9]{24}"))){
            stopIfIdle(startId)
            return START_NOT_STICKY
        }
        when(intent.action){
            CANCEL->{
                deferredJobs.remove(id)
                prefs.edit().remove("job_deferred_$id").commit()
                // Do not unload the native engine on the UI process or erase
                // resumable quarantine pieces while its writer is active.
                // This durable tombstone blocks later automatic RESUME/ADD.
                TorrentTransfers.markCancelled(this,id)
                stopRequests.add(id)
                paused.add(id)
                workers[id]?.interrupt()
                update(id,"Cancelled · selected torrent removed from queue; "+
                    "private pieces retained for explicit security review")
                stopIfIdle(startId)
                return START_NOT_STICKY
            }
            PAUSE->{
                deferredJobs.remove(id)
                prefs.edit().remove("job_deferred_$id").commit()
                paused.add(id)
                prefs.edit().putBoolean("job_paused_$id",true).apply()
                update(id,"Paused")
                stopIfIdle(startId)
                return START_NOT_STICKY
            }
            RESUME->{
                if(TorrentTransfers.isMarkedCancelled(this,id)){
                    update(id,"Cancelled · select torrent again to restart")
                    stopIfIdle(startId)
                    return START_NOT_STICKY
                }
                val selected=TorrentDeferredSelection.read(id,prefs.all,deferred=false)
                if(selected==null){
                    update(id,"FAILED: Review the saved file selection and destination")
                }else if(!prefs.edit().putBoolean("job_paused_$id",false).commit()){
                    update(id,"Paused · Could not persist resume; try again")
                }else{
                    paused.remove(id)
                    if(!inFlight.contains(id))startJob(id,selected.folder,selected.indices)
                    else update(id,"Resuming")
                }
                stopIfIdle(startId)
                return START_NOT_STICKY
            }
            ADD->{
                val reply=selectionReply(intent)
                try{
                    // Read the exact chooser proposal in this process. A
                    // duplicate ADD cannot rewrite the files of an active
                    // transfer, deferred request or concurrent export.
                    val choice=TorrentPendingChoice.read(this,id)
                    choice.requireAdmission(id,intent.getStringExtra("choice"),
                        TorrentTransfers.cancellationStamp(this,id),
                        id in inFlight || id in deferredJobs || exportWorkers.isNotEmpty() ||
                            prefs.getBoolean("job_deferred_$id",false))
                    // Keep the durable discard marker in place until the
                    // exact replacement selection has actually committed.
                    check(prefs.edit()
                        .putString("job_folder_$id",choice.folder)
                        .putString("job_indices_$id",choice.indices)
                        .putBoolean("job_paused_$id",false)
                        .remove("job_cancelled_$id")
                        .commit() &&
                        prefs.getString("job_folder_$id",null)==choice.folder &&
                        prefs.getString("job_indices_$id",null)==choice.indices &&
                        !prefs.getBoolean("job_paused_$id",true)){
                        "No worker started. Could not retain this file choice."
                    }
                    check(TorrentTransfers.clearCancellationForExplicitSelection(this,choice) &&
                        !TorrentTransfers.isMarkedCancelled(this,id)){
                        "Cancellation changed; review the selection again"
                    }
                    stopRequests.remove(id)
                    paused.remove(id)
                    update(id,"QUEUED · ${choice.chosen.size} selected files awaiting verification")
                    val running=startJob(id,choice.folder,choice.indices)
                    check(running || (id in deferredJobs && prefs.getBoolean("job_deferred_$id",false))){
                        "No worker admission confirmed. Check Downloads."
                    }
                    reply?.send(1,android.os.Bundle().apply{
                        putString("job",id);putString("choice",choice.token())
                        putBoolean("deferred",!running)
                    })
                }catch(e:Exception){
                    reply?.send(0,android.os.Bundle().apply{
                        putString("error",(e.message?:"Cannot admit this selection").take(200))
                    })
                }
                stopIfIdle(startId)
                return START_NOT_STICKY
            }
        }
        stopIfIdle(startId)
        return START_NOT_STICKY
    }
    /** Android 15+ expires dataSync foreground time. Unlike a redelivered
     * service intent, this leaves a durable resumable job without crashing
     * the main app or immediately restarting the same native operation.
     */
    override fun onTimeout(startId:Int,fgsType:Int) {
        val prefs=getSharedPreferences("torrent_transfers",MODE_PRIVATE)
        metadataWorkers.toList().forEach{it.interrupt()}
        exportWorkers.toList().forEach{it.interrupt()}
        for(id in inFlight){
            stopRequests.add(id)
            paused.add(id)
            prefs.edit().putBoolean("job_paused_$id",true).apply()
            workers[id]?.interrupt()
            update(id,"Paused by Android · resume torrent to continue")
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() {
        destroyed=true
        metadataWorkers.toList().forEach{it.interrupt()}
        exportWorkers.toList().forEach{it.interrupt()}
        for(id in inFlight){
            stopRequests.add(id)
            workers[id]?.interrupt()
        }
        super.onDestroy()
    }

    private fun update(id: String, state: String, progress: Int? = null) {
        TorrentTransfers.record(this, "job_$id", "${id.take(8)} · $state")
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION, notification(state, progress))
    }
    private fun transfer(id: String, folder: String, encoded: String) {
        if(TorrentTransfers.isMarkedCancelled(this,id))
            throw InterruptedException("Torrent was discarded before native transfer")
        val descriptor = File(File(filesDir, "torrent-jobs"), "$id.torrent")
        require(descriptor.isFile) { "Torrent metadata missing" }
        require(descriptor.length()>=33L && TorrentDescriptorBudget.allows(descriptor.length())){"Invalid torrent descriptor size"}
        val descriptorBytes=descriptor.readBytes()
        val descriptorId=MessageDigest.getInstance("SHA-256")
            .digest(descriptorBytes).take(12).joinToString(""){"%02x".format(it)}
        require(descriptorId==id){"Torrent descriptor identity mismatch"}
        val manifest=BencodedTorrentManifest.parse(descriptorBytes)
        val info = TorrentInfo(descriptorBytes)
        require(info.isValid() && info.numFiles()==manifest.files.size) { "Torrent is invalid" }
        val nativeFiles=info.files()
        require(manifest.files.indices.all{i->
            manifest.files[i].path==nativeFiles.filePath(i) &&
                manifest.files[i].size==nativeFiles.fileSize(i)
        }){"Native file selection differs from the authenticated descriptor"}
        val selected=encoded.split(',').map{
            it.toIntOrNull()?:error("Invalid selected file index")
        }.toSet()
        require(selected.isNotEmpty() && selected.all { it in 0 until info.numFiles() }) {
            "Invalid selected file indices"
        }
        val priorities = Array(info.numFiles()) {
            if (it in selected) Priority.DEFAULT else Priority.IGNORE
        }
        // ALL untrusted torrent payloads remain in private durable storage.
        // BitTorrent piece hashes only verify integrity, never malware safety.
        // No file is published to public Downloads without an independent
        // trusted malware verdict. Existing partials remain resumable here.
        val storage = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: filesDir
        val destination = File(storage, "torrent-data/$id").apply { mkdirs() }
        val files = info.files()
        selected.forEach { index ->
            val candidate = File(destination, files.filePath(index)).canonicalFile
            require(candidate.path.startsWith(destination.canonicalPath + File.separator)) {
                "Unsafe torrent path"
            }
        }
        val session = TorrentTransfers.session(this)
        session.download(info, destination, null, priorities, null, torrent_flags_t())
        var handle = session.find(info.infoHash())
        var attempt = 0
        while (handle == null && attempt++ < 100) {
            TorrentTransfers.checkRoute(this)
            Thread.sleep(300)
            handle = session.find(info.infoHash())
        }
        require(handle != null && handle.isValid()) { "Torrent engine did not accept descriptor" }
        // libtorrent4j SessionManager.download() returns early for an existing
        // info hash and changes priorities but DOES NOT resume a paused handle.
        // Previously our RESUME/ADD path could reconnect peers indefinitely
        // without requesting another piece. Explicitly reactivate the real
        // handle after restoring the user's file selection.
        TorrentTransfers.checkRoute(this)
        if(session.isPaused)session.resume()
        handle.resume()
        var progressClock=TorrentPeerDiagnostics.ProgressClock(
            0L,android.os.SystemClock.elapsedRealtime())
        while (true) {
            TorrentTransfers.checkRoute(this)
            if(stopRequests.contains(id) || Thread.currentThread().isInterrupted ||
                TorrentTransfers.isMarkedCancelled(this,id))
                throw InterruptedException("Torrent transfer stopped; pieces retained")
            if (paused.contains(id)) {
                handle.pause()
                update(id, "Paused")
                while (paused.contains(id)) {
                    TorrentTransfers.checkRoute(this)
                    if(stopRequests.contains(id) || Thread.currentThread().isInterrupted ||
                        TorrentTransfers.isMarkedCancelled(this,id))
                        throw InterruptedException("Torrent paused or discarded")
                    Thread.sleep(500)
                }
                TorrentTransfers.checkRoute(this)
                handle.resume()
                progressClock=progressClock.resume(android.os.SystemClock.elapsedRealtime())
            }
            val status = handle.status()
            val currentProgress=status.progress()
            val checkedBytes=status.totalWantedDone().coerceAtLeast(0L)
            val wantedBytes=status.totalWanted().coerceAtLeast(0L)
            val checking=status.state().toString().contains("checking",ignoreCase=true)
            val now=android.os.SystemClock.elapsedRealtime()
            progressClock=progressClock.observe(now,checkedBytes,checking)
            val connected=status.numPeers().coerceAtLeast(0)
            val seeds=status.numSeeds().coerceIn(0,connected)
            val leechers=(connected-seeds).coerceAtLeast(0)
            val idle=progressClock.idle(now)
            if(!checking && !status.isFinished() &&
                TorrentPeerDiagnostics.shouldReannounce(
                    idle,seeds,progressClock.reannounced)){
                // Reannounce only once per 2-minute stall, respecting the
                // tracker's own min_interval. Discover new seeders without
                // discarding verified pieces or restarting the torrent.
                handle.forceReannounce(0,-1)
                progressClock=progressClock.copy(reannounced=true)
            }
            // Connected peers are not necessarily seeders; a swarm can have
            // many leechers and still lack the pieces we need. Expose both.
            // Preserve all previously verified pieces on a stalled transfer.
            if(!checking && !status.isFinished() && connected==0 && idle>=5L*60_000L)
                throw java.io.IOException(
                    "No connected peers for five minutes; torrent stalled; partials quarantined")
            if(!checking && !status.isFinished() && connected>0 && idle>=7L*60_000L)
                throw java.io.IOException(
                    "Connected to $connected peers ($seeds seeders, $leechers leechers) "+
                    "but no verified piece advanced for seven minutes; "+
                    "torrent stalled; partials quarantined")
            TorrentTransfers.recordMetrics(this,id,checkedBytes,wantedBytes,
                status.downloadPayloadRate().toLong().coerceAtLeast(0L),
                connected)
            val percent = (currentProgress * 100).toInt().coerceIn(0, 100)
            val speed=status.downloadPayloadRate().coerceAtLeast(0)/1024
            val detail=TorrentPeerDiagnostics.describe(
                percent,speed.toLong(),connected,seeds,if(checking)0L else idle,
                checkedBytes,wantedBytes,speed.toLong())
            update(id,TorrentTransfers.progressText(info.name(),detail),percent)
            if(status.isFinished()&&!checking){
                // End peer traffic now, not after a potentially long local hash
                // and quarantine review. Normal native shutdown still follows.
                handle.pause()
                session.pause()
                break
            }
            Thread.sleep(2000)
        }
        // Finish BitTorrent integrity verification, then enforce private
        // quarantine. An untrusted payload must NEVER become a publicly
        // accessible Downloads/ file merely because its pieces match hashes.
        update(id,"Verifying selected files in private quarantine…",100)
        var checked=0
        val findings=ArrayList<String>()
        val hashes=ArrayList<String>()
        fun stillReviewing(){
            if(stopRequests.contains(id)||Thread.currentThread().isInterrupted||
                paused.contains(id)||TorrentTransfers.isMarkedCancelled(this,id))
                throw InterruptedException("Torrent review interrupted; pieces quarantined")
        }
        for(index in selected.sorted()){
            if(stopRequests.contains(id)||Thread.currentThread().isInterrupted ||
                TorrentTransfers.isMarkedCancelled(this,id))
                throw InterruptedException("Torrent review interrupted; pieces quarantined")
            val path=files.filePath(index)
            val source=File(destination,path).canonicalFile
            require(source.path.startsWith(destination.canonicalPath+File.separator) &&
                source.isFile){"Quarantine file missing or unsafe: $path"}
            require(source.length()==files.fileSize(index)){
                "Quarantine file length mismatch: $path"
            }
            val review=TorrentQuarantineGate.preliminaryReview(source,path)
            findings+=path+" | "+review
            hashes+=TorrentRelease.digest(source,::stillReviewing)
            check(source.length()==files.fileSize(index)){"Quarantine source changed"}
            checked++
            update(id,"Private quarantine · reviewed $checked/${selected.size}",100)
        }
        val report=File(File(filesDir,"torrent-jobs"),"$id.security-review.txt")
        val temp=File(report.parentFile,"$id.security-review.tmp")
        temp.writeText("UNTRUSTED - NOT CLEARED FOR RELEASE\n"+
            "BitTorrent verification only; no certified malware scan completed.\n"+
            findings.joinToString("\n"))
        check(temp.renameTo(report) || run{
            report.delete();temp.renameTo(report)
        }){"Cannot persist quarantine review"}
        val proof=TorrentRelease(java.util.UUID.randomUUID().toString(),TorrentRelease.digest(descriptorBytes),
            TorrentRelease.digest(report,::stillReviewing),folder,encoded,hashes)
        stillReviewing()
        TorrentRelease.retain(this,id,proof)
        stillReviewing()
        // The review is not malware clearance. Only the owner's separate
        // confirmation may publish these exact still-matching bytes.
        update(id,"QUARANTINED · $checked files retained privately; malware scan required",100)

    }
}
