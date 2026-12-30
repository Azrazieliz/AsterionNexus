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
    private data class ScopeProgress(val scope:String,val cursor:NexusPersonalUnderstanding.CalibrationCursor)
    private fun context(scope:String)=JSONObject(scope).let{row->row.keys().asSequence().associateWith{row.getString(it)}}
    private fun scope(context:JSONObject)=JSONObject(context.keys().asSequence().sorted().associateWith{context.getString(it)}).toString()

    private class Ledger(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-preference-calibration-agenda.db",null,2) {
        private fun create(db:SQLiteDatabase) {
            db.execSQL("""CREATE TABLE progress(authority TEXT NOT NULL,domain TEXT NOT NULL,scope TEXT NOT NULL,
                revision INTEGER NOT NULL,family TEXT NOT NULL,after_term TEXT,complete_dependency INTEGER NOT NULL,
                checked INTEGER NOT NULL,PRIMARY KEY(authority,domain,scope)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE prepared(authority TEXT NOT NULL,domain TEXT NOT NULL,scope TEXT NOT NULL,term TEXT NOT NULL,
                candidate TEXT NOT NULL,id TEXT NOT NULL,PRIMARY KEY(authority,domain,scope,term)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX agenda_due_scope ON progress(authority,domain,complete_dependency,checked)")
            db.execSQL("""CREATE TABLE scope_frontier(authority TEXT NOT NULL,domain TEXT NOT NULL,revision INTEGER NOT NULL,
                event TEXT,checked INTEGER NOT NULL,PRIMARY KEY(authority,domain)) WITHOUT ROWID""")
        }
        override fun onCreate(db:SQLiteDatabase) {
            create(db)
            db.execSQL("CREATE TABLE turn(authority TEXT PRIMARY KEY,domain TEXT NOT NULL)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion==1&&newVersion==2)
            db.execSQL("ALTER TABLE progress RENAME TO prior_progress")
            db.execSQL("ALTER TABLE prepared RENAME TO prior_prepared")
            create(db)
            db.execSQL("INSERT INTO progress SELECT authority,domain,'{}',revision,family,after_term,-1,0 FROM prior_progress")
            db.execSQL("INSERT INTO prepared SELECT authority,domain,'{}',term,candidate,id FROM prior_prepared")
            db.execSQL("DROP TABLE prior_progress")
            db.execSQL("DROP TABLE prior_prepared")
        }
    }

    /** Rotate scheduling opportunities, not creative output or owner tastes.
     * Each call completes one actual changed-axis page, leaving other domains
     * independent even when an individual domain has a large backlog. */
    internal fun order(domains:List<String>,after:String):List<String>{
        val sorted=domains.distinct().sorted()
        return sorted.filter{it>after}+sorted.filter{it<=after}
    }
    private fun enroll(db:SQLiteDatabase,authority:String,domain:String,scope:String){
        db.execSQL("INSERT OR IGNORE INTO progress VALUES(?,?,?,0,'',NULL,-1,0)",arrayOf(authority,domain,scope))
    }
    /** Discover exact observed contexts from the same authoritative owner
     * event frontier as initiative. No manufactured combinations or fixed
     * set of personal dimensions, even while Control is entirely offline. */
    private fun discover(c:Context,db:SQLiteDatabase,authority:String,revision:Long,domains:List<String>,stop:()->Boolean):Boolean {
        db.beginTransactionNonExclusive()
        try{
            for(domain in domains){
                db.execSQL("INSERT OR IGNORE INTO scope_frontier VALUES(?,?,0,NULL,0)",arrayOf(authority,domain))
                enroll(db,authority,domain,"{}")
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        val row=db.rawQuery("""SELECT domain,revision,event FROM scope_frontier WHERE authority=?
            AND (revision<? OR event IS NOT NULL) ORDER BY checked,domain LIMIT 1""",arrayOf(authority,revision.toString())).use{q->
            if(!q.moveToFirst())null else Triple(q.getString(0),q.getLong(1),if(q.isNull(2))null else q.getString(2))
        }?:return false
        if(stop())return false
        val page=model.activeEvidenceContexts(c,row.first,row.second,32,authority,revision,row.third,ratingOnly=true)
        if(stop())return false
        val next=if(page.isNull("nextAfterRevision"))revision else page.getLong("nextAfterRevision")
        val event=if(page.isNull("nextAfterEventId"))null else page.getString("nextAfterEventId")
        val priorEvent=row.third
        require(next>row.second||next==row.second&&priorEvent!=null&&(event==null||event>priorEvent))
        db.beginTransactionNonExclusive()
        try {
            val scopes=page.getJSONArray("contexts")
            for(i in 0 until scopes.length())enroll(db,authority,row.first,scope(scopes.getJSONObject(i)))
            db.execSQL("UPDATE scope_frontier SET revision=?,event=?,checked=? WHERE authority=? AND domain=?",
                arrayOf<Any?>(next,event,System.currentTimeMillis(),authority,row.first))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }

    fun advance(c:Context,stop:()->Boolean):Boolean=synchronized(gate) {
        if(stop())return@synchronized false
        val state=model.authorityState(c)
        val authority=state.getString("knowledgeAuthority");val revision=state.getLong("revision")
        val domains=model.calibrationAgendaDomains(c)
        if(domains.isEmpty())return@synchronized false
        Ledger(c).use{h->
            val db=h.writableDatabase
            val discovered=discover(c,db,authority,revision,domains,stop)
            val last=db.rawQuery("SELECT domain FROM turn WHERE authority=?",arrayOf(authority)).use{q->
                if(q.moveToFirst())q.getString(0)else ""
            }
            for(domain in order(domains,last)){
                if(stop())return@synchronized discovered
                val dependency=model.creativeContextDependency(c,domain,authority,revision)
                val selected=db.rawQuery("""SELECT scope,revision,family,after_term FROM progress
                    WHERE authority=? AND domain=? AND complete_dependency<? ORDER BY checked,scope LIMIT 1""",
                    arrayOf(authority,domain,dependency.toString())).use{q->
                    if(q.moveToFirst())ScopeProgress(q.getString(0),NexusPersonalUnderstanding.CalibrationCursor(
                        q.getLong(1),q.getString(2),if(q.isNull(3))null else q.getString(3)))else null
                }?:continue
                val page=model.calibrationAgendaPage(c,domain,selected.cursor,4,context(selected.scope))
                if(stop()||page!=null&&page.authority!=authority)return@synchronized discovered
                db.beginTransactionNonExclusive()
                try{
                    if(page==null){
                        db.execSQL("UPDATE progress SET complete_dependency=?,checked=? WHERE authority=? AND domain=? AND scope=?",
                            arrayOf<Any>(dependency,System.currentTimeMillis(),authority,domain,selected.scope))
                    }else{
                        for(row in page.changes){
                            val candidate=row.candidate
                            if(candidate==null)db.delete("prepared","authority=? AND domain=? AND scope=? AND term=?",
                                arrayOf(authority,domain,selected.scope,row.term))
                            else db.insertWithOnConflict("prepared",null,ContentValues().apply{
                                put("authority",authority);put("domain",domain);put("scope",selected.scope);put("term",row.term)
                                put("candidate",candidate.toString());put("id",candidate.getString("id"))
                            },SQLiteDatabase.CONFLICT_REPLACE)
                        }
                        val next=page.cursor
                        db.execSQL("UPDATE progress SET revision=?,family=?,after_term=?,checked=? WHERE authority=? AND domain=? AND scope=?",
                            arrayOf<Any?>(next.revision,next.family,next.afterTerm,System.currentTimeMillis(),authority,domain,selected.scope))
                    }
                    db.insertWithOnConflict("turn",null,ContentValues().apply{put("authority",authority);put("domain",domain)},SQLiteDatabase.CONFLICT_REPLACE)
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                return@synchronized true
            }
            return@synchronized discovered
        }
    }

    /** No unbounded materialization, even after a long disconnected period.
     * An empty result page can still have a continuation because settled or
     * stale proposals are suppressed by the peer at delivery. */
    fun page(c:Context,authority:String,after:NexusPreferencePeerContract.AgendaKey?,limit:Int):Page=Ledger(c).use{h->
        require(limit>0)
        val d=after?.domain.orEmpty();val s=after?.scope.orEmpty()
        val rows=h.readableDatabase.rawQuery("""SELECT domain,scope,term,id FROM prepared WHERE authority=?
            AND (domain>? OR (domain=? AND (scope>? OR (scope=? AND term>?))))
            ORDER BY domain,scope,term LIMIT ?""",
            arrayOf(authority,d,d,s,s,after?.term.orEmpty(),Math.addExact(limit,1).toString())).use{q->
            buildList{while(q.moveToNext())add(Prepared(NexusPreferencePeerContract.AgendaKey(q.getString(0),q.getString(2),q.getString(1)),q.getString(3)))}
        }
        val visible=rows.take(limit)
        Page(visible,if(rows.size>limit)visible.last().key else null)
    }
}
