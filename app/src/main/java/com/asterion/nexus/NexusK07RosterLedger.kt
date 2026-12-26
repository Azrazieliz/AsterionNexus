package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Incremental discovery cursor, not a second taxonomy authority. A record
 * here only says an exact provider item was already reconciled with the
 * writer named by the watch; the signed K07 retains the actual CH record. */
internal class NexusK07RosterLedger(c:Context):SQLiteOpenHelper(c,"nexus-k07-roster-ledger.db",null,2) {
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE roster_seen(watch TEXT NOT NULL, work TEXT NOT NULL, external_id TEXT NOT NULL, canonical_id TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(watch,work,external_id))")
        db.execSQL("CREATE TABLE roster_scanned(watch TEXT NOT NULL, work TEXT NOT NULL, PRIMARY KEY(watch,work))")
        db.execSQL("CREATE TABLE roster_bindings(watch TEXT NOT NULL, work TEXT NOT NULL, external_id TEXT NOT NULL, canonical_id TEXT NOT NULL, PRIMARY KEY(watch,work,external_id,canonical_id))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        require(oldVersion==1&&newVersion==2)
        db.execSQL("ALTER TABLE roster_seen ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE TABLE roster_scanned(watch TEXT NOT NULL, work TEXT NOT NULL, PRIMARY KEY(watch,work))")
        db.execSQL("CREATE TABLE roster_bindings(watch TEXT NOT NULL, work TEXT NOT NULL, external_id TEXT NOT NULL, canonical_id TEXT NOT NULL, PRIMARY KEY(watch,work,external_id,canonical_id))")
    }
    data class Seen(val canonical:String,val revision:Long)
    fun seen(watch:String,work:String,external:String):Seen?=
        readableDatabase.rawQuery("SELECT canonical_id,revision FROM roster_seen WHERE watch=? AND work=? AND external_id=?",
            arrayOf(watch,work,external)).use{if(it.moveToFirst())Seen(it.getString(0),it.getLong(1))else null}
    fun scanned(watch:String,work:String):Boolean=
        readableDatabase.rawQuery("SELECT 1 FROM roster_scanned WHERE watch=? AND work=?",arrayOf(watch,work)).use{it.moveToFirst()}
    fun finishScan(watch:String,work:String){
        val v=ContentValues().apply{put("watch",watch);put("work",work)}
        writableDatabase.insertWithOnConflict("roster_scanned",null,v,SQLiteDatabase.CONFLICT_IGNORE)
    }
    fun bindings(watch:String,work:String,external:String):List<String>{
        val ids=linkedSetOf<String>()
        seen(watch,work,external)?.let{ids.add(it.canonical)}
        readableDatabase.rawQuery("SELECT canonical_id FROM roster_bindings WHERE watch=? AND work=? AND external_id=?",
            arrayOf(watch,work,external)).use{while(it.moveToNext())ids.add(it.getString(0))}
        return ids.toList()
    }
    fun observeBinding(watch:String,work:String,external:String,canonical:String){
        val v=ContentValues().apply{put("watch",watch);put("work",work);put("external_id",external);put("canonical_id",canonical)}
        writableDatabase.insertWithOnConflict("roster_bindings",null,v,SQLiteDatabase.CONFLICT_IGNORE)
    }
    fun remember(watch:String,work:String,external:String,canonical:String,revision:Long=0){
        require(canonical.matches(Regex("CH[0-9]+(?:-[0-9]+)*"))){"Expected native CH identifier"}
        val values=ContentValues().apply{put("watch",watch);put("work",work);put("external_id",external);put("canonical_id",canonical);put("revision",revision)}
        val old=seen(watch,work,external)
        if(old!=null&&old.canonical==canonical&&old.revision>=revision)return
        if(revision>0L)writableDatabase.delete("roster_bindings","watch=? AND work=? AND external_id=?",arrayOf(watch,work,external))
        writableDatabase.insertWithOnConflict("roster_seen",null,values,SQLiteDatabase.CONFLICT_REPLACE)
    }
}
