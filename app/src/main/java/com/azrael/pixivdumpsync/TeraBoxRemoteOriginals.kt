package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import com.openlocal.office.core.FgProviderRateGate
import com.openlocal.office.core.FgTeraboxClient
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/**
 * Server-side TeraBox acquisition of public original file URLs. The phone
 * sends only the URL and cloud destination; no file media is written to local
 * storage by this lane.
 *
 * Pages, player embeds, HLS manifests, private/session downloads and locally
 * assembled EPUB/ZIP are NOT eligible. They require a verified publisher
 * original and cloud-capable packaging first. Never fall back to device save
 * just because this cloud lane reports an unsupported source.
 */
internal object TeraBoxRemoteOriginals {
    private val extensions=setOf("png","jpg","jpeg","gif","webp","avif",
        "mp4","m4v","mkv","webm","mov","mp3","flac","m4a","wav",
        "opus","ogg","zip","epub","cbz","7z","rar","pdf",
        "blend","fbx","obj","glb","gltf","stl","pmx","pmd","vmd",
        "vpd","vrm","moc3","psd","kra","clip","unitypackage",
        "pak","xp3","rpa","rpy","apk","torrent")
    private val dnsName=Regex("""(?i)^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,30}$""")
    private val privateName=Regex("""(?i)(?:^localhost$|\.localhost$|\.local$|\.internal$|\.lan$|\.home$|\.test$|\.invalid$)""")
    private val authParameters=Regex("""(?i)(?:^|[&;])(?:username|password|passwd|access_token|cookie|authorization)=""")
    /** Classification only, not permission to import a URL. Signed file
     * links must also bypass website/HTML catalogue discovery. */
    fun hasKnownFileExtension(path:String):Boolean=
        path.substringAfterLast('/').substringAfterLast('.',missingDelimiterValue="")
            .lowercase(Locale.ROOT) in extensions

    fun verifiedPublicFileLink(url:String):Boolean=runCatching {
        val value=URI(url)
        val host=value.host.orEmpty().lowercase(Locale.ROOT)
        if(value.scheme!="https" || value.userInfo!=null ||
            value.fragment!=null || value.rawFragment!=null ||
            value.port !in setOf(-1,443) || url.length !in 16..3500 ||
            !dnsName.matches(host) || privateName.containsMatchIn(host) ||
            value.rawPath.orEmpty().contains("..") ||
            authParameters.containsMatchIn(value.rawQuery.orEmpty()))
            return@runCatching false
        hasKnownFileExtension(value.path.orEmpty()) && value.path.orEmpty().substringAfterLast('/')
            .length in 5..200
    }.getOrDefault(false)
    fun safeName(url:String):String {
        require(verifiedPublicFileLink(url)){"Not a public original HTTPS file URL"}
        // TeraBox takes the source URL and destination folder, not a local
        // rename. The expected leaf must be the exact publisher filename.
        val rawLeaf=URI(url).rawPath.orEmpty().substringAfterLast('/')
        val name=URI("/"+rawLeaf).path.orEmpty().removePrefix("/")
        require(hasKnownFileExtension(name)&&name.none{it.isISOControl()||it=='�'}&&
            runCatching{NduTeraboxClient.safeFileName(name)==name}.getOrDefault(false)){
            "This cloud original does not have an exact safe filename"
        }
        return name
    }
    fun identity(url:String):String {
        require(verifiedPublicFileLink(url)){"Remote cloud URL not eligible"}
        return MessageDigest.getInstance("SHA-256").digest(
            url.toByteArray(Charsets.UTF_8)).joinToString(""){
            "%02x".format(it.toInt() and 255)
        }
    }
    /** Provider readback cooldowns apply to accepted imports too. Their
     * independent verification interval must not shorten that deadline. */
    internal fun retryDeadline(now:Long,backoff:Long,submitted:Boolean,retry:Boolean,provider:Long?):Long{
        if(!submitted&&!retry)return 0L
        val delay=if(submitted)maxOf(backoff,120_000L) else backoff
        val local=if(now>Long.MAX_VALUE-delay)Long.MAX_VALUE else now+delay
        return maxOf(local,provider?:0L)
    }

    internal const val TASK_PAGE_SIZE=30
    internal const val LAST_TASK_PAGE=1000

    private fun taskRows(records:org.json.JSONObject):org.json.JSONArray?{
        val data=records.optJSONObject("data")?:return null
        return data.optJSONArray("list")?:data.optJSONArray("records")
    }

    /** Walk only full pages. A short page ends this pass, while a response
     * without the known record shape is not proof of an exhausted history. */
    internal fun nextTaskPage(page:Int,records:org.json.JSONObject):Int{
        require(page in 1..LAST_TASK_PAGE)
        val count=taskRows(records)?.length()?:return page
        if(count>TASK_PAGE_SIZE)return page
        return if(count==TASK_PAGE_SIZE&&page<LAST_TASK_PAGE)page+1 else 1
    }

    /** A file is not cloud-verified by an HTTP 200 task submission alone. */
    fun matchingTask(records:org.json.JSONObject,
                     expectedId:String?,expectedUrl:String,expectedDestination:String?=null):Boolean {
        val list=taskRows(records)?:return false
        for(i in 0 until list.length()){
            val row=list.optJSONObject(i)?:continue
            val ids=listOf(row.optString("task_id"),
                row.optString("taskid"),row.optString("id")).filter{it.isNotBlank()}
            val urls=listOf(row.optString("url"),row.optString("source_url"),row.optString("urls")).filter{it.isNotBlank()}
            val destinations=listOf(row.optString("upload_to"),row.optString("save_path"),
                row.optString("destination")).filter{it.isNotBlank()}
            // A ticket, a URL, and a destination each describe one object.
            // Conflicting aliases on the same row are not corroboration.
            if(ids.distinct().size>1||urls.distinct().size>1||destinations.distinct().size>1)continue
            if(urls.isNotEmpty()&&expectedUrl !in urls)continue
            if(expectedDestination!=null&&destinations.isNotEmpty()&&expectedDestination !in destinations)continue
            if(expectedId!=null && expectedId in ids)return true
            // A response lost after submission must not cause another remote
            // import. Without a task ID require exact URL AND destination.
            if(expectedId==null && expectedDestination!=null && expectedUrl in urls &&
                expectedDestination in destinations)return true
        }
        return false
    }
}

