package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.azrael.galleryflow.GalleryDb

/**
 * One shared persistent outbox for Kuroha & Kyora. Downloads are never deleted,
 * nor are credentials stored in this database. Completion requires an exact,
 * account-bound readback receipt. Pause and cancellation retain all evidence.
 */
class NduCloudQueue(context: Context) :
    SQLiteOpenHelper(context,"nocturne_ndus_queue.db",null,8) {
    private val app=context.applicationContext
    data class Job(val category:String,val name:String,val uri:String,
                   val attempts:Int,val state:String,val accountScope:String="",val destination:String?=null,
                   val obligationKey:String="",val destinationFolderId:Long?=null)
    internal data class RetainedPublication(val destination:String,val receiptPath:String,val remote:NduRemoteReceipt)
    data class Status(val pending:Int,val completed:Int,val lastError:String?,
                      val verificationPending:Int=0,val lastVerifiedPath:String?=null)
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE jobs(
            category TEXT NOT NULL,
            name TEXT NOT NULL,
            content_uri TEXT NOT NULL,
            state TEXT NOT NULL DEFAULT 'PENDING',
            attempts INTEGER NOT NULL DEFAULT 0,
            retry_after INTEGER NOT NULL DEFAULT 0,
            last_error TEXT,
            remote_path TEXT,remote_size INTEGER,remote_fs_id INTEGER,
            remote_md5 TEXT,verified_at INTEGER,receipt_path TEXT,
            remote_sha256 TEXT,readback_at INTEGER,
            account_scope TEXT NOT NULL DEFAULT '',
            destination_folder TEXT,
            destination_folder_id INTEGER,
            obligation_key TEXT NOT NULL DEFAULT '',
            PRIMARY KEY(category,content_uri,account_scope,obligation_key)
        )""")
        db.execSQL("CREATE INDEX jobs_scope_state ON jobs(account_scope,state,retry_after)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
        check(oldVersion in 1..7&&newVersion==8){"Unsupported upload ledger migration"}
        if(oldVersion==7){
            // Old paths remain exactly as assigned. Never invent a folder ID.
            db.execSQL("ALTER TABLE jobs ADD COLUMN destination_folder_id INTEGER")
            return
        }
        if(oldVersion==6){
            // Preserve all existing obligation keys, destination pins and
            // receipts. Metadata-only receipts remain history, not byte proof.
            db.execSQL("ALTER TABLE jobs ADD COLUMN remote_sha256 TEXT")
            db.execSQL("ALTER TABLE jobs ADD COLUMN readback_at INTEGER")
            db.execSQL("ALTER TABLE jobs ADD COLUMN destination_folder_id INTEGER")
            db.execSQL("UPDATE jobs SET state='VERIFY_PENDING' WHERE state='VERIFIED' AND ("+invalidReceipt("")+")")
            return
        }
        val columns=mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(jobs)",null).use{c->while(c.moveToNext())columns.add(c.getString(1))}
        db.execSQL("ALTER TABLE jobs RENAME TO jobs_legacy")
        db.execSQL("DROP INDEX IF EXISTS jobs_scope_state")
        onCreate(db)
        val fields=listOf("category","name","content_uri","state","attempts","retry_after","last_error",
            "remote_path","remote_size","remote_fs_id","remote_md5","verified_at","account_scope","destination_folder","receipt_path")
        val select=fields.joinToString(","){name->when{
            name=="state"->"CASE WHEN state='UPLOADED' THEN 'VERIFY_PENDING' ELSE state END"
            name=="account_scope"&&name !in columns->"''"
            name=="receipt_path"&&name !in columns&&"remote_path" in columns->"remote_path"
            name in columns->name
            name in setOf("attempts","retry_after")->"0"
            else->"NULL"
        }}
        // Unscoped legacy rows retain their evidence but are held until ownership is established.
        db.execSQL("INSERT INTO jobs("+fields.joinToString(",")+") SELECT "+select+" FROM jobs_legacy")
        db.execSQL("DROP TABLE jobs_legacy")
        // Keep historical receipts, but do not use incomplete evidence as a
        // new publication acceptance. The normal worker rechecks these rows.
        db.execSQL("UPDATE jobs SET state='VERIFY_PENDING' WHERE state='VERIFIED' AND ("+invalidReceipt("")+")")
    }
    @Synchronized fun enqueue(category:String,name:String,uri:Uri) {
        enqueueScoped(category,name,uri,NduSettings.accountScope(app))
    }
    @Synchronized internal fun enqueueScoped(category:String,name:String,uri:Uri,scope:String,pinnedDestination:String?=null,pinnedFolderId:Long?=null) {
        require(category in setOf("kuroha","kyora","x","comics","videos",
            "books","games","assets","koikatsu","images","torrents","creators","audio","originals"))
        NduTeraboxClient.safeFileName(name)
        require(uri.scheme=="content") { "Only locally owned files may be queued" }
        val destination=pinnedDestination?.let(NduSettings::validateDirectory)
            ?:if(app.packageName.startsWith("com.asterion.nexus"))
                com.asterion.nexus.NexusPublicationFolders.configuredForJob(app,scope,category) else null
        require(pinnedFolderId==null||pinnedFolderId>0&&pinnedDestination!=null&&scope.isNotBlank()){"Exact folder identity requires an account and destination"}
        val obligation=publicationObligation(name,destination,pinnedFolderId)
        val row=ContentValues().apply {
            put("account_scope",scope)
            put("category",category);put("name",name);put("content_uri",uri.toString())
            destination?.let{put("destination_folder",it)}
            pinnedFolderId?.let{put("destination_folder_id",it)}
            put("obligation_key",obligation)
            put("state","PENDING")
        }
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            // Reuse a migrated or not-yet-routed obligation only for the same
            // provider/name/destination. Equal content is not enough.
            // SQLite rawQuery selectionArgs are strings: a null entry is rejected
            // by SQLiteProgram.bindAllArgsAsStrings before SQL is evaluated.
            // Retain the previous SQL semantics without binding a null value.
            val predicate=when{
                pinnedFolderId!=null->" AND destination_folder_id=?"
                destination==null->""
                pinnedDestination!=null->" AND destination_folder=?"
                else->" AND (destination_folder=? OR destination_folder IS NULL)"
            }
            val args=if(destination==null) arrayOf(category,uri.toString(),scope,name)
                else if(pinnedFolderId!=null)arrayOf(category,uri.toString(),scope,name,pinnedFolderId.toString())
                else arrayOf(category,uri.toString(),scope,name,destination)
            val existing=db.rawQuery("SELECT 1 FROM jobs WHERE category=? AND content_uri=? AND account_scope=? AND name=?"+predicate+" LIMIT 1",
                args).use{it.moveToFirst()}
            if(!existing)check(db.insertWithOnConflict("jobs",null,row,SQLiteDatabase.CONFLICT_IGNORE)!=-1L){"Publication obligation was not recorded"}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    companion object {
        internal fun publicationObligation(name:String,destination:String?,folderId:Long?):String {
            require(folderId==null||folderId>0&&destination!=null)
            val key=name+"\n"+destination.orEmpty()+(folderId?.let{"\nfolder-id="+it}.orEmpty())
            return com.asterion.nexus.NexusOriginalStore.sourceKey(key)
        }
    }
    @Synchronized fun nextBatch(limit:Int=100,nexusOnly:Boolean=false):List<Job> =
        nextBatchScoped(NduSettings.accountScope(app),limit,nexusOnly)
    @Synchronized internal fun nextBatchScoped(scope:String,limit:Int,nexusOnly:Boolean):List<Job> {
        if(scope.isBlank())return emptyList()
        val result=mutableListOf<Job>()
        readableDatabase.query("jobs",
            arrayOf("category","name","content_uri","attempts","state","account_scope","destination_folder","obligation_key","destination_folder_id"),
            "state IN ('PENDING','VERIFY_PENDING') AND retry_after<=? AND account_scope=?"+
                (if(nexusOnly)" AND content_uri LIKE 'content://"+app.packageName+".library/original/%'" else ""),
            arrayOf(System.currentTimeMillis().toString(),scope),null,null,
            "CASE WHEN state='VERIFY_PENDING' THEN 0 ELSE 1 END, attempts ASC,category ASC,name ASC",
            limit.coerceIn(1,250).toString()
        ).use { c ->
            while(c.moveToNext()) result+=Job(c.getString(0),c.getString(1),
                c.getString(2),c.getInt(3),c.getString(4),c.getString(5),if(c.isNull(6))null else c.getString(6),c.getString(7),
                if(c.isNull(8))null else c.getLong(8))
        }
        return result
    }
    /** Snapshot the resolved existing folder before uploading. A subsequent
     * account or settings change must not redirect an in-flight job. */
    @Synchronized internal fun pinDestination(job:Job,folder:String):String{
        val path=NduSettings.validateDirectory(folder)
        val args=arrayOf(job.category,job.uri,job.accountScope,job.obligationKey)
        writableDatabase.update("jobs",ContentValues().apply{put("destination_folder",path)},
            "category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND destination_folder IS NULL",args)
        return readableDatabase.rawQuery("SELECT destination_folder FROM jobs WHERE category=? AND content_uri=? AND account_scope=? AND obligation_key=?",args)
            .use{c->check(c.moveToFirst()&&!c.isNull(0)){"Publication destination could not be retained"};c.getString(0)}
    }
    internal fun retainedPublication(job:Job):RetainedPublication?{
        val args=arrayOf(job.category,job.uri,job.accountScope,job.obligationKey)
        return readableDatabase.rawQuery("SELECT destination_folder,receipt_path,remote_path,remote_size,remote_fs_id,remote_md5,verified_at,remote_sha256,readback_at FROM jobs WHERE category=? AND content_uri=? AND account_scope=? AND obligation_key=?",args).use{c->
            if(!c.moveToFirst()||c.isNull(2))return@use null
            val destination=if(c.isNull(0))error("Historical publication has no retained destination") else c.getString(0)
            val receiptPath=if(c.isNull(1))error("Historical publication has no retained receipt path") else c.getString(1)
            require(receiptPath==com.asterion.nexus.NexusCloudOperations.target(destination,NduTeraboxClient.safeFileName(job.name))){"Historical destination binding requires review"}
            val remote=NduRemoteReceipt(c.getString(2),c.getLong(3),c.getLong(4),c.getString(5),c.getLong(6),
                readbackSha256=if(c.isNull(7))null else c.getString(7),readbackAt=c.getLong(8))
            require(remote.hashVerified&&remote.size>0&&remote.fsId>0){"Historical remote identity requires review"}
            RetainedPublication(destination,receiptPath,remote)
        }
    }
    private fun requireOriginalReadback(job:Job,proof:NduRemoteReceipt){
        if(app.packageName.startsWith("com.asterion.nexus")){
            require(proof.fullReadbackVerified){"Complete remote byte readback required"}
            val uri=Uri.parse(job.uri)
            if(uri.authority==app.packageName+".library"){
                require(uri.lastPathSegment==proof.readbackSha256){"Receipt content does not match registered original"}
            }
        }
    }
    /** Reverify the retained exact remote object, including an owner-moved
     * path. Never republish to the old pinned destination on this route. */
    @Synchronized internal fun reverified(job:Job,prior:RetainedPublication,proof:NduRemoteReceipt,allowCompletion:Boolean=true):Boolean{
        requireOriginalReadback(job,proof)
        require(proof.path==prior.remote.path&&proof.fsId==prior.remote.fsId&&proof.size==prior.remote.size&&
            proof.remoteMd5.equals(prior.remote.remoteMd5,true)&&
            (prior.remote.readbackSha256==null||proof.readbackSha256==prior.remote.readbackSha256)){"Retained publication changed"}
        val db=writableDatabase
        val args=arrayOf(job.category,job.uri,job.accountScope,job.obligationKey,prior.destination,prior.receiptPath,
            prior.remote.path,prior.remote.fsId.toString(),prior.remote.size.toString(),prior.remote.remoteMd5.orEmpty())
        val where="category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND destination_folder=? AND receipt_path=? AND remote_path=? AND remote_fs_id=? AND remote_size=? AND remote_md5=?"
        db.beginTransactionNonExclusive()
        try{
            val changed=db.update("jobs",ContentValues().apply{
                put("verified_at",proof.verifiedAt);put("remote_sha256",proof.readbackSha256);put("readback_at",proof.readbackAt);put("retry_after",0L)
            },where,args)
            if(changed!=1)return false
            val accepted=if(allowCompletion)db.update("jobs",ContentValues().apply{put("state","VERIFIED");putNull("last_error")},
                where+" AND state IN ('PENDING','VERIFY_PENDING','VERIFIED')",args)==1
            else{
                db.update("jobs",ContentValues().apply{
                    put("state","VERIFY_PENDING");put("retry_after",System.currentTimeMillis()+30_000L)
                    put("last_error","Publication authorization interrupted; receipt retained")
                },where+" AND state IN ('PENDING','VERIFY_PENDING')",args)
                false
            }
            db.setTransactionSuccessful()
            return accepted
        }finally{db.endTransaction()}
    }
    @JvmOverloads @Synchronized fun completed(job:Job,proof:NduRemoteReceipt,allowCompletion:Boolean=true):Boolean {
        val suffix="/"+NduTeraboxClient.safeFileName(job.name)
        val pinned=readableDatabase.rawQuery("SELECT destination_folder FROM jobs WHERE category=? AND content_uri=? AND account_scope=? AND obligation_key=?",
            arrayOf(job.category,job.uri,job.accountScope,job.obligationKey)).use{c->if(c.moveToFirst()&&!c.isNull(0))c.getString(0)else null}
        require(proof.size>0L && proof.fsId>0L && proof.path.endsWith(suffix) &&
            proof.verifiedAt>0L && proof.hashVerified &&
            (if(app.packageName.startsWith("com.asterion.nexus"))pinned!=null&&proof.path==pinned+suffix else pinned==null||proof.path==pinned+suffix)){
            "Cloud receipt does not match the queued file"
        }
        requireOriginalReadback(job,proof)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
        val changed=db.update("jobs", ContentValues().apply {
            put("remote_path",proof.path);put("remote_size",proof.size)
            put("receipt_path",proof.path)
            put("remote_fs_id",proof.fsId);put("remote_md5",proof.remoteMd5)
            put("verified_at",proof.verifiedAt);put("retry_after",0L)
            if(proof.fullReadbackVerified){put("remote_sha256",proof.readbackSha256);put("readback_at",proof.readbackAt)}
            else{putNull("remote_sha256");putNull("readback_at")}
        },"category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND (remote_fs_id IS NULL OR remote_fs_id<=0 OR (remote_fs_id=? AND remote_path=? AND remote_size=? AND remote_md5=?))",
            arrayOf(job.category,job.uri,job.accountScope,job.obligationKey,proof.fsId.toString(),proof.path,proof.size.toString(),proof.remoteMd5.orEmpty()))
        check(changed==1){"Publication receipt did not match exactly one queued obligation or conflicts with retained evidence"}
        // A late network reply is still useful evidence, but it cannot undo
        // an explicit pause/cancel committed while that request was running.
        val completed=if(allowCompletion)db.update("jobs",ContentValues().apply{
            put("state","VERIFIED");putNull("last_error")
        },"category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND state IN ('PENDING','VERIFY_PENDING','VERIFIED')",
            arrayOf(job.category,job.uri,job.accountScope,job.obligationKey))==1
        else{
            db.update("jobs",ContentValues().apply{
                put("state","VERIFY_PENDING");put("retry_after",System.currentTimeMillis()+30_000L)
                put("last_error","Publication authorization interrupted; receipt retained")
            },"category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND state IN ('PENDING','VERIFY_PENDING')",
                arrayOf(job.category,job.uri,job.accountScope,job.obligationKey))
            false
        }
        db.setTransactionSuccessful()
        return completed
        }finally{db.endTransaction()}
    }
    @Synchronized fun missingRemote(job:Job){
        writableDatabase.update("jobs",ContentValues().apply{
            put("state","PENDING");put("retry_after",System.currentTimeMillis()+1000L)
            put("last_error","Historical cloud copy not found; upload queued")
        },"category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND state='VERIFY_PENDING'",
            arrayOf(job.category,job.uri,job.accountScope,job.obligationKey))
    }
    @JvmOverloads @Synchronized fun failed(job:Job, reason:String,providerRetryAt:Long=0L) {
        val backoff=minOf(6*60*60_000L,60_000L*(1L shl minOf(job.attempts,7)))
        writableDatabase.update("jobs",ContentValues().apply {
            put("attempts",job.attempts+1)
            put("retry_after",maxOf(System.currentTimeMillis()+backoff,providerRetryAt))
            put("last_error",reason.take(180))
        },"category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND state IN ('PENDING','VERIFY_PENDING')",arrayOf(job.category,job.uri,job.accountScope,job.obligationKey))
    }
    /** Re-open only work delayed by account rejection. Never reset a provider
     * throttle, an authorization hold, a pause, cancellation, receipt or pin. */
    internal fun sessionRestored(scope:String):Int{
        require(scope.isNotBlank())
        return writableDatabase.update("jobs",ContentValues().apply{
            put("retry_after",0L);putNull("last_error")
        },"account_scope=? AND state IN ('PENDING','VERIFY_PENDING') AND ("+
            "last_error LIKE 'NDUS is expired or the account is not signed in on %' OR "+
            "last_error LIKE 'TeraBox directory listing error code % (session may have expired)' OR "+
            "last_error LIKE 'TeraBox file metadata error code % (session may have expired)' OR "+
            "last_error LIKE 'TeraBox login error code % (session may have expired)' OR "+
            "last_error='Renew TeraBox access for this destination')",arrayOf(scope))
    }
    internal fun deferSource(job:Job){
        writableDatabase.update("jobs",ContentValues().apply{
            put("retry_after",System.currentTimeMillis()+30_000L)
            put("last_error","Waiting for source authorization")
        },"category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND state IN ('PENDING','VERIFY_PENDING')",
            arrayOf(job.category,job.uri,job.accountScope,job.obligationKey))
    }
    internal fun isRunnable(job:Job):Boolean=readableDatabase.rawQuery(
        "SELECT destination_folder,destination_folder_id FROM jobs WHERE category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND state IN ('PENDING','VERIFY_PENDING')",
        arrayOf(job.category,job.uri,job.accountScope,job.obligationKey)).use{
        it.moveToFirst()&&(job.destination==null||job.destination==it.getString(0))&&
            (job.destinationFolderId==null||!it.isNull(1)&&job.destinationFolderId==it.getLong(1))
    }
    /** Acquire a real folder identity before the first provider mutation.
     * The caller resolves the actual directory and holds its publication lane.
     * Old receipt bindings are never rewritten to a new path. */
    @Synchronized internal fun bindResolvedDestination(job:Job,folder:String,id:Long):Job{
        require(id>0&&NduSettings.validateDirectory(folder)==folder)
        val args=arrayOf(job.category,job.uri,job.accountScope,job.obligationKey)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val bound=db.rawQuery("SELECT destination_folder,destination_folder_id,remote_path FROM jobs WHERE category=? AND content_uri=? AND account_scope=? AND obligation_key=?",args).use{
                check(it.moveToFirst()&&it.getString(0)==folder&&it.isNull(2)){"Publication destination changed or has a retained receipt"}
                if(it.isNull(1))null else it.getLong(1)
            }
            check(bound==null||bound==id){"Reserved folder identity changed"}
            if(bound==null)check(db.update("jobs",ContentValues().apply{put("destination_folder_id",id)},
                "category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND destination_folder_id IS NULL",args)==1)
            db.setTransactionSuccessful()
            return job.copy(destination=folder,destinationFolderId=id)
        }finally{db.endTransaction()}
    }
    /** A verified organization move preserves the same directory object.
     * Pending obligations without a receipt follow that identity; the
     * historical destination and receipt of a published file remain intact.
     * Keep the original obligation key even across multiple moves/undo. */
    @Synchronized internal fun relocatePinnedDestination(scope:String,folderId:Long,oldPath:String,newPath:String){
        require(scope.isNotBlank()&&folderId>0&&oldPath!=newPath)
        val old=NduSettings.validateDirectory(oldPath);val next=NduSettings.validateDirectory(newPath)
        writableDatabase.execSQL("UPDATE jobs SET destination_folder=?,retry_after=0 WHERE account_scope=? AND destination_folder_id=? AND destination_folder=? AND remote_path IS NULL AND receipt_path IS NULL",
            arrayOf(next,scope,folderId.toString(),old))
    }
    internal fun pausePublication(uri:String,scope:String,identity:String)=holdPublication(uri,scope,identity,"PAUSED","Publication paused")
    internal fun cancelPublication(uri:String,scope:String,identity:String)=holdPublication(uri,scope,identity,"CANCELLED","Publication cancelled; retained original preserved")
    private fun holdPublication(uri:String,scope:String,identity:String,state:String,message:String){
        val category=identity.substringBefore(':');val key=identity.substringAfter(':',"")
        require(identity.contains(':')&&scope.isNotBlank())
        writableDatabase.update("jobs",ContentValues().apply{put("state",state);put("last_error",message)},
            "content_uri=? AND account_scope=? AND category=? AND obligation_key=? AND state IN ('PENDING','VERIFY_PENDING','PAUSED')",
            arrayOf(uri,scope,category,key))
    }
    internal fun resumePublication(uri:String,scope:String,identity:String){
        val category=identity.substringBefore(':');val key=identity.substringAfter(':',"")
        require(identity.contains(':')&&scope.isNotBlank())
        // Only this explicit action may revive a user-held obligation. Source
        // re-enablement, enqueue(), retry and worker failures never do so.
        writableDatabase.execSQL("UPDATE jobs SET state=CASE WHEN remote_fs_id>0 THEN 'VERIFY_PENDING' ELSE 'PENDING' END,retry_after=0,last_error=NULL WHERE content_uri=? AND account_scope=? AND category=? AND obligation_key=? AND state='PAUSED'",
            arrayOf(uri,scope,category,key))
    }
    /** VERIFIED always has a read-after-write TeraBox receipt. */
    fun stateFor(category:String,uri:String):String?=readableDatabase.rawQuery(
        "SELECT state FROM jobs WHERE category=? AND content_uri=? AND account_scope=? AND account_scope<>'' LIMIT 1",
        arrayOf(category,uri,NduSettings.accountScope(app))).use{c->if(c.moveToFirst())c.getString(0)else null}
    fun receiptFor(uri:String):NduRemoteReceipt?=receiptForScoped(uri,NduSettings.accountScope(app))
    private fun invalidReceipt(alias:String):String{
        val p=if(alias.isEmpty())"" else alias+"."
        val library="content://"+app.packageName+".library/original/"
        return p+"remote_path IS NULL OR "+p+"remote_size IS NULL OR "+p+"remote_size<=0 OR "+p+"remote_fs_id IS NULL OR "+p+"remote_fs_id<=0 OR "+
            p+"remote_md5 IS NULL OR length("+p+"remote_md5)<>32 OR "+p+"remote_md5 GLOB '*[^0-9a-fA-F]*' OR "+p+"verified_at IS NULL OR "+p+"verified_at<=0"+
            if(app.packageName.startsWith("com.asterion.nexus"))" OR "+p+"destination_folder IS NULL OR "+p+"receipt_path IS NULL OR "+p+"receipt_path<>"+p+"destination_folder||'/'||"+p+"name"+
                " OR "+p+"remote_sha256 IS NULL OR length("+p+"remote_sha256)<>64 OR "+p+"remote_sha256 GLOB '*[^0-9a-f]*' OR "+p+"readback_at IS NULL OR "+p+"readback_at<=0"+
                " OR ("+p+"content_uri LIKE '"+library+"%' AND "+p+"remote_sha256<>substr("+p+"content_uri,"+(library.length+1)+",64))" else ""
    }
    internal fun reconcileReceiptEvidence(){
        writableDatabase.execSQL("UPDATE jobs SET state='VERIFY_PENDING',retry_after=0,last_error='Saved copy requires verification' WHERE state='VERIFIED' AND ("+invalidReceipt("")+")")
    }
    internal fun receiptForScoped(uri:String,scope:String):NduRemoteReceipt?=receiptForPublication(uri,scope)
    internal fun receiptForPublication(uri:String,scope:String,category:String?=null,name:String?=null,
                                       destination:String?=null,folderId:Long?=null):NduRemoteReceipt? {
        // Android binds rawQuery selectionArgs via bindString; null is illegal.
        // Build only the optional predicates actually requested, identically in
        // the receipt and outstanding-obligation queries. Empty strings remain
        // literal values (not wildcards), and all values stay parameterized.
        val filters=buildList<Pair<String,String>>{
            category?.let{add("category" to it)}
            name?.let{add("name" to it)}
            destination?.let{NduSettings.validateDirectory(it);if(folderId==null)add("destination_folder" to it)}
            folderId?.let{require(it>0&&destination!=null);add("destination_folder_id" to it.toString())}
        }
        fun predicates(alias:String)=filters.joinToString(""){(column,_)->" AND "+alias+"."+column+"=?"}
        val values=filters.map{it.second}
        val args=(listOf(uri,scope)+values+values).toTypedArray()
        return readableDatabase.rawQuery(
            "SELECT remote_path,remote_size,remote_fs_id,remote_md5,verified_at,remote_sha256,readback_at "+
                "FROM jobs WHERE content_uri=? AND state='VERIFIED' AND account_scope=? AND account_scope<>'' "+
                predicates("jobs")+
                " AND NOT ("+invalidReceipt("jobs")+") "+
                "AND destination_folder IS NOT NULL AND receipt_path=destination_folder||'/'||name "+
                "AND NOT EXISTS (SELECT 1 FROM jobs pending WHERE pending.content_uri=jobs.content_uri AND pending.account_scope=jobs.account_scope "+
                predicates("pending")+" AND (pending.state<>'VERIFIED' OR "+invalidReceipt("pending")+")) "+
                "ORDER BY verified_at DESC",
            args).use{c->
                while(c.moveToNext()){
                    val receipt=NduRemoteReceipt(c.getString(0),c.getLong(1),c.getLong(2),c.getString(3),c.getLong(4),
                        readbackSha256=if(c.isNull(5))null else c.getString(5),readbackAt=c.getLong(6))
                    if(receipt.hashVerified&&(!app.packageName.startsWith("com.asterion.nexus")||receipt.fullReadbackVerified))return@use receipt
                }
                null
            }
    }
    fun uploadedFor(uri:String):Boolean=receiptFor(uri)!=null
    data class NexusPublication(val uri:String,val name:String,val state:String,
        val error:String?,val size:Long,val path:String?,val scope:String="",val obligationKey:String="",val receiptValid:Boolean=false,val destination:String?=null)
    fun nexusPublications():List<NexusPublication>{
        val rows=mutableListOf<NexusPublication>()
        readableDatabase.rawQuery("SELECT content_uri,name,state,last_error,remote_size,remote_path,account_scope,category||':'||obligation_key,CASE WHEN "+invalidReceipt("")+" THEN 0 ELSE 1 END,destination_folder FROM jobs WHERE account_scope<>'' AND content_uri LIKE ? ORDER BY CASE WHEN state='VERIFIED' THEN 1 ELSE 0 END,retry_after ASC,verified_at DESC LIMIT 500",
            arrayOf("content://"+app.packageName+".library/original/%")).use{c->
            while(c.moveToNext())rows.add(NexusPublication(c.getString(0),c.getString(1),c.getString(2),
                c.getString(3),c.getLong(4),c.getString(5),c.getString(6),c.getString(7),c.getInt(8)==1,c.getString(9)))
        }
        return rows
    }
    internal fun hasScopedPublication(uri:String,scope:String):Boolean=readableDatabase.rawQuery("SELECT 1 FROM jobs WHERE content_uri=? AND account_scope=? LIMIT 1",arrayOf(uri,scope)).use{it.moveToFirst()}
    internal fun hasPublicationObligation(uri:String,scope:String,category:String,name:String,
                                           destination:String?=null,folderId:Long?=null):Boolean{
        require(folderId==null||folderId>0&&destination!=null)
        val checked=destination?.let(NduSettings::validateDirectory)
        val args=listOf(uri,scope,category,name)+listOfNotNull(checked?.takeIf{folderId==null},folderId?.toString())
        return readableDatabase.rawQuery(
            "SELECT 1 FROM jobs WHERE content_uri=? AND account_scope=? AND category=? AND name=?"+
                (if(checked!=null&&folderId==null)" AND destination_folder=?" else "")+
                (if(folderId!=null)" AND destination_folder_id=?" else "")+" LIMIT 1",
            args.toTypedArray()).use{it.moveToFirst()}
    }
    /** State of one reservation, not the latest job sharing its bytes. */
    internal fun publicationState(uri:String,scope:String,category:String,name:String,
                                  destination:String?=null):String?=readableDatabase.rawQuery(
        "SELECT state FROM jobs WHERE content_uri=? AND account_scope=? AND category=? AND name=?"+
            (if(destination!=null)" AND destination_folder=?" else "")+" ORDER BY CASE WHEN state='VERIFIED' THEN 1 ELSE 0 END LIMIT 1",
        (listOf(uri,scope,category,name)+listOfNotNull(destination?.let(NduSettings::validateDirectory))).toTypedArray()).use{
        if(it.moveToFirst())it.getString(0)else null
    }
    internal fun publicationScopes(uri:String,category:String,name:String):List<String>{
        val scopes=mutableListOf<String>()
        readableDatabase.rawQuery("SELECT DISTINCT account_scope FROM jobs WHERE content_uri=? AND category=? AND name=? AND account_scope<>''",
            arrayOf(uri,category,name)).use{c->while(c.moveToNext())scopes+=c.getString(0)}
        return scopes
    }
    fun hasAnyPublication(uri:String):Boolean=readableDatabase.rawQuery("SELECT 1 FROM jobs WHERE content_uri=? LIMIT 1",arrayOf(uri)).use{it.moveToFirst()}
    internal fun hasPendingPublication(uri:String):Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM jobs WHERE content_uri=? AND (state<>'VERIFIED' OR "+invalidReceipt("")+") LIMIT 1",arrayOf(uri)
    ).use{it.moveToFirst()}
    fun retryNexus(uri:String){retryNexusScoped(uri,NduSettings.accountScope(app))}
    fun retryNexusScoped(uri:String,scope:String){
        reconcileReceiptEvidence()
        writableDatabase.execSQL("UPDATE jobs SET retry_after=0,last_error=NULL WHERE content_uri=? AND account_scope=? AND account_scope<>'' AND state IN ('PENDING','VERIFY_PENDING')",
            arrayOf(uri,scope))
    }
    internal fun retryUnroutedCategory(scope:String,category:String){
        writableDatabase.execSQL("UPDATE jobs SET retry_after=0,last_error=NULL WHERE account_scope=? AND category=? AND destination_folder IS NULL AND state IN ('PENDING','VERIFY_PENDING')",
            arrayOf(scope,category))
    }
    internal fun pendingScoped(scope:String,nexusOnly:Boolean):Int=readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM jobs WHERE account_scope=? AND state IN ('PENDING','VERIFY_PENDING')"+
            if(nexusOnly)" AND content_uri LIKE ?" else "",
        if(nexusOnly)arrayOf(scope,"content://"+app.packageName+".library/original/%") else arrayOf(scope)
    ).use{if(it.moveToFirst())it.getInt(0)else 0}
    internal fun pendingNexus(scope:String):Int=pendingScoped(scope,true)

    internal fun relocateVerified(scope:String,fsId:Long,oldPath:String,newPath:String,size:Long){
        require(scope.isNotBlank()&&fsId>0&&size>0)
        writableDatabase.execSQL("UPDATE jobs SET remote_path=?,state=CASE WHEN state='VERIFIED' THEN 'VERIFY_PENDING' ELSE state END,retry_after=0 WHERE account_scope=? AND remote_fs_id=? AND remote_path=? AND remote_size=? AND state IN ('VERIFIED','VERIFY_PENDING','PAUSED','CANCELLED')",
            arrayOf(newPath,scope,fsId,oldPath,size))
    }

    fun status():Status {
        var pending=0;var complete=0;var rechecking=0
        val scope=NduSettings.currentAccountScope(app)
        readableDatabase.rawQuery("SELECT CASE WHEN state='VERIFIED' AND ("+invalidReceipt("")+") THEN 'VERIFY_PENDING' ELSE state END AS observed_state,COUNT(*) FROM jobs WHERE account_scope=? AND account_scope<>'' GROUP BY observed_state",arrayOf(scope)).use { c ->
            while(c.moveToNext()){
                val state=c.getString(0)
                if(state=="VERIFIED")complete+=c.getInt(1)
                else{
                    pending+=c.getInt(1)
                    if(state=="VERIFY_PENDING")rechecking+=c.getInt(1)
                }
            }
        }
        val err=readableDatabase.rawQuery(
            "SELECT last_error FROM jobs WHERE last_error IS NOT NULL AND account_scope=? AND account_scope<>'' " +
                "ORDER BY retry_after DESC LIMIT 1",arrayOf(scope)).use {
            if(it.moveToFirst()) it.getString(0) else null
        }
        val last=readableDatabase.rawQuery(
            "SELECT remote_path FROM jobs WHERE state='VERIFIED' AND account_scope=? AND account_scope<>'' "+
                "ORDER BY verified_at DESC LIMIT 1",arrayOf(scope)).use{
            if(it.moveToFirst())it.getString(0)else null
        }
        return Status(pending,complete,err,rechecking,last)
    }
    /** Scan only files owned by this app, never a user's whole photo library. */
    fun enqueueExisting(ctx:Context, includeKuroha:Boolean=true,
                        includeKyora:Boolean=true):Int {
        var count=0
        if(includeKuroha) {
            // Stream MediaStore rows: do not allocate a 300k+ filename list.
            val relative=android.os.Environment.DIRECTORY_DOWNLOADS + "/" +
                ctx.getString(R.string.pixiv_download_folder) + "/"
            val dirs=if(ctx.resources.getBoolean(R.bool.nocturne_preview))
                listOf(relative) else listOf(relative,"Download/PixiFlow/")
            val pattern=Regex("[0-9]+_p[0-9]+\\.(jpg|jpeg|png|gif|webp)")
            for(dir in dirs) {
                ctx.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(android.provider.BaseColumns._ID,
                        MediaStore.MediaColumns.DISPLAY_NAME),
                    MediaStore.MediaColumns.RELATIVE_PATH+"=?",
                    arrayOf(dir),null)?.use { c ->
                    while(c.moveToNext()) {
                        val name=c.getString(1)
                        if(name.matches(pattern)) {
                            val uri=android.content.ContentUris.withAppendedId(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI,c.getLong(0))
                            enqueue("kuroha",name,uri)
                            count++
                        }
                    }
                }
            }
        }
        if(includeKyora) GalleryDb(ctx).use { db ->
            // Iterate the MediaStore-owned content URIs, not remote download links.
            // A DB streaming cursor avoids loading a large image library in memory.
            db.readableDatabase.rawQuery(
                "SELECT filename,content_uri FROM media WHERE state='complete' " +
                    "AND content_uri IS NOT NULL AND filename IS NOT NULL " +
                    "GROUP BY filename,content_uri",null
            ).use { c ->
                while(c.moveToNext()) {
                    val name=c.getString(0)
                    val uri=runCatching { Uri.parse(c.getString(1)) }.getOrNull()
                    if(uri?.scheme=="content") {
                        runCatching { enqueue("kyora",name,uri);count++ }
                    }
                }
            }
        }
        // Flat local downloads for X, comics and VideoFlow are also uploaded.
        val ownedFolders=listOf(
            "x" to "Download/AsterionDownloader/X/",
            "comics" to "Download/AsterionDownloader/Comics/",
            "videos" to "Download/VideoFlow/"
        )
        for((category,relative) in ownedFolders) {
            ctx.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(android.provider.BaseColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME),
                MediaStore.MediaColumns.RELATIVE_PATH+"=?",
                arrayOf(relative),null)?.use { cursor->
                while(cursor.moveToNext()){
                    val name=cursor.getString(1)?:continue
                    val uri=android.content.ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,cursor.getLong(0))
                    runCatching{enqueue(category,name,uri);count++}
                }
            }
        }
        return count
    }
}
