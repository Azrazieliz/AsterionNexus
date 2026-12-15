package com.asterion.videoflow

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import com.azrael.pixivdumpsync.RegistrationMedia
import com.azrael.pixivdumpsync.PerformerQueueGrant
import com.azrael.pixivdumpsync.NameWatchDb
import com.azrael.pixivdumpsync.CreatorTransferGrant

data class Video(val id: Long, val url: String, val title: String, val status: String, val progress: Int, val savedUri: String?, val error: String?, val watchId: Long, val updated: Long = 0L, val lease:Long=0L)

class VideoDb(context: Context): SQLiteOpenHelper(context, "videoflow.sqlite", null, 9) {
    private val appContext = context.applicationContext
    init { setWriteAheadLoggingEnabled(true) }
    private val staleLeaseMs=90_000L
    private val performerReader=lazy{NameWatchDb(appContext)}
    override fun close(){
        if(performerReader.isInitialized())performerReader.value.close()
        super.close()
    }
    internal fun allowed(origin:String):Boolean =when{
        CreatorTransferGrant.bound(origin)->CreatorTransferGrant.state(this,origin)==CreatorTransferGrant.State.ACTIVE
        PerformerQueueGrant.bound(origin)->PerformerQueueGrant.permitted(appContext,performerReader.value,origin)
        else->true
    }

