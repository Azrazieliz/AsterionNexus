package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.azrael.pixivdumpsync.TorrentVerifiedExport.Receipt
import java.util.UUID

/**
 * One transaction per *changed file*, not a rewrite of every selected path
 * after every block. The legacy JSON is imported exactly once, atomically,
 * and kept intact. A failed import cannot masquerade as an empty job.
 *
 * The empty URI is a durable reservation before MediaStore insertion. A
 * non-empty ticket identifies our own hidden, not-yet-verified copying row.
 * PREPARED drops the ticket only after readback and retains the exact URI.
 */
internal class TorrentMediaJournal(context:Context,private val job:String):
    SQLiteOpenHelper(context.applicationContext,"torrent-exports.sqlite",null,1) {

    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE jobs(id TEXT PRIMARY KEY) WITHOUT ROWID")
        db.execSQL("""CREATE TABLE exports(
            job TEXT NOT NULL, path TEXT NOT NULL, size INTEGER NOT NULL CHECK(size>=0),
            sha256 TEXT NOT NULL CHECK(length(sha256)=64),
            ticket TEXT UNIQUE, uri TEXT UNIQUE, prepared INTEGER NOT NULL CHECK(prepared IN (0,1)),
            PRIMARY KEY(job,path), CHECK(uri IS NOT NULL OR ticket IS NOT NULL),
            CHECK(ticket IS NULL OR prepared=1)
        ) WITHOUT ROWID""")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=
        error("Unexpected torrent export journal version")

    fun imported()=readableDatabase.rawQuery("SELECT 1 FROM jobs WHERE id=?",arrayOf(job)).use{it.moveToFirst()}

    fun importLegacy(read:()->List<Receipt>){
        if(imported())return
        val rows=read()
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            if(!imported()){
                rows.forEach{insert(db,it)}
                db.insertOrThrow("jobs",null,ContentValues().apply{put("id",job)})
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    private fun Receipt.values()=ContentValues().apply{
        put("job",job);put("path",path);put("size",this@values.size);put("sha256",sha256)
        if(uri.isEmpty())putNull("uri") else put("uri",uri)
        if(ticket.isEmpty())putNull("ticket") else put("ticket",ticket)
        put("prepared",if(prepared)1 else 0)
    }
    private fun insert(db:SQLiteDatabase,row:Receipt){
        db.insertOrThrow("exports",null,row.values())
    }

    private val columns="path,COALESCE(uri,''),size,sha256,prepared,COALESCE(ticket,'')"
    private fun Cursor.receipt()=Receipt(
        getString(0),getString(1),getLong(2),getString(3),getInt(4)==1,getString(5))

    fun published():List<Receipt> = readableDatabase.rawQuery(
        "SELECT $columns FROM exports WHERE job=? AND prepared=0 ORDER BY path",arrayOf(job)
    ).use{c->buildList{while(c.moveToNext())add(c.receipt())}}

    fun published(uri:String):Receipt? = readableDatabase.rawQuery(
        "SELECT $columns FROM exports WHERE job=? AND uri=? AND prepared=0",arrayOf(job,uri)
    ).use{if(it.moveToFirst())it.receipt() else null}

    fun current(path:String):Receipt? = readableDatabase.rawQuery(
        "SELECT $columns FROM exports WHERE job=? AND path=?",arrayOf(job,path)
    ).use{if(it.moveToFirst())it.receipt() else null}

    fun reserve(path:String,size:Long,hash:String):Receipt{
        val row=Receipt(path,"",size,hash,true,UUID.randomUUID().toString())
        insert(writableDatabase,row)
        check(current(path)==row){"Media reservation unavailable"}
        return row
    }

    fun advance(old:Receipt,next:Receipt):Receipt{
        check(old.path==next.path&&old.size==next.size&&old.sha256==next.sha256&&old.prepared)
        check(next.uri.isNotEmpty()&&when{
            old.uri.isEmpty()->old.ticket==next.ticket&&next.prepared
            old.ticket.isNotEmpty()->next.ticket.isEmpty()&&next.prepared&&old.uri==next.uri
            else->!next.prepared&&next.ticket.isEmpty()&&old.uri==next.uri
        })
        val count=writableDatabase.update("exports",next.values(),
            "job=? AND path=? AND size=? AND sha256=? AND COALESCE(uri,'')=? "+
                "AND COALESCE(ticket,'')=? AND prepared=1",
            arrayOf(job,old.path,old.size.toString(),old.sha256,old.uri,old.ticket))
        check(count==1&&current(old.path)==next){"Torrent destination changed. Review before retrying."}
        return next
    }
}
