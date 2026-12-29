package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.MediaStore
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.azrael.galleryflow.GalleryDb
import com.openlocal.office.core.FgFilenameSearch

/**
 * One shared persistent outbox for Kuroha & Kyora. Downloads are never deleted,
 * nor are credentials stored in this database. Completion requires an exact,
 * account-bound readback receipt. Pause and cancellation retain all evidence.
 */
class NduCloudQueue(context: Context) :
    SQLiteOpenHelper(context,"nocturne_ndus_queue.db",null,13) {
    private val app=context.applicationContext
    data class Job(val category:String,val name:String,val uri:String,
                   val attempts:Int,val state:String,val accountScope:String="",val destination:String?=null,
                   val obligationKey:String="",val destinationFolderId:Long?=null,val authority:Long=1L,
                   val phoneEpoch:Long=0L,val editionLocation:Long?=null)
    internal data class RetainedPublication(val destination:String,val receiptPath:String,val remote:NduRemoteReceipt)
    data class Status(val pending:Int,val completed:Int,val lastError:String?,
                      val verificationPending:Int=0,val lastVerifiedPath:String?=null)
    override fun onConfigure(db:SQLiteDatabase){
        super.onConfigure(db)
        // Fold at query time so pre-upgrade rows and newly inserted jobs
        // use the same search key. Do not rewrite names, commands or receipts.
        db.setCustomScalarFunction("nexus_fold_name"){FgFilenameSearch.fold(it)}
    }
    override fun onCreate(db:SQLiteDatabase) {
        createBase(db)
        installHistory(db)
        installPhoneApprovals(db)
        installTransferObservations(db)
        installEditionBinding(db)
        installCatalogueReplay(db)
    }
    private fun createBase(db:SQLiteDatabase) {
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
        check(oldVersion in 1..12&&newVersion==13){"Unsupported upload ledger migration"}
        if(oldVersion<8)upgradeToEight(db,oldVersion)
        if(oldVersion<9)installHistory(db)
        if(oldVersion<10)installPhoneApprovals(db)
        if(oldVersion<11)installTransferObservations(db)
        if(oldVersion<12)installEditionBinding(db)
        installCatalogueReplay(db)
    }
    private fun installCatalogueReplay(db:SQLiteDatabase){
        // The exact receipt is already stored on the job. A separate
        // pending bit is only an incremental catalogue obligation and
        // never affects upload authority or receipt acceptance.
        db.execSQL("ALTER TABLE jobs ADD COLUMN catalogue_pending INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE jobs ADD COLUMN catalogue_retry_at INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX jobs_catalogue_replay ON jobs(account_scope,catalogue_pending,catalogue_retry_at)")
        // Historical rows have no reliable knowledge of whether their
        // earlier catalogue observation committed. Preserve normal durable
        // incremental index recovery rather than gratuitously rescanning
        // every old completed publication.
    }
    /** A SHA names bytes, not a particular accepted edition. Keep existing
     * receipts intact and never infer an edition location during migration. */
    private fun installEditionBinding(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE jobs ADD COLUMN edition_location INTEGER CHECK(edition_location IS NULL OR edition_location>0)")
        db.execSQL("""CREATE TRIGGER jobs_edition_origin BEFORE UPDATE OF edition_location ON jobs
            WHEN OLD.edition_location IS NOT NEW.edition_location
            BEGIN SELECT RAISE(ABORT,'An edition binding is immutable'); END""")
    }
    /** These fields are deliberately absent from jobs_change. An observed
     * byte count is neither a receipt nor a new command revision. Clear
     * observations when the actual route moves, not on pause or restart. */
    private fun installTransferObservations(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE jobs ADD COLUMN observed_phase TEXT")
        db.execSQL("ALTER TABLE jobs ADD COLUMN observed_bytes INTEGER")
        db.execSQL("ALTER TABLE jobs ADD COLUMN observed_extent INTEGER")
        db.execSQL("ALTER TABLE jobs ADD COLUMN observed_at INTEGER")
        db.execSQL("""CREATE TRIGGER jobs_observation_reset AFTER UPDATE OF category,name,content_uri,
            account_scope,destination_folder,destination_folder_id,obligation_key ON jobs
            WHEN OLD.observed_phase IS NOT NULL AND (
                OLD.category<>NEW.category OR OLD.name<>NEW.name OR OLD.content_uri<>NEW.content_uri OR
                OLD.account_scope<>NEW.account_scope OR OLD.obligation_key<>NEW.obligation_key OR
                OLD.destination_folder IS NOT NEW.destination_folder OR OLD.destination_folder_id IS NOT NEW.destination_folder_id)
            BEGIN UPDATE jobs SET observed_phase=NULL,observed_bytes=NULL,observed_extent=NULL,observed_at=NULL
                WHERE rowid=NEW.rowid; END""")
    }
    private fun installPhoneApprovals(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE confirmed_phone_uploads(
            account_scope TEXT NOT NULL, content_uri TEXT NOT NULL, obligation_key TEXT NOT NULL,
            folder_id INTEGER NOT NULL CHECK(folder_id>0), policy_epoch INTEGER NOT NULL CHECK(policy_epoch>0),
            PRIMARY KEY(account_scope,content_uri,obligation_key))""")
    }
    /** The digest in obligation_key binds the exact name, path and provider
     * folder ID. No migrated, automatically routed or donor job is granted. */
    private fun phoneFilter(oneOff:Long,epoch:Long=NduSettings.policyEpoch(app)):String{
        require(oneOff>=0L&&epoch>0L)
        if(oneOff!=0L&&oneOff!=epoch)return " AND 0"
        // Enabling automatic saving must never grant (or restore) direct
        // uploads. In that mode only non-phone categories may run without
        // an exact, current approval. The same guard covers staging cleanup.
        val approved="jobs.destination_folder_id>0 AND EXISTS ("+
            "SELECT 1 FROM confirmed_phone_uploads a WHERE a.account_scope=jobs.account_scope "+
            "AND a.content_uri=jobs.content_uri AND a.obligation_key=jobs.obligation_key "+
            "AND a.folder_id=jobs.destination_folder_id AND a.policy_epoch="+epoch+")"
        return if(oneOff==0L)" AND (jobs.category<>'phone-upload' OR ($approved))"
            else " AND jobs.category='phone-upload' AND "+approved
    }
    private fun acceptsPhoneApproval(epoch:Long):Boolean{
        return epoch>0L&&epoch==NduSettings.policyEpoch(app)&&
            (NduSettings.allowsPass(app,0L)||NduSettings.allowsPass(app,epoch))
    }
    private fun beginPhoneApproval(scope:String,uri:Uri,name:String,path:String,folder:Long,epoch:Long){
        require(scope.matches(Regex("[0-9a-f-]{36}"))&&folder>0&&path==NduSettings.validateDirectory(path)&&
            name==NduTeraboxClient.safeFileName(name)&&uri==com.asterion.nexus.NexusLibraryProvider.uriFor(app,requireNotNull(uri.lastPathSegment)))
        // Preferences are a wake hint only. Acquire the settings monitor
        // before, never during, either outbox write transaction.
        NduSettings.requestPhoneWake(app,epoch)
        check(acceptsPhoneApproval(epoch))
    }
    private fun writePhoneApproval(db:SQLiteDatabase,scope:String,uri:Uri,name:String,path:String,folder:Long,epoch:Long){
        db.execSQL("INSERT OR REPLACE INTO confirmed_phone_uploads(account_scope,content_uri,obligation_key,folder_id,policy_epoch) VALUES(?,?,?,?,?)",
            arrayOf(scope,uri.toString(),publicationObligation(name,path,folder),folder,epoch))
    }
    /** A private picker intake may have to recover before its first job
     * exists. It must not issue a new grant for an in-place Library row. */
    internal fun approvePhoneUpload(scope:String,uri:Uri,name:String,path:String,folder:Long,epoch:Long,
                                    newIntakeGuard:()->Unit={}){
        beginPhoneApproval(scope,uri,name,path,folder,epoch)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            // A fresh picker intake never acts as Retry, Resume or
            // renewed approval for an old or concurrent publication.
            check(phonePublication(uri.toString(),scope,name,folder)==null){"Upload history changed"}
            newIntakeGuard()
            writePhoneApproval(db,scope,uri,name,path,folder,epoch)
            check(acceptsPhoneApproval(epoch))
            newIntakeGuard()
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** In-place originals have no intake file to recover. Persist their
     * one-time grant and immutable source binding in the SAME transaction.
     * A lost acknowledgement can find the complete row, never just a grant
     * which a different, same-byte picker intake could consume. */
    @Synchronized internal fun enqueueRegisteredPhone(owner:NduSettings.UploadAccount,uri:Uri,name:String,
            path:String,folder:Long,epoch:Long,location:Long,power:AppPower.Ticket=AppPower.ticket(app),
            stopped:()->Boolean):NexusPublication{
        require(location>0L)
        val scope=owner.scope
        fun active(){
            if(stopped()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Preparation stopped")
            if(!AppPower.current(app,power)||!NduSettings.uploadBindingCurrent(app,owner)||!acceptsPhoneApproval(epoch))
                throw SecurityException("Upload authorization changed")
        }
        beginPhoneApproval(scope,uri,name,path,folder,epoch)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            active()
            check(phonePublication(uri.toString(),scope,name,folder)==null){"Upload history changed"}
            // enqueueScoped uses this helper's nested transaction, so the
            // job isn't visible until the outer approval write commits.
            enqueueScoped("phone-upload",name,uri,scope,path,folder,location)
            writePhoneApproval(db,scope,uri,name,path,folder,epoch)
            val row=checkNotNull(phonePublication(uri.toString(),scope,name,folder))
            check(row.editionLocation==location&&row.destination==path&&row.oneOffEpoch==epoch&&row.state=="PENDING")
            active()
            db.setTransactionSuccessful()
            return row
        }finally{db.endTransaction()}
    }
    internal fun approvedIntake(scope:String,uri:Uri,name:String,path:String,folder:Long,epoch:Long):Boolean{
        require(epoch>0L)
        return readableDatabase.rawQuery("""SELECT 1 FROM confirmed_phone_uploads a
            WHERE a.account_scope=? AND a.content_uri=? AND a.obligation_key=? AND a.folder_id=? AND a.policy_epoch=?
            AND NOT EXISTS (SELECT 1 FROM jobs j WHERE j.category='phone-upload' AND j.account_scope=a.account_scope
                AND j.content_uri=a.content_uri AND j.obligation_key=a.obligation_key AND j.edition_location IS NOT NULL)""",
            arrayOf(scope,uri.toString(),publicationObligation(name,path,folder),folder.toString(),epoch.toString())).use{it.moveToFirst()}
    }
    /** Wake hint only: approval may have been recorded before the private
     * copy completed. An already queued (including paused or cancelled)
     * obligation is not another intake to recover. */
    internal fun awaitingPhoneIntake(scope:String,epoch:Long):Boolean{
        if(scope.isBlank()||!acceptsPhoneApproval(epoch))return false
        return readableDatabase.rawQuery("""SELECT 1 FROM confirmed_phone_uploads a
            WHERE a.account_scope=? AND a.policy_epoch=? AND NOT EXISTS (
                SELECT 1 FROM jobs j WHERE j.category='phone-upload' AND j.account_scope=a.account_scope
                AND j.content_uri=a.content_uri AND j.obligation_key=a.obligation_key
                AND j.destination_folder_id=a.folder_id
            ) LIMIT 1""",arrayOf(scope,epoch.toString())).use{it.moveToFirst()}
    }
    /** Stable page identity survives VACUUM. UI revisions cover all writes
     * including late evidence, while worker epochs change only when the
     * owner interrupts or redirects a running obligation. No observed state
     * or rowid alone authorizes a command. */
    private fun installHistory(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE publication_sweeps(
            kind TEXT NOT NULL, owner TEXT NOT NULL, run TEXT NOT NULL, visited INTEGER NOT NULL,
            ceiling INTEGER NOT NULL CHECK(visited>=0 AND visited<=ceiling), PRIMARY KEY(kind,owner))""")
        db.execSQL("ALTER TABLE jobs ADD COLUMN ledger_id INTEGER")
        db.execSQL("ALTER TABLE jobs ADD COLUMN row_revision INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE jobs ADD COLUMN authority_generation INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE jobs ADD COLUMN provider_hold INTEGER NOT NULL DEFAULT 0")
        db.execSQL("""UPDATE jobs SET ledger_id=rowid,provider_hold=CASE
            WHEN last_error LIKE 'TeraBox rate limited; retry at epoch ms %' THEN retry_after ELSE 0 END""")
        db.execSQL("CREATE UNIQUE INDEX jobs_ledger ON jobs(ledger_id)")
        db.execSQL("CREATE INDEX jobs_phase_history ON jobs(state,ledger_id)")
        db.execSQL("CREATE INDEX jobs_issue_history ON jobs(ledger_id) WHERE state IN ('PENDING','VERIFY_PENDING') AND last_error IS NOT NULL")
        db.execSQL("CREATE INDEX jobs_uri_scope ON jobs(content_uri,account_scope,category,name)")
        db.execSQL("""CREATE TRIGGER jobs_insert AFTER INSERT ON jobs WHEN NEW.ledger_id IS NULL BEGIN
            UPDATE jobs SET ledger_id=(SELECT coalesce(max(ledger_id),0)+1 FROM jobs) WHERE rowid=NEW.rowid;
        END""")
        // Explicit columns keep this non-recursive even with recursive_triggers enabled.
        db.execSQL("""CREATE TRIGGER jobs_change AFTER UPDATE OF category,name,content_uri,state,
            attempts,retry_after,last_error,remote_path,remote_size,remote_fs_id,remote_md5,
            verified_at,receipt_path,remote_sha256,readback_at,account_scope,destination_folder,
            destination_folder_id,obligation_key,provider_hold ON jobs BEGIN
            UPDATE jobs SET row_revision=OLD.row_revision+1,
            authority_generation=OLD.authority_generation+CASE WHEN
                (NEW.state<>OLD.state AND (NEW.state IN ('PAUSED','CANCELLED') OR OLD.state IN ('PAUSED','CANCELLED')))
                OR (OLD.destination_folder IS NOT NULL AND OLD.destination_folder IS NOT NEW.destination_folder)
                THEN 1 ELSE 0 END WHERE rowid=NEW.rowid;
        END""")
    }
    private fun upgradeToEight(db:SQLiteDatabase,oldVersion:Int){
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
        createBase(db)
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
    @Synchronized internal fun enqueueScoped(category:String,name:String,uri:Uri,scope:String,pinnedDestination:String?=null,
                                              pinnedFolderId:Long?=null,editionLocation:Long?=null) {
        val sharedVideoLocation=editionLocation?.takeIf{category in setOf("images","videos")}
        val verifiedComic=editionLocation!=null&&category=="comics"&&runCatching{
            val sha=requireNotNull(uri.lastPathSegment)
            val item=com.asterion.nexus.NexusRegistry(app).findLocation(editionLocation,sha)
            item!=null&&item.displayName==name&&com.asterion.nexus.NexusTranslationReadingReadiness.readyComic(app,item)!=null
        }.getOrDefault(false)
        if(editionLocation!=null)require(editionLocation>0L&&
            (category in setOf("books","phone-upload")||verifiedComic||sharedVideoLocation!=null&&pinnedFolderId!=null&&pinnedDestination!=null)&&
            uri==com.asterion.nexus.NexusLibraryProvider.uriFor(app,requireNotNull(uri.lastPathSegment)))
        require(category in setOf("kuroha","kyora","x","comics","videos",
            "books","games","assets","koikatsu","images","torrents","creators","audio","originals","phone-upload"))
        if(category=="phone-upload"){
            require(scope.isNotBlank()&&pinnedDestination!=null&&pinnedFolderId!=null&&pinnedFolderId>0&&
                pinnedDestination==NduSettings.validateDirectory(pinnedDestination)&&NduTeraboxClient.safeFileName(name)==name)
            val sha=requireNotNull(uri.lastPathSegment)
            require(sha.matches(Regex("[0-9a-f]{64}"))&&uri==com.asterion.nexus.NexusLibraryProvider.uriFor(app,sha))
        }
        NduTeraboxClient.safeFileName(name)
        require(uri.scheme=="content") { "Only locally owned files may be queued" }
        val destination=pinnedDestination?.let(NduSettings::validateDirectory)
            ?:if(app.packageName.startsWith("com.asterion.nexus"))
                com.asterion.nexus.NexusPublicationFolders.configuredForJob(app,scope,category) else null
        require(pinnedFolderId==null||pinnedFolderId>0&&pinnedDestination!=null&&scope.isNotBlank()){"Exact folder identity requires an account and destination"}
        val obligation=publicationObligation(name,destination,pinnedFolderId,sharedVideoLocation)
        val row=ContentValues().apply {
            put("account_scope",scope)
            put("category",category);put("name",name);put("content_uri",uri.toString())
            destination?.let{put("destination_folder",it)}
            pinnedFolderId?.let{put("destination_folder_id",it)}
            editionLocation?.let{put("edition_location",it)}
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
                sharedVideoLocation!=null->" AND destination_folder_id=? AND destination_folder=?"
                pinnedFolderId!=null->" AND destination_folder_id=?"
                destination==null->""
                pinnedDestination!=null->" AND destination_folder=?"
                else->" AND (destination_folder=? OR destination_folder IS NULL)"
            }
            val args=if(destination==null) arrayOf(category,uri.toString(),scope,name)
                else if(sharedVideoLocation!=null)arrayOf(category,uri.toString(),scope,name,pinnedFolderId.toString(),destination)
                else if(pinnedFolderId!=null)arrayOf(category,uri.toString(),scope,name,pinnedFolderId.toString())
                else arrayOf(category,uri.toString(),scope,name,destination)
            val locationFilter=if(category in setOf("images","videos")){
                if(sharedVideoLocation==null)" AND edition_location IS NULL" else " AND edition_location=?"
            }else ""
            val existing=db.rawQuery("SELECT edition_location FROM jobs WHERE category=? AND content_uri=? AND account_scope=? AND name=?"+
                predicate+locationFilter+" LIMIT 1",args+listOfNotNull(sharedVideoLocation?.toString())).use{cursor->
                    if(!cursor.moveToFirst())false else{
                        if(category=="phone-upload"||editionLocation!=null)
                            check((if(cursor.isNull(0))null else cursor.getLong(0))==editionLocation){"Another edition already uses this upload name"}
                        true
                    }
                }
            if(!existing)check(db.insertWithOnConflict("jobs",null,row,SQLiteDatabase.CONFLICT_IGNORE)!=-1L){"Publication obligation was not recorded"}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    companion object {
        internal const val EDITION_HOLD="Waiting for edition authorization"
        internal const val PHONE_NAME_HOLD="Waiting for review of this TeraBox filename"
        internal fun reviewRequired(error:String?)=error==EDITION_HOLD||error==PHONE_NAME_HOLD
        private const val ELIGIBLE_PUBLICATION=" AND (last_error IS NULL OR last_error NOT IN ('$EDITION_HOLD','$PHONE_NAME_HOLD'))"
        internal fun publicationObligation(name:String,destination:String?,folderId:Long?,sharedVideoLocation:Long?=null):String {
            require(folderId==null||folderId>0&&destination!=null)
            require(sharedVideoLocation==null||sharedVideoLocation>0L&&folderId!=null)
            val key=name+"\n"+destination.orEmpty()+(folderId?.let{"\nfolder-id="+it}.orEmpty())+
                (sharedVideoLocation?.let{"\nshared-video-location="+it}.orEmpty())
            return com.asterion.nexus.NexusOriginalStore.sourceKey(key)
        }
    }
    @Synchronized fun nextBatch(limit:Int=100,nexusOnly:Boolean=false):List<Job> =
        nextBatchScoped(NduSettings.accountScope(app),limit,nexusOnly)
    @Synchronized internal fun nextBatchScoped(scope:String,limit:Int,nexusOnly:Boolean,oneOff:Long=0L):List<Job> {
        if(scope.isBlank())return emptyList()
        val result=mutableListOf<Job>()
        val epoch=NduSettings.policyEpoch(app)
        val now=System.currentTimeMillis().toString()
        readableDatabase.query("jobs",
            arrayOf("category","name","content_uri","attempts","state","account_scope","destination_folder","obligation_key","destination_folder_id","authority_generation","edition_location"),
            "state IN ('PENDING','VERIFY_PENDING') AND retry_after<=? AND provider_hold<=? AND account_scope=?"+ELIGIBLE_PUBLICATION+
                (if(nexusOnly)" AND content_uri LIKE 'content://"+app.packageName+".library/original/%'" else "")+phoneFilter(oneOff,epoch),
            arrayOf(now,now,scope),null,null,
            "CASE WHEN category='phone-upload' AND attempts=0 THEN 0 WHEN state='VERIFY_PENDING' THEN 1 ELSE 2 END, attempts ASC,category ASC,name ASC",
            limit.coerceIn(1,250).toString()
        ).use { c ->
            while(c.moveToNext()) result+=Job(c.getString(0),c.getString(1),
                c.getString(2),c.getInt(3),c.getString(4),c.getString(5),if(c.isNull(6))null else c.getString(6),c.getString(7),
                if(c.isNull(8))null else c.getLong(8),c.getLong(9),if(c.getString(0)=="phone-upload")epoch else 0L,
                if(c.isNull(10))null else c.getLong(10))
        }
        return result
    }
    private val runnable="category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND authority_generation=? AND state IN ('PENDING','VERIFY_PENDING')"+ELIGIBLE_PUBLICATION
    private fun worker(job:Job)=arrayOf(job.category,job.uri,job.accountScope,job.obligationKey,job.authority.toString())
    /** Snapshot the resolved existing folder before uploading. A subsequent
     * account or settings change must not redirect an in-flight job. */
    @Synchronized internal fun pinDestination(job:Job,folder:String):String{
        val path=NduSettings.validateDirectory(folder)
        val args=worker(job)
        writableDatabase.update("jobs",ContentValues().apply{put("destination_folder",path)},
            runnable+" AND destination_folder IS NULL",args)
        return readableDatabase.rawQuery("SELECT destination_folder FROM jobs WHERE "+runnable,args)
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
                require(job.uri==com.asterion.nexus.NexusLibraryProvider.uriFor(app,proof.readbackSha256).toString()){"Receipt content does not match registered original"}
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
                put("verified_at",proof.verifiedAt);put("remote_sha256",proof.readbackSha256);put("readback_at",proof.readbackAt)
            },where,args)
            if(changed!=1)return false
            val current=where+" AND authority_generation=?"
            val bound=args+job.authority.toString()
            val accepted=if(allowCompletion&&phoneLeaseCurrent(job))db.update("jobs",ContentValues().apply{put("state","VERIFIED");put("retry_after",0L);putNull("last_error")
                if(app.packageName.startsWith("com.asterion.nexus")){put("catalogue_pending",1);put("catalogue_retry_at",0L)}},
                current+" AND state IN ('PENDING','VERIFY_PENDING','VERIFIED')",bound)==1
            else{
                db.update("jobs",ContentValues().apply{
                    put("state","VERIFY_PENDING");put("retry_after",System.currentTimeMillis()+30_000L)
                    put("last_error","Publication authorization interrupted; receipt retained")
                },current+" AND state IN ('PENDING','VERIFY_PENDING')",bound)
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
            put("verified_at",proof.verifiedAt)
            if(proof.fullReadbackVerified){put("remote_sha256",proof.readbackSha256);put("readback_at",proof.readbackAt)}
            else{putNull("remote_sha256");putNull("readback_at")}
        },"category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND "+
            (if(pinned==null)"destination_folder IS NULL" else "destination_folder=?")+
            (if(job.destinationFolderId==null)"" else " AND destination_folder_id=?")+
            " AND (remote_fs_id IS NULL OR remote_fs_id<=0 OR (remote_fs_id=? AND remote_path=? AND remote_size=? AND remote_md5=?))",
            (listOf(job.category,job.uri,job.accountScope,job.obligationKey)+
                listOfNotNull(pinned,job.destinationFolderId?.toString())+
                listOf(proof.fsId.toString(),proof.path,proof.size.toString(),proof.remoteMd5.orEmpty())).toTypedArray())
        check(changed==1){"Publication receipt did not match exactly one queued obligation or conflicts with retained evidence"}
        // A late network reply is still useful evidence, but it cannot undo
        // an explicit pause/cancel committed while that request was running.
        val completed=if(allowCompletion&&phoneLeaseCurrent(job))db.update("jobs",ContentValues().apply{
            put("state","VERIFIED");put("retry_after",0L);putNull("last_error")
            if(app.packageName.startsWith("com.asterion.nexus")){put("catalogue_pending",1);put("catalogue_retry_at",0L)}
        },"category=? AND content_uri=? AND account_scope=? AND obligation_key=? AND authority_generation=? AND state IN ('PENDING','VERIFY_PENDING','VERIFIED')"+ELIGIBLE_PUBLICATION,
            worker(job))==1
        else{
            db.update("jobs",ContentValues().apply{
                put("state","VERIFY_PENDING");put("retry_after",System.currentTimeMillis()+30_000L)
                put("last_error","Publication authorization interrupted; receipt retained")
            },runnable,worker(job))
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
        },runnable+" AND state='VERIFY_PENDING'",worker(job))
    }
    @JvmOverloads @Synchronized fun failed(job:Job, reason:String,providerRetryAt:Long=0L) {
        writableDatabase.update("jobs",failureValues(job,reason,providerRetryAt),runnable,worker(job))
    }
    private fun failureValues(job:Job,reason:String,providerRetryAt:Long):ContentValues{
        val backoff=minOf(6*60*60_000L,60_000L*(1L shl minOf(job.attempts,7)))
        return ContentValues().apply{
            put("attempts",job.attempts+1)
            put("retry_after",maxOf(System.currentTimeMillis()+backoff,providerRetryAt))
            put("last_error",NexusPublicationIssue.storable(reason))
            if(providerRetryAt>0L)put("provider_hold",providerRetryAt)
        }
    }
    /** Check the exact credential inside the same writer as the failure.
     * If renewal already committed, an expired worker cannot mark the new
     * session failed. If this writer is first, the renewal's subsequent
     * sessionRestored write still sees the just-recorded rejection. */
    @Synchronized internal fun failedScopedLogin(job:Job,account:NduSettings.UploadAccount,
                                                  reason:String,oneOff:Long):Boolean{
        if(job.accountScope!=account.scope)return false
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            if(!NduSettings.uploadBindingCurrent(app,account)||!isRunnable(job,oneOff))return false
            val updated=db.update("jobs",failureValues(job,reason,0L),
                runnable+" AND attempts=? AND state=?",worker(job)+arrayOf(job.attempts.toString(),job.state))
            if(updated!=1)return false
            db.setTransactionSuccessful()
            return true
        }finally{db.endTransaction()}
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
        },runnable,worker(job))
    }
    /** A private draft is not a transient network failure. Keep receipt,
     * authority, cooldown and history, but stop polling the provider. */
    internal fun holdEdition(job:Job){
        writableDatabase.update("jobs",ContentValues().apply{put("last_error",EDITION_HOLD)},runnable,worker(job))
    }
    /** A permanent name collision isn't a connection failure. Keep the
     * request addressable in Problems, but don't hash it every few hours
     * or take the name later without the owner's explicit retry. */
    internal fun holdPhoneName(job:Job,oneOff:Long):Boolean{
        if(job.category!="phone-upload")return false
        val path=job.destination?:return false
        val id=job.destinationFolderId?:return false
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            // Same writer lock for the immutable location and live grant
            // checks and the exact attempt transition. Never lose a receipt.
            if(!isRunnable(job,oneOff))return false
            val changed=db.update("jobs",ContentValues().apply{
                put("last_error",PHONE_NAME_HOLD)
                put("attempts",Math.incrementExact(job.attempts))
                put("retry_after",0L)
            },runnable+" AND name=? AND destination_folder=? AND destination_folder_id=? AND attempts=? AND state=?"+
                " AND remote_path IS NULL AND remote_fs_id IS NULL AND receipt_path IS NULL"+phoneFilter(oneOff,job.phoneEpoch),
                worker(job)+arrayOf(job.name,path,id.toString(),job.attempts.toString(),job.state))
            if(changed!=1||!phoneLeaseCurrent(job))return false
            db.setTransactionSuccessful()
            return true
        }finally{db.endTransaction()}
    }
    internal data class PhoneSubject(val name:String,val uri:String,val location:Long?)
    /** Hint only, read during name review. A conflict observed for one
     * request is never evidence about a different file or edition. Stream
     * the held rows; memory scales with this selection, not the archive. */
    internal fun firstHeldPhoneName(scope:String,path:String,folder:Long,selection:Map<PhoneSubject,Int>,
                                    stopped:()->Boolean):Int{
        require(scope.isNotBlank()&&folder>0L&&path==NduSettings.validateDirectory(path))
        var first:Int?=null
        readableDatabase.rawQuery("SELECT name,content_uri,edition_location FROM jobs WHERE category='phone-upload' "+
            "AND account_scope=? AND destination_folder=? AND destination_folder_id=? "+
            "AND state IN ('PENDING','VERIFY_PENDING') AND last_error=?",
            arrayOf(scope,path,folder.toString(),PHONE_NAME_HOLD)).use{c->
            while(c.moveToNext()){
                if(stopped()||Thread.currentThread().isInterrupted)
                    throw java.io.InterruptedIOException("Name review stopped")
                val subject=PhoneSubject(c.getString(0),c.getString(1),if(c.isNull(2))null else c.getLong(2))
                val index=selection[subject]?:continue
                first=minOf(first?:index,index)
                if(first==0)break
            }
        }
        return first?:-1
    }
    internal fun approvedBook(scope:String,uri:String,name:String,location:Long,unambiguous:Boolean){
        require(scope.isNotBlank()&&location>0L)
        writableDatabase.execSQL("UPDATE jobs SET last_error=NULL WHERE account_scope=? AND content_uri=? "+
            "AND category='books' AND name=? AND last_error=? AND state IN ('PENDING','VERIFY_PENDING') "+
            "AND (edition_location=?"+(if(unambiguous)" OR edition_location IS NULL" else "")+") "+
            "AND 1=(SELECT COUNT(*) FROM jobs peer WHERE peer.account_scope=? AND peer.content_uri=? "+
            "AND peer.name=? AND peer.category='books' AND peer.state IN ('PENDING','VERIFY_PENDING'))",
            arrayOf(scope,uri,name,EDITION_HOLD,location,scope,uri,name))
    }
    // A reapproval after revocation belongs to a new worker, even if a
    // delayed reply names the same URI, folder and row generation.
    private fun phoneLeaseCurrent(job:Job):Boolean=
        job.category!="phone-upload"||acceptsPhoneApproval(job.phoneEpoch)
    internal fun isRunnable(job:Job,oneOff:Long=0L):Boolean=phoneLeaseCurrent(job)&&readableDatabase.rawQuery(
        "SELECT destination_folder,destination_folder_id,edition_location FROM jobs WHERE "+runnable+phoneFilter(oneOff),worker(job)).use{
        it.moveToFirst()&&(job.destination==null||job.destination==it.getString(0))&&
            (if(it.isNull(2))null else it.getLong(2))==job.editionLocation&&
            (job.destinationFolderId==null||!it.isNull(1)&&job.destinationFolderId==it.getLong(1))
    }
    /** Live meter belongs to this exact displayed revision. Old snapshots,
     * aliases and ordinary donor progress have no wire-rate identity. */
    internal fun uploadWireRow(job:Job,oneOff:Long):NduUploadWireMeter.Row?{
        if(job.category!="phone-upload"||!phoneLeaseCurrent(job))return null
        val folder=job.destination?:return null
        val id=job.destinationFolderId?:return null
        return readableDatabase.rawQuery("SELECT ledger_id,row_revision,edition_location FROM jobs WHERE "+runnable+
            " AND name=? AND destination_folder=? AND destination_folder_id=? AND attempts=? AND state=?"+phoneFilter(oneOff),
            worker(job)+arrayOf(job.name,folder,id.toString(),job.attempts.toString(),job.state)).use{c->
            if(!c.moveToFirst()||(if(c.isNull(2))null else c.getLong(2))!=job.editionLocation)null
            else NduUploadWireMeter.Row(c.getLong(0),c.getLong(1),job.phoneEpoch)
        }
    }

    // Older PARTS values may include local multipart replay. Never read
    // them as acknowledged bytes or measure speed from the persisted table.
    internal enum class TransferPhase{SOURCE,PARTS,ACCEPTED,STAGE,FINAL}
    internal data class TransferPosition(val phase:TransferPhase,val bytes:Long,val extent:Long,val at:Long)
    /** History only. Resume decisions always come from NduBoundUpload and
     * fresh provider checks, never these display counters. */
    internal fun observeTransfer(job:Job,oneOff:Long,phase:TransferPhase,bytes:Long,extent:Long):Boolean{
        require(extent>0L&&bytes in 0L..extent)
        val folder=job.destination?:return false
        val id=job.destinationFolderId?:return false
        if(!phoneLeaseCurrent(job)||!job.uri.startsWith(originalPrefix.removeSuffix("%")))return false
        return writableDatabase.update("jobs",ContentValues().apply{
            put("observed_phase",phase.name);put("observed_bytes",bytes);put("observed_extent",extent)
            put("observed_at",System.currentTimeMillis())
        },runnable+" AND name=? AND destination_folder=? AND destination_folder_id=?"+phoneFilter(oneOff),
            worker(job)+arrayOf(job.name,folder,id.toString()))==1
    }
    internal fun transferPositions(rows:List<NexusPublication>):Map<Long,TransferPosition>{
        require(rows.size<=48)
        val shown=rows.filter{it.state in setOf("PENDING","VERIFY_PENDING","PAUSED")}.associateBy{it.ledgerId}
        if(shown.isEmpty())return emptyMap()
        val result=mutableMapOf<Long,TransferPosition>()
        readableDatabase.rawQuery("SELECT ledger_id,row_revision,observed_phase,observed_bytes,observed_extent,observed_at "+
            "FROM jobs WHERE observed_phase IS NOT NULL AND ledger_id IN ("+shown.keys.joinToString(","){"?"}+")",
            shown.keys.map{it.toString()}.toTypedArray()).use{c->
            while(c.moveToNext()){
                val id=c.getLong(0)
                if(shown[id]?.revision!=c.getLong(1)||c.isNull(3)||c.isNull(4)||c.isNull(5))continue
                val phase=TransferPhase.values().firstOrNull{it.name==c.getString(2)}?:continue
                val bytes=c.getLong(3);val total=c.getLong(4);val at=c.getLong(5)
                if(total>0&&bytes in 0L..total&&at>0)result[id]=TransferPosition(phase,bytes,total,at)
            }
        }
        return result
    }
    /** Acquire a real folder identity before the first provider mutation.
     * The caller resolves the actual directory and holds its publication lane.
     * Old receipt bindings are never rewritten to a new path. */
    @Synchronized internal fun bindResolvedDestination(job:Job,folder:String,id:Long):Job{
        require(id>0&&NduSettings.validateDirectory(folder)==folder)
        val args=worker(job)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val bound=db.rawQuery("SELECT destination_folder,destination_folder_id,remote_path FROM jobs WHERE "+runnable,args).use{
                check(it.moveToFirst()&&it.getString(0)==folder&&it.isNull(2)){"Publication destination changed or has a retained receipt"}
                if(it.isNull(1))null else it.getLong(1)
            }
            check(bound==null||bound==id){"Reserved folder identity changed"}
            if(bound==null)check(db.update("jobs",ContentValues().apply{put("destination_folder_id",id)},
                runnable+" AND destination_folder_id IS NULL",args)==1)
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
        writableDatabase.execSQL("UPDATE jobs SET destination_folder=?,retry_after=0 WHERE account_scope=? AND destination_folder_id=? AND destination_folder=? AND remote_path IS NULL AND receipt_path IS NULL "+
            "AND NOT (category IN ('images','videos') AND edition_location IS NOT NULL)",
            arrayOf(next,scope,folderId.toString(),old))
    }
    /** VERIFIED always has a read-after-write TeraBox receipt. */
    fun stateFor(category:String,uri:String):String?=readableDatabase.rawQuery(
        "SELECT state FROM jobs WHERE category=? AND content_uri=? AND account_scope=? AND account_scope<>'' LIMIT 1",
        arrayOf(category,uri,NduSettings.accountScope(app))).use{c->if(c.moveToFirst())c.getString(0)else null}
    internal data class CatalogueReplay(val scope:String,val category:String,val uri:String,val obligation:String,val receipt:NduRemoteReceipt)
    internal fun pendingCatalogue(scope:String,limit:Int):List<CatalogueReplay>{
        require(limit in 1..64)
        return readableDatabase.rawQuery("SELECT category,content_uri,obligation_key,remote_path,remote_size,remote_fs_id,remote_md5,verified_at,remote_sha256,readback_at FROM jobs "+
            "WHERE account_scope=? AND catalogue_pending=1 AND catalogue_retry_at<=? AND state='VERIFIED' AND NOT ("+invalidReceipt("")+") ORDER BY catalogue_retry_at,rowid LIMIT ?",
            arrayOf(scope,System.currentTimeMillis().toString(),limit.toString())).use{c->
            buildList{while(c.moveToNext())add(CatalogueReplay(scope,c.getString(0),c.getString(1),c.getString(2),
                NduRemoteReceipt(c.getString(3),c.getLong(4),c.getLong(5),c.getString(6),c.getLong(7),
                    readbackSha256=c.getString(8),readbackAt=c.getLong(9))))}
        }
    }
    private fun catalogueWhere()="account_scope=? AND category=? AND content_uri=? AND obligation_key=? AND state='VERIFIED' AND catalogue_pending=1 "+
        "AND remote_path=? AND remote_fs_id=? AND remote_size=? AND remote_md5=? AND remote_sha256=? AND readback_at=?"
    private fun catalogueArgs(r:CatalogueReplay)=arrayOf(r.scope,r.category,r.uri,r.obligation,r.receipt.path,r.receipt.fsId.toString(),
        r.receipt.size.toString(),checkNotNull(r.receipt.remoteMd5),checkNotNull(r.receipt.readbackSha256),r.receipt.readbackAt.toString())
    internal fun catalogueCurrent(r:CatalogueReplay):Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM jobs WHERE "+catalogueWhere(),catalogueArgs(r)).use{it.moveToFirst()}
    internal fun catalogueObserved(r:CatalogueReplay){
        writableDatabase.update("jobs",ContentValues().apply{put("catalogue_pending",0);put("catalogue_retry_at",0L)},catalogueWhere(),catalogueArgs(r))
    }
    internal fun catalogueRetry(r:CatalogueReplay,at:Long){
        writableDatabase.update("jobs",ContentValues().apply{put("catalogue_retry_at",at)},catalogueWhere(),catalogueArgs(r))
    }
    internal fun catalogueDue(scope:String):Long?=readableDatabase.rawQuery(
        "SELECT MIN(catalogue_retry_at) FROM jobs WHERE account_scope=? AND catalogue_pending=1 AND state='VERIFIED' AND NOT ("+invalidReceipt("")+")",
        arrayOf(scope)).use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
    fun receiptFor(uri:String):NduRemoteReceipt?=receiptForScoped(uri,NduSettings.accountScope(app))
    private fun invalidReceipt(alias:String):String{
        val p=if(alias.isEmpty())"" else alias+"."
        val library="content://"+app.packageName+".library/original/"
        return p+"remote_path IS NULL OR "+p+"remote_size IS NULL OR "+p+"remote_size<=0 OR "+p+"remote_fs_id IS NULL OR "+p+"remote_fs_id<=0 OR "+
            p+"remote_md5 IS NULL OR length("+p+"remote_md5)<>32 OR "+p+"remote_md5 GLOB '*[^0-9a-fA-F]*' OR "+p+"verified_at IS NULL OR "+p+"verified_at<=0"+
            if(app.packageName.startsWith("com.asterion.nexus"))" OR "+p+"destination_folder IS NULL OR "+p+"receipt_path IS NULL OR "+p+"receipt_path<>"+p+"destination_folder||'/'||"+p+"name"+
                " OR "+p+"remote_sha256 IS NULL OR length("+p+"remote_sha256)<>64 OR "+p+"remote_sha256 GLOB '*[^0-9a-f]*' OR "+p+"readback_at IS NULL OR "+p+"readback_at<=0"+
                " OR ("+p+"content_uri LIKE '"+library+"%' AND "+p+"content_uri<>'"+library+"'||"+p+"remote_sha256)" else ""
    }
    internal fun reconcileReceiptEvidence(){
        writableDatabase.execSQL("UPDATE jobs SET state='VERIFY_PENDING',retry_after=0,last_error='Saved copy requires verification' WHERE state='VERIFIED' AND ("+invalidReceipt("")+")")
    }
    internal fun receiptForScoped(uri:String,scope:String):NduRemoteReceipt?=receiptForPublication(uri,scope)
    internal fun receiptForPublication(uri:String,scope:String,category:String?=null,name:String?=null,
                                       destination:String?=null,folderId:Long?=null,
                                       sharedVideoLocation:Long?=null):NduRemoteReceipt? {
        require(sharedVideoLocation==null||sharedVideoLocation>0L&&category in setOf("images","videos")&&folderId!=null)
        // Android binds rawQuery selectionArgs via bindString; null is illegal.
        // Build only the optional predicates actually requested, identically in
        // the receipt and outstanding-obligation queries. Empty strings remain
        // literal values (not wildcards), and all values stay parameterized.
        val filters=buildList<Pair<String,String>>{
            category?.let{add("category" to it)}
            name?.let{add("name" to it)}
            destination?.let{NduSettings.validateDirectory(it);if(folderId==null||sharedVideoLocation!=null)add("destination_folder" to it)}
            folderId?.let{require(it>0&&destination!=null);add("destination_folder_id" to it.toString())}
            sharedVideoLocation?.let{add("edition_location" to it.toString())}
        }
        fun predicates(alias:String)=filters.joinToString(""){(column,_)->" AND "+alias+"."+column+"=?"}+
            (if(sharedVideoLocation==null)" AND ($alias.category NOT IN ('images','videos') OR $alias.edition_location IS NULL)" else "")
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
        val error:String?,val size:Long,val path:String?,val scope:String,val obligationKey:String,
        val receiptValid:Boolean,val destination:String?,val ledgerId:Long,val revision:Long,
        val folderId:Long?,val fsId:Long?,val verifiedAt:Long,val md5:String?,val sha256:String?,
        val retryAt:Long,val providerHold:Long,val attempts:Int,val oneOffEpoch:Long=0L,
        val editionLocation:Long?=null,val authorityGeneration:Long=0L)
    internal enum class PublicationAction{PAUSE,RESUME,CANCEL,RETRY}
    internal data class PublicationEdge(val id:Long,val newer:Boolean)
    internal data class PublicationPage(val rows:List<NexusPublication>,val before:PublicationEdge?,val after:PublicationEdge?)
    private val publicationStates=listOf("PENDING","VERIFY_PENDING","PAUSED","CANCELLED","VERIFIED")
    private val originalPrefix get()="content://"+app.packageName+".library/original/%"
    private fun publicationRows(where:String,values:List<String>,newer:Boolean,limit:Int,
                                cancel:CancellationSignal?=null):List<NexusPublication>{
        val rows=mutableListOf<NexusPublication>()
        readableDatabase.rawQuery(
            "SELECT content_uri,name,state,last_error,remote_size,remote_path,account_scope,category||':'||obligation_key,"+
            "CASE WHEN "+invalidReceipt("")+" THEN 0 ELSE 1 END,destination_folder,ledger_id,row_revision,"+
            "destination_folder_id,remote_fs_id,verified_at,remote_md5,remote_sha256,retry_after,provider_hold,attempts,"+
            "CASE WHEN category='phone-upload' THEN (SELECT policy_epoch FROM confirmed_phone_uploads a "+
            "WHERE a.account_scope=jobs.account_scope AND a.content_uri=jobs.content_uri AND a.obligation_key=jobs.obligation_key "+
            "AND a.folder_id=jobs.destination_folder_id) ELSE 0 END,edition_location,authority_generation "+
            "FROM jobs WHERE account_scope<>'' AND content_uri LIKE ?"+where+
            " ORDER BY ledger_id "+(if(newer)"ASC" else "DESC")+" LIMIT "+limit,
            (listOf(originalPrefix)+values).toTypedArray(),cancel).use{c->
            while(c.moveToNext())rows.add(NexusPublication(c.getString(0),c.getString(1),c.getString(2),
                c.getString(3),c.getLong(4),c.getString(5),c.getString(6),c.getString(7),c.getInt(8)==1,c.getString(9),
                c.getLong(10),c.getLong(11),if(c.isNull(12))null else c.getLong(12),if(c.isNull(13))null else c.getLong(13),
                c.getLong(14),c.getString(15),c.getString(16),maxOf(c.getLong(17),c.getLong(18)),c.getLong(18),c.getInt(19),
                if(c.isNull(20))0L else c.getLong(20),if(c.isNull(21))null else c.getLong(21),c.getLong(22)))
        }
        return if(newer)rows.asReversed() else rows
    }
    /** The small activity board never lets a long pending queue hide every
     * paused, cancelled or saved record. The separate archive pages all rows. */
    fun nexusPublications():List<NexusPublication> = publicationStates.flatMap{
        publicationRows(" AND state=?",listOf(it),false,100)
    }.distinctBy{it.ledgerId}
    // Home and the full saving history must name the same set. A cancelled
    // request isn't pending; a pending check isn't a second download. Never
    // derive these numbers from a recent sample or decrypt account material.
    private val openPublicationFilter=" AND state IN ('PENDING','VERIFY_PENDING','PAUSED')"
    internal data class PublicationWork(val waiting:Long,val checks:Long,val paused:Long,val problems:Long){
        val total get()=waiting+checks+paused+problems
    }
    internal fun publicationWork():PublicationWork{
        return readableDatabase.rawQuery(
            "SELECT count(CASE WHEN state='PENDING' AND last_error IS NULL THEN 1 END),"+
            "count(CASE WHEN state='VERIFY_PENDING' AND last_error IS NULL THEN 1 END),"+
            "count(CASE WHEN state='PAUSED' THEN 1 END),"+
            "count(CASE WHEN state IN ('PENDING','VERIFY_PENDING') AND last_error IS NOT NULL THEN 1 END) "+
            "FROM jobs WHERE account_scope<>'' AND content_uri LIKE ?"+openPublicationFilter,
            arrayOf(originalPrefix)).use{cursor->
            check(cursor.moveToFirst())
            PublicationWork(cursor.getLong(0),cursor.getLong(1),cursor.getLong(2),cursor.getLong(3))
        }
    }
    internal fun publicationPage(state:String?,edge:PublicationEdge?,name:String="",cancel:CancellationSignal?=null):PublicationPage{
        require(state==null||state=="ISSUES"||state=="OPEN"||state in publicationStates)
        cancel?.throwIfCanceled()
        val search=FgFilenameSearch.needle(name).takeIf{it.isNotEmpty()}
        // User text is literal. '%' and '_' in a filename are not SQL wildcards.
        val stateFilter=when(state){
            null->""
            "OPEN"->openPublicationFilter
            "ISSUES"->" AND state IN ('PENDING','VERIFY_PENDING') AND last_error IS NOT NULL"
            else->" AND state=?"
        }+(if(search==null)"" else " AND instr(nexus_fold_name(name),?)>0")
        val args=listOfNotNull(state?.takeIf{it in publicationStates},search)
        val newer=edge?.newer==true
        val comparison=if(edge==null)"" else if(newer)" AND ledger_id>?" else " AND ledger_id<?"
        val rows=publicationRows(stateFilter+comparison,args+listOfNotNull(edge?.id?.toString()),newer,48,cancel)
        fun hasMore(id:Long,above:Boolean)=readableDatabase.rawQuery(
            "SELECT 1 FROM jobs WHERE account_scope<>'' AND content_uri LIKE ?"+stateFilter+
                (if(above)" AND ledger_id>?" else " AND ledger_id<?")+" LIMIT 1",
            (listOf(originalPrefix)+args+id.toString()).toTypedArray(),cancel).use{it.moveToFirst()}
        val first=rows.firstOrNull()?.ledgerId
        val last=rows.lastOrNull()?.ledgerId
        return PublicationPage(rows,first?.takeIf{hasMore(it,true)}?.let{PublicationEdge(it,true)},
            last?.takeIf{hasMore(it,false)}?.let{PublicationEdge(it,false)})
    }
    internal fun publication(id:Long)=publicationRows(" AND ledger_id=?",listOf(id.toString()),false,1).singleOrNull()
    /** A cleanup retry is an explicit action on this verified receipt,
     * not a new upload or a retry of a failed sibling. Leave all job state
     * and readback facts intact. */
    @Synchronized internal fun renewPhoneCleanup(row:NexusPublication,epoch:Long):Boolean{
        if(row.state!="VERIFIED"||!row.receiptValid||!row.obligationKey.startsWith("phone-upload:")||
            row.folderId==null||row.folderId<=0L||row.destination==null||epoch!=NduSettings.policyEpoch(app))return false
        NduSettings.requestPhoneWake(app,epoch)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            if(publication(row.ledgerId)!=row||!acceptsPhoneApproval(epoch))return false
            db.execSQL("INSERT OR REPLACE INTO confirmed_phone_uploads(account_scope,content_uri,obligation_key,folder_id,policy_epoch) VALUES(?,?,?,?,?)",
                arrayOf(row.scope,row.uri,row.obligationKey.substringAfter(':'),row.folderId,epoch))
            db.setTransactionSuccessful()
            return true
        }finally{db.endTransaction()}
    }
    /** A retry applies to one shown obligation, never to every publication
     * of the same bytes in this account. The compare and transition occur
     * under one writer lock, including the original URI and destination. */
    @Synchronized internal fun command(row:NexusPublication,action:PublicationAction,oneOff:Long=0L):Boolean{
        val renew=row.obligationKey.startsWith("phone-upload:")&&
            action in setOf(PublicationAction.RESUME,PublicationAction.RETRY)
        if(renew!=(oneOff!=0L))return false
        if(oneOff!=0L){
            if(row.folderId==null||row.folderId<=0L||row.destination==null||oneOff!=NduSettings.policyEpoch(app))return false
            // No settings monitor may be acquired under a SQLite write lock.
            NduSettings.requestPhoneWake(app,oneOff)
        }
        val db=writableDatabase
        // Never announce an inner transaction that the outer writer could
        // roll back. Pause/cancel own their entire durable transition.
        val stopping=row.obligationKey.startsWith("phone-upload:")&&
            (action==PublicationAction.PAUSE||action==PublicationAction.CANCEL)
        if(stopping&&db.inTransaction())return false
        db.beginTransactionNonExclusive()
        try{
            if(publication(row.ledgerId)!=row)return false
            val pending=row.state=="PENDING"||row.state=="VERIFY_PENDING"
            val values=ContentValues()
            when(action){
                PublicationAction.PAUSE->{
                    // Already held. A pause followed by resume must not
                    // discard the collision and silently reclaim this name.
                    if(!pending||row.error==PHONE_NAME_HOLD)return false
                    values.put("state","PAUSED");values.put("last_error","Publication paused")
                }
                PublicationAction.CANCEL->{
                    if(!pending&&row.state!="PAUSED")return false
                    values.put("state","CANCELLED");values.put("last_error","Publication cancelled; retained original preserved")
                }
                PublicationAction.RESUME,PublicationAction.RETRY->{
                    if(action==PublicationAction.RESUME){
                        if(row.state!="PAUSED")return false
                    }else{
                        if(!(pending||row.state=="VERIFIED"&&!row.receiptValid)||
                            row.error=="Waiting for source authorization"||row.providerHold>System.currentTimeMillis())return false
                    }
                    val retaining=row.fsId!=null||row.path!=null||row.state in setOf("VERIFY_PENDING","VERIFIED")
                    values.put("state",if(retaining)"VERIFY_PENDING" else "PENDING")
                    values.put("retry_after",row.providerHold);values.putNull("last_error")
                }
            }
            val updated=db.update("jobs",values,
                "ledger_id=? AND row_revision=? AND content_uri=? AND account_scope=? AND category=? AND obligation_key=? AND state=?",
                arrayOf(row.ledgerId.toString(),row.revision.toString(),row.uri,row.scope,row.obligationKey.substringBefore(':'),
                    row.obligationKey.substringAfter(':'),row.state))
            if(updated!=1)return false
            if(row.error==PHONE_NAME_HOLD&&action==PublicationAction.RETRY){
                // Even if the policy epoch did not change, a delayed worker
                // from the conflicting attempt cannot consume this retry.
                if(!renew||db.update("jobs",ContentValues().apply{
                        put("authority_generation",Math.incrementExact(row.authorityGeneration))
                    },"ledger_id=? AND authority_generation=?",
                    arrayOf(row.ledgerId.toString(),row.authorityGeneration.toString()))!=1)return false
            }
            if(oneOff!=0L){
                if(!acceptsPhoneApproval(oneOff))return false
                db.execSQL("INSERT OR REPLACE INTO confirmed_phone_uploads(account_scope,content_uri,obligation_key,folder_id,policy_epoch) VALUES(?,?,?,?,?)",
                    arrayOf(row.scope,row.uri,row.obligationKey.substringAfter(':'),checkNotNull(row.folderId),oneOff))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        // Only a committed stop can interrupt the prior worker. The UI
        // revision changes for history too; the worker authority does not.
        if(stopping)NduPhoneBodyCancellation.live.revoke(NduPhoneBodyCancellation.Owner(
            row.scope,row.uri,row.obligationKey.substringAfter(':'),row.authorityGeneration))
        return true
    }
    /** Continuations are scan positions, never proof of eligibility, cleanup
     * or receipt delivery. Bound each pass so a moving tail cannot starve
     * changes behind the cursor. The next pass revisits every retained row. */
    internal enum class RecoveryKind {STAGING,ACQUISITION,GALLERY}
    internal data class Sweep(val kind:RecoveryKind,val owner:String,val run:String,val visited:Long,val ceiling:Long)
    internal fun sweep(kind:RecoveryKind,owner:String,ceiling:()->Long):Sweep?{
        require(owner.isNotBlank())
        fun retained()=readableDatabase.rawQuery("SELECT run,visited,ceiling FROM publication_sweeps WHERE kind=? AND owner=?",
            arrayOf(kind.name,owner)).use{c->
                if(c.moveToFirst())Sweep(kind,owner,c.getString(0),c.getLong(1),c.getLong(2)) else null
            }
        retained()?.let{return it}
        val last=ceiling()
        if(last<=0L)return null
        writableDatabase.insertWithOnConflict("publication_sweeps",null,ContentValues().apply{
            put("kind",kind.name);put("owner",owner);put("run",java.util.UUID.randomUUID().toString())
            put("visited",0L);put("ceiling",last)
        },SQLiteDatabase.CONFLICT_IGNORE)
        return checkNotNull(retained())
    }
    private fun Sweep.binding()=arrayOf(kind.name,owner,run,visited.toString(),ceiling.toString())
    private val sweepWhere="kind=? AND owner=? AND run=? AND visited=? AND ceiling=?"
    internal fun advance(sweep:Sweep,id:Long):Sweep{
        require(id>sweep.visited&&id<=sweep.ceiling)
        check(writableDatabase.update("publication_sweeps",ContentValues().apply{put("visited",id)},
            sweepWhere,sweep.binding())==1){"Recovery position changed"}
        return sweep.copy(visited=id)
    }
    internal fun finish(sweep:Sweep){
        check(writableDatabase.delete("publication_sweeps",sweepWhere,sweep.binding())==1){"Recovery pass changed"}
    }
    /** Multiple destinations can share one library URI. Cleanup must name
     * the actual remote object in a valid readback receipt for this scope. */
    internal fun exactStagingReceipt(uri:String,scope:String,remote:com.asterion.nexus.NexusRegistry.RemoteLocation,
                                     phoneOwned:Boolean,oneOff:Long=0L,sharedVideoLocation:Long?=null):Boolean{
        if(sharedVideoLocation!=null&&(sharedVideoLocation<=0L||phoneOwned||oneOff!=0L))return false
        if(scope.isBlank()||remote.fsId<=0L||remote.length<=0L||
            uri!=com.asterion.nexus.NexusLibraryProvider.uriFor(app,remote.sha256).toString())return false
        if(oneOff!=0L&&!phoneOwned)return false
        // Only a picker intake can authorize staging cleanup. An in-place
        // Library or edition receipt is not a grant over identical bytes.
        val owner=when{
            phoneOwned->" AND category='phone-upload' AND edition_location IS NULL"
            sharedVideoLocation!=null->" AND category IN ('images','videos') AND edition_location=?"
            else->" AND category<>'phone-upload' AND (category NOT IN ('images','videos') OR edition_location IS NULL)"
        }
        return readableDatabase.rawQuery("SELECT 1 FROM jobs WHERE content_uri=? AND account_scope=? AND state='VERIFIED'"+
            " AND remote_fs_id=? AND remote_path=? AND remote_size=? AND lower(remote_md5)=? AND remote_sha256=?"+
            " AND NOT ("+invalidReceipt("")+")"+owner+phoneFilter(oneOff)+
            " AND NOT EXISTS (SELECT 1 FROM jobs pending WHERE pending.content_uri=jobs.content_uri AND "+
            "(pending.state<>'VERIFIED' OR "+invalidReceipt("pending")+")) LIMIT 1",
            arrayOf(uri,scope,remote.fsId.toString(),remote.path,remote.length.toString(),remote.md5,remote.sha256)+
                listOfNotNull(sharedVideoLocation?.toString())).use{it.moveToFirst()}
    }
    /** A temporary independently issued reading output can release its
     * local staging only on the exact edition-location publication receipt.
     * A same-SHA donor, historical unbound job, or ordinary phone picker
     * upload never supplies this authorization. */
    internal fun exactReadingStagingReceipt(uri:String,scope:String,remote:com.asterion.nexus.NexusRegistry.RemoteLocation,
                                            edition:Long,oneOff:Long):Boolean{
        if(edition<=0||scope.isBlank()||remote.fsId<=0||remote.length<=0||
            uri!=com.asterion.nexus.NexusLibraryProvider.uriFor(app,remote.sha256).toString())return false
        return readableDatabase.rawQuery("SELECT 1 FROM jobs WHERE content_uri=? AND account_scope=? AND state='VERIFIED'"+
            " AND edition_location=? AND category IN ('books','comics','phone-upload')"+
            " AND remote_fs_id=? AND remote_path=? AND remote_size=? AND lower(remote_md5)=? AND remote_sha256=?"+
            " AND NOT ("+invalidReceipt("")+")"+phoneFilter(oneOff)+
            " AND NOT EXISTS (SELECT 1 FROM jobs pending WHERE pending.content_uri=jobs.content_uri AND "+
            "(pending.state<>'VERIFIED' OR "+invalidReceipt("pending")+")) LIMIT 1",
            arrayOf(uri,scope,edition.toString(),remote.fsId.toString(),remote.path,remote.length.toString(),remote.md5,remote.sha256)).use{it.moveToFirst()}
    }
    /** A manual selection is never silently reported as a new transfer if
     * an earlier request was paused, cancelled or verified. */
    internal fun phonePublication(uri:String,scope:String,name:String,folder:Long):NexusPublication? {
        require(folder>0)
        val rows=publicationRows(" AND category='phone-upload' AND content_uri=? AND account_scope=? AND name=? AND destination_folder_id=?",
            listOf(uri,scope,name,folder.toString()),false,2)
        check(rows.size<=1)
        return rows.singleOrNull()
    }
    internal fun hasScopedPublication(uri:String,scope:String):Boolean=readableDatabase.rawQuery("SELECT 1 FROM jobs WHERE content_uri=? AND account_scope=? LIMIT 1",arrayOf(uri,scope)).use{it.moveToFirst()}
    /** Look up the retained obligation of a saved Gallery/Video row, not
     * the newest upload sharing its digest. Older rows without a destination
     * or scope may recover only when the exact original has one candidate. */
    internal fun savedOriginalPublication(uri:String,scope:String?,category:String,name:String,
                                         destination:String?,folderId:Long?,sharedVideoLocation:Long?=null):NexusPublication?{
        require(folderId==null||folderId>0&&destination!=null)
        require(sharedVideoLocation==null||sharedVideoLocation>0L&&category in setOf("images","videos")&&folderId!=null)
        val filters=buildList{
            add("content_uri" to uri);add("category" to category);add("name" to name)
            scope?.let{add("account_scope" to it)}
            if(folderId!=null)add("destination_folder_id" to folderId.toString())
            if(folderId==null||sharedVideoLocation!=null)
                destination?.let{add("destination_folder" to NduSettings.validateDirectory(it))}
            sharedVideoLocation?.let{add("edition_location" to it.toString())}
        }
        return publicationRows(filters.joinToString(""){" AND "+it.first+"=?"}+
            (if(sharedVideoLocation==null)" AND edition_location IS NULL" else ""),
            filters.map{it.second},false,2).singleOrNull()
    }
    internal fun hasPublicationObligation(uri:String,scope:String,category:String,name:String,
                                           destination:String?=null,folderId:Long?=null,
                                           sharedVideoLocation:Long?=null):Boolean{
        require(folderId==null||folderId>0&&destination!=null)
        require(sharedVideoLocation==null||sharedVideoLocation>0L&&category in setOf("images","videos")&&folderId!=null)
        val checked=destination?.let(NduSettings::validateDirectory)
        val exactPath=checked?.takeIf{folderId==null||sharedVideoLocation!=null}
        val args=listOf(uri,scope,category,name)+listOfNotNull(exactPath,folderId?.toString(),
            sharedVideoLocation?.toString())
        return readableDatabase.rawQuery(
            "SELECT 1 FROM jobs WHERE content_uri=? AND account_scope=? AND category=? AND name=?"+
                (if(exactPath!=null)" AND destination_folder=?" else "")+
                (if(folderId!=null)" AND destination_folder_id=?" else "")+
                (if(sharedVideoLocation!=null)" AND edition_location=?" else
                    if(category in setOf("images","videos"))" AND edition_location IS NULL" else "")+" LIMIT 1",
            args.toTypedArray()).use{it.moveToFirst()}
    }
    /** State of one reservation, not the latest job sharing its bytes. */
    internal fun publicationState(uri:String,scope:String,category:String,name:String,
                                  destination:String?=null):String?=readableDatabase.rawQuery(
        "SELECT state FROM jobs WHERE content_uri=? AND account_scope=? AND category=? AND name=?"+
            (if(destination!=null)" AND destination_folder=?" else "")+
            " AND (category NOT IN ('images','videos') OR edition_location IS NULL) ORDER BY CASE WHEN state='VERIFIED' THEN 1 ELSE 0 END LIMIT 1",
        (listOf(uri,scope,category,name)+listOfNotNull(destination?.let(NduSettings::validateDirectory))).toTypedArray()).use{
        if(it.moveToFirst())it.getString(0)else null
    }
    internal fun publicationScopes(uri:String,category:String,name:String):List<String>{
        val scopes=mutableListOf<String>()
        readableDatabase.rawQuery("SELECT DISTINCT account_scope FROM jobs WHERE content_uri=? AND category=? AND name=? AND account_scope<>''"+
            " AND (category NOT IN ('images','videos') OR edition_location IS NULL)",
            arrayOf(uri,category,name)).use{c->while(c.moveToNext())scopes+=c.getString(0)}
        return scopes
    }
    fun hasAnyPublication(uri:String):Boolean=readableDatabase.rawQuery("SELECT 1 FROM jobs WHERE content_uri=? LIMIT 1",arrayOf(uri)).use{it.moveToFirst()}
    internal fun hasPendingPublication(uri:String):Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM jobs WHERE content_uri=? AND (state<>'VERIFIED' OR "+invalidReceipt("")+") LIMIT 1",arrayOf(uri)
    ).use{it.moveToFirst()}
    internal fun retryUnroutedCategory(scope:String,category:String){
        writableDatabase.execSQL("UPDATE jobs SET retry_after=0,last_error=NULL WHERE account_scope=? AND category=? AND destination_folder IS NULL AND state IN ('PENDING','VERIFY_PENDING')"+ELIGIBLE_PUBLICATION,
            arrayOf(scope,category))
    }
    internal data class Waiting(val count:Int,val dueAt:Long?)
    /** A single aggregate, using the same scope and persisted eligibility as
     * nextBatchScoped. Neither a pause nor a revoked sibling warrants a wake. */
    internal fun waitingScoped(scope:String,nexusOnly:Boolean,oneOff:Long=0L):Waiting=readableDatabase.rawQuery(
        "SELECT COUNT(*),MIN(CASE WHEN provider_hold>retry_after THEN provider_hold ELSE retry_after END) "+
            "FROM jobs WHERE account_scope=? AND state IN ('PENDING','VERIFY_PENDING')"+ELIGIBLE_PUBLICATION+phoneFilter(oneOff)+
            if(nexusOnly)" AND content_uri LIKE ?" else "",
        if(nexusOnly)arrayOf(scope,"content://"+app.packageName+".library/original/%") else arrayOf(scope)
    ).use{check(it.moveToFirst());Waiting(it.getInt(0),if(it.isNull(1))null else it.getLong(1))}
    internal fun pendingScoped(scope:String,nexusOnly:Boolean,oneOff:Long=0L):Int=waitingScoped(scope,nexusOnly,oneOff).count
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
        return Status(pending,complete,err?.let(NexusPublicationIssue::explain),rechecking,last)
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
