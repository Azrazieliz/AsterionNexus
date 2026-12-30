package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Incremental exact head notification, durable retries, and receipt
 * frontier committed atomically. No total inventory-sized in-memory state. */
internal class NexusAssetKnowledgeFrontier(context:Context):SQLiteOpenHelper(
    context.applicationContext,"nexus-asset-knowledge-frontier.db",null,1) {
    init { setWriteAheadLoggingEnabled(true) }
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE frontier(slot INTEGER PRIMARY KEY,ordinal INTEGER NOT NULL,last_repair INTEGER NOT NULL)")
        db.execSQL("INSERT INTO frontier VALUES(1,0,0)")
        db.execSQL("CREATE TABLE pending(namespace TEXT PRIMARY KEY,sha TEXT NOT NULL,due INTEGER NOT NULL,attempt INTEGER NOT NULL,generation TEXT NOT NULL)")
        db.execSQL("CREATE INDEX pending_due ON pending(due,namespace)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=Unit
    data class Pending(val namespace:String,val sha:String,val attempt:Int,val generation:String)
    fun frontier():Pair<Long,Long> = readableDatabase.rawQuery("SELECT ordinal,last_repair FROM frontier WHERE slot=1",null).use{
        check(it.moveToFirst());it.getLong(0) to it.getLong(1)
    }
    private fun offer(db:SQLiteDatabase,namespace:String,sha:String,force:Boolean){
        val row=ContentValues().apply{put("namespace",namespace);put("sha",sha);put("due",0L);put("attempt",0);put("generation",java.util.UUID.randomUUID().toString())}
        if(force){db.insertWithOnConflict("pending",null,row,SQLiteDatabase.CONFLICT_REPLACE);return}
        db.insertWithOnConflict("pending",null,row,SQLiteDatabase.CONFLICT_IGNORE)
    }
    fun offer(namespace:String,sha:String){offer(writableDatabase,namespace,sha,true)}
    fun advance(changes:List<NexusResultIndex.CharacterChange>,repairAt:Long?){
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            for(change in changes)offer(db,change.namespace,change.sha,false)
            val last=changes.lastOrNull()?.ordinal
            if(last!=null)db.execSQL("UPDATE frontier SET ordinal=MAX(ordinal,?) WHERE slot=1",arrayOf(last))
            if(repairAt!=null)db.execSQL("UPDATE frontier SET last_repair=MAX(last_repair,?) WHERE slot=1",arrayOf(repairAt))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun due(now:Long,limit:Int):List<Pending> = readableDatabase.rawQuery(
        "SELECT namespace,sha,attempt,generation FROM pending WHERE due<=? ORDER BY due,namespace LIMIT ?",arrayOf(now.toString(),limit.toString())).use{r->
            buildList{while(r.moveToNext())add(Pending(r.getString(0),r.getString(1),r.getInt(2),r.getString(3)))}
        }
    fun finish(p:Pending){writableDatabase.delete("pending","namespace=? AND sha=? AND attempt=? AND generation=?",arrayOf(p.namespace,p.sha,p.attempt.toString(),p.generation))}
    fun retry(p:Pending,now:Long){
        val attempt=(p.attempt+1).coerceAtMost(20)
        val interval=minOf(24*60*60_000L,60_000L shl minOf(attempt,10))
        writableDatabase.update("pending",ContentValues().apply{put("due",now+interval);put("attempt",attempt)},
            "namespace=? AND sha=? AND attempt=? AND generation=?",arrayOf(p.namespace,p.sha,p.attempt.toString(),p.generation))
    }
}
