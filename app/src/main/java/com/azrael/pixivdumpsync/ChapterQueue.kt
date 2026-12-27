package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class ChapterTask(val id:Long,val url:String,val title:String,val state:String,
    val progress:Int,val error:String?,val savedUri:String?,val attempts:Int,val updated:Long=0L,
    val syncEnabled:Boolean=true,val lastCheck:Long=0L,val fingerprint:String?=null,val lease:Long=0L,
    val edition:String?=null)

class ChapterQueue(context:Context):SQLiteOpenHelper(context,"asterion_chapter_queue.sqlite",null,6){
    private val app=context.applicationContext
    private val granted="(requested_by='user' OR (requested_by='watch' AND sync_enabled=1 AND followed=1))"
    private fun followingSchema(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE tasks ADD COLUMN followed INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX chapter_ready ON tasks(state,updated,id)")
        db.execSQL("CREATE INDEX chapter_periodic ON tasks(followed,sync_enabled,state,id)")
    }
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE tasks(
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          url TEXT NOT NULL UNIQUE,
          title TEXT NOT NULL,
          state TEXT NOT NULL DEFAULT 'queued',
          progress INTEGER NOT NULL DEFAULT 0,
          attempts INTEGER NOT NULL DEFAULT 0,
          error TEXT,
          saved_uri TEXT,
          updated INTEGER NOT NULL,
          sync_enabled INTEGER NOT NULL DEFAULT 0,
          last_check INTEGER NOT NULL DEFAULT 0,
          fingerprint TEXT,
          lease INTEGER NOT NULL DEFAULT 0,
          requested_by TEXT NOT NULL DEFAULT 'user')""")
        followingSchema(db)
        ChapterPublication.install(db)
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        if(oldVersion<4)db.execSQL("ALTER TABLE tasks ADD COLUMN lease INTEGER NOT NULL DEFAULT 0")
        if(oldVersion<2){
            db.execSQL("ALTER TABLE tasks ADD COLUMN sync_enabled INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE tasks ADD COLUMN last_check INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE tasks ADD COLUMN fingerprint TEXT")
        }
        if(oldVersion<3){
            db.execSQL("ALTER TABLE tasks ADD COLUMN requested_by TEXT NOT NULL DEFAULT 'legacy'")
            // Existing queue stays recoverable, but cannot silently restart
            // unsolicited archive jobs on a version upgrade.
            db.execSQL("""UPDATE tasks SET state='paused',
                error='Older queue held; RETRY to authorize'
                WHERE requested_by='legacy' AND state IN ('queued','working','error')""")
        }
        if(oldVersion<5){
            followingSchema(db)
            // Prior versions enabled sync on every Add, even one-off
            // downloads. Keep those rows discoverable; require affirmative
            // series sync before assigning any new background work.
            db.execSQL("UPDATE tasks SET followed=1,sync_enabled=0 WHERE requested_by!='legacy' AND state!='dismissed'")
        }
        if(oldVersion<6){
            ChapterPublication.install(db)
            // Existing verified NDU obligations are preserved independently.
            // No unassigned local copy is a grant for today's upload account.
            db.execSQL("""UPDATE tasks SET state='paused',error='Confirm the upload destination and retry this archive.'
                WHERE state IN ('queued','working','error') AND edition IS NULL""")
        }
    }
    fun enqueue(url:String,title:String=url,follow:Boolean=false):Boolean {
        val address=url.trim()
        if(!com.azrael.galleryflow.GalleryListing.retainable(address))return false
        if(follow&&!BookEntryPolicy.series(address))return false
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val values=ContentValues().apply{
                put("url",address);put("title",title.take(130));put("state","queued")
                put("requested_by","user");put("followed",if(follow)1 else 0);put("sync_enabled",if(follow)1 else 0)
                put("updated",System.currentTimeMillis())
            }
            val inserted=db.insertWithOnConflict("tasks",null,values,SQLiteDatabase.CONFLICT_IGNORE)>0L
            val restored=!inserted&&db.update("tasks",values.apply{
                put("attempts",0);put("progress",0);putNull("error")
            },"url=? AND state='dismissed'",arrayOf(address))==1
            val adopted=!inserted&&!restored&&follow&&db.update("tasks",ContentValues().apply{
                put("followed",1);put("sync_enabled",1)
            },"url=? AND followed=0 AND requested_by!='legacy' AND state!='dismissed'",arrayOf(address))==1
            if(inserted||restored||adopted){
                val id=db.rawQuery("SELECT id FROM tasks WHERE url=?",arrayOf(address)).use{c->
                    check(c.moveToFirst());c.getLong(0)
                }
                val pending=ChapterPublication.select(app,db,id,address,fresh=inserted||restored,explicit=true,reuseUnfinished=restored)
                if(restored&&pending)db.execSQL("UPDATE tasks SET state='publication_pending',progress=99 WHERE id=?",arrayOf(id))
            }
            db.setTransactionSuccessful()
            return inserted||restored||adopted
        }finally{db.endTransaction()}
    }
    /** Only remove an inactive job from the list. The original ZIP and all
     * cached chapter images remain intact. A worker never claims dismissed.
     */
    private fun rowMatch(expected:ChapterTask?)=if(expected==null)"" else " AND url=? AND state=? AND lease=? AND COALESCE(edition,'')=?"
    private fun rowArgs(id:Long,expected:ChapterTask?)=if(expected==null)arrayOf(id.toString())
        else arrayOf(id.toString(),expected.url,expected.state,expected.lease.toString(),expected.edition.orEmpty())
    fun dismiss(id:Long,expected:ChapterTask?=null):Boolean =
        writableDatabase.update("tasks",ContentValues().apply{
            put("state","dismissed");put("sync_enabled",0)
            put("updated",System.currentTimeMillis())
        },"id=? AND state NOT IN ('working','dismissed')"+rowMatch(expected),rowArgs(id,expected))>0
    internal fun visitSeries(visit:(ChapterTask)->Unit){
        readableDatabase.rawQuery("""SELECT id,url,title,state,progress,error,sync_enabled
            FROM tasks WHERE state!='dismissed' AND requested_by!='legacy' AND followed=1""",null).use{c->
            while(c.moveToNext()){
                val url=c.getString(1)
                if(!BookEntryPolicy.series(url))continue
                visit(ChapterTask(c.getLong(0),url,c.getString(2),c.getString(3),c.getInt(4),
                    c.getString(5),null,0,syncEnabled=c.getInt(6)==1))
            }
        }
    }
    fun list():List<ChapterTask> = listForDownloads(emptyList(),1000)

    fun listForDownloads(states:List<String>,limit:Int):List<ChapterTask>{
        val result=ArrayList<ChapterTask>()
        val where=if(states.isEmpty())"" else " AND state IN ("+states.joinToString(","){"?"}+")"
        readableDatabase.rawQuery("""SELECT id,url,title,state,progress,error,saved_uri,attempts,updated,
                   sync_enabled,last_check,fingerprint,lease,edition
            FROM tasks WHERE state!='dismissed'"""+where+" ORDER BY updated DESC,id DESC LIMIT ?",
            (states+limit.coerceIn(1,1000).toString()).toTypedArray()).use{c->
            while(c.moveToNext()){
                result.add(ChapterTask(c.getLong(0),c.getString(1),c.getString(2),
                    c.getString(3),c.getInt(4),c.getString(5),c.getString(6),
                    c.getInt(7),c.getLong(8),c.getInt(9)==1,c.getLong(10),
                    c.getString(11),c.getLong(12),c.getString(13)))
            }
        }
        return result
    }
    fun setSync(id:Long,enabled:Boolean){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val address=db.rawQuery("SELECT url FROM tasks WHERE id=? AND state!='dismissed' AND requested_by!='legacy'",
                arrayOf(id.toString())).use{check(it.moveToFirst()){"This series changed. Refresh before following."};it.getString(0)}
            if(enabled){
                require(BookEntryPolicy.series(address)){"Sync requires a complete supported series."}
                ChapterPublication.select(app,db,id,address,fresh=false,explicit=true)
            }
            db.update("tasks",ContentValues().apply{
                put("sync_enabled",if(enabled)1 else 0);put("followed",1)
            },"id=?",arrayOf(id.toString()))
            if(!enabled){
                db.execSQL("""UPDATE tasks SET state='paused',lease=lease+1,
                    error='Automatic refresh stopped. Previous edition retained.',updated=?
                    WHERE id=? AND requested_by='watch' AND state IN ('queued','working','error','publication_pending')""",
                    arrayOf(System.currentTimeMillis(),id))
            }else{
                db.execSQL("""UPDATE tasks SET state=CASE WHEN EXISTS(SELECT 1 FROM comic_editions e
                    WHERE e.request=tasks.edition AND e.uri IS NOT NULL AND e.verified=0)
                    THEN 'publication_pending' ELSE 'queued' END,error=NULL
                    WHERE id=? AND requested_by='watch' AND state='paused'
                    AND error='Automatic refresh stopped. Previous edition retained.'""",arrayOf(id))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun refreshDue(now:Long=System.currentTimeMillis()):Int{
        val due=(now-6L*60L*60_000L).toString()
        var after=0L
        var accepted=0
        while(!Thread.currentThread().isInterrupted){
            val rows=readableDatabase.rawQuery("""SELECT id,url FROM tasks WHERE state='done' AND followed=1
                AND sync_enabled=1 AND requested_by!='legacy' AND last_check<=? AND id>? ORDER BY id LIMIT 96""",
                arrayOf(due,after.toString())).use{c->buildList{while(c.moveToNext())add(c.getLong(0) to c.getString(1))}}
            if(rows.isEmpty())break
            for((id,url) in rows){
                after=id
                if(!BookEntryPolicy.series(url))continue
                val db=writableDatabase
                db.beginTransactionNonExclusive()
                try{
                    val changed=db.update("tasks",ContentValues().apply{
                        put("state","queued");put("progress",0);put("attempts",0)
                        put("requested_by","watch");put("updated",now)
                    },"id=? AND url=? AND state='done' AND followed=1 AND sync_enabled=1 AND last_check<=?",
                        arrayOf(id.toString(),url,due))
                    if(changed==1)ChapterPublication.select(app,db,id,url,fresh=true,explicit=false)
                    db.setTransactionSuccessful()
                    accepted+=changed
                }finally{db.endTransaction()}
            }
        }
        return accepted
    }
    fun savedSignature(id:Long):Pair<String,String>?=
        readableDatabase.rawQuery(
            "SELECT saved_uri,fingerprint FROM tasks WHERE id=?",
            arrayOf(id.toString())).use{c->
            if(c.moveToFirst() && !c.isNull(0) && !c.isNull(1))
                c.getString(0) to c.getString(1) else null
        }
    /** A pause/retry can race worker completion. A stale claim cannot
     * replace a newer owner's progress, error, or prior verified URI. */
    private fun changeClaim(task:ChapterTask,values:ContentValues)=writableDatabase.update(
        "tasks",values,"id=? AND url=? AND state='working' AND lease=? AND $granted",
        arrayOf(task.id.toString(),task.url,task.lease.toString()))==1
    fun stillWorking(task:ChapterTask)=readableDatabase.rawQuery(
        "SELECT 1 FROM tasks WHERE id=? AND url=? AND state='working' AND lease=? AND $granted",
        arrayOf(task.id.toString(),task.url,task.lease.toString())).use{it.moveToFirst()}
    fun setProgress(task:ChapterTask,pct:Int)=changeClaim(task,ContentValues().apply{
        put("progress",pct.coerceIn(0,99))
        put("updated",System.currentTimeMillis())
    })
    fun stopClaim(task:ChapterTask,paused:Boolean,reason:String)=changeClaim(task,ContentValues().apply{
        put("state",if(paused)"paused" else "error")
        put("error",reason.take(600))
        put("updated",System.currentTimeMillis())
    })
    fun recover(){
        writableDatabase.execSQL("UPDATE tasks SET state='queued',lease=lease+1 WHERE state='working' AND $granted")
        ChapterPublication.repair(app,this)
        if(count("publication_pending")>0)runCatching{NduCloudScheduler.requestImmediate(app)}
    }
    /** SQL queue lookup has no UI-list limit: even large libraries retain
     * every pending series instead of starving tasks outside the first 1000.
     */
    fun next():ChapterTask?=readableDatabase.rawQuery(
        """SELECT id,url,title,state,progress,error,saved_uri,attempts,updated,
                  sync_enabled,last_check,fingerprint FROM tasks
           WHERE state='queued' AND $granted ORDER BY updated,id LIMIT 1""",null).use{c->
        if(c.moveToFirst())ChapterTask(c.getLong(0),c.getString(1),c.getString(2),
            c.getString(3),c.getInt(4),c.getString(5),c.getString(6),
            c.getInt(7),c.getLong(8),c.getInt(9)==1,c.getLong(10),c.getString(11))
        else null
    }
    /** Atomically claim one chapter archive. Two parallel ZIP downloaders
     * cannot take the same gallery or mark a partially written ZIP complete.
     */
    fun claimNext():ChapterTask?{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val chosen=db.rawQuery(
                """SELECT id,url,title,state,progress,error,saved_uri,attempts,
                   updated,sync_enabled,last_check,fingerprint,lease,edition FROM tasks
                   WHERE state='queued' AND $granted ORDER BY updated,id LIMIT 1""",null
            ).use{c->
                if(c.moveToFirst())ChapterTask(
                    c.getLong(0),c.getString(1),c.getString(2),c.getString(3),
                    c.getInt(4),c.getString(5),c.getString(6),c.getInt(7),
                    c.getLong(8),c.getInt(9)==1,c.getLong(10),c.getString(11),Math.addExact(c.getLong(12),1L),c.getString(13))
                else null
            }
            if(chosen==null){db.setTransactionSuccessful();return null}
            val fields=ContentValues().apply{
                put("state","working");put("attempts",chosen.attempts+1);put("lease",chosen.lease)
                put("updated",System.currentTimeMillis())
            }
            val taken=db.update("tasks",fields,"id=? AND state='queued'",
                arrayOf(chosen.id.toString()))
            db.setTransactionSuccessful()
            return if(taken==1)chosen else null
        }finally{db.endTransaction()}
    }

    fun pause(task:Long,expected:ChapterTask?=null){
        writableDatabase.execSQL("""UPDATE tasks SET state='paused',lease=lease+1,
            error='Paused by user; cached pages retained',updated=? WHERE id=? AND state IN ('queued','working','error','publication_pending')"""+
            rowMatch(expected),arrayOf<Any>(System.currentTimeMillis(),*rowArgs(task,expected)))
    }
    fun retry(task:Long,expected:ChapterTask?=null):Boolean{
        // A stale retry cannot reopen dismissed work or take a lease away
        // from another worker. Only an explicit owner request changes origin.
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val args=arrayOf(task.toString())
            val (url,fresh)=db.rawQuery("SELECT url,state FROM tasks WHERE id=? AND state IN ('done','paused','error')"+
                rowMatch(expected),rowArgs(task,expected)).use{c->
                if(!c.moveToFirst())return false
                c.getString(0) to (c.getString(1)=="done")
            }
            val pending=ChapterPublication.select(app,db,task,url,fresh,explicit=true)
            check(db.update("tasks",ContentValues().apply{
                put("state",if(pending)"publication_pending" else "queued")
                put("progress",if(pending)99 else 0);put("attempts",0);put("requested_by","user")
                put("updated",System.currentTimeMillis());put("publication_checked",0L);putNull("error")
            },"id=?",args)==1)
            db.setTransactionSuccessful()
            return true
        }finally{db.endTransaction()}
    }
    /** Reconnection/mapping correction affects only exact retained owner
     * requests, never paused or dismissed chapters or website-login holds. */
    internal fun restoreStorage(scope:String):Int=writableDatabase.compileStatement("""
        UPDATE tasks SET state='queued',updated=?,error=NULL WHERE state='error' AND $granted
        AND error IN (?,?,?) AND EXISTS (SELECT 1 FROM comic_editions e
            WHERE e.request=tasks.edition AND e.task=tasks.id AND e.upload_scope=?)
    """).use{query->
        query.bindLong(1,System.currentTimeMillis());query.bindString(2,ChapterPublication.STORAGE_WAIT)
        query.bindString(3,ChapterPublication.STORAGE_RETRY);query.bindString(4,ChapterPublication.STORAGE_MAPPING)
        query.bindString(5,scope);query.executeUpdateDelete()
    }
    fun retryDueFailures():Int{
        val now=System.currentTimeMillis()
        var queued=0
        var after=0L
        val blocked=Regex("(?i)\\b(?:401|402|403|404|410)\\b|subscription|not authorized|non-image|"+
            "did not return an image|invalid image|login|required sign-in|captcha|choose a TeraBox|folder identity changed|free storage")
        while(!Thread.currentThread().isInterrupted){
            val rows=readableDatabase.rawQuery("""SELECT id,attempts,updated,error FROM tasks
                WHERE state='error' AND (attempts<4 OR error=?) AND $granted AND id>? ORDER BY id LIMIT 96""",
                arrayOf(ChapterPublication.STORAGE_RETRY,after.toString())).use{c->buildList{
                while(c.moveToNext()){
                    after=c.getLong(0)
                    val attempts=c.getInt(1)
                    val last=c.getLong(2)
                    val reason=c.getString(3).orEmpty()
                    val storageRetry=reason==ChapterPublication.STORAGE_RETRY&&NduSettings.configured(app)&&
                        readableDatabase.rawQuery("SELECT 1 FROM comic_editions e JOIN tasks t ON e.request=t.edition AND e.task=t.id WHERE t.id=? AND e.upload_scope=?",
                            arrayOf(after.toString(),NduSettings.currentAccountScope(app))).use{it.moveToFirst()}
                    val ordinary=reason !in setOf(ChapterPublication.STORAGE_WAIT,ChapterPublication.STORAGE_RETRY,ChapterPublication.STORAGE_MAPPING)&&!blocked.containsMatchIn(reason)
                    if((storageRetry||ordinary)&&now-last>=30_000L.shl(attempts.coerceIn(0,6)))add(Triple(after,last,attempts))
                }
            }.let{it to c.count}}
            for((id,last,attempts) in rows.first){
                queued+=writableDatabase.update("tasks",ContentValues().apply{
                    put("state","queued");put("updated",now);putNull("error")
                },"id=? AND state='error' AND updated=? AND attempts=? AND $granted",
                    arrayOf(id.toString(),last.toString(),attempts.toString()))
            }
            if(rows.second<96)break
        }
        return queued
    }
    fun count(state:String):Int=readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM tasks WHERE state=?",arrayOf(state)).use{c->
        if(c.moveToFirst())c.getInt(0) else 0}
}
