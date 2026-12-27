package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Scheduling ledger, not proof of learning. A rejected candidate is attempted
 * for this Train campaign only; accepted original bytes can be skipped in
 * subsequent campaigns. Actual model inheritance still requires the signed
 * native parent. Rows are indexed individually, never an ever-growing receipt. */
internal class NexusSelfTrainingCoverage(c:Context,profile:String="E06"):SQLiteOpenHelper(c,
    when(profile){"E06"->"nexus-voice-lab-coverage.sqlite";"E09"->"nexus-creator-lab-coverage.sqlite";else->error("Unsupported laboratory")},null,1){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE coverage(scope TEXT NOT NULL, sha TEXT NOT NULL, PRIMARY KEY(scope,sha)) WITHOUT ROWID")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Laboratory coverage migration required")
    fun excluded(campaign:String,sha:String):Boolean{
        require(NexusCorpusProtocol.uuid.matches(campaign)&&NexusCorpusProtocol.sha.matches(sha))
        return readableDatabase.rawQuery("SELECT 1 FROM coverage WHERE sha=? AND scope IN ('accepted',?) LIMIT 1",arrayOf(sha,campaign)).use{it.moveToFirst()}
    }
    fun accepted(sha:String):Boolean{
        require(NexusCorpusProtocol.sha.matches(sha))
        return readableDatabase.rawQuery("SELECT 1 FROM coverage WHERE scope='accepted' AND sha=? LIMIT 1",arrayOf(sha)).use{it.moveToFirst()}
    }
    fun mark(campaign:String,roots:Collection<String>,accepted:Boolean){
        require(NexusCorpusProtocol.uuid.matches(campaign)&&roots.all(NexusCorpusProtocol.sha::matches))
        val db=writableDatabase
        db.beginTransaction()
        try{
            for(sha in roots){
                fun add(scope:String){db.insertWithOnConflict("coverage",null,ContentValues().apply{put("scope",scope);put("sha",sha)},SQLiteDatabase.CONFLICT_IGNORE)}
                add(campaign);if(accepted)add("accepted")
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun finish(campaign:String){
        require(NexusCorpusProtocol.uuid.matches(campaign))
        writableDatabase.delete("coverage","scope=?",arrayOf(campaign))
    }
}