internal class TeraBoxRemoteQueue(ctx:Context):
    SQLiteOpenHelper(ctx.applicationContext,
        "asterion_terabox_remote_originals.sqlite",null,5) {
    private val app=ctx.applicationContext
    private fun scope()=NduSettings.currentAccountScope(app)

    data class Record(val id:String,val encryptedUrl:String,
                      val category:String,val filename:String,
                      val destination:String,val state:String,
                      val taskId:String?,val attempts:Int,
                      val retryAfter:Long,val updatedAt:Long,val taskPage:Int)
    /** Conservative TeraBox server-side transfer admission; URL imports are
     * truly remote, not simultaneously buffered on the Android device. */
    data class Summary(val pending:Int,val active:Int,
                       val verified:Int,val failed:Int)

    /** Safe display metadata: signed origin URLs never appear in UI. */
    data class Display(val id:String,val category:String,val filename:String,
                       val state:String,val error:String?,val updatedAt:Long,
                       val accountScope:String="",val destination:String="",val receiptPath:String?=null,
                       val receiptSize:Long=0,val taskId:String?=null,
                       val loginRecovery:Int=0,val storedState:String=state,
                       val receiptFsId:Long=0,val receiptModified:Long=0,val receiptMd5:String?=null,
                       val receiptBrowser:String?=null){
        fun exactRevision(browser:String?)=if(state=="VERIFIED")
            NduRemoteImportProof.retained(browser,receiptBrowser,receiptPath,receiptSize,
                receiptFsId,receiptModified,receiptMd5)
            else null
    }
    fun stateForId(id:String,account:String=scope()):String?{
        if(!id.matches(Regex("[0-9a-f]{64}"))||account.isBlank())return null
        return readableDatabase.rawQuery(
            "SELECT state FROM remote_originals WHERE id=? AND account_scope=? AND account_scope<>'' LIMIT 1",
            arrayOf(id,account)).use{c->
            if(c.moveToFirst())c.getString(0) else null
        }
    }
    private val nexus=app.packageName.startsWith("com.asterion.nexus")
    private val receiptEvidence="""destination<>'' AND remote_size>0 AND remote_fs_id>0
        AND remote_path=destination||'/'||filename AND substr(remote_path,1,1)='/'"""
    // Mirror NduRemoteImportProof.retained: provider seconds are eligible
    // only if converted to positive milliseconds without overflow, and an
    // optional checksum must be a complete ASCII digest.
    private val nexusReceiptRevision="""remote_modified BETWEEN 1 AND 9223372036854775
        AND (remote_md5 IS NULL OR (typeof(remote_md5)='text' AND length(remote_md5)=32
          AND length(CAST(remote_md5 AS BLOB))=32
          AND lower(remote_md5) NOT GLOB '*[^0-9a-f]*'))"""
    private val receiptAccountPair="""(account_scope=? AND remote_browser_scope=?)"""
    private fun displayState(receipt:String)="CASE WHEN state='VERIFIED' AND NOT COALESCE(("+receipt+"),0) THEN 'HELD' "+
        "WHEN login_recovery<>0 AND state IN ('QUEUED','SUBMITTED') THEN 'HELD' "+
        "WHEN state IN ('ERROR','QUEUED') AND destination='' AND task_id IS NULL "+
        "AND (last_error LIKE 'Download destination:%' OR last_error LIKE 'Choose an existing TeraBox folder%') THEN 'HELD' ELSE state END"
    private data class DownloadAccess(val scopes:List<String>,val receipt:String,val bindings:List<String> = emptyList())
    /** Use one account view for both the projected state and the rows it
     * admits. A retained browser receipt cannot be adopted by a remap. */
    private fun downloadAccess():DownloadAccess{
        if(!nexus)return DownloadAccess(listOf(scope()).filter{it.isNotBlank()},receiptEvidence)
        val slots=NduSettings.uploadAccounts(app).filter{it.scope.isNotBlank()&&it.browserScope.isNotBlank()}
        if(slots.isEmpty())return DownloadAccess(emptyList(),"0")
        return DownloadAccess(slots.map{it.scope},
            receiptEvidence+" AND "+nexusReceiptRevision+" AND ("+
                slots.joinToString(" OR "){receiptAccountPair}+")",
            slots.flatMap{listOf(it.scope,it.browserScope)})
    }
    private fun visibleScopes():List<String> = downloadAccess().scopes

    fun hasVerifiedReceipt(id:String,account:String=scope()):Boolean{
        if(!id.matches(Regex("[0-9a-f]{64}"))||account.isBlank())return false
        val access=downloadAccess()
        if(account !in access.scopes)return false
        return readableDatabase.rawQuery(
            "SELECT 1 FROM remote_originals WHERE id=? AND account_scope=? AND state='VERIFIED' AND "+access.receipt+" LIMIT 1",
            (listOf(id,account)+access.bindings).toTypedArray()).use{it.moveToFirst()}
    }
    internal enum class Reselection(val detail:String){
        IN_LIBRARY("The exact original is already in Library"),
        TRACKED("The same original is already tracked in Downloads"),
        DIFFERENT_ROUTE("The original is already tracked for a different folder in this account. Check Downloads"),
        UNAVAILABLE("The exact retained TeraBox original couldn’t be reopened. Check the original account in Downloads")
    }
    private data class PriorSelection(val state:String,val category:String,val filename:String,val destination:String,
                                      val path:String?,val size:Long,val fsId:Long,val modified:Long,
                                      val md5:String?,val browser:String?)
    private val reuseLookup="""SELECT state,category,filename,destination,remote_path,remote_size,
        remote_fs_id,remote_modified,remote_md5,remote_browser_scope FROM remote_originals
        WHERE id=? AND account_scope=? AND account_scope<>'' AND state!='CANCELLED' LIMIT 1"""
    private fun priorSelection(id:String,account:String):PriorSelection?=
        readableDatabase.rawQuery(reuseLookup,arrayOf(id,account)).use{c->
            if(!c.moveToFirst())null else PriorSelection(c.getString(0),c.getString(1),c.getString(2),
                c.getString(3),c.getString(4),c.getLong(5),c.getLong(6),c.getLong(7),c.getString(8),c.getString(9))
        }

    /** Join a verified server-side URL import to the current retained
     * Library row, without a new HTTP request or opening the file. Unlike
     * a queued claim, this is bound to the exact imported object revision.
     * Supported across every remote-import category. */
    internal fun retainedLibraryMatch(url:String,owner:NduSettings.UploadAccount,
        index:com.openlocal.office.core.FgTeraboxSearchIndex,generation:Int):Boolean{
        if(!TeraBoxRemoteOriginals.verifiedPublicFileLink(url)||generation<=0||!NduSettings.stillAuthorized(app,owner))return false
        val uploadScope=owner.scope
        val browser=owner.browserScope
        val id=TeraBoxRemoteOriginals.identity(url)
        val record=priorSelection(id,uploadScope)?.takeIf{it.state=="VERIFIED"}?:return false
        val revision=NduRemoteImportProof.retained(browser,record.browser,record.path,record.size,
            record.fsId,record.modified,record.md5)?:return false
        val selected=index.previewExact(generation,revision.path)?.media?:return false
        return selected.objectId.toLongOrNull()==revision.objectId&&selected.size==revision.size&&
            selected.modified==revision.modified&&revision.matchesChecksum(selected.checksum)&&
            priorSelection(id,uploadScope)==record&&NduSettings.stillAuthorized(app,owner)
    }

    /** The selected URL may already have travelled through direct TeraBox
     * import rather than Android staging. Do not treat another account,
     * same filename or same digest as its prior request. An accepted or
     * unavailable exact row is not permission to start a second transfer. */
    internal fun reopenTrackedSelection(ctx:Context,url:String,category:String,uploadScope:String):Reselection?{
        if(category !in setOf("images","videos")||uploadScope.isBlank()||
            !TeraBoxRemoteOriginals.verifiedPublicFileLink(url))return null
        val id=TeraBoxRemoteOriginals.identity(url)
        val record=priorSelection(id,uploadScope)?:return null
        return try{
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Download selection interrupted")
            val lease=NduSettings.uploadAccounts(ctx).singleOrNull{it.scope==uploadScope}
                ?:return Reselection.UNAVAILABLE
            if(!NduSettings.stillAuthorized(ctx,lease)||
                com.asterion.nexus.NexusCloudPublication.directDestination(ctx)!=uploadScope)
                return Reselection.UNAVAILABLE
            val wanted=com.asterion.nexus.NexusPublicationFolders.configuredForJob(ctx,uploadScope,category)
            if(record.category!=category||record.filename!=TeraBoxRemoteOriginals.safeName(url)||
                (wanted!=null&&record.destination.isNotBlank()&&wanted!=record.destination))
                return Reselection.DIFFERENT_ROUTE
            if(record.state!="VERIFIED")return Reselection.TRACKED
            val revision=NduRemoteImportProof.retained(lease.browserScope,record.browser,
                record.path,record.size,record.fsId,record.modified,record.md5)
                ?:return Reselection.UNAVAILABLE
            check(record.destination.isNotBlank()&&revision.path==record.destination+"/"+record.filename)
            val cloud=FgTeraboxClient.forScope(ctx,lease.browserScope)
            cloud.requireScope(lease.browserScope)
            check(cloud.sameAuthorizedSession(lease.browserScope,lease.token))
            revision.requireDetails(cloud.selectedFileDetails(revision.path))
            val bytes=minOf(4096L,revision.size).toInt()
            check(cloud.readRange(revision.path,0L,bytes,revision.size,revision).size==bytes)
            revision.requireDetails(cloud.selectedFileDetails(revision.path))
            check(cloud.sameAuthorizedSession(lease.browserScope,lease.token)&&
                NduSettings.stillAuthorized(ctx,lease)&&
                com.asterion.nexus.NexusCloudPublication.directDestination(ctx)==uploadScope)
            check(priorSelection(id,uploadScope)==record)
            Reselection.IN_LIBRARY
        }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
        catch(cancel:InterruptedException){throw cancel}
        catch(cancel:java.io.InterruptedIOException){
            if(Thread.currentThread().isInterrupted)throw cancel
            Reselection.UNAVAILABLE
        }
        catch(_:Exception){Reselection.UNAVAILABLE}
    }

    fun recent(limit:Int=100):List<Display> = listForDownloads(emptyList(),limit)
    fun listForDownloads(states:List<String>,limit:Int):List<Display>{
        val access=downloadAccess()
        if(access.scopes.isEmpty())return emptyList()
        val found=ArrayList<Display>()
        val where=if(states.isEmpty())"" else " WHERE shown_state IN ("+states.joinToString(","){"?"}+")"
        readableDatabase.rawQuery(
            "SELECT id,category,filename,shown_state,last_error,updated_at,account_scope,destination,"+
                "CASE WHEN shown_state='VERIFIED' THEN remote_path END,remote_size,task_id,login_recovery,state,"+
                "remote_fs_id,remote_modified,remote_md5,remote_browser_scope "+
                "FROM (SELECT remote_originals.*,("+displayState(access.receipt)+") AS shown_state FROM remote_originals "+
                "WHERE state!='CANCELLED' AND account_scope IN ("+access.scopes.joinToString(","){"?"}+"))"+
                where+" ORDER BY updated_at DESC,id LIMIT ?",
            (access.bindings+access.scopes+states+limit.coerceIn(1,300).toString()).toTypedArray()).use{c->
            while(c.moveToNext())found.add(Display(c.getString(0),c.getString(1),c.getString(2),c.getString(3),
                c.getString(4),c.getLong(5),c.getString(6),c.getString(7),c.getString(8),c.getLong(9),c.getString(10),
                c.getInt(11),c.getString(12),c.getLong(13),c.getLong(14),c.getString(15),c.getString(16)))
        }
        return found
    }
    /** The same derived receipt and mapping states drive full counters. */
    fun downloadStateCounts():Map<String,Int>{
        val access=downloadAccess()
        if(access.scopes.isEmpty())return emptyMap()
        return readableDatabase.rawQuery(
            "SELECT ("+displayState(access.receipt)+") AS display_state,COUNT(*) FROM remote_originals WHERE state!='CANCELLED' "+
                "AND account_scope IN ("+access.scopes.joinToString(","){"?"}+") GROUP BY display_state",
            (access.bindings+access.scopes).toTypedArray()
        ).use{rows->buildMap{
            while(rows.moveToNext())put(rows.getString(0),rows.getInt(1))
        }}
    }
    /** Authentication holds do not own the original, task or retry clock. */
    internal fun holdRejectedLogin(scope:String):Int {
        require(scope.isNotBlank())
        return changeLoginState(scope,1,"state IN ('QUEUED','SUBMITTED') AND login_recovery<>1")
    }
    internal fun sessionRestored(scope:String):Int {
        require(scope.isNotBlank())
        return changeLoginState(scope,2,"login_recovery=1")
    }
    private fun changeLoginState(scope:String,target:Int,condition:String):Int =
        advance("login_recovery="+target,"account_scope=? AND "+condition,scope)

    /** Use this same monotonic revision for owner and worker transitions.
     * Two UI actions within one wall-clock tick are still distinct. */
    private fun advance(values:String,where:String,vararg args:String):Int =
        writableDatabase.compileStatement("UPDATE remote_originals SET "+values+",updated_at=MAX(updated_at+1,?) WHERE "+where).use{statement->
            statement.bindLong(1,System.currentTimeMillis())
            args.forEachIndexed{index,arg->statement.bindString(index+2,arg)}
            statement.executeUpdateDelete()
        }

    /** Read-only recheck for the specific import's original account dialog. */
    internal fun loginHoldIsCurrent(shown:Display):Boolean{
        if(shown.state!="HELD"||shown.loginRecovery!=1||shown.storedState !in setOf("QUEUED","SUBMITTED")||
            shown.accountScope.isBlank())return false
        return readableDatabase.rawQuery("SELECT 1 FROM remote_originals WHERE "+
            "account_scope=? AND id=? AND state=? AND category=? AND filename=? AND destination=? "+
            "AND COALESCE(task_id,'')=? AND updated_at=? AND login_recovery=1",
            arrayOf(shown.accountScope,shown.id,shown.storedState,shown.category,shown.filename,
                shown.destination,shown.taskId.orEmpty(),shown.updatedAt.toString())).use{it.moveToFirst()}
    }

    /** A verified renewal only makes a precise owner retry possible. In
     * particular, an uncertain SUBMITTED import remains query-only. */
    fun retryAfterReconnect(shown:Display):Boolean {
        if(shown.state!="HELD"||shown.loginRecovery!=2||shown.storedState !in setOf("QUEUED","SUBMITTED")||
            shown.accountScope !in visibleScopes())return false
        return advance("login_recovery=0",
            "account_scope=? AND id=? AND state=? AND category=? AND filename=? AND destination=? "+
                "AND COALESCE(task_id,'')=? AND updated_at=? AND login_recovery=2",
            shown.accountScope,shown.id,shown.storedState,shown.category,shown.filename,
            shown.destination,shown.taskId.orEmpty(),shown.updatedAt.toString())==1
    }
    fun pauseQueued(id:String):Boolean=pauseQueuedScoped(id,scope())
    fun pauseQueuedScoped(id:String,account:String):Boolean =
        account in visibleScopes() && advance("state='PAUSED'",
            "id=? AND account_scope=? AND state='QUEUED' AND task_id IS NULL AND login_recovery=0",id,account)>0
    fun resume(id:String):Boolean=resumeScoped(id,scope())
    fun resumeScoped(id:String,account:String):Boolean =
        account in visibleScopes() && advance("state='QUEUED',retry_after=0,last_error=NULL",
            "id=? AND account_scope=? AND state IN ('PAUSED','ERROR') AND task_id IS NULL",id,account)>0
    /** Never cancel or resubmit a potentially accepted import. */
    fun cancelUnsubmitted(id:String):Boolean=cancelUnsubmittedScoped(id,scope())
    fun cancelUnsubmittedScoped(id:String,account:String):Boolean =
        account in visibleScopes() && advance("state='CANCELLED'",
            "id=? AND account_scope=? AND state IN ('QUEUED','PAUSED','ERROR') AND task_id IS NULL",id,account)>0
    /** A changed mapping may wake only jobs which have never been submitted
     * and have no pinned destination. Never redirect an uncertain import. */
    internal fun retryUnroutedCategory(account:String,category:String){
        require(account.isNotBlank())
        advance("state='QUEUED',retry_after=0,last_error=NULL",
            "account_scope=? AND category=? AND destination='' AND task_id IS NULL "+
            "AND (state='QUEUED' OR (state='ERROR' AND (last_error LIKE 'Download destination:%' OR last_error LIKE 'Choose an existing TeraBox folder%')))",
            account,category)
    }
    fun nextDueDelayMs(now:Long=System.currentTimeMillis()):Long? {
        val accounts=if(app.packageName.startsWith("com.asterion.nexus"))
            NduSettings.uploadAccounts(app).map{it.scope} else listOf(scope()).filter{it.isNotBlank()}
        return accounts.mapNotNull{account->
            readableDatabase.rawQuery("SELECT MIN(retry_after) FROM remote_originals "+
                "WHERE state IN ('QUEUED','SUBMITTED') AND account_scope=? AND account_scope<>'' AND login_recovery=0",arrayOf(account)).use{c->
                if(!c.moveToFirst()||c.isNull(0))null else (c.getLong(0)-now).coerceAtLeast(1000L)
            }
        }.minOrNull()
    }
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE remote_originals(
            id TEXT NOT NULL,
            account_scope TEXT NOT NULL DEFAULT '',
            url_cipher TEXT NOT NULL,
            category TEXT NOT NULL,
            filename TEXT NOT NULL,
            destination TEXT NOT NULL,
            state TEXT NOT NULL DEFAULT 'QUEUED',
            task_id TEXT,
            attempts INTEGER NOT NULL DEFAULT 0,
            retry_after INTEGER NOT NULL DEFAULT 0,
            last_error TEXT,
            remote_path TEXT,
            remote_size INTEGER,
            remote_fs_id INTEGER,
            remote_modified INTEGER NOT NULL DEFAULT 0,
            remote_md5 TEXT,
            remote_browser_scope TEXT,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            login_recovery INTEGER NOT NULL DEFAULT 0,
            task_page INTEGER NOT NULL DEFAULT 1,
            PRIMARY KEY(account_scope,id)
        )""")
        db.execSQL("CREATE INDEX remote_original_state ON remote_originals(account_scope,state,retry_after)")
    }
    override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
        check(new==5&&old in 1..4){"Unknown cloud queue migration $old -> $new"}
        if(old>=2){
            if(old==2)db.execSQL("ALTER TABLE remote_originals ADD COLUMN login_recovery INTEGER NOT NULL DEFAULT 0")
            if(old<=3){
                db.execSQL("ALTER TABLE remote_originals ADD COLUMN remote_modified INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE remote_originals ADD COLUMN remote_md5 TEXT")
                db.execSQL("ALTER TABLE remote_originals ADD COLUMN remote_browser_scope TEXT")
            }
            db.execSQL("ALTER TABLE remote_originals ADD COLUMN task_page INTEGER NOT NULL DEFAULT 1")
            return
        }
        db.execSQL("ALTER TABLE remote_originals RENAME TO remote_originals_legacy")
        db.execSQL("DROP INDEX IF EXISTS remote_original_state")
        onCreate(db)
        // Historical jobs had no account evidence. Preserve them without
        // ever silently resuming a transfer into a different cloud account.
        val fields="id,url_cipher,category,filename,destination,state,task_id,attempts,retry_after,last_error,remote_path,remote_size,remote_fs_id,created_at,updated_at"
        db.execSQL("INSERT INTO remote_originals("+fields+") SELECT "+fields+" FROM remote_originals_legacy")
        db.execSQL("DROP TABLE remote_originals_legacy")
    }
    @Synchronized fun enqueue(ctx:Context,url:String,category:String,
                              explicitName:String?,account:String):Boolean{
        require(category in setOf("kyora","x","comics","videos","books",
            "games","assets","koikatsu","images","torrents",
            "creators","originals","kuroha","audio")){"Unknown remote destination module"}
        check(NduSettings.configured(ctx)){"Connect TeraBox before queuing cloud originals"}
        require(TeraBoxRemoteOriginals.verifiedPublicFileLink(url)){
            "This link is not a public original file; cloud-only transfer requires a resolved file URL"
        }
        // URL-based reservation occurs *before* the backend downloads bytes,
        // even when two modules request the same original simultaneously.
        check(account.isNotBlank()&&NduSettings.currentAccountScope(ctx)==account){
            "The chosen TeraBox account changed before reservation"
        }
        val id=TeraBoxRemoteOriginals.identity(url)
        // Remote TeraBox chooses the source filename; an unrelated article
        // title cannot rename the remote task's output or verify its receipt.
        val name=TeraBoxRemoteOriginals.safeName(url)
        val encrypted=DirectRetryVault.protect(url)
        // New Nexus jobs bind to an existing account-specific folder. If
        // unresolved, retain the reservation and resolve in the IO worker.
        val destination=if(ctx.packageName.startsWith("com.asterion.nexus"))
            com.asterion.nexus.NexusPublicationFolders.configuredForJob(ctx,account,category).orEmpty()
            else NduSettings.destination(ctx,category)+"/"+id.take(12)
        val row=ContentValues().apply{
            put("id",id);put("account_scope",account);put("url_cipher",encrypted);put("category",category)
            put("filename",name);put("destination",destination)
            put("state","QUEUED");put("created_at",System.currentTimeMillis())
            put("updated_at",System.currentTimeMillis())
        }
        val inserted=writableDatabase.insertWithOnConflict("remote_originals",
            null,row,SQLiteDatabase.CONFLICT_IGNORE)>0
        if(!inserted){
            // Explicitly re-selecting a cancelled original reuses its
            // canonical reservation. Never duplicate an in-flight task.
            advance("state='QUEUED',retry_after=0",
                "id=? AND account_scope=? AND state='CANCELLED'",id,account)
        }
        return inserted
    }
    fun summary():Summary{
        val found=HashMap<String,Int>()
        readableDatabase.rawQuery(
            "SELECT state,COUNT(*) FROM remote_originals WHERE account_scope=? AND account_scope<>'' GROUP BY state",
            arrayOf(scope())).use{c->
            while(c.moveToNext())found[c.getString(0)]=c.getInt(1)
        }
        return Summary(found.getOrDefault("QUEUED",0),
            found.getOrDefault("SUBMITTED",0),
            found.getOrDefault("VERIFIED",0),
            found.getOrDefault("ERROR",0))
    }
    private fun pending(limit:Int,account:String):List<Record>{
        val out=ArrayList<Record>()
        val query="""SELECT id,url_cipher,category,filename,destination,state,
            task_id,attempts,retry_after,updated_at,task_page
            FROM remote_originals
            WHERE account_scope=? AND account_scope<>'' AND state IN ('QUEUED','SUBMITTED') AND login_recovery=0 AND retry_after<=?
            ORDER BY CASE WHEN state='SUBMITTED' THEN 0 ELSE 1 END,
                created_at ASC LIMIT ?"""
        readableDatabase.rawQuery(query,arrayOf(
            account,System.currentTimeMillis().toString(),limit.coerceIn(1,100).toString()
        )).use{c->
            while(c.moveToNext())out.add(Record(c.getString(0),c.getString(1),
                c.getString(2),c.getString(3),c.getString(4),c.getString(5),
                c.getString(6),c.getInt(7),c.getLong(8),c.getLong(9),
                c.getInt(10).takeIf{it in 1..TeraBoxRemoteOriginals.LAST_TASK_PAGE}?:1))
        }
        return out
    }
    private fun advanceWorker(account:String,job:Record,values:ContentValues):Long?{
        val revision=maxOf(job.updatedAt+1,System.currentTimeMillis())
        values.put("updated_at",revision)
        return revision.takeIf{writableDatabase.update("remote_originals",values,
            "id=? AND account_scope=? AND state=? AND updated_at=? AND login_recovery=0",
            arrayOf(job.id,account,job.state,job.updatedAt.toString()))==1}
    }

    /** The preliminary path lookup avoids an unnecessary network probe. It
     * is not a reservation: another process can pass it for a different URL
     * with the same leaf. Only this single SQLite write authorizes a POST. */
    private fun claimSubmission(account:String,job:Record,retryAt:Long):Long?{
        val revision=maxOf(job.updatedAt+1,System.currentTimeMillis())
        val db=writableDatabase
        return db.compileStatement("""UPDATE remote_originals SET state='SUBMITTED',retry_after=?,updated_at=?
            WHERE account_scope=? AND id=? AND filename=? AND destination=? AND state='QUEUED'
            AND updated_at=? AND login_recovery=0 AND task_id IS NULL
            AND NOT EXISTS (SELECT 1 FROM remote_originals peer
                WHERE peer.account_scope=remote_originals.account_scope AND peer.id<>remote_originals.id
                AND peer.destination=remote_originals.destination AND peer.filename=remote_originals.filename
                AND peer.state IN ('SUBMITTED','VERIFIED'))
            AND (SELECT COUNT(*) FROM remote_originals live
                WHERE live.account_scope=remote_originals.account_scope AND live.state='SUBMITTED')<?""").use{
            it.bindLong(1,retryAt);it.bindLong(2,revision);it.bindString(3,account)
            it.bindString(4,job.id);it.bindString(5,job.filename);it.bindString(6,job.destination)
            it.bindLong(7,job.updatedAt);it.bindLong(8,MAX_REMOTE_IMPORTS.toLong())
            if(it.executeUpdateDelete()==1)revision else null
        }
    }

    private fun update(account:String,job:Record,state:String,taskId:String?=null,
                       receipt:NduRemoteReceipt?=null,error:String?=null,attempt:Int=0,
                       retryAfter:Long=0L,receiptBrowser:String?=null,taskPage:Int?=null):Boolean =
        advanceWorker(account,job,ContentValues().apply{
            put("state",state);put("retry_after",retryAfter)
            put("attempts",attempt)
            if(taskId!=null)put("task_id",taskId)
            if(taskPage!=null)put("task_page",taskPage)
            if(error!=null)put("last_error",error.take(150))
            else putNull("last_error")
            if(receipt!=null){
                put("remote_path",receipt.path)
                put("remote_size",receipt.size)
                put("remote_fs_id",receipt.fsId)
                if(receiptBrowser!=null){
                    put("remote_browser_scope",receiptBrowser)
                    put("remote_modified",receipt.remoteModifiedSeconds)
                    put("remote_md5",receipt.remoteMd5)
                }
            }
        })!=null
    /** Provider cooldown is an account-scoped wake fence, not a transfer
     * failure. Preserve later deadlines, exact claim state and retry budget. */
    private fun deferThrottledAccount(account:String,deadline:Long){
        writableDatabase.execSQL("UPDATE remote_originals SET retry_after=?,updated_at=MAX(updated_at+1,?) "+
            "WHERE account_scope=? AND state IN ('QUEUED','SUBMITTED') AND login_recovery=0 AND retry_after<?",
            arrayOf(deadline,System.currentTimeMillis(),account,deadline))
    }

    private fun minorNetwork(error:Throwable):Boolean {
        val reason=error.message.orEmpty().lowercase(Locale.ROOT)
        return Regex("""(?:timed?\s*out|timeout|connection reset|connection refused|dns|unknownhost|temporary unavailable|broken pipe|http\s+(?:408|425|429|500|502|503|504))""")
            .containsMatchIn(reason)
    }
    /** One app-owned scheduled execution at a time. The backend performs
     * actual source fetching; this loop sends requests and checks receipts.
     */
    fun drain(ctx:Context,limit:Int=24,stop:()->Boolean={false}):Summary{
        val nexus=ctx.packageName.startsWith("com.asterion.nexus")
        if(!NduSettings.configured(ctx)&&!nexus)return summary()
        if(!NduSettings.enabled(ctx)||!NduSettings.cloudOnly(ctx))return summary()
        synchronized(admission){
            if(active)return summary()
            active=true
        }
        try{
            val leases=if(nexus)NduSettings.uploadAccounts(ctx) else emptyList()
            val session=if(nexus)null else NduSettings.session(ctx)
            val accounts=if(nexus)leases.map{it.scope} else listOfNotNull(session?.scope)
            for(account in accounts){
            if(stop())break
            val lease=leases.firstOrNull{it.scope==account}
            fun cancelled()=stop()||!NduSettings.enabled(ctx)||!NduSettings.cloudOnly(ctx)||
                if(lease!=null)!NduSettings.stillAuthorized(ctx,lease) else scope()!=account
            val list=pending(limit,account)
            if(list.isEmpty()||cancelled())continue
            val cloud=try{
                lease?.let{com.openlocal.office.core.FgTeraboxClient.forScope(ctx,it.browserScope).also{client->
                    check(client.sameAuthorizedSession(it.browserScope,it.token)){"Browsing and upload accounts no longer match"}
                }}
            }catch(_:Exception){continue}
            val client=NduTeraboxClient.remoteImportClient(ctx,lease?.token?:session!!.token,
                lease?.host?:NduSettings.domain(ctx))
            try{
                FgProviderRateGate.admit(ctx)
                if(cancelled())continue
                client.connect()
            }catch(throttle:FgProviderRateGate.RateLimitedException){
                if(!cancelled())deferThrottledAccount(account,throttle.retryAtMs)
                continue
            }catch(rejected:NduTeraboxClient.SessionRejected){
                // Only typed rejection of the signed-in upload account can
                // park its jobs. Folder errors and bootstrap loss cannot.
                if(lease!=null&&!cancelled()&&NduSettings.holdRemoteImports(ctx,lease,rejected))
                    DownloadStateSignals.changed(ctx)
                continue
            }catch(_:Exception){continue}
            // Read only pages requested by a due, already submitted job.
            // Jobs on the same page share one read for this account/pass.
            val taskPages=HashMap<Int,org.json.JSONObject>()
            var submitted=readableDatabase.rawQuery(
                "SELECT COUNT(*) FROM remote_originals WHERE state='SUBMITTED' AND account_scope=?",
                arrayOf(account)).use{c->if(c.moveToFirst())c.getInt(0)else 0}
            for(snapshot in list){
                if(cancelled())break
                var job=snapshot
                try{
                    // Also respect a cooldown reported by browsing since
                    // this pass connected, without spending a retry.
                    FgProviderRateGate.admit(ctx)
                    if(cancelled())break
                    val address=DirectRetryVault.reveal(job.encryptedUrl)
                    require(TeraBoxRemoteOriginals.verifiedPublicFileLink(address) &&
                        TeraBoxRemoteOriginals.identity(address)==job.id){
                        "Encrypted cloud original identity no longer matches"
                    }
                    // Never reinterpret the identity of an accepted or
                    // uncertain import. Correct only a still-unsubmitted row.
                    if(job.state=="QUEUED"){
                        val name=TeraBoxRemoteOriginals.safeName(address)
                        if(name!=job.filename){
                            val revision=advanceWorker(account,job,ContentValues().apply{put("filename",name)})?:continue
                            job=job.copy(filename=name,updatedAt=revision)
                        }
                    }
                    var destination=job.destination
                    if(job.state=="QUEUED"&&lease!=null){
                        if(destination.isBlank()){
                            destination=com.asterion.nexus.NexusPublicationFolders.resolveForAccount(ctx,lease,job.category)
                            val revision=advanceWorker(account,job,ContentValues().apply{put("destination",destination)})?:continue
                            job=job.copy(destination=destination,updatedAt=revision)
                        }
                        com.asterion.nexus.NexusPublicationFolders.requireExisting(cloud!!,lease.browserScope,destination)
                    }
                    val remotePath=destination+"/"+job.filename
                    if(job.state=="QUEUED"){
                        if(submitted>=MAX_REMOTE_IMPORTS)continue
                        val reserved=readableDatabase.rawQuery(
                            "SELECT 1 FROM remote_originals WHERE account_scope=? AND id<>? AND destination=? AND filename=? AND state IN ('SUBMITTED','VERIFIED') LIMIT 1",
                            arrayOf(account,job.id,destination,job.filename)).use{it.moveToFirst()}
                        check(!reserved){"Cloud destination reserved by a different original"}
                        // An existing unknown cloud file is NOT evidence of
                        // this selected URL. Never overwrite or duplicate it.
                        check(client.remoteOriginalReceipt(remotePath)==null){
                            "Cloud destination already occupied; identity unverified"
                        }
                        // Admission must precede the irreversible local
                        // SUBMITTED claim. A denied local wake sent no POST.
                        FgProviderRateGate.admit(ctx)
                        if(cancelled())break
                        // Persist uncertainty BEFORE the network write. A
                        // process death/timeout must never re-submit the URL.
                        val retryAt=System.currentTimeMillis()+60_000L
                        val claimed=claimSubmission(account,job,retryAt)?:continue
                        job=job.copy(state="SUBMITTED",retryAfter=retryAt,updatedAt=claimed)
                        submitted++
                        val ticket=client.submitRemoteOriginal(address,destination,createMissing=lease==null)
                        update(account,job,"SUBMITTED",ticket.taskId,
                            attempt=job.attempts,
                            retryAfter=System.currentTimeMillis()+60_000L)
                        continue
                    }
                    // Full cloud receipt needs a matching server-side task
                    // AND actual metadata read-after-write at the unique
                    // per-original cloud folder. No task acceptance shortcuts.
                    val current=taskPages.getOrPut(job.taskPage){
                        client.remoteImportRecords(page=job.taskPage,limit=TeraBoxRemoteOriginals.TASK_PAGE_SIZE)
                    }
                    if(cancelled())break
                    val linked=TeraBoxRemoteOriginals.matchingTask(
                        current,job.taskId,address,destination)
                    if(!linked){
                        update(account,job,"SUBMITTED",job.taskId,
                            attempt=job.attempts,
                            retryAfter=System.currentTimeMillis()+60_000L,
                            taskPage=TeraBoxRemoteOriginals.nextTaskPage(job.taskPage,current))
                        continue
                    }
                    val receipt=client.remoteOriginalReceipt(remotePath)
                    if(receipt==null){
                        update(account,job,"SUBMITTED",job.taskId,
                            attempt=job.attempts,
                            retryAfter=System.currentTimeMillis()+60_000L)
                    }else{
                        val exact=if(cloud!=null&&lease!=null){
                            check(cloud.sameAuthorizedSession(lease.browserScope,lease.token)){
                                "Browsing and upload accounts no longer match"
                            }
                            val selection=NduRemoteImportProof.pin(receipt,cloud.selectedFileDetails(receipt.path))
                            val bytes=minOf(4096L,selection.size).toInt()
                            check(cloud.readRange(selection.path,0L,bytes,selection.size,selection).size==bytes){
                                "Matching TeraBox original cannot be reopened"
                            }
                            val verified=NduRemoteImportProof.confirm(selection,cloud.selectedFileDetails(selection.path))
                            check(cloud.sameAuthorizedSession(lease.browserScope,lease.token)){
                                "Browsing and upload accounts no longer match"
                            }
                            receipt.copy(remoteModifiedSeconds=verified.modified/1000L,remoteMd5=verified.md5)
                        }else receipt
                        if(cancelled())break
                        if(update(account,job,"VERIFIED",job.taskId,
                            receipt=exact,attempt=job.attempts,receiptBrowser=lease?.browserScope))
                            submitted=(submitted-1).coerceAtLeast(0)
                    }
                }catch(throttle:FgProviderRateGate.RateLimitedException){
                    if(!cancelled()){
                        val submittedOrUncertain=job.state=="SUBMITTED"
                        val deadline=TeraBoxRemoteOriginals.retryDeadline(
                            System.currentTimeMillis(),0L,submittedOrUncertain,true,throttle.retryAtMs)
                        update(account,job,job.state,job.taskId,error="TeraBox is limiting checks; retry scheduled",
                            attempt=job.attempts,retryAfter=maxOf(job.retryAfter,deadline))
                        deferThrottledAccount(account,throttle.retryAtMs)
                    }
                    break
                }catch(e:Exception){
                    if(lease!=null&&e is NduTeraboxClient.SessionRejected){
                        // This came from a read-only login recheck after an
                        // operation failed. Never POST again to test access.
                        if(!cancelled()&&NduSettings.holdRemoteImports(ctx,lease,e))
                            DownloadStateSignals.changed(ctx)
                        break
                    }
                    if(lease!=null&&e is FgTeraboxClient.MetadataFailure&&e.sessionExpired&&
                        e.operation in setOf("directory listing","file metadata")){
                        // The selected account can expire after bootstrap,
                        // during folder or original metadata verification.
                        // Keep the accepted task and deadline; let the same
                        // verified account reconnect before an owner retry.
                        if(!cancelled()&&NduSettings.holdRemoteImports(ctx,lease,e))
                            DownloadStateSignals.changed(ctx)
                        break
                    }
                    val submittedOrUncertain=job.state=="SUBMITTED"
                    val n=job.attempts+1
                    val mappingPending=e is com.asterion.nexus.DestinationMappingPending
                    val retry=mappingPending||(minorNetwork(e) && n<=5)
                    val backoff=if(retry)(15_000L shl (n-1).coerceIn(0,4))
                        else 0L
                    // Keep potentially submitted work visible and query-only,
                    // including after exhausted network retries.
                    update(account,job,if(submittedOrUncertain)"SUBMITTED" else if(retry)"QUEUED" else "ERROR",
                        job.taskId,error=if(submittedOrUncertain)"Awaiting remote task verification" else e.message?:e.javaClass.simpleName,
                        attempt=n,retryAfter=TeraBoxRemoteOriginals.retryDeadline(
                            System.currentTimeMillis(),backoff,submittedOrUncertain,retry,null))
                }
            }
            }
            return summary()
        }finally{synchronized(admission){active=false}}
    }
    companion object {
        const val MAX_REMOTE_IMPORTS=4
        private val admission=Any()
        @Volatile private var active=false
    }
}
