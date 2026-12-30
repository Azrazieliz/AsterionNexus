package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/**
 * Independently prepared optional questions. This is a local producer, not
 * a conversation engine or a Control worker. Preparation survives process
 * death and never writes an owner judgement. Control only consults the
 * prepared agenda and chooses whether/when to present a current question.
 */
internal object NexusPreferenceCalibrationAgenda {
    private val gate=Any()
    private val model=NexusPersonalUnderstanding
    data class Prepared(val key:NexusPreferencePeerContract.AgendaKey,val candidateId:String)
    data class Page(val rows:List<Prepared>,val next:NexusPreferencePeerContract.AgendaKey?)

    private class Ledger(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-preference-calibration-agenda.db",null,1) {
        override fun onCreate(db:SQLiteDatabase) {
            db.execSQL("""CREATE TABLE progress(authority TEXT NOT NULL,domain TEXT NOT NULL,revision INTEGER NOT NULL,
                family TEXT NOT NULL,after_term TEXT,PRIMARY KEY(authority,domain)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE prepared(authority TEXT NOT NULL,domain TEXT NOT NULL,term TEXT NOT NULL,
                candidate TEXT NOT NULL,id TEXT NOT NULL,PRIMARY KEY(authority,domain,term)) WITHOUT ROWID""")
            db.execSQL("CREATE TABLE turn(authority TEXT PRIMARY KEY,domain TEXT NOT NULL)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported agenda schema")
    }

    /** Rotate scheduling opportunities, not creative output or owner tastes.
     * Each call completes one actual changed-axis page, leaving other domains
     * independent even when an individual domain has a large backlog. */
    internal fun order(domains:List<String>,after:String):List<String>{
        val sorted=domains.distinct().sorted()
        return sorted.filter{it>after}+sorted.filter{it<=after}
    }

    fun advance(c:Context,stop:()->Boolean):Boolean=synchronized(gate) {
        if(stop())return@synchronized false
        val authority=model.authorityState(c).getString("knowledgeAuthority")
        val domains=model.calibrationAgendaDomains(c)
        if(domains.isEmpty())return@synchronized false
        Ledger(c).use{h->
            val last=h.readableDatabase.rawQuery("SELECT domain FROM turn WHERE authority=?",arrayOf(authority)).use{q->
                if(q.moveToFirst())q.getString(0)else ""
            }
            for(domain in order(domains,last)){
                if(stop())return@synchronized false
                val cursor=h.readableDatabase.rawQuery("""SELECT revision,family,after_term FROM progress
                    WHERE authority=? AND domain=?""",arrayOf(authority,domain)).use{q->
                    if(q.moveToFirst())NexusPersonalUnderstanding.CalibrationCursor(q.getLong(0),q.getString(1),
                        if(q.isNull(2))null else q.getString(2)) else NexusPersonalUnderstanding.CalibrationCursor()
                }
                val page=model.calibrationAgendaPage(c,domain,cursor,4)?:continue
                if(stop()||page.authority!=authority)return@synchronized false
                val db=h.writableDatabase;db.beginTransactionNonExclusive()
                try{
                    for(row in page.changes){
                        val candidate=row.candidate
                        if(candidate==null)db.delete("prepared","authority=? AND domain=? AND term=?",arrayOf(authority,domain,row.term))
                        else db.insertWithOnConflict("prepared",null,ContentValues().apply{
                            put("authority",authority);put("domain",domain);put("term",row.term)
                            put("candidate",candidate.toString());put("id",candidate.getString("id"))
                        },SQLiteDatabase.CONFLICT_REPLACE)
                    }
                    val next=page.cursor
                    db.insertWithOnConflict("progress",null,ContentValues().apply{
                        put("authority",authority);put("domain",domain);put("revision",next.revision);put("family",next.family)
                        if(next.afterTerm==null)putNull("after_term")else put("after_term",next.afterTerm)
                    },SQLiteDatabase.CONFLICT_REPLACE)
                    db.insertWithOnConflict("turn",null,ContentValues().apply{put("authority",authority);put("domain",domain)},SQLiteDatabase.CONFLICT_REPLACE)
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                return@synchronized true
            }
        }
        false
    }

    /** No unbounded materialization, even after a long disconnected period.
     * An empty result page can still have a continuation because settled or
     * stale proposals are suppressed by the peer at delivery. */
    fun page(c:Context,authority:String,after:NexusPreferencePeerContract.AgendaKey?,limit:Int):Page=Ledger(c).use{h->
        require(limit>0)
        val rows=h.readableDatabase.rawQuery("""SELECT domain,term,id FROM prepared WHERE authority=?
            AND (domain>? OR (domain=? AND term>?)) ORDER BY domain,term LIMIT ?""",
            arrayOf(authority,after?.domain.orEmpty(),after?.domain.orEmpty(),after?.term.orEmpty(),Math.addExact(limit,1).toString())).use{q->
            buildList{while(q.moveToNext())add(Prepared(NexusPreferencePeerContract.AgendaKey(q.getString(0),q.getString(1)),q.getString(2)))}
        }
        val visible=rows.take(limit)
        Page(visible,if(rows.size>limit)visible.last().key else null)
    }
}
