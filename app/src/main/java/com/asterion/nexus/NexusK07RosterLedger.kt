package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Incremental discovery cursor, not a second taxonomy authority. A record
 * here only says an exact provider item was already reconciled with the
 * writer named by the watch; the signed K07 retains the actual CH record. */
internal class NexusK07RosterLedger(c:Context):SQLiteOpenHelper(c,"nexus-k07-roster-ledger.db",null,1) {
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE roster_seen(watch TEXT NOT NULL, work TEXT NOT NULL, external_id TEXT NOT NULL, canonical_id TEXT NOT NULL, PRIMARY KEY(watch,work,external_id))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("No roster ledger migration defined")
    fun known(watch:String,work:String,external:String):Boolean=
        readableDatabase.rawQuery("SELECT 1 FROM roster_seen WHERE watch=? AND work=? AND external_id=?",
            arrayOf(watch,work,external)).use{it.moveToFirst()}
    fun remember(watch:String,work:String,external:String,canonical:String){
        require(canonical.matches(Regex("CH[0-9]+(?:-[0-9]+)*"))){"Expected native CH identifier"}
        val values=ContentValues().apply{put("watch",watch);put("work",work);put("external_id",external);put("canonical_id",canonical)}
        writableDatabase.insertWithOnConflict("roster_seen",null,values,SQLiteDatabase.CONFLICT_IGNORE)
    }
}
