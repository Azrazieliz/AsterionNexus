package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class ChapterTask(val id:Long,val url:String,val title:String,val state:String,
    val progress:Int,val error:String?,val savedUri:String?,val attempts:Int,val updated:Long=0L,
    val syncEnabled:Boolean=true,val lastCheck:Long=0L,val fingerprint:String?=null,val lease:Long=0L)

class ChapterQueue(context:Context):SQLiteOpenHelper(context,"asterion_chapter_queue.sqlite",null,5){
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
            db.setTransactionSuccessful()
            return inserted||restored||adopted
        }finally{db.endTransaction()}
    }
    /** Only remove an inactive job from the list. The original ZIP and all
     * cached chapter images remain intact. A worker never claims dismissed.
     */
    fun dismiss(id:Long):Boolean =
        writableDatabase.update("tasks",ContentValues().apply{
            put("state","dismissed");put("sync_enabled",0)
            put("updated",System.currentTimeMillis())
        },"id=? AND state NOT IN ('working','dismissed')",
            arrayOf(id.toString()))>0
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
                   sync_enabled,last_check,fingerprint
            FROM tasks WHERE state!='dismissed'"""+where+" ORDER BY updated DESC,id DESC LIMIT ?",
            (states+limit.coerceIn(1,1000).toString()).toTypedArray()).use{c->
            while(c.moveToNext()){
                result.add(ChapterTask(c.getLong(0),c.getString(1),c.getString(2),
                    c.getString(3),c.getInt(4),c.getString(5),c.getString(6),
                    c.getInt(7),c.getLong(8),c.getInt(9)==1,c.getLong(10),
                    c.getString(11)))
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
            if(enabled)require(BookEntryPolicy.series(address)){"Sync requires a complete supported series."}
            db.update("tasks",ContentValues().apply{
                put("sync_enabled",if(enabled)1 else 0);put("followed",1)
            },"id=?",arrayOf(id.toString()))
            if(!enabled){
                db.execSQL("""UPDATE tasks SET state='paused',lease=lease+1,
                    error='Automatic refresh stopped. Previous edition retained.',updated=?
                    WHERE id=? AND requested_by='watch' AND state IN ('queued','working','error')""",
                    arrayOf(System.currentTimeMillis(),id))
            }else{
                db.execSQL("""UPDATE tasks SET state='done',progress=100,error=NULL
                    WHERE id=? AND requested_by='watch' AND state='paused' AND saved_uri IS NOT NULL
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
                accepted+=writableDatabase.update("tasks",ContentValues().apply{
                    put("state","queued");put("progress",0);put("attempts",0)
                    put("requested_by","watch");put("updated",now)
                },"id=? AND url=? AND state='done' AND followed=1 AND sync_enabled=1 AND last_check<=?",
                    arrayOf(id.toString(),url,due))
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
    fun completeCheck(task:ChapterTask,saved:String,signature:String)=changeClaim(task,ContentValues().apply{
        put("state","done");put("progress",100)
        put("saved_uri",saved);put("fingerprint",signature)
        put("last_check",System.currentTimeMillis())
        put("updated",System.currentTimeMillis())
        putNull("error")
    })
    fun recover(){
        writableDatabase.execSQL("UPDATE tasks SET state='queued',lease=lease+1 WHERE state='working' AND $granted")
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
                   updated,sync_enabled,last_check,fingerprint,lease FROM tasks
                   WHERE state='queued' AND $granted ORDER BY updated,id LIMIT 1""",null
            ).use{c->
                if(c.moveToFirst())ChapterTask(
                    c.getLong(0),c.getString(1),c.getString(2),c.getString(3),
                    c.getInt(4),c.getString(5),c.getString(6),c.getInt(7),
                    c.getLong(8),c.getInt(9)==1,c.getLong(10),c.getString(11),Math.addExact(c.getLong(12),1L))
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

    fun pause(task:Long){
        writableDatabase.execSQL("""UPDATE tasks SET state='paused',lease=lease+1,
            error='Paused by user; cached pages retained',updated=? WHERE id=? AND state IN ('queued','working','error')""",
            arrayOf(System.currentTimeMillis(),task))
    }
    fun retry(task:Long){
        // A stale retry cannot reopen dismissed work or take a lease away
        // from another worker. Only an explicit owner request changes origin.
        writableDatabase.execSQL("""UPDATE tasks SET state='queued',progress=0,attempts=0,
            requested_by='user',updated=?,error=NULL WHERE id=? AND state IN ('done','paused','error')""",
            arrayOf(System.currentTimeMillis(),task))
    }
    fun retryDueFailures():Int{
        val now=System.currentTimeMillis()
        var queued=0
        var after=0L
        val blocked=Regex("(?i)\\b(?:401|402|403|404|410)\\b|subscription|not authorized|non-image|"+
            "did not return an image|invalid image|login|required sign-in|captcha")
        while(!Thread.currentThread().isInterrupted){
            val rows=readableDatabase.rawQuery("""SELECT id,attempts,updated,error FROM tasks
                WHERE state='error' AND attempts<4 AND $granted AND id>? ORDER BY id LIMIT 96""",
                arrayOf(after.toString())).use{c->buildList{
                while(c.moveToNext()){
                    after=c.getLong(0)
                    val attempts=c.getInt(1)
                    val last=c.getLong(2)
                    if(!blocked.containsMatchIn(c.getString(3).orEmpty())&&
                        now-last>=30_000L.shl(attempts.coerceIn(0,6)))add(Triple(after,last,attempts))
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
