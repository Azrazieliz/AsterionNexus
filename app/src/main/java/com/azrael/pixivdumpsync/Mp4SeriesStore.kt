package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Per-work persistent subscriptions. Parents and spin-offs share a family ID,
 * but keep their own volume floor, content type, scan cursor and dedup state.
 * No filename conventions are baked into this database.
 */
data class Mp4Follow(val id:Long,val family:String,val name:String,val aliases:String,
    val type:String,val firstVolume:Int,val backfill:Boolean,val sync:Boolean,
    val cursor:String?,val lastScan:Long,val error:String?)
data class Mp4Candidate(val url:String,val workId:Long,val title:String,
    val volume:Int?,val type:String,val state:String)
data class Mp4OrderedCandidate(val url:String,val title:String,val volume:Int,
    val state:String,val downloadId:Long?,val rowId:Long=0)
internal data class Mp4SourcePage(val rows:List<Mp4OrderedCandidate>,val previous:Long?,val next:Long?)

class Mp4SeriesStore(context:Context):
    SQLiteOpenHelper(context,"asterion_mp4_subscriptions.sqlite",null,4) {
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE subscriptions(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            family TEXT NOT NULL,name TEXT NOT NULL,aliases TEXT NOT NULL DEFAULT '',
            type TEXT NOT NULL DEFAULT 'EPUB',
            first_volume INTEGER NOT NULL DEFAULT 1,
            backfill INTEGER NOT NULL DEFAULT 1,sync INTEGER NOT NULL DEFAULT 1,
            cursor TEXT,last_scan INTEGER NOT NULL DEFAULT 0,error TEXT,
            UNIQUE(family,name,type))""")
        db.execSQL("""CREATE TABLE candidates(
            url TEXT PRIMARY KEY,work_id INTEGER NOT NULL,title TEXT NOT NULL,
            volume INTEGER,type TEXT NOT NULL,state TEXT NOT NULL DEFAULT 'DISCOVERED',
            updated INTEGER NOT NULL,download_id INTEGER)""")
        db.execSQL("CREATE INDEX candidate_work_state ON candidates(work_id,state)")
        installVolumeScope(db);Mp4VolumeLink.install(db);Mp4CatalogLedger.install(db)
    }
    private fun installVolumeScope(db:SQLiteDatabase){
        db.execSQL("CREATE INDEX IF NOT EXISTS candidate_number ON candidates(work_id,type,volume)")
        db.execSQL("CREATE TABLE IF NOT EXISTS volume_intent(work_id INTEGER NOT NULL,url TEXT PRIMARY KEY)")
    }
    override fun onUpgrade(db:SQLiteDatabase,old:Int,next:Int){
        if(old<2)installVolumeScope(db)
        if(old<3)Mp4VolumeLink.install(db)
        if(old<4)Mp4CatalogLedger.install(db)
    }
    fun clearScan(id:Long){writableDatabase.delete("volume_intent","work_id=?",arrayOf(id.toString()))}
    fun scanAllowed(id:Long,url:String?=null):Boolean{
        val args=mutableListOf(id.toString())
        val predicate=if(url!=null){args+=url;" AND url=?"}else ""
        return readableDatabase.rawQuery("SELECT 1 FROM volume_intent WHERE work_id=?"+predicate+" LIMIT 1",
            args.toTypedArray()).use{it.moveToFirst()}
    }
    fun consume(id:Long,volume:Int){
        writableDatabase.delete("volume_intent","work_id=? AND url IN (SELECT url FROM candidates WHERE work_id=? AND volume=?)",
            arrayOf(id.toString(),id.toString(),volume.toString()))
    }
    fun authorizeRetry(work:Mp4Follow,url:String){
        writableDatabase.execSQL("""INSERT OR IGNORE INTO volume_intent(work_id,url) SELECT work_id,url FROM candidates
            WHERE url=? AND work_id=? AND type=? AND volume>=? AND state='FAILED'""",
            arrayOf(url,work.id,work.type,work.firstVolume))
    }
    @Synchronized fun add(family:String,name:String,firstVolume:Int=1,
                          type:String="EPUB",aliases:String=""):Long {
        require(name.isNotBlank() && name.length<=180 && family.length in 1..180)
        require(firstVolume in 1..999 && type in setOf("EPUB","ZIP"))
        val v=ContentValues().apply{
            put("family",family.trim());put("name",name.trim())
            put("aliases",aliases.take(600));put("type",type)
            put("first_volume",firstVolume)
        }
        writableDatabase.insertWithOnConflict("subscriptions",null,v,
            SQLiteDatabase.CONFLICT_IGNORE)
        return readableDatabase.rawQuery(
            "SELECT id FROM subscriptions WHERE family=? AND name=? AND type=?",
            arrayOf(family.trim(),name.trim(),type)).use{c->
            check(c.moveToFirst());c.getLong(0)
        }
    }
    private fun works(where:String,parameters:List<String>,order:String):List<Mp4Follow>{
        val out=ArrayList<Mp4Follow>()
        readableDatabase.rawQuery("""SELECT id,family,name,aliases,type,
            first_volume,backfill,sync,cursor,last_scan,error FROM subscriptions
            WHERE $where ORDER BY $order""",parameters.toTypedArray()).use{c->
            while(c.moveToNext())out+=Mp4Follow(c.getLong(0),c.getString(1),
                c.getString(2),c.getString(3),c.getString(4),c.getInt(5),
                c.getInt(6)==1,c.getInt(7)==1,c.getString(8),
                c.getLong(9),c.getString(10))
        }
        return out
    }
    internal data class SeriesPage(val rows:List<Mp4Follow>,val previous:Long?,val next:Long?)
    internal fun seriesPage(term:String,boundary:Long):SeriesPage{
        require(term.length<=180 && boundary!=Long.MIN_VALUE)
        val previous=boundary<0
        val direction=if(previous)">" else "<"
        val order=if(previous)"ASC" else "DESC"
        val filter=if(term.isEmpty())"1" else "instr(lower(family||' '||name||' '||aliases),lower(?))>0"
        val values=mutableListOf<String>()
        if(term.isNotEmpty())values.add(term)
        val key=if(boundary==0L)"" else " AND id $direction ?".also{values.add(kotlin.math.abs(boundary).toString())}
        val rows=works(filter+key,values,"id $order LIMIT 9")
        val page=rows.take(8).let{if(previous)it.asReversed() else it}
        val more=rows.size>page.size
        return SeriesPage(page,if((previous&&more)||boundary>0)page.firstOrNull()?.id?.let{-it} else null,
            if(previous||more)page.lastOrNull()?.id else null)
    }
    /** Compare the displayed settings, not transient check times or progress. */
    internal fun requireSelection(shown:Mp4Follow){
        val current=checkNotNull(find(shown.id))
        check(current.copy(cursor=shown.cursor,lastScan=shown.lastScan,error=shown.error)==shown)
    }
    internal fun updateSelection(shown:Mp4Follow,change:Mp4SeriesStore.()->Unit){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            requireSelection(shown)
            change()
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun find(id:Long):Mp4Follow? = works("id=?",listOf(id.toString()),"id").singleOrNull()
    internal fun lastWorkId():Long=readableDatabase.rawQuery("SELECT MAX(id) FROM subscriptions",null).use{
        if(it.moveToFirst())it.getLong(0)else 0L
    }
    /** Do not enqueue one task or retain one object per saved series. */
    internal fun batch(after:Long,ceiling:Long,transfers:Boolean=false,resume:Boolean=false):List<Mp4Follow>{
        val filter=if(transfers)"""(EXISTS(SELECT 1 FROM volume_intent v WHERE v.work_id=subscriptions.id)
            OR EXISTS(SELECT 1 FROM candidates c WHERE c.work_id=subscriptions.id AND c.state='QUEUED'))"""
            else if(resume)"EXISTS(SELECT 1 FROM catalog_run r WHERE r.work_id=subscriptions.id AND r.status IN ('SCANNING','DISPATCH'))"
            else "sync=1"
        return works("id>? AND id<=? AND $filter",listOf(after.toString(),ceiling.toString()),"id ASC LIMIT 12")
    }
    internal fun hasActive():Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM candidates WHERE state='QUEUED' LIMIT 1",null).use{it.moveToFirst()}

    fun toggle(id:Long,backfill:Boolean,sync:Boolean){
        Mp4CatalogLedger(this).invalidate(id)
        if(!sync)clearScan(id)
        writableDatabase.update("subscriptions",ContentValues().apply{
            put("backfill",if(backfill)1 else 0)
            put("sync",if(sync)1 else 0)
        },"id=?",arrayOf(id.toString()))
    }
    fun setAliases(id:Long,aliases:String){
        Mp4CatalogLedger(this).invalidate(id)
        writableDatabase.delete("catalog_source","work_id=?",arrayOf(id.toString()))
        clearScan(id)
        writableDatabase.update("subscriptions",ContentValues().apply{
            put("aliases",aliases.take(600))
        },"id=?",arrayOf(id.toString()))
    }
    fun startAt(id:Long,firstVolume:Int){
        require(firstVolume in 1..999)
        Mp4CatalogLedger(this).invalidate(id)
        clearScan(id)
        writableDatabase.update("subscriptions",ContentValues().apply{
            put("first_volume",firstVolume)
        },"id=?",arrayOf(id.toString()))
    }
    fun checked(id:Long,cursor:String?,error:String?){
        writableDatabase.update("subscriptions",ContentValues().apply{
            put("last_scan",System.currentTimeMillis())
            if(cursor==null)putNull("cursor") else put("cursor",cursor)
            if(error==null)putNull("error") else put("error",error.take(240))
        },"id=?",arrayOf(id.toString()))
    }
    internal fun recentLinks(work:Mp4Follow):List<Mp4Candidate>{
        val out=ArrayList<Mp4Candidate>()
        readableDatabase.rawQuery("""SELECT url,work_id,title,volume,type,state
            FROM candidates WHERE work_id=? AND type=? AND volume IS NOT NULL AND state!='REVIEW'
            ORDER BY updated DESC,rowid DESC LIMIT 14""",
            arrayOf(work.id.toString(),work.type)).use{c->
            while(c.moveToNext())out+=Mp4Candidate(c.getString(0),c.getLong(1),
                c.getString(2),if(c.isNull(3))null else c.getInt(3),
                c.getString(4),c.getString(5))
        }
        return out
    }
    /** A release can have many candidate editions. rowid is monotone in
     * this append-only ledger, unlike updated, which changes during dispatch. */
    internal fun volumePage(work:Mp4Follow,number:Int,boundary:Long=0):Mp4SourcePage{
        val pageSize=24
        require(boundary!=Long.MIN_VALUE)
        val previous=boundary<0
        val direction=if(previous)"<" else ">"
        val order=if(previous)"DESC" else "ASC"
        val rows=sourceRows(work,number,"rowid $direction ?",kotlin.math.abs(boundary).toString(),
            "rowid $order LIMIT "+(pageSize+1))
        val page=rows.take(pageSize).let{if(previous)it.asReversed() else it}
        val more=rows.size>page.size
        return Mp4SourcePage(page,
            if(if(previous)more else boundary>0)page.firstOrNull()?.rowId?.let{-it} else null,
            if(if(previous)true else more)page.lastOrNull()?.rowId else null)
    }
    internal fun candidate(work:Mp4Follow,number:Int,url:String)=
        sourceRows(work,number,"url=?",url,"rowid LIMIT 1").singleOrNull()
    internal fun queued(work:Mp4Follow,number:Int):Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM candidates WHERE work_id=? AND type=? AND volume=? AND state='QUEUED' LIMIT 1",
        arrayOf(work.id.toString(),work.type,number.toString())).use{it.moveToFirst()}
    private fun sourceRows(work:Mp4Follow,number:Int,where:String,value:String,order:String):List<Mp4OrderedCandidate>{
        val out=ArrayList<Mp4OrderedCandidate>()
        readableDatabase.rawQuery(
            """SELECT url,title,volume,state,download_id,rowid FROM candidates
               WHERE work_id=? AND type=? AND volume=? AND $where
               ORDER BY $order""",arrayOf(work.id.toString(),work.type,number.toString(),value)).use{c->
            while(c.moveToNext())out+=Mp4OrderedCandidate(
                c.getString(0),c.getString(1),c.getInt(2),c.getString(3),
                if(c.isNull(4))null else c.getLong(4),c.getLong(5))
        }
        return out
    }
    fun transferring(work:Mp4Follow):Mp4OrderedCandidate?=readableDatabase.rawQuery(
        """SELECT url,title,volume,state,download_id FROM candidates
           WHERE work_id=? AND type=? AND volume IS NOT NULL AND state='QUEUED'
           ORDER BY volume,updated,url LIMIT 1""",arrayOf(work.id.toString(),work.type)).use{c->
        if(!c.moveToFirst())null else Mp4OrderedCandidate(c.getString(0),c.getString(1),c.getInt(2),
            c.getString(3),if(c.isNull(4))null else c.getLong(4))
    }
    fun lastNumber(work:Mp4Follow):Int=readableDatabase.rawQuery(
        "SELECT MAX(volume) FROM candidates WHERE work_id=? AND type=? AND volume BETWEEN 1 AND 999",
        arrayOf(work.id.toString(),work.type)).use{if(it.moveToFirst())it.getInt(0) else 0}
    fun notice(id:Long,message:String?){
        writableDatabase.update("subscriptions",ContentValues().apply{
            if(message==null)putNull("error")else put("error",message.take(240))
        },"id=?",arrayOf(id.toString()))
    }
    fun mark(url:String,state:String,downloadId:Long?=null){
        require(state in setOf("READY","REVIEW","QUEUED","PRESENT","FAILED"))
        writableDatabase.update("candidates",ContentValues().apply{
            put("state",state);put("updated",System.currentTimeMillis())
            if(downloadId!=null)put("download_id",downloadId) else putNull("download_id")
        },"url=?",arrayOf(url))
    }
}
