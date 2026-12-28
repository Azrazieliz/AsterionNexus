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
import com.azrael.galleryflow.SiteSession
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRecovery
import com.asterion.nexus.NexusDownloadRequirement
import com.asterion.nexus.NexusOriginalStore
import com.asterion.nexus.NexusRegistry
import com.asterion.nexus.NexusSavedOriginal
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
    SQLiteOpenHelper(context,"asterion_interapp_downloads.sqlite",null,8){
    private val bookQueue="state='QUEUED' AND managed_plan IS NOT NULL"
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE requests(
            id TEXT PRIMARY KEY,secret TEXT NOT NULL,
            category TEXT NOT NULL,name TEXT NOT NULL,sender TEXT NOT NULL,
            state TEXT NOT NULL DEFAULT 'PENDING',attempts INTEGER NOT NULL DEFAULT 0,
            retry_after INTEGER NOT NULL DEFAULT 0,last_update INTEGER NOT NULL,
            message TEXT,download_id INTEGER NOT NULL DEFAULT 0,
            video_transfer_secret TEXT,cloud_original_id TEXT,cloud_account_scope TEXT,
            managed_selection TEXT,managed_plan TEXT)""")
        createManagedSelectionIndex(db)
        createManagedBookCursor(db)
        createV11Binding(db)
    }
    private fun createV11Binding(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS v11_requests(
            request_id TEXT NOT NULL, work_id TEXT NOT NULL,
            PRIMARY KEY(request_id,work_id))""")
    }
    internal fun bindV11(item:InterAppRequest,workIds:List<String>):Boolean{
        require(workIds.isNotEmpty())
        val db=writableDatabase
        db.beginTransaction()
        try{
            val changed=db.update("requests",ContentValues().apply{
                put("state","QUEUED");put("message","Accepted by Download");put("last_update",System.currentTimeMillis())
            },"id=? AND sender=? AND state IN ('PENDING','RETRY')",arrayOf(item.id,item.sender))==1
            if(changed)workIds.distinct().forEach{workId->
                db.insertWithOnConflict("v11_requests",null,ContentValues().apply{
                    put("request_id",item.id);put("work_id",workId)
                },SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
            return changed
        }finally{db.endTransaction()}
    }
    internal data class V11Request(val id:String,val sender:String,val works:List<String>)
    internal fun v11Queued():List<V11Request> =
        readableDatabase.rawQuery("""SELECT r.id,r.sender,v.work_id FROM requests r
            JOIN v11_requests v ON v.request_id=r.id WHERE r.state='QUEUED' ORDER BY r.id""",null).use{cursor->
            val result=linkedMapOf<Pair<String,String>,MutableList<String>>()
            while(cursor.moveToNext())result.getOrPut(cursor.getString(0) to cursor.getString(1)){mutableListOf()}.add(cursor.getString(2))
            result.map{(key,ids)->V11Request(key.first,key.second,ids)}
        }
    internal fun completeV11(request:V11Request):Boolean =
        writableDatabase.update("requests",ContentValues().apply{
            put("state","COMPLETED");put("message","Verified originals saved to Library");put("last_update",System.currentTimeMillis())
        },"id=? AND sender=? AND state='QUEUED'",arrayOf(request.id,request.sender))==1
    private fun createManagedBookCursor(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE managed_book_probe(
            slot INTEGER PRIMARY KEY CHECK(slot=1),after_id TEXT NOT NULL,
            upper_id TEXT NOT NULL,generation INTEGER NOT NULL)""")
        db.execSQL("INSERT INTO managed_book_probe(slot,after_id,upper_id,generation) VALUES(1,'','',0)")
        db.execSQL("CREATE INDEX interapp_managed_book_probe_order ON requests(id) WHERE "+bookQueue)
    }
    private fun createManagedSelectionIndex(db:SQLiteDatabase){
        db.execSQL("CREATE UNIQUE INDEX interapp_managed_selection ON requests(managed_selection) "+
            "WHERE managed_selection IS NOT NULL")
    }
    override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int){
        if(a<2)db.execSQL(
            "ALTER TABLE requests ADD COLUMN download_id INTEGER NOT NULL DEFAULT 0")
        if(a<3)db.execSQL(
            "ALTER TABLE requests ADD COLUMN video_transfer_secret TEXT")
        if(a<4)db.execSQL(
            "ALTER TABLE requests ADD COLUMN cloud_original_id TEXT")
        if(a<5)db.execSQL(
            "ALTER TABLE requests ADD COLUMN cloud_account_scope TEXT")
        if(a<6){
            db.execSQL("ALTER TABLE requests ADD COLUMN managed_selection TEXT")
            db.execSQL("ALTER TABLE requests ADD COLUMN managed_plan TEXT")
            createManagedSelectionIndex(db)
        }
        if(a<7)createManagedBookCursor(db)
        if(a<8)createV11Binding(db)
    }
    fun attachTransfer(id:String,downloadId:Long){
        val cv=ContentValues().apply{put("download_id",downloadId)}
        writableDatabase.update("requests",cv,"id=? AND state IN ('PENDING','RETRY')",arrayOf(id))
    }
    internal fun replaceTransfer(previous:Long,current:Long){
        writableDatabase.update("requests",ContentValues().apply{put("download_id",current)},
            "download_id=? AND state IN ('PENDING','RETRY','QUEUED')",arrayOf(previous.toString()))
    }
    /** Set before remote reservation. Restart/retry cannot keep the URL
     * while silently changing the only account whose receipt may answer. */
    fun pinCloud(id:String,originalId:String,accountScope:String){
        require(originalId.matches(Regex("[0-9a-f]{64}"))&&accountScope.isNotBlank())
        val pinned=writableDatabase.update("requests",ContentValues().apply{
            put("cloud_original_id",originalId);put("cloud_account_scope",accountScope)
        },"id=? AND state IN ('PENDING','RETRY') AND "+
            "((cloud_original_id IS NULL AND cloud_account_scope IS NULL) OR "+
                "(cloud_original_id=? AND cloud_account_scope=?))",arrayOf(id,originalId,accountScope))
        if(pinned!=1)throw OriginalAccessException(OriginalAccessCause.SIGN_IN,
            "The original TeraBox account or saved selection changed")
    }
    data class CloudTransfer(val requestId:String,val originalId:String,
                             val sender:String,val accountScope:String)
    fun inFlightCloud(limit:Int=500):List<CloudTransfer>{
        val results=ArrayList<CloudTransfer>()
        readableDatabase.rawQuery(
            "SELECT id,cloud_original_id,sender,cloud_account_scope FROM requests WHERE "+
                "state='QUEUED' AND cloud_original_id IS NOT NULL AND COALESCE(cloud_account_scope,'')<>'' LIMIT ?",
            arrayOf(limit.coerceIn(1,1000).toString())).use{c->
            while(c.moveToNext())results+=CloudTransfer(
                c.getString(0),c.getString(1),c.getString(2),c.getString(3))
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
                "WHERE state='QUEUED' AND download_id>0 AND managed_plan IS NULL "+
                    "ORDER BY last_update ASC LIMIT ?",
            arrayOf(limit.coerceIn(1,1000).toString())
        ).use{c->
            while(c.moveToNext())result+=Transfer(c.getString(0),c.getLong(1),c.getString(2))
        }
        return result
    }
    internal fun finishTransfer(transfer:Transfer,state:String,message:String):Boolean{
        require(state=="COMPLETED"||state=="ERROR")
        val values=ContentValues().apply{
            put("state",state);put("message",message)
            put("last_update",System.currentTimeMillis());put("attempts",0)
        }
        // An Android replacement may have moved this request since the
        // OS query. Only the exact still-queued ID can notify its sender.
        return writableDatabase.update("requests",values,
            "id=? AND sender=? AND state='QUEUED' AND download_id=?",
            arrayOf(transfer.requestId,transfer.sender,transfer.downloadId.toString()))==1
    }
    internal fun rejectUnaccepted(request:InterAppRequest):Boolean{
        val values=ContentValues().apply{
            put("state","ERROR")
            put("message","No new download was accepted for this selected original")
            put("last_update",System.currentTimeMillis())
        }
        // Never attach another selection just because the Android dedup
        // claim matches its source. Existing queued requests are untouched.
        return writableDatabase.update("requests",values,
            "id=? AND sender=? AND state IN ('PENDING','RETRY')",arrayOf(request.id,request.sender))==1
    }
    internal data class ManagedBook(val id:String,val sender:String,val saved:String,val request:DirectRetryVault.Request)
    private fun restoreBook(id:String,sender:String,category:String,selection:String,saved:String):ManagedBook{
        val request=DirectRetryVault.decode(0L,saved)
            ?:throw NexusDownloadBlocked(NexusDownloadRequirement.ANDROID)
        check(category in setOf("BOOKS","COMICS")&&request.staged&&request.interAppBook&&request.folder==category&&
            request.selection==selection&&!request.uploadScope.isNullOrBlank())
        request.origin() // Require the canonical selection identity.
        return ManagedBook(id,sender,saved,request)
    }
    internal fun managedBook(item:InterAppRequest):ManagedBook?=
        readableDatabase.rawQuery("SELECT managed_selection,managed_plan FROM requests WHERE id=? AND sender=?",
            arrayOf(item.id,item.sender)).use{r->
            if(!r.moveToFirst()||r.isNull(1))return@use null
            restoreBook(item.id,item.sender,item.category,r.getString(0),r.getString(1))
        }

    internal fun pinManagedBook(item:InterAppRequest,request:DirectRetryVault.Request):ManagedBook{
        val saved=DirectRetryVault.seal(request)
        val plan=restoreBook(item.id,item.sender,item.category,checkNotNull(request.selection),saved)
        check(writableDatabase.update("requests",ContentValues().apply{
            put("managed_selection",request.selection);put("managed_plan",saved)
        },"id=? AND sender=? AND state IN ('PENDING','RETRY') AND managed_plan IS NULL",
            arrayOf(item.id,item.sender))==1){"Exact book admission changed"}
        return plan
    }

    internal fun currentManagedBook(plan:ManagedBook):Boolean=
        readableDatabase.rawQuery("SELECT 1 FROM requests WHERE "+
            "id=? AND sender=? AND state IN ('PENDING','RETRY') AND managed_plan=?",
            arrayOf(plan.id,plan.sender,plan.saved)).use{it.moveToFirst()}

    // Called only by the sealed Android offer after its exact Android ID
    // and vault/tracker projection are durable. A pending/unreadable plan
    // must not become a new download or attach another same-URL claim.
    internal fun bindManagedBook(request:DirectRetryVault.Request):Transfer?{
        if(!request.interAppBook||request.folder !in setOf("BOOKS","COMICS")||request.selection==null)return null
        val plan=readableDatabase.rawQuery("SELECT id,sender,category,managed_plan FROM requests "+
            "WHERE managed_selection=? AND state IN ('PENDING','RETRY')",arrayOf(request.selection)).use{r->
            if(!r.moveToFirst())return@use null
            restoreBook(r.getString(0),r.getString(1),r.getString(2),request.selection,r.getString(3))
        }?:return null
        require(request.id>0L&&plan.request==request.copy(id=0L))
        val bound=writableDatabase.update("requests",ContentValues().apply{
            put("download_id",request.id);put("state","QUEUED");put("last_update",System.currentTimeMillis())
            put("message","Accepted by native download engine")
        },"id=? AND sender=? AND state IN ('PENDING','RETRY') AND managed_plan=?",
            arrayOf(plan.id,plan.sender,plan.saved))==1
        return if(bound)Transfer(plan.id,request.id,plan.sender)else null
    }

    internal data class BookCursor(val after:String,val upper:String,val generation:Long)
    internal data class BookProbe(val id:String,val plan:ManagedBook?)
    internal data class BookPage(val cursor:BookCursor,val entries:List<BookProbe>)

    private fun bookCursor():BookCursor=readableDatabase.rawQuery(
        "SELECT after_id,upper_id,generation FROM managed_book_probe WHERE slot=1",null).use{row->
        check(row.moveToFirst())
        BookCursor(row.getString(0),row.getString(1),row.getLong(2))
    }

    private fun moveBookCursor(before:BookCursor,after:String,upper:String):BookCursor?{
        val next=BookCursor(after,upper,Math.addExact(before.generation,1L))
        return next.takeIf{
            writableDatabase.update("managed_book_probe",ContentValues().apply{
                put("after_id",after);put("upper_id",upper);put("generation",next.generation)
            },"slot=1 AND generation=?",arrayOf(before.generation.toString()))==1
        }
    }

    internal fun inFlightBooks(limit:Int=500):BookPage?{
        var cursor=bookCursor()
        repeat(2){
            if(cursor.upper.isEmpty()){
                // Freeze the upper key of this pass. New arrivals beyond
                // it cannot postpone wraparound to older unresolved rows.
                val upper=readableDatabase.rawQuery("SELECT id FROM requests WHERE "+bookQueue+
                    " ORDER BY id DESC LIMIT 1",null).use{if(it.moveToFirst())it.getString(0)else null}
                    ?:return null
                cursor=moveBookCursor(cursor,"",upper)?:return null
            }
            val entries=readableDatabase.rawQuery(
                "SELECT id,sender,category,managed_selection,managed_plan FROM requests WHERE "+bookQueue+
                    " AND id>? AND id<=? ORDER BY id ASC LIMIT ?",
                arrayOf(cursor.after,cursor.upper,limit.coerceIn(1,1000).toString())).use{rows->
                buildList{
                    while(rows.moveToNext()){
                        val id=rows.getString(0)
                        val plan=runCatching{restoreBook(id,rows.getString(1),
                            rows.getString(2),rows.getString(3),rows.getString(4))}.getOrNull()
                        // An unreadable plan still occupies its fair slot
                        // this pass. Never edit it or infer a terminal state.
                        add(BookProbe(id,plan))
                    }
                }
            }
            if(entries.isNotEmpty())return BookPage(cursor,entries)
            cursor=moveBookCursor(cursor,"","")?:return null
        }
        return null
    }

    internal fun checkpointBookProbe(cursor:BookCursor,id:String):BookCursor?{
        check(id>cursor.after&&id<=cursor.upper)
        return if(id==cursor.upper)moveBookCursor(cursor,"","")
            else moveBookCursor(cursor,id,cursor.upper)
    }

    internal fun finishBookAttempt(item:InterAppRequest,state:String,message:String?,attempts:Int):Boolean{
        val now=System.currentTimeMillis()
        return writableDatabase.update("requests",ContentValues().apply{
            put("state",state);put("last_update",now);put("attempts",attempts)
            put("message",message?.take(170))
            if(state=="RETRY")put("retry_after",now+(30_000L shl attempts.coerceIn(0,7)).coerceAtMost(6*60*60_000L))
        },"id=? AND sender=? AND state IN ('PENDING','RETRY')",arrayOf(item.id,item.sender))==1
    }

    internal fun completeManagedBook(plan:ManagedBook):Boolean=
        writableDatabase.update("requests",ContentValues().apply{
            put("state","COMPLETED");put("last_update",System.currentTimeMillis())
            put("message","TeraBox book has an exact verified original receipt")
        },"id=? AND sender=? AND state='QUEUED' AND managed_plan=?",
            arrayOf(plan.id,plan.sender,plan.saved))==1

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
            }
            val eligible="id=? AND state IN ('NEEDS_AUTH','ERROR','WAITING_APPROVAL','CANCELLED')"
            db.beginTransactionNonExclusive()
            try{
                // The user explicitly reselected this terminal request.
                // Discard only an unscoped legacy reference, not a real pin.
                db.execSQL("UPDATE requests SET cloud_original_id=NULL,cloud_account_scope=NULL WHERE "+
                    eligible+" AND COALESCE(cloud_account_scope,'')=''",arrayOf(id))
                db.update("requests",retry,eligible,arrayOf(id))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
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

    internal fun publishManagedBookAdmission(context:Context,request:DirectRetryVault.Request){
        if(!request.interAppBook)return
        val row=InterAppDownloadDb(context).use{it.bindManagedBook(request)}?:return
        // Android admission is already durable. A notification failure is
        // not permission to repeat it.
        runCatching{report(context,row.requestId,row.sender,"QUEUED")}
    }

    private fun hasExactBookReceipt(context:Context,plan:InterAppDownloadDb.ManagedBook):Boolean{
        val request=plan.request
        val registry=NexusRegistry(context)
        val category=CloudOriginalRouting.category(request.folder)
        val account=checkNotNull(request.uploadScope)
        val origin=request.origin()
        val item=registry.findSourceIdentity("downloader/"+category,account,origin)?:return false
        val route=registry.galleryRouteForLocation(item.locationId)?:return false
        val mime=if(category=="books")"application/epub+zip" else "application/vnd.comicbook+zip"
        if(item.sourceKind!="downloader/"+category||item.accountKey!=account||item.mime!=mime||
            route.originKey!=NexusOriginalStore.sourceKey(origin)||route.accountScope!=account||
            route.category!=category||request.destination?.let{it!=route.destination}==true||
            route.destination.isBlank()||item.length<=0L)return false
        // Registry staging, a successful Android transport or the same SHA
        // under another account/map cannot complete a cloud-only request.
        return NexusSavedOriginal.registered(context,registry,item,item.sha256,item.length,
            NexusSavedOriginal.Reservation(account,category,route.destination),
            preferLocal=false).state==NexusSavedOriginal.State.CLOUD_RECEIPT
    }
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
                        if(knownFiles[transferId]?.job?.requiresPublication==true ||
                            oldReceipt=="STAGED")continue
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
                            systemStatus,oldReceipt,check)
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
                            if(db.finishTransfer(job,result,
                                if(result=="COMPLETED")
                                    "Saved original verified on this device"
                                else if(systemStatus==DownloadManager.STATUS_FAILED)
                                    "DownloadManager reported a failed transfer"
                                else "Original failed format, size or receipt verification"))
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
                    val remote=cloud.stateForId(job.originalId,job.accountScope)
                    val state=when{
                        remote=="VERIFIED" &&
                            cloud.hasVerifiedReceipt(job.originalId,job.accountScope)->"COMPLETED"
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
            db.inFlightBooks()?.let{page->
                var cursor=page.cursor
                for((index,entry) in page.entries.withIndex()){
                    if(Thread.currentThread().isInterrupted)break
                    val book=entry.plan
                    if(book!=null&&runCatching{hasExactBookReceipt(context,book)}.getOrDefault(false)&&
                        db.completeManagedBook(book))
                        report(context,book.id,book.sender,"COMPLETED")
                    // Bound replay after a killed worker without forcing a
                    // separate durable write for every unresolved receipt.
                    if((index+1)%16==0||index==page.entries.lastIndex)
                        cursor=db.checkpointBookProbe(cursor,entry.id)?:break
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
                            videoState=="done" && videoDb.hasPublishedNexusOriginal(context,job.url)->"COMPLETED"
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
    private fun enqueueManagedBook(context:Context,db:InterAppDownloadDb,item:InterAppRequest){
        check(NduSettings.cloudOnly(context)){"Cloud original route requires cloud-only download mode"}
        check(NduSettings.configured(context)){"Connect TeraBox before queuing a cloud original"}
        val plan=db.managedBook(item)?:run{
            val original=AuthorizedOriginalResolver.resolve(item.url,item.category)
            if(item.category=="BOOKS")require(original.kind=="epub"){"Books require an original EPUB"}
            else require(original.kind=="archive"&&original.filename.endsWith(".zip",ignoreCase=true)){
                "Comics require the complete original ZIP archive"}
            val request=NexusDownloadStaging.prepare(context,original.url,item.category,original.filename,null)
                .copy(interAppBook=true)
            db.pinManagedBook(item,request)
        }
        val accepted=NexusDownloadStaging.submitPrepared(context,plan.request){
            check(db.currentManagedBook(plan)){"Exact book admission changed"}
        }
        if(accepted==null&&db.rejectUnaccepted(item))report(context,item,"ERROR")
        // AndroidTransferAdmission publishes the corresponding QUEUED
        // projection before it retires the sealed offer, including recovery.
    }

    private fun runPending(context:Context){
        if(!AppPower.enabled(context))return
        // New requests enter the same module work catalogue as owner
        // selections. The IPC ledger retains only its authenticated sender
        // and exact work bindings, not a second transfer queue.
        InterAppDownloadDb(context).use{db->
            val power=AppPower.ticket(context)
            for(item in db.pending()){
                if(!AppPower.current(context,power))break
                if(item.sender !in AsterionPeerTrust.approved(context)){
                    db.freeze(item.sender);continue
                }
                try{
                    val module=when(item.category){
                        "ARTWORK","IMAGES"->"Artworks"
                        "COSPLAY","COSPLAYS"->"Cosplays"
                        "ADULT","PORN","VIDEOS"->"Porn"
                        "HENTAI"->"Hentai"
                        "BOOKS","COMICS"->"Books"
                        "GAMES"->"Games"
                        "AUDIO"->"Audio"
                        "ASSETS","KOIKATSU"->"3D Assets"
                        else->error("Unsupported requested media category")
                    }
                    val found=com.asterion.nexus.NexusDownloadV11Runtime.acquire(context,item.url,module,item.name.ifBlank{null}){
                        !AppPower.current(context,power)||item.sender !in AsterionPeerTrust.approved(context)||Thread.currentThread().isInterrupted
                    }
                    val selected=com.asterion.nexus.NexusDownloadV11Store(context).use{store->
                        found.filter{work->store.work(work.id)?.let{it.explicit&&it.completeInventory&&it.members.isNotEmpty()}==true}
                    }
                    if(selected.isEmpty())throw IllegalStateException("The selected source did not establish an exact original inventory")
                    if(db.bindV11(item,selected.map{it.id}))report(context,item,"QUEUED")
                }catch(interrupted:InterruptedException){Thread.currentThread().interrupt();break}
                catch(_:Exception){
                    if(!AppPower.current(context,power))break
                    val state=if(item.attempts>=5)"ERROR" else "RETRY"
                    db.status(item.id,state,"The exact work has not been admitted",item.attempts+1)
                    if(state=="ERROR")report(context,item,state)
                }
            }
            // Only completed exact member receipts establish IPC completion.
            com.asterion.nexus.NexusDownloadV11Store(context).use{store->
                db.v11Queued().forEach{request->
                    if(request.works.isNotEmpty()&&request.works.all{store.status(it).state=="complete"}&&db.completeV11(request))
                        report(context,request.id,request.sender,"COMPLETED")
                }
            }
        }
        // Historical in-flight publisher receipts still finish under their
        // original authority; this pass does not enqueue a donor transfer.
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
