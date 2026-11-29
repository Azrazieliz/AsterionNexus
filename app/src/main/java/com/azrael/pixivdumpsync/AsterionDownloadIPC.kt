package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Build
import android.os.Environment
import com.azrael.galleryflow.SiteSession
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine
import java.security.MessageDigest
import kotlin.concurrent.thread

/** Certificate-and-consent protected IPC for independently signed Asterion applications.
 * ACTION_REQUEST extras: url (HTTPS), category, name (optional).
 * ACTION_RESULT extras: request_id, state; states QUEUED/COMPLETED/NEEDS_AUTH/ERROR.
 * No sensitive URL is broadcast, logged, or stored in plaintext.
 */
object AsterionDownloadIPC {
    const val ACTION_REQUEST="com.azrael.pixivdumpsync.action.DOWNLOAD_REQUEST"
    const val ACTION_RESULT="com.azrael.pixivdumpsync.action.DOWNLOAD_RESULT"
    const val EXTRA_URL="url"
    const val EXTRA_CATEGORY="category"
    const val EXTRA_NAME="name"
    const val EXTRA_REQUEST_ID="request_id"
    const val EXTRA_STATE="state"
    const val PERMISSION="com.azrael.pixivdumpsync.permission.REQUEST_ASTERION_DOWNLOAD"
    val categories=setOf("ASSETS","ARTWORK","VIDEOS","BOOKS","COMICS","GAMES","KOIKATSU")
    private fun hex(value:ByteArray)=value.joinToString(""){"%02x".format(it)}
    fun identifier(url:String,category:String,sender:String=""):String=hex(
        MessageDigest.getInstance("SHA-256")
            .digest((category+"|"+sender+"|"+SearchRanking.canonicalKey(url))
                .toByteArray(Charsets.UTF_8)))
}
data class InterAppRequest(val id:String,val url:String,val category:String,
    val name:String,val sender:String,val attempts:Int)