    internal fun reconcileOrigin(origin:String){
        require(PerformerQueueGrant.bound(origin)||CreatorTransferGrant.bound(origin))
        val now=System.currentTimeMillis()
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            // Never release a user's own pause, a failed transfer, or a hold
            // from any other creator or mode.
            if(!allowed(origin))db.execSQL(
                """UPDATE videos SET state='paused',lease=lease+1,error=?,updated=?
                    WHERE request_origin=? AND state IN ('queued','running','retry_wait')""",
                arrayOf(PerformerQueueGrant.HELD,now,origin))
            else db.execSQL(
                """UPDATE videos SET state=CASE WHEN retry_after>? THEN 'retry_wait' ELSE 'queued' END,
                    error=NULL,lease=lease+1,updated=? WHERE request_origin=? AND state='paused' AND error=?""",
                arrayOf(now,now,origin,PerformerQueueGrant.HELD))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE watches(id INTEGER PRIMARY KEY, address TEXT UNIQUE NOT NULL, label TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 1, last_check INTEGER NOT NULL DEFAULT 0, error TEXT, cursor TEXT, backfill_complete INTEGER NOT NULL DEFAULT 0, revision TEXT NOT NULL)")
        db.execSQL("CREATE TABLE videos(id INTEGER PRIMARY KEY, url TEXT UNIQUE NOT NULL, title TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'queued', progress INTEGER NOT NULL DEFAULT 0, saved_uri TEXT, error TEXT, watch_id INTEGER NOT NULL DEFAULT 0, updated INTEGER NOT NULL DEFAULT 0, attempts INTEGER NOT NULL DEFAULT 0, retry_after INTEGER NOT NULL DEFAULT 0, request_origin TEXT NOT NULL DEFAULT 'user', lease INTEGER NOT NULL DEFAULT 0, heartbeat_at INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX video_queue ON videos(state, updated)")
        VideoPublication.install(db)
        CreatorTransferGrant.install(db)
        CreatorTransferGrant.installRoutes(db)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if(oldVersion<2) {
            db.execSQL("ALTER TABLE videos ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE videos ADD COLUMN retry_after INTEGER NOT NULL DEFAULT 0")
        }
        if(oldVersion<3){
            db.execSQL("ALTER TABLE watches ADD COLUMN cursor TEXT")
            db.execSQL("ALTER TABLE watches ADD COLUMN backfill_complete INTEGER NOT NULL DEFAULT 0")
        }
        if(oldVersion<4){
            db.execSQL("ALTER TABLE videos ADD COLUMN request_origin TEXT NOT NULL DEFAULT 'legacy'")
            // Preserve old transfer records/files, but do not silently resume
            // thousands of website-discovered videos never explicitly chosen.
            // Any retained job can be manually resumed with its Retry action.
            db.execSQL("""UPDATE videos SET state='paused',
                error='Older queue held; tap RETRY to authorize this file'
                WHERE request_origin='legacy' AND state IN
                    ('queued','running','retry_wait')""")
        }
        if(oldVersion<5){
            db.execSQL("ALTER TABLE videos ADD COLUMN lease INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE videos ADD COLUMN heartbeat_at INTEGER NOT NULL DEFAULT 0")
        }
        if(oldVersion<6){
            // Preserve saved watches, successful items, pauses and partials.
            // A deleted/re-added row must never accept a stale page result.
            db.execSQL("ALTER TABLE watches ADD COLUMN revision TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE watches SET revision=hex(randomblob(16))")
        }
        if(oldVersion<7)VideoPublication.install(db)
        if(oldVersion<8)CreatorTransferGrant.install(db)
        if(oldVersion<9)CreatorTransferGrant.installRoutes(db)
    }
    fun addWatch(address:String,label:String=address,enabled:Boolean=true):Boolean {
        val normalized = address.trim()
        if (!WebDiscovery.isUrl(normalized) || RegistrationMedia.legacyPhotoWatch(normalized)) return false
        val row = ContentValues().apply {
            put("address", normalized); put("label", label.take(120));put("enabled",if(enabled)1 else 0)
            put("revision",java.util.UUID.randomUUID().toString())
        }
        return writableDatabase.insertWithOnConflict("watches", null, row, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }
    /** Official source correction: retain the existing watch, toggle,
     * cursor and every saved video. No new subscription or duplicate scan.
     */
    fun migrateProviderListing(oldUrl:String,newUrl:String){
        if(oldUrl==newUrl)return
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val old=db.rawQuery("SELECT id FROM watches WHERE address=?",
                arrayOf(oldUrl)).use{if(it.moveToFirst())it.getLong(0)else null}
            if(old!=null){
                val existing=db.rawQuery("SELECT id FROM watches WHERE address=?",
                    arrayOf(newUrl)).use{if(it.moveToFirst())it.getLong(0)else null}
                if(existing==null){
                    db.execSQL("UPDATE watches SET address=?,revision=hex(randomblob(16)) WHERE id=?",
                        arrayOf(newUrl,old))
                }else{
                    db.execSQL("UPDATE videos SET watch_id=? WHERE watch_id=?",
                        arrayOf(existing,old))
                    db.execSQL("""UPDATE watches SET revision=hex(randomblob(16)),
                        enabled=MAX(enabled,(SELECT enabled FROM watches WHERE id=?)),
                        last_check=MAX(last_check,(SELECT last_check FROM watches WHERE id=?)),
                        cursor=COALESCE(cursor,(SELECT cursor FROM watches WHERE id=?)),
                        backfill_complete=MAX(backfill_complete,
                            (SELECT backfill_complete FROM watches WHERE id=?))
                        WHERE id=?""",
                        arrayOf(old,old,old,old,existing))
                    db.delete("watches","id=?",arrayOf(old.toString()))
                }
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun resetWatchBackfill(id:Long){
        writableDatabase.execSQL("UPDATE watches SET revision=hex(randomblob(16)),last_check=0,error=NULL,cursor=NULL,backfill_complete=0 WHERE id=?",arrayOf(id))
    }
    fun removeWatch(id: Long) { writableDatabase.delete("watches", "id=?", arrayOf("$id")) }
    /** Preserve video history and completed originals; suspend every pending
     * transfer from the provider removed by the user.
     */
    fun pauseProvider(domain:String):Int {
        val pending=ArrayList<Long>()
        readableDatabase.rawQuery(
            "SELECT id,url FROM videos WHERE state NOT IN ('done','paused')",null
        ).use { cursor ->
            while(cursor.moveToNext()) {
                val address=cursor.getString(1)
                val host=runCatching { java.net.URI(address).host.orEmpty().lowercase() }
                    .getOrDefault("")
                if(host==domain || host.endsWith("."+domain))
                    pending.add(cursor.getLong(0))
            }
        }
        for(id in pending) {
            writableDatabase.update("videos",ContentValues().apply {
                put("state","paused")
                put("error","Source retired by user; historical record preserved")
                put("lease",android.database.DatabaseUtils.longForQuery(
                    readableDatabase,"SELECT lease FROM videos WHERE id=?",
                    arrayOf(id.toString()))+1L)
            },"id=?",arrayOf(id.toString()))
        }
        return pending.size
    }
    fun enableWatch(id: Long, enabled: Boolean) {
        val value=if(enabled)1 else 0
        writableDatabase.execSQL("UPDATE watches SET enabled=?,revision=hex(randomblob(16)) WHERE id=? AND enabled<>?",
            arrayOf(value,id,value))
    }
    /** Stable monitor and scheduler page, including paused watches. */
    internal fun watchAt(address:String):Watch?=readableDatabase.rawQuery(
        "SELECT id,address,label,enabled,last_check,error,cursor,backfill_complete,revision "+
            "FROM watches WHERE address=?",arrayOf(address)).use{row->
        if(!row.moveToFirst())null else Watch(row.getLong(0),row.getString(1),row.getString(2),
            row.getInt(3)==1,row.getLong(4),row.getString(5),row.getString(6),row.getInt(7)==1,row.getString(8))
    }

    /** Even switching between history-only and live-only must invalidate
     * old menus and in-flight work, though both project to enabled=1. */
    internal fun reviseGrant(id:Long,enabled:Boolean){
        writableDatabase.execSQL("UPDATE watches SET enabled=?,revision=hex(randomblob(16)) WHERE id=?",
            arrayOf(if(enabled)1 else 0,id))
    }

    internal fun watchPage(afterId:Long,limit:Int=25):List<Watch> =
        videoWatchPage(afterId,limit){after,count->
            readableDatabase.rawQuery(
                "SELECT id,address,label,enabled,last_check,error,cursor,backfill_complete,revision FROM watches "+
                    "WHERE id>? ORDER BY id LIMIT ?",arrayOf(after.toString(),count.toString())).use{cursor->
                buildList{
                    while(cursor.moveToNext())add(Watch(cursor.getLong(0),cursor.getString(1),cursor.getString(2),
                        cursor.getInt(3)==1,cursor.getLong(4),cursor.getString(5),cursor.getString(6),cursor.getInt(7)==1,cursor.getString(8)))
                }
            }
        }
    /** SQLite can reuse a deleted integer key. A stale source menu must not
     * modify a newly inserted watch or reverse somebody else's edit. */
    internal fun changeWatch(expected:Watch,change:VideoDb.(Long)->Unit):Boolean{
        if(RegistrationMedia.legacyPhotoWatch(expected.address))return false
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val same=watchCurrent(expected)
            if(!same)return false
            change(expected.id)
            db.setTransactionSuccessful()
            return true
        }finally{db.endTransaction()}
    }
    fun listWatches(): List<Watch> {
        val out = ArrayList<Watch>()
        readableDatabase.rawQuery("SELECT id,address,label,enabled,last_check,error,cursor,backfill_complete,revision FROM watches ORDER BY id", null).use { c ->
            while(c.moveToNext()){
                val address=c.getString(1)
                if(RegistrationMedia.legacyPhotoWatch(address))continue
                out += Watch(c.getLong(0), address, c.getString(2), c.getInt(3)==1, c.getLong(4), c.getString(5),c.getString(6),c.getInt(7)==1,c.getString(8))
            }
        }
        return out
    }
    fun checked(id: Long, error: String?) {
        writableDatabase.update("watches", ContentValues().apply {
            put("last_check", System.currentTimeMillis())
            if(error==null) putNull("error") else put("error", error.take(300))
        }, "id=?", arrayOf("$id"))
    }
    private fun watchArgs(expected:Watch)=arrayOf(expected.id.toString(),expected.address,
        if(expected.enabled)"1" else "0",expected.revision)
    private val watchWhere="id=? AND address=? AND enabled=? AND revision=?"
    internal fun watchCurrent(expected:Watch)=readableDatabase.rawQuery(
        "SELECT 1 FROM watches WHERE "+watchWhere,watchArgs(expected)).use{it.moveToFirst()}

    /** The canonical catalogue transaction owns the cursor. Mirror it only
     * after the catalogue rows and visited-page receipt have committed. */
    internal fun projectWatch(expected:Watch,cursor:String?,complete:Boolean,error:String?):Watch?{
        val next=expected.copy(lastCheck=System.currentTimeMillis(),cursor=cursor,
            backfillComplete=complete,error=error?.take(300),revision=java.util.UUID.randomUUID().toString())
        val values=ContentValues().apply{
            put("revision",next.revision);put("last_check",next.lastCheck)
            if(next.error==null)putNull("error") else put("error",next.error)
            if(cursor==null)putNull("cursor")else put("cursor",cursor)
            put("backfill_complete",if(complete)1 else 0)
        }
        return next.takeIf{writableDatabase.update("watches",values,watchWhere,watchArgs(expected))==1}
    }
    fun addVideo(url: String, title: String = url, watchId: Long = 0,
                 origin:String=if(watchId==0L)"user" else "website"): Boolean {
        val normalized = WebDiscovery.normalize(url) ?: return false
        if(!allowed(origin) || com.azrael.pixivdumpsync.ProviderRetirement.isRetired(normalized))return false
        val row = ContentValues().apply {
            put("url", normalized); put("title", title.take(220))
            put("watch_id", watchId); put("state", "queued")
            put("request_origin",origin.take(24))
            VideoPublication.begin(appContext,this)
            put("updated", System.currentTimeMillis())
        }
        val db=writableDatabase
        if(db.insertWithOnConflict("videos",null,row,
                SQLiteDatabase.CONFLICT_IGNORE)!=-1L)return true
        // A user tapping an already indexed video must be able to take over
        // the previously automated/held row and request that exact original.
        // Never replace a running transfer or overwrite a completed file.
        if(origin!="user" || watchId!=0L)return false
        val statement=db.compileStatement(
            """UPDATE videos SET request_origin='user',watch_id=0,
               state='queued',progress=0,attempts=0,retry_after=0,error=NULL,
               lease=lease+1,updated=?
               WHERE url=? AND state NOT IN ('running','done','publication_pending','cloud_pending')
                 AND (request_origin!='user' OR
                      state IN ('full_only_hold','retry_wait','error','paused','dismissed'))""")
        db.beginTransactionNonExclusive()
        try{
            val changed=statement.use{
                it.bindLong(1,System.currentTimeMillis())
                it.bindString(2,normalized)
                it.executeUpdateDelete()==1
            }
            if(changed){
                val id=android.database.DatabaseUtils.longForQuery(db,
                    "SELECT id FROM videos WHERE url=?",arrayOf(normalized))
                VideoPublication.bindMissing(appContext,db,id)
            }
            db.setTransactionSuccessful()
            return changed
        }finally{db.endTransaction()}
    }
    /** Per-row authorization: crawling a followed website is not an
     * explicit selection by the user, even if the crawl found a valid page.
     */
    /** Explicit cancellation state and retained incomplete storage are
     * different things. Only dismissed, long-idle jobs may be reclaimed.
     * Paused/failed/retry originals are never eligible for this sweep.
     */
    fun stateAndUpdated(id:Long):Pair<String,Long>? =
        readableDatabase.rawQuery(
            "SELECT state,updated FROM videos WHERE id=? LIMIT 1",
            arrayOf(id.toString())).use{c->
            if(c.moveToFirst())c.getString(0) to c.getLong(1) else null
        }

    fun longDismissedIds(cutoffMs:Long,limit:Int=60):List<Long>{
        val ids=ArrayList<Long>()
        readableDatabase.rawQuery(
            "SELECT id FROM videos WHERE state='dismissed' "+
                "AND updated>0 AND updated<=? ORDER BY updated ASC LIMIT ?",
            arrayOf(cutoffMs.toString(),limit.coerceIn(1,100).toString())
        ).use{cursor->while(cursor.moveToNext())ids+=cursor.getLong(0)}
        return ids
    }

    fun requestOrigin(id:Long):String? =
        readableDatabase.rawQuery(
            "SELECT request_origin FROM videos WHERE id=? LIMIT 1",
            arrayOf(id.toString())).use { cursor ->
            if(cursor.moveToFirst())cursor.getString(0) else null
        }

    fun hasVideo(url:String):Boolean {
        val normalized=WebDiscovery.normalize(url)?:return false
        return readableDatabase.rawQuery(
            "SELECT 1 FROM videos WHERE url=? LIMIT 1",
            arrayOf(normalized)).use{it.moveToFirst()}
    }
    /** A GalleryFlow fallback may count only a completed, exact selected
     * article receipt that still points to a readable local video. A queued,
     * cloud-pending, unrelated, or missing file never qualifies. */
    internal fun verifiedLocalVideoForUrl(url:String):Boolean =
        verifiedLocalVideoUriForUrl(url)!=null

    internal fun verifiedLocalVideoUriForUrl(url:String):String? {
        val normalized=WebDiscovery.normalize(url)?:return null
        val uriValue=readableDatabase.rawQuery(
            "SELECT saved_uri FROM videos WHERE url=? AND state='done' LIMIT 1",
            arrayOf(normalized)).use{c->if(c.moveToFirst())c.getString(0)else null}
            ?:return null
        if(!savedFileReadable(uriValue))return null
        val uri=Uri.parse(uriValue)
        if(uri.scheme!="content")return null
        val valid=runCatching{
            val retriever=android.media.MediaMetadataRetriever()
            try{
                retriever.setDataSource(appContext,uri)
                val duration=retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?:0L
                val hasVideo=retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                duration>0L && hasVideo=="yes"
            }finally{retriever.release()}
        }.getOrDefault(false)
        return uriValue.takeIf{valid}
    }

    fun stateForUrl(url:String):String? {
        val normalized=WebDiscovery.normalize(url)?:return null
        return readableDatabase.rawQuery(
            "SELECT state FROM videos WHERE url=? LIMIT 1",
            arrayOf(normalized)).use{c->if(c.moveToFirst())c.getString(0)else null}
    }
    /** Reconcile a selected video with its real TeraBox original receipt. */
    fun pendingCloudIdForUrl(url:String):String? {
        val normalized=WebDiscovery.normalize(url)?:return null
        return readableDatabase.rawQuery(
            "SELECT saved_uri FROM videos WHERE url=? AND state='cloud_pending' "+
                "LIMIT 1",arrayOf(normalized)).use{c->
            if(!c.moveToFirst())return@use null
            val value=c.getString(0).orEmpty()
            value.removePrefix("terabox-pending:").takeIf{
                value.startsWith("terabox-pending:") &&
                    it.matches(Regex("[0-9a-f]{64}"))
            }
        }
    }
    fun next(nativeOnly:Boolean=false): Video? {
        val now=System.currentTimeMillis().toString()
        // Enforce explicit episode order inside ONE recognisable series only.
        // Only episodes actually eligible to transfer now block later
        // episodes in the same series. A paused/failed/held episode or a
        // not-yet-due retry previously prevented every subsequent episode
        // from being claimed, leaving the queue idle indefinitely.
        val firstUnfinished=HashMap<String,com.azrael.pixivdumpsync.SequenceOrder.Index>()
        readableDatabase.rawQuery(
            """SELECT url,title,watch_id FROM videos
               WHERE state IN ('queued','running')
                  OR (state='retry_wait' AND retry_after<=?)
               ORDER BY updated ASC LIMIT 10000""",
            arrayOf(now)).use{scan->
            while(scan.moveToNext()){
                // A manually selected video (watch_id=0) is independent of
                // other selections, even when their titles share a series.
                // Episode ordering applies to automatic watched-site jobs.
                if(!VideoQueueClaimPolicy.enforceEpisodeOrder(scan.getLong(2)))continue
                val title=scan.getString(1)
                val series=com.azrael.pixivdumpsync.SequenceOrder
                    .episodeSeries(title)?:continue
                val number=com.azrael.pixivdumpsync.SequenceOrder.index(
                    com.azrael.pixivdumpsync.SequenceOrder.Kind.EPISODE,
                    title)?:continue
                val host=runCatching{java.net.URI(scan.getString(0))
                    .host.orEmpty().lowercase()}.getOrDefault("")
                val group=scan.getLong(2).toString()+"|"+host+"|"+series
                val current=firstUnfinished[group]
                if(current==null || number<current)
                    firstUnfinished[group]=number
            }
        }
        // Pausing a site's Sync AND Backfill must stop its pending transfers.
        // User-added one-off downloads (watch_id=0) remain independently usable.
        readableDatabase.rawQuery("""SELECT v.id,v.url,v.title,v.state,v.progress,
                v.saved_uri,v.error,v.watch_id,w.address,v.request_origin
            FROM videos v LEFT JOIN watches w ON w.id=v.watch_id
            WHERE (v.state='queued' OR
                (v.state='retry_wait' AND v.retry_after<=?))
              AND (v.watch_id=0 OR w.enabled=1)
            ORDER BY CASE WHEN v.watch_id=0 THEN 0 ELSE 1 END,
                v.updated ASC LIMIT 15000""",arrayOf(now)).use { c ->
            while(c.moveToNext()){
                if(com.azrael.pixivdumpsync.ProviderRetirement.isRetired(c.getString(1)))
                    continue
                // Secondary agent may also resolve selected webpage media
                // when memory permits (independent Android process and CWD).
                // Under memory pressure it deliberately takes direct HTTP
                // originals only, keeping Python from multiplying OOM risk.
                if(nativeOnly){
                    if(c.getString(6)=="secondary_native_deferred")continue
                    if(!NativeMediaDownloader.isNativeEligible(
                            c.getString(1),c.getString(1)) &&
                        !SecondaryLightNativeOriginal.eligible(c.getString(1)))
                        continue
                }
                if(!allowed(c.getString(9)))continue
                val watchId=c.getLong(7)
                if(watchId!=0L){
                    val origin=c.getString(8)
                    if(origin.isNullOrBlank() ||
                        !com.azrael.pixivdumpsync.SiteControls.any(appContext,origin))
                        continue
                }
                val name=c.getString(2)
                val series=if(!VideoQueueClaimPolicy.enforceEpisodeOrder(watchId))null else
                    com.azrael.pixivdumpsync.SequenceOrder.episodeSeries(name)
                if(series!=null){
                    val number=com.azrael.pixivdumpsync.SequenceOrder.index(
                        com.azrael.pixivdumpsync.SequenceOrder.Kind.EPISODE,
                        name)
                    val host=runCatching{java.net.URI(c.getString(1))
                        .host.orEmpty().lowercase()}.getOrDefault("")
                    val earliest=firstUnfinished[
                        watchId.toString()+"|"+host+"|"+series]
                    if(number!=null && earliest!=null && earliest<number)
                        continue
                }
                return Video(c.getLong(0),c.getString(1),name,
                    c.getString(3),c.getInt(4),c.getString(5),
                    c.getString(6),watchId)
            }
        }
        return null
    }
    /** Cross-process atomic lease: the two isolated video agents may never
     * take the same original. The existing next() keeps episode ordering and
     * sync/backfill eligibility; this wraps selection and claiming in one
     * SQLite write transaction.
     */
    fun claimNext(nativeOnly:Boolean=false):Video?{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val next=next(nativeOnly)
            if(next==null){db.setTransactionSuccessful();return null}
            val oldLease=android.database.DatabaseUtils.longForQuery(
                db,"SELECT lease FROM videos WHERE id=?",
                arrayOf(next.id.toString()))
            val now=System.currentTimeMillis()
            val values=ContentValues().apply{
                put("state","running");put("progress",0);put("updated",now)
                put("heartbeat_at",now);put("lease",oldLease+1L)
                putNull("error")
            }
            val updated=db.update("videos",values,
                "id=? AND (state='queued' OR (state='retry_wait' AND retry_after<=?))",
                arrayOf(next.id.toString(),now.toString()))
            db.setTransactionSuccessful()
            return if(updated==1)next.copy(status="running",lease=oldLease+1L)
                else null
        }finally{db.endTransaction()}
    }
    /** Returning an unresolvable static original is NOT a failed media
     * download. Leave the selected job for the primary extractor; the
     * lightweight secondary excludes it on its next pass and never launches
     * the memory-heavy Python runtime.
     */
    fun deferToPrimary(id:Long,lease:Long):Boolean{
        return writableDatabase.update("videos",ContentValues().apply{
            put("state","queued")
            put("progress",0)
            put("retry_after",0L)
            put("error","secondary_native_deferred")
            put("updated",System.currentTimeMillis())
        },"id=? AND lease=? AND state='running'",
            arrayOf(id.toString(),lease.toString()))==1
    }

    /** A worker must relinquish a video as soon as its lease is paused or
     * replaced. This also refreshes its crash-recovery heartbeat.
     */
    fun touchClaim(id:Long,lease:Long):Boolean{
        if(!ownsClaim(id,lease))return false
        val row=ContentValues().apply{put("heartbeat_at",System.currentTimeMillis())}
        return writableDatabase.update("videos",row,
            "id=? AND lease=? AND state='running'",
            arrayOf(id.toString(),lease.toString()))==1
    }
    fun ownsClaim(id:Long,lease:Long):Boolean{
        val origin=readableDatabase.rawQuery(
            "SELECT request_origin FROM videos WHERE id=? AND lease=? AND state='running' LIMIT 1",
            arrayOf(id.toString(),lease.toString())).use{if(it.moveToFirst())it.getString(0) else null}
            ?:return false
        if(allowed(origin))return true
        reconcileOrigin(origin)
        return false
    }

    /** Cloud import is pending until TeraBox confirms its real file.
     * The selected video cannot be marked locally saved or re-claimed.
     */
    fun completeCloudClaim(id:Long,lease:Long,cloudId:String):Boolean{
        if(!ownsClaim(id,lease))return false
        require(cloudId.matches(Regex("[0-9a-f]{64}")))
        return writableDatabase.update("videos",ContentValues().apply{
            put("state","cloud_pending")
            put("progress",0)
            put("saved_uri","terabox-pending:"+cloudId)
            putNull("error")
            put("retry_after",0L)
            put("updated",System.currentTimeMillis())
        },"id=? AND lease=? AND state='running'",
            arrayOf(id.toString(),lease.toString()))==1
    }
    fun completeClaim(id:Long,lease:Long,uri:String):Boolean{
        if(!ownsClaim(id,lease))return false
        val values=ContentValues().apply{
            put("state","done");put("progress",100);put("saved_uri",uri)
            put("updated",System.currentTimeMillis());putNull("error")
        }
        return writableDatabase.update("videos",values,
            "id=? AND lease=? AND state='running'",
            arrayOf(id.toString(),lease.toString()))==1
    }
    internal fun markPublished(uri:String,scope:String)=
        VideoPublication.repair(appContext,this,uri,scope)

    internal fun publicationAllowed(job:com.azrael.pixivdumpsync.NduCloudQueue.Job):Boolean=
        VideoPublication.allowed(this,job)

    fun hasPublishedNexusOriginal(context:Context,url:String):Boolean {
        val saved=verifiedLocalVideoUriForUrl(url) ?: return false
        val uri=android.net.Uri.parse(saved)
        if(uri.authority!=context.packageName+".library")return false
        val sha=uri.lastPathSegment ?: return false
        val normalized=WebDiscovery.normalize(url)?:return false
        val registry=com.asterion.nexus.NexusRegistry(context)
        return readableDatabase.rawQuery(
            """SELECT publication_scope,publication_location,publication_name,publication_destination,
                publication_folder_id FROM videos WHERE url=? AND saved_uri=? AND state='done'""",
            arrayOf(normalized,saved)).use record@{c->
            if(!c.moveToFirst())return@record false
            val folderId=c.getLong(4).takeIf{it>0}
            val item=if(c.getLong(1)>0)registry.findLocation(c.getLong(1),sha)
                else registry.findSourceIdentity("downloader/videos","device",normalized)
            if(item==null||item.sha256!=sha)return@record false
            com.azrael.pixivdumpsync.NduCloudQueue(context).use receipt@{queue->
                val scope=c.getString(0)?:queue.publicationScopes(saved,"videos",item.displayName)
                    .singleOrNull()?:return@receipt false
                val proof=queue.receiptForPublication(saved,scope,"videos",item.displayName,c.getString(3),folderId)
                VideoPublication.accepts(proof,sha,item.length)
            }
        }
    }
    fun listVideos(limit: Int = 100): List<Video> {
        val out=ArrayList<Video>()
        readableDatabase.rawQuery("SELECT id,url,title,state,progress,saved_uri,error,watch_id,updated,lease FROM videos ORDER BY CASE state WHEN 'running' THEN 0 WHEN 'queued' THEN 1 ELSE 2 END, updated DESC LIMIT ${limit.coerceIn(1,1000)}", null).use { c ->
            while(c.moveToNext()) out += Video(c.getLong(0),c.getString(1),c.getString(2),c.getString(3),c.getInt(4),c.getString(5),c.getString(6),c.getLong(7),c.getLong(8),c.getLong(9))
        }
        return out
    }
    /** Status-filtered query for diagnostics. Applying a filter after the
     * first page hid 757 errors behind 300 queued rows on Android.
     */
    /** A persisted running flag is not a live transfer after process death. */
    internal fun liveRunningIds():Set<Long>{
        val ids=hashSetOf<Long>()
        val now=System.currentTimeMillis()
        readableDatabase.rawQuery("SELECT id FROM videos WHERE state='running' AND heartbeat_at BETWEEN ? AND ?",
            arrayOf((now-staleLeaseMs).toString(),now.toString())).use{c->
            while(c.moveToNext())ids+=c.getLong(0)
        }
        return ids
    }

    fun listVideosForTab(tab:String,limit:Int=300):List<Video>{
        val where=when(tab){
            "Active"->" WHERE state='running'"
            "Queued"->" WHERE state IN ('queued','publication_pending','cloud_pending')"
            "Saved"->" WHERE state='done'"
            "Held"->" WHERE state IN ('full_only_hold','retry_wait')"
            "Paused"->" WHERE state='paused'"
            "Failed"->" WHERE state='error'"
            else->" WHERE state!='dismissed'"
        }
        val out=ArrayList<Video>()
        val query="SELECT id,url,title,state,progress,saved_uri,error,watch_id,updated,lease "+
            "FROM videos"+where+
            " ORDER BY CASE state WHEN 'running' THEN 0 WHEN 'queued' THEN 1 "+
            "ELSE 2 END, updated DESC LIMIT "+limit.coerceIn(1,1000)
        readableDatabase.rawQuery(query,null).use { c->
            while(c.moveToNext())out+=Video(c.getLong(0),c.getString(1),
                c.getString(2),c.getString(3),c.getInt(4),c.getString(5),
                c.getString(6),c.getLong(7),c.getLong(8),c.getLong(9))
        }
        return out
    }
    /**
     * A second isolated Android worker is justified only when at least two
     * real transfers are currently runnable. Empty scheduled scans and a
     * single stalled provider must not keep a second Python/JNI process
     * resident. Historical/retired watches and not-yet-due retries do not
     * count. This only gates process creation; no queued item is discarded.
     */
    fun hasParallelRunnableWork():Boolean {
        val sql="""SELECT v.url,v.watch_id,w.address,v.request_origin
            FROM videos v LEFT JOIN watches w ON w.id=v.watch_id
            WHERE v.state='running' OR
                ((v.state='queued' OR
                  (v.state='retry_wait' AND v.retry_after<=?))
                 AND (v.watch_id=0 OR w.enabled=1))
            ORDER BY CASE WHEN v.state='running' THEN 0 ELSE 1 END
            LIMIT 1000"""
        readableDatabase.rawQuery(sql,
            arrayOf(System.currentTimeMillis().toString())).use { c ->
            var count=0
            while(c.moveToNext()) {
                if(com.azrael.pixivdumpsync.ProviderRetirement.isRetired(
                        c.getString(0)))continue
                if(c.getLong(1)!=0L && !com.azrael.pixivdumpsync.SiteControls
                        .any(appContext,c.getString(2).orEmpty()))continue
                if(!allowed(c.getString(3)))continue
                if(++count>=2)return true
            }
        }
        return false
    }

    fun count(status: String): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM videos WHERE state=?", arrayOf(status)).use { c -> c.moveToFirst(); return c.getInt(0) }
    }
    fun update(id: Long, state: String, progress: Int = 0, savedUri: String? = null, error: String? = null) {
        val row = ContentValues().apply {
            put("state", state); put("progress", progress.coerceIn(0,100))
            put("updated", System.currentTimeMillis())
            if(savedUri != null) put("saved_uri", savedUri)
            if(error != null) put("error", error.take(700)) else putNull("error")
        }
        writableDatabase.update("videos", row, "id=?", arrayOf("$id"))
    }
    /**
     * Only the current cross-process lease may publish transfer progress.
     * A stale native/Python callback previously overwrote a paused, retried,
     * or replaced video row even after that worker lost ownership.
     */
    fun progressClaim(id:Long,lease:Long,percent:Int):Boolean =
        ownsClaim(id,lease) && writableDatabase.update("videos",
            ContentValues().apply {
                put("progress",percent.coerceIn(0,99))
                put("heartbeat_at",System.currentTimeMillis())
            },
            "id=? AND lease=? AND state='running'",
            arrayOf(id.toString(),lease.toString()))==1

