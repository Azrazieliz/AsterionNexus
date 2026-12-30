package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Incremental discovery cursor, not a second taxonomy authority. A record
 * here only says an exact provider item was already reconciled with the
 * writer named by the watch; the signed K07 retains the actual CH record. */
internal class NexusK07RosterLedger(c:Context):SQLiteOpenHelper(c,"nexus-k07-roster-ledger.db",null,4) {
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE roster_seen(watch TEXT NOT NULL, work TEXT NOT NULL, external_id TEXT NOT NULL, canonical_id TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(watch,work,external_id))")
        db.execSQL("CREATE TABLE roster_scanned(watch TEXT NOT NULL, work TEXT NOT NULL, PRIMARY KEY(watch,work))")
        db.execSQL("CREATE TABLE roster_bindings(watch TEXT NOT NULL, work TEXT NOT NULL, external_id TEXT NOT NULL, canonical_id TEXT NOT NULL, PRIMARY KEY(watch,work,external_id,canonical_id))")
        createPostings(db)
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        require(oldVersion in 1..3&&newVersion==4)
        if(oldVersion==1){
            db.execSQL("ALTER TABLE roster_seen ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE TABLE roster_scanned(watch TEXT NOT NULL, work TEXT NOT NULL, PRIMARY KEY(watch,work))")
            db.execSQL("CREATE TABLE roster_bindings(watch TEXT NOT NULL, work TEXT NOT NULL, external_id TEXT NOT NULL, canonical_id TEXT NOT NULL, PRIMARY KEY(watch,work,external_id,canonical_id))")
        }
        if(oldVersion<3)createPostings(db) else createKnowledgeFrontier(db)
    }
    private fun createKnowledgeFrontier(db:SQLiteDatabase){
        db.execSQL("CREATE INDEX IF NOT EXISTS roster_knowledge_paging ON roster_indexed(watch,work,canonical_id)")
        db.execSQL("CREATE TABLE IF NOT EXISTS roster_knowledge_frontier(watch TEXT NOT NULL, work TEXT NOT NULL, revision TEXT NOT NULL,last_id TEXT NOT NULL,complete INTEGER NOT NULL, PRIMARY KEY(watch,work))")
    }
    private fun createPostings(db:SQLiteDatabase){
        for(table in listOf("roster_indexed","roster_index_stage")){
            db.execSQL("CREATE TABLE $table(watch TEXT NOT NULL, work TEXT NOT NULL, external_id TEXT NOT NULL, canonical_id TEXT NOT NULL, admissible INTEGER NOT NULL, PRIMARY KEY(watch,work,external_id,canonical_id))")
        }
        db.execSQL("CREATE TABLE roster_blocked(watch TEXT NOT NULL, work TEXT NOT NULL, external_id TEXT NOT NULL, PRIMARY KEY(watch,work,external_id))")
        db.execSQL("CREATE TABLE roster_index_snapshot(watch TEXT NOT NULL, work TEXT NOT NULL, revision TEXT NOT NULL, PRIMARY KEY(watch,work))")
        createKnowledgeFrontier(db)
    }
    fun beginPostings(watch:String,work:String){
        writableDatabase.delete("roster_index_stage","watch=? AND work=?",arrayOf(watch,work))
    }
    data class Posting(val external:String,val canonical:String,val admissible:Boolean)
    fun snapshotRevision(watch:String,work:String):String?=
        readableDatabase.rawQuery("SELECT revision FROM roster_index_snapshot WHERE watch=? AND work=?",arrayOf(watch,work)).use{if(it.moveToFirst())it.getString(0) else null}
    fun stagePage(watch:String,work:String,postings:List<Posting>){
        val db=writableDatabase;db.beginTransaction()
        try{
            for(posting in postings){
                require(posting.external.matches(Regex("Q[1-9][0-9]{0,19}"))&&posting.canonical.matches(Regex("CH[0-9]+(?:-[0-9]+)*")))
                val values=ContentValues().apply{put("watch",watch);put("work",work);put("external_id",posting.external);put("canonical_id",posting.canonical);put("admissible",if(posting.admissible)1 else 0)}
                db.insertWithOnConflict("roster_index_stage",null,values,SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Replace only after every signed cursor page completed. A source
     * whose previously indexed link disappeared is not a new Character:
     * preserve that unresolved correction until a signed active binding is
     * restored. A newly unique remap keeps the actual provider label revision
     * instead of downloading/teaching it again. */
    fun finishPostings(watch:String,work:String,revision:String){
        val db=writableDatabase;val args=arrayOf(watch,work)
        db.beginTransaction()
        try{
            db.execSQL("INSERT OR IGNORE INTO roster_blocked SELECT o.watch,o.work,o.external_id FROM roster_indexed o WHERE o.watch=? AND o.work=? AND NOT EXISTS (SELECT 1 FROM roster_index_stage s WHERE s.watch=o.watch AND s.work=o.work AND s.external_id=o.external_id)",args)
            db.execSQL("INSERT OR IGNORE INTO roster_blocked SELECT watch,work,external_id FROM roster_index_stage WHERE watch=? AND work=? GROUP BY watch,work,external_id HAVING COUNT(*)<>1 OR MIN(admissible)=0",args)
            db.execSQL("DELETE FROM roster_blocked WHERE watch=? AND work=? AND external_id IN (SELECT s.external_id FROM roster_index_stage s WHERE s.watch=roster_blocked.watch AND s.work=roster_blocked.work GROUP BY s.external_id HAVING COUNT(*)=1 AND MIN(s.admissible)=1)",args)
            db.execSQL("UPDATE roster_seen SET canonical_id=(SELECT s.canonical_id FROM roster_index_stage s WHERE s.watch=roster_seen.watch AND s.work=roster_seen.work AND s.external_id=roster_seen.external_id) WHERE watch=? AND work=? AND external_id IN (SELECT s.external_id FROM roster_index_stage s WHERE s.watch=roster_seen.watch AND s.work=roster_seen.work GROUP BY s.external_id HAVING COUNT(*)=1 AND MIN(s.admissible)=1)",args)
            // Active signed postings supersede stale legacy candidates only
            // for that exact provider identity; unrelated legacy rows remain.
            db.execSQL("DELETE FROM roster_bindings WHERE watch=? AND work=? AND external_id IN (SELECT s.external_id FROM roster_index_stage s WHERE s.watch=roster_bindings.watch AND s.work=roster_bindings.work)",args)
            db.delete("roster_indexed","watch=? AND work=?",args)
            db.execSQL("INSERT INTO roster_indexed SELECT * FROM roster_index_stage WHERE watch=? AND work=?",args)
            db.delete("roster_index_stage","watch=? AND work=?",args)
            val snapshot=ContentValues().apply{put("watch",watch);put("work",work);put("revision",revision)}
            db.insertWithOnConflict("roster_index_snapshot",null,snapshot,SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Recover every admitted existing K07 roster entry without Gallery
     * media. A completed signed snapshot is read in stable bounded pages;
     * duplicate/conflicted external bindings cannot enqueue a Character. */
    data class KnowledgeFrontier(val revision:String,val last:String,val complete:Boolean)
    fun knowledgeFrontier(watch:String,work:String,revision:String):KnowledgeFrontier{
        val state=readableDatabase.rawQuery("SELECT revision,last_id,complete FROM roster_knowledge_frontier WHERE watch=? AND work=?",
            arrayOf(watch,work)).use{r->if(r.moveToFirst())KnowledgeFrontier(r.getString(0),r.getString(1),r.getInt(2)!=0)else null}
        return state?.takeIf{it.revision==revision}?:KnowledgeFrontier(revision,"",false)
    }
    fun knowledgePage(watch:String,work:String,state:KnowledgeFrontier,limit:Int):List<String>{
        require(limit>0&&snapshotRevision(watch,work)==state.revision)
        return readableDatabase.rawQuery("""SELECT DISTINCT i.canonical_id FROM roster_indexed i
            WHERE i.watch=? AND i.work=? AND i.canonical_id>? AND i.admissible=1
            AND NOT EXISTS(SELECT 1 FROM roster_blocked b WHERE b.watch=i.watch AND b.work=i.work AND b.external_id=i.external_id)
            AND (SELECT COUNT(*) FROM roster_indexed a WHERE a.watch=i.watch AND a.work=i.work AND a.external_id=i.external_id)=1
            ORDER BY i.canonical_id LIMIT ?""",arrayOf(watch,work,state.last,limit.toString())).use{r->buildList{
            while(r.moveToNext())add(r.getString(0))
        }}
    }
    fun knowledgeAdvance(watch:String,work:String,state:KnowledgeFrontier,rows:List<String>,limit:Int){
        check(snapshotRevision(watch,work)==state.revision)
        writableDatabase.execSQL("INSERT OR REPLACE INTO roster_knowledge_frontier VALUES(?,?,?,?,?)",
            arrayOf<Any>(watch,work,state.revision,rows.lastOrNull()?:state.last,if(rows.size<limit)1 else 0))
    }
    data class Legacy(val external:String,val canonical:String)
    // Old sourceRecord/evidence links can predate the incoming index. Only
    // this residual roster needs exact point verification, never a full CH scan.
    fun legacySeen(watch:String,work:String):List<Legacy>{
        val result=ArrayList<Legacy>()
        readableDatabase.rawQuery("SELECT s.external_id,s.canonical_id FROM roster_seen s WHERE s.watch=? AND s.work=? AND NOT EXISTS (SELECT 1 FROM roster_indexed i WHERE i.watch=s.watch AND i.work=s.work AND i.external_id=s.external_id) AND NOT EXISTS (SELECT 1 FROM roster_blocked b WHERE b.watch=s.watch AND b.work=s.work AND b.external_id=s.external_id)",arrayOf(watch,work)).use{
            while(it.moveToNext())result.add(Legacy(it.getString(0),it.getString(1)))
        }
        return result
    }
    fun blockLegacy(watch:String,work:String,external:String){
        val v=ContentValues().apply{put("watch",watch);put("work",work);put("external_id",external)}
        writableDatabase.insertWithOnConflict("roster_blocked",null,v,SQLiteDatabase.CONFLICT_IGNORE)
    }
    fun blocked(watch:String,work:String,external:String):Boolean=
        readableDatabase.rawQuery("SELECT 1 FROM roster_blocked WHERE watch=? AND work=? AND external_id=?",arrayOf(watch,work,external)).use{it.moveToFirst()}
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
        readableDatabase.rawQuery("SELECT canonical_id FROM roster_indexed WHERE watch=? AND work=? AND external_id=?",arrayOf(watch,work,external)).use{while(it.moveToNext())ids.add(it.getString(0))}
        if(ids.isNotEmpty())return ids.toList()
        seen(watch,work,external)?.let{ids.add(it.canonical)}
        readableDatabase.rawQuery("SELECT canonical_id FROM roster_bindings WHERE watch=? AND work=? AND external_id=?",
            arrayOf(watch,work,external)).use{while(it.moveToNext())ids.add(it.getString(0))}
        return ids.toList()
    }
    fun observeBinding(watch:String,work:String,external:String,canonical:String){
        val v=ContentValues().apply{put("watch",watch);put("work",work);put("external_id",external);put("canonical_id",canonical)}
        writableDatabase.insertWithOnConflict("roster_bindings",null,v,SQLiteDatabase.CONFLICT_IGNORE)
    }
    fun remember(watch:String,work:String,external:String,canonical:String,revision:Long=0,indexed:Boolean=false){
        require(canonical.matches(Regex("CH[0-9]+(?:-[0-9]+)*"))){"Expected native CH identifier"}
        val values=ContentValues().apply{put("watch",watch);put("work",work);put("external_id",external);put("canonical_id",canonical);put("revision",revision)}
        val old=seen(watch,work,external)
        if(old==null||old.canonical!=canonical||old.revision<revision){
            if(revision>0L)writableDatabase.delete("roster_bindings","watch=? AND work=? AND external_id=?",arrayOf(watch,work,external))
            writableDatabase.insertWithOnConflict("roster_seen",null,values,SQLiteDatabase.CONFLICT_REPLACE)
        }
        if(indexed){
            val binding=ContentValues().apply{put("watch",watch);put("work",work);put("external_id",external);put("canonical_id",canonical);put("admissible",1)}
            writableDatabase.insertWithOnConflict("roster_indexed",null,binding,SQLiteDatabase.CONFLICT_REPLACE)
        }
    }
}