class InterAppDownloadDb(context:Context):
    SQLiteOpenHelper(context,"asterion_interapp_downloads.sqlite",null,4){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE requests(
            id TEXT PRIMARY KEY,secret TEXT NOT NULL,
            category TEXT NOT NULL,name TEXT NOT NULL,sender TEXT NOT NULL,
            state TEXT NOT NULL DEFAULT 'PENDING',attempts INTEGER NOT NULL DEFAULT 0,
            retry_after INTEGER NOT NULL DEFAULT 0,last_update INTEGER NOT NULL,
            message TEXT,download_id INTEGER NOT NULL DEFAULT 0,
            video_transfer_secret TEXT,cloud_original_id TEXT)""")
    }
    override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int){
        if(a<2)db.execSQL(
            "ALTER TABLE requests ADD COLUMN download_id INTEGER NOT NULL DEFAULT 0")
        if(a<3)db.execSQL(
            "ALTER TABLE requests ADD COLUMN video_transfer_secret TEXT")
        if(a<4)db.execSQL(
            "ALTER TABLE requests ADD COLUMN cloud_original_id TEXT")
    }
    fun attachTransfer(id:String,downloadId:Long){
        val cv=ContentValues().apply{put("download_id",downloadId)}
        writableDatabase.update("requests",cv,"id=? AND state IN ('PENDING','RETRY')",arrayOf(id))
    }
    fun attachCloud(id:String,originalId:String){
        require(originalId.matches(Regex("[0-9a-f]{64}")))
        writableDatabase.update("requests",ContentValues().apply{
            put("cloud_original_id",originalId)
        },"id=? AND state IN ('PENDING','RETRY')",arrayOf(id))
    }
    data class CloudTransfer(val requestId:String,val originalId:String,
                             val sender:String)
    fun inFlightCloud(limit:Int=500):List<CloudTransfer>{
        val results=ArrayList<CloudTransfer>()
        readableDatabase.rawQuery(
            "SELECT id,cloud_original_id,sender FROM requests WHERE "+
                "state='QUEUED' AND cloud_original_id IS NOT NULL LIMIT ?",
            arrayOf(limit.coerceIn(1,1000).toString())).use{c->
            while(c.moveToNext())results+=CloudTransfer(
                c.getString(0),c.getString(1),c.getString(2))
        }
        return results
    }
    fun attachVideo(id:String,url:String){
        val cv=ContentValues().apply{
            put("video_transfer_secret",DirectRetryVault.protect(url))
        }
        writableDatabase.update("requests",cv,"id=? AND state IN ('PENDING','RETRY')",
            arrayOf(id))
    }
    data class VideoTransfer(val requestId:String,val url:String,val sender:String)
    fun inFlightVideos(limit:Int=500):List<VideoTransfer>{
        val results=ArrayList<VideoTransfer>()
        readableDatabase.rawQuery(
            "SELECT id,video_transfer_secret,sender FROM requests WHERE "+
                "state='QUEUED' AND category='VIDEOS' AND "+
                "video_transfer_secret IS NOT NULL ORDER BY last_update ASC LIMIT ?",
            arrayOf(limit.coerceIn(1,1000).toString())
        ).use{c->
            while(c.moveToNext()){
                val original=runCatching{DirectRetryVault.reveal(c.getString(1))}
                    .getOrNull()?:continue
                results+=VideoTransfer(c.getString(0),original,c.getString(2))
            }
        }
        return results
    }
    data class Transfer(val requestId:String,val downloadId:Long,val sender:String)
    fun inFlight(limit:Int=500):List<Transfer>{
        val result=ArrayList<Transfer>()
        readableDatabase.rawQuery(
            "SELECT id,download_id,sender FROM requests "+
                "WHERE state='QUEUED' AND download_id>0 ORDER BY last_update ASC LIMIT ?",
            arrayOf(limit.coerceIn(1,1000).toString())
        ).use{c->
            while(c.moveToNext())result+=Transfer(c.getString(0),c.getLong(1),c.getString(2))
        }
        return result
    }
    @Synchronized fun enqueue(url:String,category:String,name:String,sender:String,
                              approved:Boolean=true):String{
        require(AsterionDownloadIPC.categories.contains(category)){"Unknown content category"}
        require(url.startsWith("https://") && SearchRanking.validUrl(url)){
            "Only verified HTTPS originals or creator pages are accepted"
        }
        val peer=sender.take(120)
        // Each sending package owns its request state and result notifications.
        val id=AsterionDownloadIPC.identifier(url,category,peer)
        val nextState=if(approved)"PENDING" else "WAITING_APPROVAL"
        val cv=ContentValues().apply{
            put("id",id);put("secret",DirectRetryVault.protect(url))
            put("category",category);put("name",name.take(140))
            put("sender",peer);put("last_update",System.currentTimeMillis())
            put("state",nextState)
        }
        val db=writableDatabase
        val inserted=db.insertWithOnConflict("requests",null,cv,
            SQLiteDatabase.CONFLICT_IGNORE)
        if(inserted==-1L) {
            // A second request after login or a failed transfer must be actionable.
            // Completed/active transfers are never reset or downloaded twice.
            val retry=ContentValues(cv).apply{
                remove("id")
                put("attempts",0);put("retry_after",0);put("download_id",0)
                putNull("message");putNull("video_transfer_secret")
                putNull("cloud_original_id")
            }
            db.update("requests",retry,
                "id=? AND state IN ('NEEDS_AUTH','ERROR','WAITING_APPROVAL','CANCELLED')",
                arrayOf(id))
        }
        return id
    }
    fun approve(pkg:String){
        writableDatabase.execSQL(
            "UPDATE requests SET state='PENDING' WHERE sender=? AND state='WAITING_APPROVAL'",
            arrayOf(pkg))
    }
    fun freeze(pkg:String){
        writableDatabase.execSQL(
            "UPDATE requests SET state='WAITING_APPROVAL' "+
                "WHERE sender=? AND state IN ('PENDING','RETRY')",arrayOf(pkg))
    }
    fun pending(limit:Int=4):List<InterAppRequest>{
        val out=ArrayList<InterAppRequest>()
        readableDatabase.rawQuery("""SELECT id,secret,category,name,sender,attempts
            FROM requests WHERE state IN ('PENDING','RETRY') AND retry_after<=?
            ORDER BY last_update ASC LIMIT ?""",
            arrayOf(System.currentTimeMillis().toString(),limit.coerceIn(1,10).toString())
        ).use{cur->
            while(cur.moveToNext()){
                val url=runCatching{DirectRetryVault.reveal(cur.getString(1))}
                    .getOrNull()?:continue
                out+=InterAppRequest(cur.getString(0),url,cur.getString(2),
                    cur.getString(3),cur.getString(4),cur.getInt(5))
            }
        }
        return out
    }
    fun status(id:String,state:String,message:String?=null,attempts:Int=0){
        val cv=ContentValues().apply{
            put("state",state);put("last_update",System.currentTimeMillis())
            put("attempts",attempts)
            if(message==null)putNull("message") else put("message",message.take(170))
            if(state=="RETRY")put("retry_after",System.currentTimeMillis()+
                (30_000L shl attempts.coerceIn(0,7)).coerceAtMost(6*60*60_000L))
        }
        writableDatabase.update("requests",cv,"id=?",arrayOf(id))
    }
    data class Receipt(val state:String,val downloadId:Long,val attempts:Int)
    fun receipt(id:String,sender:String):Receipt? =
        readableDatabase.rawQuery("SELECT state,download_id,attempts FROM requests WHERE id=? AND sender=?",
            arrayOf(id,sender)).use { row ->
            if(row.moveToFirst())Receipt(row.getString(0),row.getLong(1),row.getInt(2)) else null
        }
    fun cancelQueued(id:String,sender:String):Boolean =
        writableDatabase.update("requests",ContentValues().apply{
            put("state","CANCELLED");put("last_update",System.currentTimeMillis())
        },"id=? AND sender=? AND state IN ('PENDING','RETRY','WAITING_APPROVAL')",
            arrayOf(id,sender))==1
    fun summary():Pair<Int,Int>{
        val counts=HashMap<String,Int>()
        readableDatabase.rawQuery("SELECT state,COUNT(*) FROM requests GROUP BY state",null)
            .use{c->while(c.moveToNext())counts[c.getString(0)]=c.getInt(1)}
        return (counts.getOrDefault("PENDING",0)+counts.getOrDefault("RETRY",0)) to
            counts.getOrDefault("NEEDS_AUTH",0)
    }
}
class AsterionDownloadRequestReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action!=AsterionDownloadIPC.ACTION_REQUEST)return
        // Capture the system UID before returning from onReceive; no caller-supplied
        // extras are trusted as identity. Older Android releases must use the
        // existing explicit user-mediated import instead of unverified broadcasts.
        val uid=if(Build.VERSION.SDK_INT>=34)sentFromUid else -1
        val ordered=isOrderedBroadcast
        val pending=goAsync()
        thread(name="asterion-interapp-intake"){
            try{
                val url=intent.getStringExtra(AsterionDownloadIPC.EXTRA_URL).orEmpty()
                val category=intent.getStringExtra(AsterionDownloadIPC.EXTRA_CATEGORY)
                    .orEmpty().uppercase()
                val name=intent.getStringExtra(AsterionDownloadIPC.EXTRA_NAME)
                    .orEmpty()
                val peer=AsterionPeerTrust.verifiedCaller(context,uid)
                    ?:error("Sender was not a verified Asterion app")
                val id=InterAppDownloadDb(context).use{
                    it.enqueue(url,category,name,peer.pkg,peer.approved)
                }
                if(peer.approved)AsterionDownloadWorker.schedule(context)
                if(ordered){
                    pending.setResultCode(android.app.Activity.RESULT_OK)
                    pending.setResultData(id)
                }
            }catch(_:Exception){
                if(ordered)pending.setResultCode(android.app.Activity.RESULT_CANCELED)
            }finally{pending.finish()}
        }
    }
}
object AsterionDownloadWorker {
    private const val PERIODIC=49867
    private const val ONCE=49868
    /** Status is explicit to the verified sender package; URLs and cookies never leave. */
    private fun report(context:Context,requestId:String,sender:String,state:String){
        context.sendBroadcast(Intent(AsterionDownloadIPC.ACTION_RESULT).apply{
            setPackage(sender)
            putExtra(AsterionDownloadIPC.EXTRA_REQUEST_ID,requestId)
            putExtra(AsterionDownloadIPC.EXTRA_STATE,state)
        })
    }
    private fun report(context:Context,item:InterAppRequest,state:String)=
        report(context,item.id,item.sender,state)
    /** Confirm actual DownloadManager completion; QUEUED is never labeled completed. */
    private fun reconcile(context:Context){
        InterAppDownloadDb(context).use{db->
            val jobs=db.inFlight()
            if(jobs.isNotEmpty()){
                val dm=context.getSystemService(DownloadManager::class.java)
                // Multiple Asterion apps may request the same existing transfer.
                val byId=jobs.groupBy{it.downloadId}
                val query=DownloadManager.Query()
                    .setFilterById(*jobs.map{it.downloadId}.toLongArray())
                // A successful OS HTTP job can contain an HTML login page,
                // truncated archive or mismatched file. An inter-app
                // COMPLETED receipt must match the same on-device original
                // validation required by the standalone Download Center.
                val knownFiles=DirectDownloadTracker.states(context,250)
                    .associateBy{it.job.id}
                dm.query(query)?.use{cursor->
                    val idColumn=cursor.getColumnIndex(DownloadManager.COLUMN_ID)
                    val statusColumn=cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    val nameColumn=cursor.getColumnIndex(DownloadManager.COLUMN_TITLE)
                    val totalColumn=cursor.getColumnIndex(
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    if(idColumn>=0 && statusColumn>=0)while(cursor.moveToNext()){
                        val transferId=cursor.getLong(idColumn)
                        val requests=byId[transferId].orEmpty()
                        if(requests.isEmpty())continue
                        val systemStatus=cursor.getInt(statusColumn)
                        if(systemStatus !in setOf(
                                DownloadManager.STATUS_SUCCESSFUL,
                                DownloadManager.STATUS_FAILED))continue
                        val oldReceipt=OriginalReceiptState.get(context,transferId)
                        val selectedName=knownFiles[transferId]?.job?.filename
                            ?.takeIf{it.isNotBlank()}
                            ?:if(nameColumn>=0)cursor.getString(nameColumn)
                                .orEmpty().takeIf{it.isNotBlank()} else null
                        val expectedBytes=if(totalColumn>=0)
                            cursor.getLong(totalColumn) else -1L
                        val check=if(systemStatus==DownloadManager.STATUS_SUCCESSFUL &&
                            selectedName!=null && oldReceipt !in setOf(
                                "INVALID","DISMISSED","STALLED"))
                            OriginalFileReceipt.verify(context,dm,transferId,
                                selectedName,expectedBytes)
                        else null
                        val result=InterAppOriginalCompletionPolicy.resolve(
                            systemStatus,oldReceipt,check?.valid)
                        if(result==null)continue
                        if(systemStatus==DownloadManager.STATUS_SUCCESSFUL &&
                            result=="COMPLETED"){
                            OriginalReceiptState.set(context,transferId,"VERIFIED")
                            CrossSourceDedup(context).use{
                                it.completeById(transferId)
                            }
                        }else if(systemStatus==DownloadManager.STATUS_SUCCESSFUL){
                            OriginalReceiptState.set(context,transferId,"INVALID")
                        }
                        for(job in requests){
                            db.status(job.requestId,result,
                                if(result=="COMPLETED")
                                    "Saved original verified on this device"
                                else if(systemStatus==DownloadManager.STATUS_FAILED)
                                    "DownloadManager reported a failed transfer"
                                else "Original failed format, size or receipt verification")
                            report(context,job.requestId,job.sender,result)
                        }
                    }
                }
            }
            // Cross-app cloud originals are completed ONLY when an actual
            // TeraBox task is linked to a positive-size remote file receipt.
            // No completed state from a task submission or HTTP metadata.
            val cloudJobs=db.inFlightCloud()
            if(cloudJobs.isNotEmpty())TeraBoxRemoteQueue(context).use{cloud->
                for(job in cloudJobs){
                    val remote=cloud.stateForId(job.originalId)
                    val state=when{
                        remote=="VERIFIED" &&
                            cloud.hasVerifiedReceipt(job.originalId)->"COMPLETED"
                        remote=="ERROR" || remote=="CANCELLED"->"ERROR"
                        else->null
                    }?:continue
                    db.status(job.requestId,state,
                        if(state=="COMPLETED")
                            "TeraBox original has verified remote file receipt"
                        else "TeraBox original import was not completed")
                    report(context,job.requestId,job.sender,state)
                }
            }
            // VideoFlow has its own native queue and cannot be checked through
            // DownloadManager. Report completion only after its saved media exists.
            val videoJobs=db.inFlightVideos()
            if(videoJobs.isNotEmpty())VideoDb(context).use{videoDb->
                TeraBoxRemoteQueue(context).use{remote->
                    for(job in videoJobs){
                        val videoState=videoDb.stateForUrl(job.url)
                        val cloudId=videoDb.pendingCloudIdForUrl(job.url)
                        val result=when{
                            cloudId!=null &&
                                remote.hasVerifiedReceipt(cloudId)->"COMPLETED"
                            cloudId!=null && remote.stateForId(cloudId)
                                in setOf("ERROR","CANCELLED")->"ERROR"
                            videoState=="done" &&
                                !NduSettings.cloudOnly(context)->"COMPLETED"
                            videoState=="error"->"ERROR"
                            else->null
                        }?:continue
                        db.status(job.requestId,result,
                            if(result=="COMPLETED")
                                "Verified original at required destination"
                            else "Selected video original not delivered")
                        report(context,job.requestId,job.sender,result)
                    }
                }
            }
        }
    }
    fun ensure(context:Context){
        val service=context.getSystemService(JobScheduler::class.java)
        if(service.allPendingJobs.none{it.id==PERIODIC})
            service.schedule(JobInfo.Builder(PERIODIC,
                ComponentName(context,AsterionDownloadJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true).setPeriodic(15*60_000L).build())
    }
    fun schedule(context:Context){
        context.getSystemService(JobScheduler::class.java)
            .schedule(JobInfo.Builder(ONCE,
                ComponentName(context,AsterionDownloadJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(1000).setOverrideDeadline(60_000L).build())
    }
    private val transferLock=java.util.concurrent.locks.ReentrantLock()
    fun cancelQueued(context:Context,id:String,sender:String):Boolean{
        if(!transferLock.tryLock())return false
        try{return InterAppDownloadDb(context).use{it.cancelQueued(id,sender)}}
        finally{transferLock.unlock()}
    }
    fun run(context:Context){
        if(!transferLock.tryLock())return
        try{runPending(context)}finally{transferLock.unlock()}
    }
    private fun runPending(context:Context){
        if(!AppPower.enabled(context))return
        InterAppDownloadDb(context).use{db->
            for(item in db.pending()){
                try{
                    val hint=when(item.category){
                        "ASSETS"->"ASSETS"
                        "KOIKATSU"->"ARTWORK"
                        "ARTWORK"->"ARTWORK"
                        "VIDEOS"->"VIDEOS"
                        "BOOKS"->"BOOKS"
                        "COMICS"->"COMICS"
                        else->"GAMES"
                    }
                    val original=AuthorizedOriginalResolver.resolve(item.url,hint)
                    if(item.category=="KOIKATSU" &&
                        !original.filename.endsWith(".png",true))
                        error("A Koikatsu character card must be an original PNG")
                    if(item.category=="BOOKS" && original.kind!="epub")
                        error("Books require an original EPUB")
                    if(item.category=="COMICS" &&
                        (original.kind!="archive" ||
                         !original.filename.endsWith(".zip",ignoreCase=true)))
                        error("Comics require the complete original ZIP archive")
                    if(item.category=="VIDEOS"){
                        val queued=VideoDb(context).use{
                            it.addVideo(original.url,item.name.ifBlank{original.filename})
                        }
                        if(queued)runCatching{VideoEngine.launch(context,false)}
                        val accepted=queued || VideoDb(context).use{
                            it.hasVideo(original.url)
                        }
                        require(accepted){"VideoFlow did not accept the download request"}
                        db.attachVideo(item.id,original.url)
                    }else{
                        if(NduSettings.cloudOnly(context)){
                            // A validated cross-app request may never write to
                            // Android Downloads. The cloud reservation is
                            // canonical across sender applications.
                            CloudOriginalRouting.enqueue(context,original.url,
                                item.category,original.filename)
                            db.attachCloud(item.id,
                                TeraBoxRemoteOriginals.identity(original.url))
                            db.status(item.id,"QUEUED",
                                "Waiting for TeraBox verified original")
                            report(context,item,"QUEUED")
                            continue
                        }
                        if(!CrossSourceDedup(context).use{it.reserve(original.url)}){
                            val claim=CrossSourceDedup(context).use{
                                it.claim(original.url)
                            }
                            when{
                                claim?.managerId!=null && claim.managerId>0L->{
                                    db.attachTransfer(item.id,claim.managerId)
                                    db.status(item.id,"QUEUED",
                                        "Already tracked by an existing native transfer")
                                    report(context,item,"QUEUED")
                                }
                                claim?.state=="complete"->{
                                    db.status(item.id,"COMPLETED",
                                        "Original was previously marked complete")
                                    report(context,item,"COMPLETED")
                                }
                                else->{
                                    db.status(item.id,"RETRY",
                                        "Another transfer reservation is still pending",
                                        item.attempts+1)
                                }
                            }
                            continue
                        }
                        val filename=original.filename.take(95)
                        val folder=when(item.category){
                            "KOIKATSU"->"Koikatsu/Cards"
                            "ASSETS"->"Assets";"ARTWORK"->"Images"
                            "BOOKS"->"Books";"COMICS"->"Comics"
                            else->"Games"
                        }
                        try{
                            val dm=context.getSystemService(DownloadManager::class.java)
                            val request=DownloadManager.Request(Uri.parse(original.url)).apply{
                                setTitle(filename)
                                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                                    "AsterionDownloader/"+folder+"/"+filename)
                                setNotificationVisibility(
                                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                SiteSession.cookie(original.url)?.let{
                                    addRequestHeader("Cookie",it)
                                }
                                ResourceDownloads.privacyReferer(original.url,original.referer)
                                    ?.let{addRequestHeader("Referer",it)}
                            }
                            val id=dm.enqueue(request)
                            CrossSourceDedup(context).use{it.attach(original.url,id)}
                            DirectDownloadTracker.record(context,id,filename,folder,original.url)
                            DirectDownloadRetry.remember(context,id,original.url,folder,filename,
                                original.referer)
                            db.attachTransfer(item.id,id)
                        }catch(t:Exception){
                            // A failed enqueue must not leave an unattached claim
                            // blocking all later requests for two hours.
                            val claim=CrossSourceDedup(context).use{
                                it.claim(original.url)
                            }
                            if(claim?.managerId==null)
                                CrossSourceDedup(context).use{it.release(original.url)}
                            throw t
                        }
                    }
                    db.status(item.id,"QUEUED","Accepted by native download engine")
                    report(context,item,"QUEUED")
                }catch(t:Exception){
                    val auth=(t as? OriginalAccessException)?.reason in
                        setOf(OriginalAccessCause.ENTITLEMENT,OriginalAccessCause.SIGN_IN)
                    val state=if(auth)"NEEDS_AUTH"
                        else if(item.attempts>=5)"ERROR" else "RETRY"
                    db.status(item.id,state,t.message?.take(150),item.attempts+1)
                    // The sender must not remain forever at SUBMITTED when authentication
                    // is required or the retry budget has been exhausted.
                    if(state=="NEEDS_AUTH" || state=="ERROR")report(context,item,state)
                }
            }
        }
        // Periodic and immediate jobs both inspect local completion states.
        reconcile(context)
    }
}
class AsterionDownloadJob:JobService(){
    override fun onStartJob(params:JobParameters):Boolean{
        thread(name="asterion-interapp-download-job"){
            try{AsterionDownloadWorker.run(applicationContext)}
            finally{jobFinished(params,false)}
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean=true
}