    /** Older callers may use raw progress while migrating to lease-aware
     * updates. Never mark a completed file from this non-verified callback.
     */
    fun progress(id: Long, percent: Int) {
        writableDatabase.update("videos",
            ContentValues().apply { put("progress", percent.coerceIn(0,99)) },
            "id=? AND state='running'", arrayOf(id.toString()))
    }
    /** Read the exact displayed attempt and mutate it in the same writer
     * transaction. Stale screens, including old bulk actions, cannot revoke
     * a replacement selection or a freshly resumed attempt. */
    internal fun changeDisplayed(item:Video,action:VideoDb.()->Boolean):Boolean {
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val same=db.rawQuery("SELECT 1 FROM videos WHERE id=? AND url=? AND lease=? AND state=? AND COALESCE(saved_uri,'')=?",
                arrayOf(item.id.toString(),item.url,item.lease.toString(),item.status,
                    item.savedUri.orEmpty())).use{it.moveToFirst()}
            if(!same||!action())return false
            db.setTransactionSuccessful()
            return true
        }finally{db.endTransaction()}
    }

    /** Pause is an atomic lease-revocation, not a blind state rewrite.
     * An in-flight success, dismissed row or saved original must not be
     * converted to Paused by a delayed UI event from an older screen.
     */
    fun pause(id:Long):Boolean {
        val statement=writableDatabase.compileStatement(
            """UPDATE videos SET state='paused',retry_after=0,
               error='Paused by user; resume to continue',
               lease=lease+1,updated=?
               WHERE id=? AND state IN
               ('queued','running','retry_wait','error','full_only_hold')""")
        statement.use {
            it.bindLong(1,System.currentTimeMillis())
            it.bindLong(2,id)
            return it.executeUpdateDelete()==1
        }
    }
    /** A playable file can belong to the wrong selected video. A user
     * rejection invalidates the database receipt without erasing the media
     * file, allowing later inspection/recovery. It must never show Saved=100%.
     */
    fun flagWrongOriginal(id:Long):Boolean {
        val row=ContentValues().apply{
            put("state","error")
            put("progress",0)
            putNull("saved_uri")
            put("error","Wrong video saved; selected publisher player identity unverified")
            VideoPublication.changedOriginal(this)
            put("retry_after",0L)
            put("updated",System.currentTimeMillis())
            put("attempts",0)
            put("request_origin","user")
        }
        return writableDatabase.update("videos",row,
            "id=? AND state='done'",arrayOf(id.toString()))==1
    }

    /** A JobScheduler interruption is NOT a user pause. Persist a bounded
     * automatic retry, retaining the staged original and all saved records.
     */
    fun workerInterrupted(id:Long,lease:Long):Boolean {
        val db=writableDatabase
        val attempts=db.rawQuery("SELECT attempts FROM videos WHERE id=? AND lease=?",
            arrayOf(id.toString(),lease.toString())).use{c->
            if(c.moveToFirst())c.getInt(0)+1 else return false
        }
        val now=System.currentTimeMillis()
        val cv=ContentValues().apply{
            put("state",if(attempts>=3)"error" else "retry_wait")
            put("attempts",attempts)
            put("retry_after",if(attempts>=3)0L else now+60_000L)
            put("updated",now)
            put("error","Android stopped transfer worker; partial bytes preserved")
        }
        return db.update("videos",cv,
            "id=? AND lease=? AND state='running'",
            arrayOf(id.toString(),lease.toString()))==1
    }

    /** Resume/retry may only reactivate terminal or user-paused work.
     * The prior unconditional state='queued' could steal a live download
     * or a completed file, then let two workers stream into the same stage.
     */
    fun retry(id:Long):Boolean {
        val target=readableDatabase.rawQuery(
            "SELECT url FROM videos WHERE id=?",arrayOf(id.toString())).use{
            if(it.moveToFirst())it.getString(0) else null
        }?:return false
        if(com.azrael.pixivdumpsync.ProviderRetirement.isRetired(target))
            return false
        val statement=writableDatabase.compileStatement(
            """UPDATE videos SET state='queued',progress=0,attempts=0,
               retry_after=0,request_origin='user',error=NULL,
               lease=lease+1,updated=?
               WHERE id=? AND state IN
               ('paused','retry_wait','error','full_only_hold','dismissed')""")
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val changed=statement.use {
                it.bindLong(1,System.currentTimeMillis())
                it.bindLong(2,id)
                it.executeUpdateDelete()==1
            }
            if(changed)VideoPublication.bindMissing(appContext,db,id)
            db.setTransactionSuccessful()
            return changed
        }finally{db.endTransaction()}
    }
    /** A stale 'done' row is not an actual saved original if its saved
     * MediaStore URI cannot be read. Repair only after a fresh device check,
     * and never edit an accessible completed original or delete its bytes. */
    private fun savedFileReadable(savedUri:String?):Boolean {
        if(savedUri.isNullOrBlank())return false
        return runCatching {
            val uri=Uri.parse(savedUri)
            when(uri.scheme){
                "content"->appContext.contentResolver.openFileDescriptor(uri,"r")
                    ?.use{it.statSize>0L}?:false
                "file"->java.io.File(uri.path.orEmpty())
                    .let{it.isFile && it.length()>0L}
                else->false
            }
        }.getOrDefault(false)
    }

    /** Count absent 'done' receipts without trusting a stale DB state.
     * Called off the Android UI thread from the existing Downloads snapshot.
     */
    fun missingSavedCount():Int {
        var count=0
        readableDatabase.rawQuery(
            "SELECT saved_uri FROM videos WHERE state='done'",null
        ).use{rows->
            while(rows.moveToNext()){
                if(!savedFileReadable(rows.getString(0)))count++
            }
        }
        return count
    }

    /** Manual retry of one missing saved original. A genuine existing file
     * is always protected. The former URI and job identity remain for audit
     * until a replacement selected original is genuinely completed. */
    fun retryMissingSaved(item:Video):Boolean{
        if(item.status!="done" || savedFileReadable(item.savedUri) ||
            com.azrael.pixivdumpsync.ProviderRetirement.isRetired(item.url))
            return false
        val cv=ContentValues().apply{
            put("state","queued");put("progress",0);put("attempts",0)
            put("retry_after",0L);put("request_origin","user")
            VideoPublication.changedOriginal(this)
            putNull("error");put("lease",System.currentTimeMillis())
            put("updated",System.currentTimeMillis())
        }
        return writableDatabase.update("videos",cv,
            "id=? AND url=? AND lease=? AND state='done' AND COALESCE(saved_uri,'')=?",
            arrayOf(item.id.toString(),item.url,item.lease.toString(),item.savedUri.orEmpty()))==1
    }

    /** Acknowledge a broken saved receipt without touching its original
     * URL, media URI, private staging or filesystem. Dismissal prevents
     * automatic reacquisition until the owner explicitly selects Retry. */
    fun acknowledgeMissingSaved(id:Long,expected:Video?=null):Boolean {
        val (uri,url,lease)=readableDatabase.rawQuery(
            "SELECT saved_uri,url,lease FROM videos WHERE id=? AND state='done'",
            arrayOf(id.toString())).use{c->
            if(c.moveToFirst())Triple(c.getString(0),c.getString(1),c.getLong(2)) else return false
        }
        if(expected!=null&&(expected.id!=id||expected.status!="done"||expected.lease!=lease||
                expected.url!=url||expected.savedUri!=uri))return false
        if(savedFileReadable(uri))return false
        val cv=ContentValues().apply{
            put("state","dismissed");put("progress",0)
            put("retry_after",0L);put("lease",System.currentTimeMillis())
            put("updated",System.currentTimeMillis())
            put("error","Missing saved original acknowledged by user")
        }
        return writableDatabase.update("videos",cv,
            "id=? AND url=? AND lease=? AND state='done' AND COALESCE(saved_uri,'')=?",
            arrayOf(id.toString(),url,lease.toString(),uri.orEmpty()))==1
    }

    fun acknowledgeAllMissingSaved():Int {
        val missing=ArrayList<Long>()
        readableDatabase.rawQuery(
            "SELECT id,saved_uri FROM videos WHERE state='done'",null
        ).use{c->
            while(c.moveToNext()){
                if(!savedFileReadable(c.getString(1)))missing.add(c.getLong(0))
            }
        }
        return missing.count{acknowledgeMissingSaved(it)}
    }

    /** One-time migration for rows held by the superseded runtime policy.
     * Requeue only user-designated full-video providers; old untrusted rows
     * remain available for individual manual RETRY. Preserve all completed files.
     */
    fun recoverTrustedPolicyHoldsOnce():Int {
        val prefs=appContext.getSharedPreferences("videoflow_policy_migrations",0)
        if(prefs.getBoolean("trusted_full_v2",false))return 0
        val selected=ArrayList<Long>()
        readableDatabase.rawQuery(
            "SELECT id,url,title FROM videos WHERE state='full_only_hold'",null
        ).use{rows->
            while(rows.moveToNext()){
                val url=rows.getString(1)
                val title=rows.getString(2)
                if(FullLengthVideoPolicy.knownFullReferenceHost(url) &&
                    !FullLengthVideoPolicy.isExplicitPreview(title,url))
                    selected+=rows.getLong(0)
            }
        }
        for(id in selected){
            writableDatabase.execSQL(
                "UPDATE videos SET state='queued',error=NULL,progress=0,attempts=0,"+
                    "retry_after=0,updated=? WHERE id=? AND state='full_only_hold' "+
                    "AND request_origin='user'",
                arrayOf(System.currentTimeMillis(),id)
            )
        }
        prefs.edit().putBoolean("trusted_full_v2",true).commit()
        return selected.size
    }
    /** A new verified full-version reference may unblock previous shortened/unknown
     * candidates. Only matching scene titles are reconsidered, not all downloads.
     */
    fun requeueHeldByTitle(referenceTitle:String):Int {
        val key=FullLengthVideoPolicy.sceneKey(referenceTitle)
        if(key.length<12)return 0
        val matching=ArrayList<Long>()
        readableDatabase.rawQuery(
            // A newly recognized runtime may retry only an original that
            // this user had actually selected. Site discovery is not consent
            // to bulk-download another creator's videos.
            "SELECT id,title FROM videos WHERE state='full_only_hold' "+
                "AND request_origin='user' LIMIT 5000",
            null).use{cursor->
            while(cursor.moveToNext()){
                if(FullLengthVideoPolicy.sceneKey(cursor.getString(1))==key)
                    matching+=cursor.getLong(0)
            }
        }
        for(id in matching)retry(id)
        return matching.size
    }
    /** A previously installed incompatible runtime failed 39 queued rows
     * with identical "Video engine unavailable" messages. Requeue precisely
     * those jobs once Python has initialized successfully, without touching
     * paused, user-rejected or completed downloads.
     */
    fun requeuePythonStartupFailures():Int {
        val now=System.currentTimeMillis()
        val statement=writableDatabase.compileStatement(
            """UPDATE videos SET state='queued',progress=0,error=NULL,
               retry_after=0,attempts=0,updated=?
               WHERE state='error' AND (error LIKE 'Video engine unavailable:%' OR
                    error LIKE 'Video extractor unavailable:%')
                 AND id IN (SELECT id FROM videos
                    WHERE state='error' AND request_origin='user' AND
                    (error LIKE 'Video engine unavailable:%' OR
                    error LIKE 'Video extractor unavailable:%')
                    ORDER BY updated ASC LIMIT 100)""")
        statement.bindLong(1,now)
        return statement.executeUpdateDelete()
    }
    /** A preflight ownsClaim read is not a lock. A pause, a fresh lease,
     * or replacement of a deleted row can win before this callback arrives.
     * Write the outcome and cooldown together or leave the successor intact. */
    internal fun failClaim(item:Video,reason:String,hold:Boolean=false):VideoFailurePolicy.Transition? {
        val db=writableDatabase
        val before=db.rawQuery(
            "SELECT attempts FROM videos WHERE id=? AND url=? AND lease=? AND state='running'",
            arrayOf(item.id.toString(),item.url,item.lease.toString())).use{
            if(it.moveToFirst())it.getInt(0) else return null
        }
        val now=System.currentTimeMillis()
        val result=VideoFailurePolicy.transition(reason,before,now,hold)
        val changed=db.compileStatement(
            """UPDATE videos SET state=?,progress=0,attempts=?,retry_after=?,error=?,updated=?
                WHERE id=? AND url=? AND lease=? AND state='running' AND attempts=?""").use{stmt->
            stmt.bindString(1,result.state)
            stmt.bindLong(2,result.attempts.toLong())
            stmt.bindLong(3,result.retryAfter)
            stmt.bindString(4,reason.take(700))
            stmt.bindLong(5,now)
            stmt.bindLong(6,item.id)
            stmt.bindString(7,item.url)
            stmt.bindLong(8,item.lease)
            stmt.bindLong(9,before.toLong())
            stmt.executeUpdateDelete()
        }
        return result.takeIf{changed==1}
    }
    /** Durable due-time for retriable work; periodic polling alone makes a
     * 20-second retry wait up to 15 minutes. Scheduling can wake exactly when due.
     */
    fun nextRetryDelayMs():Long?{
        val now=System.currentTimeMillis()
        return readableDatabase.rawQuery(
            "SELECT MIN(retry_after) FROM videos WHERE state='retry_wait' AND retry_after>0",
            null).use{c->
            if(!c.moveToFirst() || c.isNull(0))null
            else(c.getLong(0)-now).coerceAtLeast(1_000L)
        }
    }
    /** Older releases auto-enqueued everything found while browsing a site.
     * Retain their rows and partial bytes, but require the user to explicitly
     * resume each video. Never touch user-selected or completed files.
     * This is idempotent across both VideoFlow worker processes.
     */
    fun holdUnrequestedWebsiteVideos():Int {
        // Recover a stop/restart between the source change and queue update.
        // Keyset by immutable origin so processing a batch cannot skip rows.
        var lower=""
        while(true){
            val origins=readableDatabase.rawQuery(
                """SELECT DISTINCT request_origin FROM videos WHERE request_origin>?
                    AND (request_origin IN ('performer','archive') OR request_origin GLOB 'performer:*'
                        OR request_origin GLOB 'archive:*')
                    AND (state IN ('queued','running','retry_wait') OR (state='paused' AND error=?))
                    ORDER BY request_origin LIMIT 64""",arrayOf(lower,PerformerQueueGrant.HELD)).use{c->
                buildList{while(c.moveToNext())add(c.getString(0))}
            }
            for(origin in origins)reconcileOrigin(origin)
            lower=origins.lastOrNull()?:break
        }
        val stmt=writableDatabase.compileStatement(
            "UPDATE videos SET state='paused',retry_after=0,"+
            "error='Indexed by an older provider scan; RESUME to explicitly select this video',"+
            "lease=lease+1,updated=? "+
            "WHERE request_origin='website' AND state IN ('queued','running','retry_wait')")
        stmt.use {
            it.bindLong(1,System.currentTimeMillis())
            return it.executeUpdateDelete()
        }
    }
    fun recover():Int = recoverStale(null)
    internal fun recoverExpired(id:Long):Boolean = recoverStale(id)==1

    private fun recoverStale(selectedId:Long?):Int {
        // This is safe to invoke from either worker OR the Downloads monitor:
        // only leases whose heartbeat truly expired can be reclaimed. New
        // active lease owners update heartbeat every few seconds. A recovered
        // row must not keep reporting an endless "Connecting to source".
        val now=System.currentTimeMillis()
        val deadline=now-staleLeaseMs
        val statement=writableDatabase.compileStatement(
            """UPDATE videos SET
                state=CASE WHEN attempts>=1 THEN 'error' ELSE 'queued' END,
                progress=0, attempts=attempts+1, lease=lease+1,
                retry_after=0, updated=?,
                error=CASE WHEN attempts>=1 THEN
                  'Transfer process repeatedly terminated; retry manually'
                  ELSE 'Source worker stopped; retrying retained original' END
                WHERE state='running' AND heartbeat_at<?""" +
                (if(selectedId==null)"" else " AND id=?"))
        statement.use{
            it.bindLong(1,now)
            it.bindLong(2,deadline)
            if(selectedId!=null)it.bindLong(3,selectedId)
            return it.executeUpdateDelete()
        }
    }
    /** Permanent, reversible-from-manual-selection tombstone: auto backfill
     * cannot recreate a dismissed video. Never erase saved media or history.
     */
    fun dismiss(id:Long):Boolean {
        val cv=ContentValues().apply{
            put("state","dismissed");put("progress",0)
            put("retry_after",0L);put("updated",System.currentTimeMillis())
            put("error","Removed from downloads by user")
            put("lease",System.currentTimeMillis())
        }
        return writableDatabase.update("videos",cv,
            "id=? AND state NOT IN ('done','dismissed','publication_pending','cloud_pending')",
            arrayOf(id.toString()))==1
    }
    /** Acknowledge and remove terminal error cards without erasing the
     * original URL/title, the exact failure reason, the event history or
     * any saved media. A 'dismissed' tombstone prevents background backfill
     * from silently recreating the same failed selected task.
     *
     * Retry cooldowns, live jobs and completed originals are NOT touched.
     */
    fun clearTerminalFailures():Int {
        val statement=writableDatabase.compileStatement(
            "UPDATE videos SET state='dismissed', progress=0, retry_after=0,"+
            "lease=lease+1,updated=? "+
            "WHERE state IN ('error','full_only_hold')")
        statement.use{
            it.bindLong(1,System.currentTimeMillis())
            return it.executeUpdateDelete()
        }
    }
    fun clearTerminalFailure(id:Long):Boolean {
        val cv=ContentValues().apply{
            put("state","dismissed")
            put("progress",0)
            put("retry_after",0L)
            put("lease",System.currentTimeMillis())
            put("updated",System.currentTimeMillis())
        }
        return writableDatabase.update("videos",cv,
            "id=? AND state IN ('error','full_only_hold')",
            arrayOf(id.toString()))==1
    }

    /** Capture exactly the running claims revoked by the bulk transition,
     * not the set of IDs that happened to be running one snapshot earlier. */
    internal fun dismissWithClaims():Pair<Int,List<VideoClaimKey>>{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val keys=ArrayList<VideoClaimKey>()
            db.rawQuery("SELECT id,lease,url FROM videos WHERE state='running'",null).use{c->
                while(c.moveToNext())keys+=VideoClaimKey.from(c.getLong(0),c.getLong(1),c.getString(2))
            }
            val changed=dismissUnfinished()
            db.setTransactionSuccessful()
            return changed to keys
        }finally{db.endTransaction()}
    }
    /** Clear all unfinished video queue rows atomically; retain saved files.
     * Dismissed URLs remain in SQLite so a site scan cannot re-add them
     * until the user explicitly selects the video again.
     */
    fun dismissUnfinished():Int {
        val now=System.currentTimeMillis()
        writableDatabase.compileStatement(
            "UPDATE videos SET state='dismissed',progress=0,retry_after=0,"+
            "error='Removed from downloads by user',lease=lease+1,updated=? "+
            "WHERE state NOT IN ('done','dismissed','publication_pending','cloud_pending')"
        ).use{statement->
            statement.bindLong(1,now)
            return statement.executeUpdateDelete()
        }
    }
    fun delete(id: Long) { writableDatabase.delete("videos","id=?", arrayOf("$id")) }
}
