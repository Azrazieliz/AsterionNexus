package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.net.URI
import java.util.Locale

data class NovelEpubTask(val url:String,val title:String,val attempts:Int,val claim:String="",
    val selection:String="",val scope:String?=null,val destination:String?=null,val folder:Long=0L)
data class NovelArchiveStatus(val url:String,val title:String,val state:String,
    val attempts:Int,val error:String?,val savedUri:String?,val updated:Long,
    val syncEnabled:Boolean=false,val lastCheck:Long=0L,
    val retryAfter:Long=0L,val selection:String?=null,val signature:String?=null,
    val scope:String?=null,val destination:String?=null,val folder:Long=0L,val pending:String?=null)

/** Separate EPUB collection queue; no PDF/CBZ and no changes to manga ZIP jobs. */
class NovelEpubQueue(context:Context):
    SQLiteOpenHelper(context,"asterion_novel_epub.sqlite",null,4) {
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE novels(
            url TEXT PRIMARY KEY,title TEXT NOT NULL,
            state TEXT NOT NULL DEFAULT 'PENDING',
            attempts INTEGER NOT NULL DEFAULT 0,retry_after INTEGER NOT NULL DEFAULT 0,
            last_update INTEGER NOT NULL DEFAULT 0,last_error TEXT,
            saved_uri TEXT,
            sync_enabled INTEGER NOT NULL DEFAULT 0,
            last_check INTEGER NOT NULL DEFAULT 0,
            fingerprint TEXT,claim TEXT,automatic INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX novel_epub_queue ON novels(state,retry_after)")
        NovelPublication.install(db)
    }
    override fun onUpgrade(db:SQLiteDatabase,old:Int,next:Int){
        if(old<2){
            db.execSQL("ALTER TABLE novels ADD COLUMN sync_enabled INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE novels ADD COLUMN last_check INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE novels ADD COLUMN fingerprint TEXT")
        }
        if(old<3){
            // Preserve existing Sync choices, chapter caches and receipts.
            // New explicit one-off admissions always write sync_enabled=0,
            // even when this database still has the old DEFAULT 1.
            db.execSQL("ALTER TABLE novels ADD COLUMN claim TEXT")
            db.execSQL("ALTER TABLE novels ADD COLUMN automatic INTEGER NOT NULL DEFAULT 0")
        }
        if(old<4)NovelPublication.install(db)
    }
    @Synchronized fun enqueue(url:String,title:String,target:Pair<String,String?>?=null):Boolean{
        require(NovelEpubParser.supportedSeries(url)){
            "Supported chapter-based novel series URL required"
        }
        val selection=java.util.UUID.randomUUID().toString()
        target?.let{require(it.first.matches(Regex("[0-9a-f-]{36}"))&&
            (it.second==null||it.second==NduSettings.validateDirectory(checkNotNull(it.second))&&it.second!="/"))}
        val v=ContentValues().apply{
            put("selection",selection);put("upload_scope",target?.first);put("destination",target?.second)
            put("url",url);put("title",title.take(180))
            put("sync_enabled",0);put("automatic",0)
            put("state","PENDING");put("last_update",System.currentTimeMillis())
        }
        val inserted=writableDatabase.insertWithOnConflict("novels",null,v,
            SQLiteDatabase.CONFLICT_IGNORE)>0
        if(inserted)return true
        return writableDatabase.update("novels",ContentValues().apply{
            put("state","PENDING");put("sync_enabled",0);put("automatic",0)
            put("title",title.take(180));putNull("claim");put("attempts",0)
            put("selection",selection);put("upload_scope",target?.first);put("destination",target?.second)
            put("folder_id",0L);putNull("pending");putNull("saved_uri");putNull("fingerprint");put("last_check",0L)
            put("retry_after",0L);putNull("last_error")
            put("last_update",System.currentTimeMillis())
        },"url=? AND state='DISMISSED'",arrayOf(url))>0
    }
    @Synchronized fun recover(){
        writableDatabase.execSQL("UPDATE novels SET state='PENDING',claim=NULL WHERE state='WORKING'")
    }
    /** Atomically reserve one complete-book task. Two EPUB workers must
     * never generate the same series or overwrite each other's saved receipt.
     */
    fun claimNext():NovelEpubTask?{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val now=System.currentTimeMillis()
            val task=db.rawQuery(
                "SELECT url,title,attempts,selection,upload_scope,destination,folder_id FROM novels "+
                    "WHERE state IN ('PENDING','RETRY') AND retry_after<=? "+
                    "ORDER BY last_update ASC LIMIT 1",
                arrayOf(now.toString())).use{c->
                if(c.moveToFirst())NovelEpubTask(
                    c.getString(0),c.getString(1),c.getInt(2),java.util.UUID.randomUUID().toString(),
                    c.getString(3)?:java.util.UUID.randomUUID().toString(),c.getString(4),c.getString(5),c.getLong(6)) else null
            }
            if(task==null){db.setTransactionSuccessful();return null}
            val fields=ContentValues().apply{
                put("state","WORKING");put("last_update",now);put("claim",task.claim);put("selection",task.selection)
            }
            val changed=db.update("novels",fields,
                "url=? AND state IN ('PENDING','RETRY') AND retry_after<=?",
                arrayOf(task.url,now.toString()))
            db.setTransactionSuccessful()
            return if(changed==1)task else null
        }finally{db.endTransaction()}
    }
    fun next():NovelEpubTask?{
        val now=System.currentTimeMillis().toString()
        return readableDatabase.rawQuery(
            """SELECT url,title,attempts FROM novels
                WHERE state IN ('PENDING','RETRY') AND retry_after<=?
                ORDER BY last_update ASC LIMIT 1""",arrayOf(now)).use{c->
            if(c.moveToFirst())NovelEpubTask(c.getString(0),c.getString(1),c.getInt(2))
            else null
        }
    }
    data class Snapshot(val pending:Int,val active:Int,val complete:Int,
                        val lastError:String?)
    fun snapshot():Snapshot{
        val counts=HashMap<String,Int>()
        readableDatabase.rawQuery("SELECT state,COUNT(*) FROM novels GROUP BY state",
            null).use{c->
            while(c.moveToNext())counts[c.getString(0)]=c.getInt(1)
        }
        val error=readableDatabase.rawQuery(
            "SELECT last_error FROM novels WHERE last_error IS NOT NULL "+
                "ORDER BY last_update DESC LIMIT 1",null).use{c->
            if(c.moveToFirst())c.getString(0)else null
        }
        return Snapshot(counts.getOrDefault("PENDING",0)+
            counts.getOrDefault("RETRY",0)+counts.getOrDefault("PUBLISHING",0),counts.getOrDefault("WORKING",0),
            counts.getOrDefault("DONE",0),error)
    }
    /** Per-book pause and cancel persist across process death. No chapter
     * cache or existing successfully saved book is deleted.
     */
    fun pause(url:String):Boolean =
        writableDatabase.update("novels",ContentValues().apply{
            put("state","PAUSED");put("retry_after",0L);putNull("claim")
            put("last_update",System.currentTimeMillis())
        },"url=? AND state IN ('WORKING','PENDING','RETRY','ERROR','WAIT_LOGIN','WAIT_ROUTE','WAIT_STORAGE','PUBLISHING')",
            arrayOf(url))>0
    fun resumePaused(url:String):Boolean=writableDatabase.compileStatement("""
        UPDATE novels SET state=CASE WHEN pending IS NOT NULL THEN 'PUBLISHING' ELSE 'PENDING' END,
        retry_after=0,last_error=NULL,last_update=? WHERE url=? AND state='PAUSED'""").use{
            it.bindLong(1,System.currentTimeMillis());it.bindString(2,url)
            it.executeUpdateDelete()==1
        }
    private val ownership="url=? AND state='WORKING' AND claim=?"
    private fun args(task:NovelEpubTask)=arrayOf(task.url,task.claim.also{require(it.isNotEmpty())})
    internal fun working(task:NovelEpubTask):Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM novels WHERE $ownership",args(task)).use{it.moveToFirst()}
    /** A system interruption isn't a failed publisher response. A prior
     * attempt must never complete a later Pause → Resume or re-add. */
    internal fun interrupted(task:NovelEpubTask)=writableDatabase.update("novels",ContentValues().apply{
        put("state","PENDING");putNull("claim");put("retry_after",0L)
        put("last_update",System.currentTimeMillis())
    },ownership,args(task))==1
    fun cancel(url:String):Boolean =
        writableDatabase.update("novels",ContentValues().apply{
            put("state","DISMISSED");putNull("claim");put("automatic",0);put("retry_after",0L)
            put("sync_enabled",0);put("last_update",System.currentTimeMillis())
        },"url=? AND state NOT IN ('DONE','DISMISSED')",arrayOf(url))>0
    fun dismiss(url:String):Boolean =
        writableDatabase.update("novels",ContentValues().apply{
            put("state","DISMISSED");putNull("claim");put("automatic",0);put("sync_enabled",0)
            put("retry_after",0L);put("last_update",System.currentTimeMillis())
        },"url=? AND state NOT IN ('WORKING','DISMISSED')",
            arrayOf(url))>0
    fun list(limit:Int=50):List<NovelArchiveStatus> = listForDownloads(emptyList(),limit)

    fun listForDownloads(states:List<String>,limit:Int):List<NovelArchiveStatus>{
        val results=ArrayList<NovelArchiveStatus>()
        val where=if(states.isEmpty())"" else " AND state IN ("+states.joinToString(","){"?"}+")"
        readableDatabase.rawQuery(
            """SELECT url,title,state,attempts,last_error,saved_uri,last_update,
                      sync_enabled,last_check,retry_after,selection,fingerprint,upload_scope,destination,folder_id,pending
               FROM novels WHERE state!='DISMISSED'"""+where+" ORDER BY last_update DESC,url LIMIT ?",
            (states+limit.coerceIn(1,300).toString()).toTypedArray()).use{cursor->
            while(cursor.moveToNext()){
                results+=NovelArchiveStatus(
                    cursor.getString(0),cursor.getString(1),cursor.getString(2),
                    cursor.getInt(3),cursor.getString(4),cursor.getString(5),
                    cursor.getLong(6),cursor.getInt(7)==1,
                    cursor.getLong(8),cursor.getLong(9),cursor.getString(10),cursor.getString(11),
                    cursor.getString(12),cursor.getString(13),cursor.getLong(14),cursor.getString(15))
            }
        }
        return results
    }
    /** Progress is neither a failed transfer nor a completed book. Reclaim
     * the same series after a bounded JobService time slice, preserving all
     * downloaded chapter caches and its precise saved reader cursor.
     */
    internal fun continueLater(task:NovelEpubTask){
        val now=System.currentTimeMillis()
        writableDatabase.update("novels",ContentValues().apply{
            put("state","RETRY");put("retry_after",now+20_000L);putNull("claim")
            // A scheduled continuation is not a failed book.
            // The live cached count is computed from chapter files.
            putNull("last_error")
            put("last_update",now)
        },ownership,args(task))
    }

    /** An existing host cooldown did not attempt a publisher request.
     * Keep the same claim's chapters, selection and failure budget. */
    internal fun waitForPublisherCooldown(task:NovelEpubTask,deadline:Long):Boolean{
        val now=System.currentTimeMillis()
        return writableDatabase.compileStatement(
            "UPDATE novels SET state='RETRY',retry_after=MAX(retry_after,?),claim=NULL,last_error=?,last_update=? "+
                "WHERE "+ownership+" AND attempts=?").use{statement->
            statement.bindLong(1,maxOf(now,deadline))
            statement.bindString(2,"Waiting for the novel publisher's cooldown; saved chapters retained")
            statement.bindLong(3,now)
            val (url,claim)=args(task)
            statement.bindString(4,url);statement.bindString(5,claim)
            statement.bindLong(6,task.attempts.toLong())
            statement.executeUpdateDelete()==1
        }
    }

    /** Schedule future partial books as well as already-due books. */
    fun nextDueDelayMs(now:Long=System.currentTimeMillis()):Long? {
        if(hasDue())return 1_000L
        val next=readableDatabase.rawQuery(
            "SELECT MIN(retry_after) FROM novels "+
                "WHERE state='RETRY' AND retry_after>?",
            arrayOf(now.toString())
        ).use { c->
            if(c.moveToFirst()&&!c.isNull(0))c.getLong(0) else null
        }
        return next?.let{(it-now).coerceAtLeast(1_000L)}
    }

    fun hasDue():Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM novels WHERE state IN ('PENDING','RETRY') AND retry_after<=? LIMIT 1",
        arrayOf(System.currentTimeMillis().toString())).use{it.moveToFirst()}
    /** Live-sync completed books without touching account-blocked or paused jobs.
     * Historical chapters remain cached; a repeat scan does not publish again
     * if the provider's observed chapter catalogue has not changed.
     */
    @Synchronized fun refreshDue(now:Long=System.currentTimeMillis()):Int =
        writableDatabase.update("novels",ContentValues().apply{
            put("state","PENDING");put("retry_after",0L);put("automatic",1)
        },"state='DONE' AND sync_enabled=1 AND last_check<=?",
            arrayOf((now-6L*60*60_000L).toString()))

    fun setSync(url:String,enabled:Boolean){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            db.update("novels",ContentValues().apply{put("sync_enabled",if(enabled)1 else 0)},
                "url=? AND state<>'DISMISSED'",arrayOf(url))
            // Only refreshDue can set this flag. Disabling Sync during an
            // automatic refresh restores the earlier completed edition;
            // a manual download or explicit Check new remains independent.
            if(!enabled)db.update("novels",ContentValues().apply{
                put("automatic",0);putNull("claim");put("state","DONE");putNull("pending")
                put("retry_after",0L);putNull("last_error");put("last_update",System.currentTimeMillis())
            },"url=? AND automatic=1 AND state<>'DISMISSED' AND saved_uri IS NOT NULL",arrayOf(url))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Manual retry must clear backoff without deleting cached chapters. */
    @Synchronized fun retryNow(url:String):Boolean=
        writableDatabase.update("novels",ContentValues().apply{
            put("state","PENDING");put("retry_after",0L);put("automatic",0);put("attempts",0)
            put("last_update",System.currentTimeMillis())
            putNull("last_error")
        },"url=? AND state IN ('RETRY','ERROR','DONE','WAIT_ROUTE','WAIT_STORAGE')",arrayOf(url))>0

    fun requestedRefresh(url:String):Boolean =
        writableDatabase.update("novels",ContentValues().apply{
            put("state","PENDING");put("retry_after",0L);put("automatic",0);put("attempts",0)
            put("last_update",System.currentTimeMillis())
            putNull("last_error")
        },"url=? AND state IN ('DONE','RETRY','ERROR','WAIT_ROUTE','WAIT_STORAGE')",arrayOf(url))>0

    internal fun previous(task:NovelEpubTask):Pair<String,String>?=readableDatabase.rawQuery(
        "SELECT saved_uri,fingerprint FROM novels WHERE $ownership",args(task)).use{c->
        if(c.moveToFirst() && !c.isNull(0) && !c.isNull(1))
            c.getString(0) to c.getString(1) else null
    }
    internal fun completed(task:NovelEpubTask,uri:String,fingerprint:String):Boolean =
        writableDatabase.update("novels",ContentValues().apply{
            put("state","DONE");put("saved_uri",uri);put("attempts",0);put("automatic",0);putNull("claim")
            put("fingerprint",fingerprint);put("last_check",System.currentTimeMillis())
            put("retry_after",0);putNull("last_error")
            put("last_update",System.currentTimeMillis())
        },ownership+" AND upload_scope IS NULL AND destination IS NULL AND folder_id=0",args(task))==1
    /** A matching catalogue is not permission to replace the previous
     * location. Keep its receipt when access is temporarily unavailable. */
    internal fun unchanged(task:NovelEpubTask,previous:Pair<String,String>):Boolean =
        writableDatabase.update("novels",ContentValues().apply{
            put("state","DONE");put("attempts",0);put("automatic",0);putNull("claim")
            put("last_check",System.currentTimeMillis());put("last_update",System.currentTimeMillis())
            put("retry_after",0);putNull("last_error")
        },ownership+" AND selection=? AND saved_uri=? AND fingerprint=?",
            args(task)+arrayOf(task.selection,previous.first,previous.second))==1
    /** Only network-transient failures retry automatically. A broken
     * parser or missing chapter is not a connection failure: hold the job
     * for inspection, without consuming bandwidth or losing chapter cache.
     */
    internal object RetryDecision{
        private val transient=Regex(
            """(?i)(?:timed?\s*out|timeout|connection reset|connection refused|connection aborted|unknownhost|dns|no route to host|network unreachable|broken pipe|unexpected eof|socketexception|sslhandshake|temporary unavailable|\b(?:408|425|429|500|502|503|504)\b|too many requests|rate.limit)"""
        )
        private val permanent=Regex(
            """(?i)(?:\b(?:404|410)\b|chapter not found|unsupported|invalid chapter|missing chapter|no supported reader|parse error|selector missing|book removed|source retired)"""
        )
        fun retryable(error:String,attempt:Int):Boolean=
            attempt in 1..5 && transient.containsMatchIn(error) &&
                !permanent.containsMatchIn(error) &&
                !NovelAccountPolicy.needsBrowserConnection(error)
        fun delay(error:String,attempt:Int):Long{
            if(Regex("""(?i)(?:\b429\b|rate.limit|too many requests)""")
                .containsMatchIn(error))return 10L*60_000L
            val shift=(attempt-1).coerceIn(0,4)
            return (15_000L shl shift).coerceAtMost(5L*60_000L)
        }
    }
    internal fun waitForDestination(task:NovelEpubTask,issue:NovelPublication.DestinationIssue){
        writableDatabase.update("novels",ContentValues().apply{
            put("state",if(issue.retryAt==null)"WAIT_STORAGE" else "RETRY");putNull("claim")
            put("retry_after",issue.retryAt?.coerceAtLeast(System.currentTimeMillis()+1000L)?:0L)
            put("last_error",issue.message);put("last_update",System.currentTimeMillis())
        },ownership,args(task))
    }

    /** Reconnect or a deliberate folder update reopens only the exact old
     * bound publication scope; source-site login and owner pause stay held. */
    internal fun restoreStorage(scope:String):Int=writableDatabase.update("novels",ContentValues().apply{
        put("state","PENDING");put("retry_after",0L);putNull("last_error");put("last_update",System.currentTimeMillis())
    },"state='WAIT_STORAGE' AND (upload_scope=? OR (upload_scope IS NULL AND destination IS NULL AND "+
        "folder_id=0 AND saved_uri IS NULL AND pending IS NULL)) AND (automatic=0 OR sync_enabled=1)",arrayOf(scope))

    internal fun waitForRoute(task:NovelEpubTask){
        writableDatabase.update("novels",ContentValues().apply{
            put("state","WAIT_ROUTE");putNull("claim");put("retry_after",0L)
            put("last_error",ROUTE_GUIDANCE);put("last_update",System.currentTimeMillis())
        },ownership,args(task))
    }

    internal companion object {
        const val ROUTE_GUIDANCE="Check Android’s connection and retry. Saved chapters stay on this phone."
    }
    fun failure(item:NovelEpubTask,error:String,notBeforeEpochMs:Long=0L){
        val n=(item.attempts+1).coerceAtMost(30)
        val blocked=NovelAccountPolicy.needsBrowserConnection(error)
        val retry=!blocked && RetryDecision.retryable(error,n)
        val delay=if(retry)RetryDecision.delay(error,n) else 0L
        writableDatabase.update("novels",ContentValues().apply{
            put("state",when{
                blocked->"WAIT_LOGIN"
                retry->"RETRY"
                else->"ERROR"
            })
            put("attempts",n);putNull("claim")
            put("retry_after",if(retry)maxOf(
                System.currentTimeMillis()+delay,notBeforeEpochMs) else 0L)
            put("last_error",error.take(200))
            put("last_update",System.currentTimeMillis())
        },ownership,args(item))
    }

    /** Resume only the blocked novels belonging to the newly connected host. */
    @Synchronized fun resumeForSite(site:String):Int {
        val host=runCatching{URI(site).host?.lowercase(Locale.ROOT)
            ?.removePrefix("www.")}.getOrNull()?:return 0
        val waiting=ArrayList<String>()
        readableDatabase.rawQuery("SELECT url FROM novels WHERE state='WAIT_LOGIN'",
            null).use{cursor->
            while(cursor.moveToNext()){
                val url=cursor.getString(0)
                val source=runCatching{URI(url).host?.lowercase(Locale.ROOT)
                    ?.removePrefix("www.")}.getOrNull()
                if(source==host)waiting+=url
            }
        }
        for(url in waiting){
            writableDatabase.update("novels",ContentValues().apply{
                put("state","PENDING");put("retry_after",0L)
                put("last_update",System.currentTimeMillis())
            },"url=? AND state='WAIT_LOGIN'",arrayOf(url))
        }
        return waiting.size
    }

}
