package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/** Optional short comparisons, never a questionnaire prerequisite or
 * additional learning evidence. Only existing contradictory, independently
 * observed owner judgements can supply a candidate. */
internal object NexusPreferenceCalibrationSession {
    private const val SCHEMA="asterion.preference.calibration-session/1"
    private const val SHORT_SESSION=3
    private fun norm(s:String)=s.trim().lowercase(Locale.ROOT)
    private fun scope(domain:String,context:Map<String,String>)=JSONArray().put(norm(domain)).put(
        JSONArray(context.entries.associate{norm(it.key) to norm(it.value)}.toSortedMap().map{
            JSONArray().put(it.key).put(it.value)})).toString()
    private fun hash(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    private fun strings(a:JSONArray)=List(a.length()){a.getString(it)}
    private data class Candidate(val id:String,val axis:String,val examples:Set<String>,val rank:Double,val question:JSONObject)

    /** Source pairs must be actual two-element evidence ID lists. Ranking
     * numbers are measured disagreement, not predicted appreciation, and
     * are not included in the proposed calibration questions. */
    private fun candidate(row:JSONObject,domain:String,context:Map<String,String>):Candidate?=runCatching {
        val id=row.getString("id")
        require(id.matches(Regex("calibration:[0-9a-f]{64}")))
        val role=row.getString("role");val key=row.getString("key");val value=row.getString("value")
        require(role.isNotBlank()&&key.isNotBlank()&&value.isNotBlank())
        val ctx=row.getJSONObject("context")
        val supplied=ctx.keys().asSequence().associateWith{ctx.getString(it)}
        require(scope(domain,supplied)==scope(domain,context))
        val exact=strings(row.getJSONArray("examples")).toSet()
        require(exact.size>=4&&exact.all{it.isNotBlank()&&it.length<=256})
        val contrasts=row.getJSONArray("comparisons")
        require(contrasts.length()==2)
        val pairs=List(contrasts.length()){index->
            val source=contrasts.getJSONObject(index)
            val ids=strings(source.getJSONArray("evidenceIds")).sorted()
            require(ids.size==2&&ids.distinct().size==2&&ids.all{it in exact})
            val magnitude=source.getDouble("effectMagnitude")
            require(magnitude.isFinite()&&magnitude>0.0&&magnitude<=100.0)
            ids to magnitude
        }
        // Both actual contrasting observations must be independent; a
        // repeated example cannot create an apparent contradiction.
        require(pairs.flatMap{it.first}.toSet()==exact&&exact.size==4)
        val disagreement=row.getDouble("disagreementMagnitude")
        require(disagreement.isFinite()&&disagreement>0.0&&disagreement<=200.0&&
            kotlin.math.abs(disagreement-pairs.sumOf{it.second})<1e-6)
        val axis=JSONArray().put(norm(role)).put(norm(key)).toString()
        val neutral=JSONObject().put("candidateId",id).put("role",role).put("key",key).put("value",value)
            .put("context",JSONObject(supplied.toSortedMap())).put("comparisons",JSONArray(pairs.map{pair->
                JSONObject().put("evidenceIds",JSONArray(pair.first))
            }.sortedBy{it.getJSONArray("evidenceIds").toString()}))
            .put("prompt","Optional comparison: which treatment do you prefer, both, neither, or depends?")
        Candidate(id,axis,exact,disagreement,neutral)
    }.getOrNull()

    /** Deterministic maximum-three independent questions; one candidate is
     * already covered by the existing individual-offer path. No quotas. */
    internal fun plan(domain:String,context:Map<String,String>,candidates:JSONArray,excluded:Set<String>):List<JSONObject>{
        val rows=(0 until candidates.length()).mapNotNull{candidates.optJSONObject(it)?.let{row->candidate(row,domain,context)}}
            .filter{it.id !in excluded}.sortedWith(compareByDescending<Candidate>{it.rank}.thenBy{it.id})
        var best=emptyList<Candidate>();var bestRank=0.0;var bestKey=""
        // The signed peer's current page is bounded. Search up to three
        // disjoint questions so the strongest single conflicting axis
        // cannot unintentionally prevent a useful pair of other questions.
        fun choose(start:Int,chosen:List<Candidate>){
            if(chosen.size>=2){
                val rank=chosen.sumOf{it.rank};val key=chosen.map{it.id}.sorted().joinToString(":")
                if(rank>bestRank||rank==bestRank&&(bestKey.isBlank()||key<bestKey)){
                    best=chosen;bestRank=rank;bestKey=key
                }
            }
            if(chosen.size==SHORT_SESSION)return
            for(i in start until rows.size){
                val candidate=rows[i]
                if(chosen.any{it.axis==candidate.axis||it.examples.any(candidate.examples::contains)})continue
                choose(i+1,chosen+candidate)
            }
        }
        choose(0,emptyList())
        return best.map{it.question}
    }

    private class Ledger(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-preference-calibration-sessions.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE session(id TEXT PRIMARY KEY,authority TEXT NOT NULL,scope TEXT NOT NULL,created INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE member(session TEXT NOT NULL,candidate TEXT NOT NULL,PRIMARY KEY(session,candidate)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE offered(session TEXT NOT NULL,revision INTEGER NOT NULL,PRIMARY KEY(session,revision)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE receipt(session TEXT PRIMARY KEY,revision INTEGER NOT NULL,disposition TEXT NOT NULL,observed INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX session_scope ON session(authority,scope)")
            db.execSQL("CREATE INDEX session_candidate ON member(candidate,session)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported calibration session schema")
    }

    /** Only explicit skip/dismissal suppresses individual unsolicited
     * delivery. Presentation alone is not a dismissal, and these receipts
     * never change the owner's actual evidence. Limit lookup to this page. */
    fun dismissedMembers(c:Context,authority:String,domain:String,context:Map<String,String>,ids:List<String>):Set<String>{
        require(UUID.fromString(authority).toString()==authority)
        if(ids.isEmpty())return emptySet()
        require(ids.size<=50)
        val placeholders=ids.joinToString(","){"?"}
        val args=listOf(authority,hash(scope(domain,context)))+ids
        return Ledger(c).use{h->h.readableDatabase.rawQuery(
            """SELECT DISTINCT m.candidate FROM member m JOIN session s ON s.id=m.session
                JOIN receipt r ON r.session=s.id WHERE s.authority=? AND s.scope=?
                AND r.disposition IN ('dismissed','skipped') AND m.candidate IN ($placeholders)""",args.toTypedArray()
        ).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}}
    }

    /** Existing signed peer calls this only from its current scoped result,
     * after filtering already-acknowledged individual candidates. */
    fun offer(c:Context,domain:String,context:Map<String,String>,row:JSONObject):JSONObject?{
        val authority=row.getString("knowledgeAuthority");require(UUID.fromString(authority).toString()==authority)
        val revision=row.getLong("revision");require(revision>=0)
        val current=NexusPersonalUnderstanding.authorityState(c)
        require(current.getString("knowledgeAuthority")==authority&&current.getLong("revision")==revision)
        val scopeKey=hash(scope(domain,context))
        return Ledger(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try {
                // Receipt marks what Elysium actually did with the optional
                // session, not that any individual rating or answer exists.
                // Prevent repeated sessions of overlapping questions after
                // presentation, dismissal or skip; individual prompts remain
                // separately available unless explicitly dismissed/skipped.
                val excluded=db.rawQuery("""SELECT DISTINCT m.candidate FROM member m JOIN session s ON s.id=m.session
                    JOIN receipt r ON r.session=s.id WHERE s.authority=? AND s.scope=?""",arrayOf(authority,scopeKey)).use{r->
                    buildSet{while(r.moveToNext())add(r.getString(0))}
                }
                val questions=plan(domain,context,row.getJSONArray("candidates"),excluded)
                if(questions.isEmpty()){db.setTransactionSuccessful();return@use null}
                val ids=questions.map{it.getString("candidateId")}.sorted()
                val id="session:"+hash(JSONArray().put(authority).put(scopeKey).put(JSONArray(ids)).toString())
                // Pagination must not manufacture a fresh session per page.
                // Replaying the same current offer is idempotent; another
                // current pending offer retains priority until acknowledged.
                val competing=db.rawQuery("""SELECT 1 FROM session s JOIN offered o ON o.session=s.id
                    WHERE s.authority=? AND s.scope=? AND o.revision=? AND s.id<>?
                    AND NOT EXISTS(SELECT 1 FROM receipt r WHERE r.session=s.id) LIMIT 1""",
                    arrayOf(authority,scopeKey,revision.toString(),id)).use{it.moveToFirst()}
                if(competing){db.setTransactionSuccessful();return@use null}
                db.insertWithOnConflict("session",null,ContentValues().apply{
                    put("id",id);put("authority",authority);put("scope",scopeKey);put("created",System.currentTimeMillis())
                },SQLiteDatabase.CONFLICT_IGNORE)
                for(candidate in ids)db.execSQL("INSERT OR IGNORE INTO member(session,candidate) VALUES(?,?)",arrayOf(id,candidate))
                db.execSQL("INSERT OR IGNORE INTO offered(session,revision) VALUES(?,?)",arrayOf<Any>(id,revision))
                db.setTransactionSuccessful()
                JSONObject().put("schema",SCHEMA).put("id",id).put("knowledgeAuthority",authority).put("revision",revision)
                    .put("domain",norm(domain)).put("context",JSONObject(context.toSortedMap())).put("optional",true)
                    .put("questions",JSONArray(questions)).put("purpose","Resolve independent real preference disagreements")
            }finally{db.endTransaction()}
        }
    }

    /** Existing signed receipt proves actual presentation/dismissal of a
     * previously offered exact scope and revision; no answer or vote is
     * implied. Same receipt replay is harmless. Authority reset invalidates
     * old sessions, but later unrelated preference updates don't erase proof
     * of an earlier actual presentation. */
    fun acknowledge(c:Context,domain:String,context:Map<String,String>,sessionId:String,revision:Long,disposition:String):Boolean{
        require(sessionId.matches(Regex("session:[0-9a-f]{64}"))&&revision>=0&&disposition in setOf("presented","dismissed","skipped"))
        val authority=NexusPersonalUnderstanding.authorityState(c).getString("knowledgeAuthority")
        val scopeKey=hash(scope(domain,context))
        return Ledger(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                require(db.rawQuery("""SELECT 1 FROM session s JOIN offered o ON o.session=s.id
                    WHERE s.id=? AND s.authority=? AND s.scope=? AND o.revision=?""",
                    arrayOf(sessionId,authority,scopeKey,revision.toString())).use{it.moveToFirst()})
                val prior=db.rawQuery("SELECT disposition FROM receipt WHERE session=?",arrayOf(sessionId)).use{r->
                    if(r.moveToFirst())r.getString(0) else null}
                if(prior==null||prior=="presented"&&disposition!="presented")
                    db.insertWithOnConflict("receipt",null,ContentValues().apply{
                        put("session",sessionId);put("revision",revision);put("disposition",disposition);put("observed",System.currentTimeMillis())
                    },SQLiteDatabase.CONFLICT_REPLACE)
                db.setTransactionSuccessful();true
            }finally{db.endTransaction()}
        }
    }
}
