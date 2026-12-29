package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/** Exact-original suggestions for nonvisual Library media. The persisted
 * index is a derivative view, never another authority or owner evidence. */
internal object NexusLibraryPreferenceProjection {
    private val digest=Regex("[0-9a-f]{64}")
    private fun descriptorHash(w:NexusPersonalUnderstanding.Work):String {
        val raw=JSONArray().put(w.domain).put(w.identity).put(w.cohort)
            .put(JSONArray(w.facets.map{JSONArray().put(it.role).put(it.key).put(it.value).toString()}.sorted()))
            .put(JSONObject(w.context.toSortedMap())).toString()
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString(""){"%02x".format(it)}
    }
    private fun encode(e:NexusPersonalUnderstanding.Estimate)=JSONObject().put("rating",e.rating).put("confidence",e.confidence)
        .put("revision",e.revision).put("support",e.support).put("reason",e.reason)
        .put("evidenceReferences",JSONArray(e.evidenceReferences))
        .put("subject",e.familiarSubject?:JSONObject.NULL).put("creator",e.familiarCreator?:JSONObject.NULL)
        .put("series",e.familiarSeries?:JSONObject.NULL).toString()
    private fun decode(raw:String)=JSONObject(raw).let{o->
        val r=o.getJSONArray("evidenceReferences")
        fun bool(key:String)=if(o.isNull(key))null else o.getBoolean(key)
        NexusPersonalUnderstanding.Estimate(o.getInt("rating"),o.getDouble("confidence"),o.getLong("revision"),
            o.getInt("support"),o.getString("reason"),List(r.length()){r.getString(it)},bool("subject"),bool("creator"),bool("series"))
    }
    private fun visual(c:Context,w:NexusPersonalUnderstanding.Work):Boolean =
        w.domain.lowercase(Locale.ROOT) in setOf("artworks","cosplays") &&
            com.ailm.android.runtime.StandaloneRuntime.retainedPreferenceWork(c,w.identity.removePrefix("sha:"))!=null
    fun mark(c:Context,sha:String,force:Boolean=true) {
        if(!digest.matches(sha))return
        NexusRegistry(c).retainedResultIndex().use{h->
            h.writableDatabase.execSQL(if(force)"INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(?)" else "INSERT OR IGNORE INTO preference_library_dirty(sha) VALUES(?)",arrayOf(sha))
        }
    }
    /** Current dependency revision + current descriptor identity, not merely a
     * cached timestamp. An unknown estimate stays unknown. Only an actually
     * presented estimate is sent to calibration by the caller. */
    fun estimate(c:Context,work:NexusPersonalUnderstanding.Work):NexusPersonalUnderstanding.Estimate? {
        val sha=work.identity.removePrefix("sha:")
        if(!digest.matches(sha)||visual(c,work))return NexusPersonalUnderstanding.predict(c,work)
        val dep=NexusPersonalUnderstanding.dependencyRevision(c,work)
        val hash=descriptorHash(work)
        val cached=NexusRegistry(c).retainedResultIndex().use{h->
            h.readableDatabase.rawQuery("SELECT estimate_json FROM preference_library_candidates WHERE sha=? AND descriptor=? AND dependency_revision=?",
                arrayOf(sha,hash,dep.toString())).use{r->if(r.moveToFirst())Pair(true,r.getString(0)) else Pair(false,null)}
        }
        if(cached.first&&NexusPersonalUnderstanding.dependencyRevision(c,work)==dep)
            return cached.second?.let{runCatching{decode(it)}.getOrNull()}
        // Publish only through the durable background queue. Foreground may
        // still give the owner the current supported answer immediately.
        mark(c,sha,false)
        return NexusPersonalUnderstanding.predict(c,work)
    }

    private fun bootstrap(db:SQLiteDatabase):Boolean{
        for(table in listOf("originals","device_content_proofs")){
            val cursor=db.rawQuery("SELECT cursor FROM preference_library_cursor WHERE name=?",arrayOf(table)).use{r->if(r.moveToFirst())r.getString(0) else ""}
            if(cursor=="DONE")continue
            val rows=db.rawQuery("SELECT DISTINCT sha256 FROM $table WHERE sha256>? AND mime NOT LIKE 'image/%' ORDER BY sha256 LIMIT 24",
                arrayOf(cursor)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
            db.beginTransactionNonExclusive()
            try{
                for(sha in rows)db.execSQL("INSERT OR IGNORE INTO preference_library_dirty(sha) VALUES(?)",arrayOf(sha))
                db.execSQL("INSERT OR REPLACE INTO preference_library_cursor(name,cursor) VALUES(?,?)",arrayOf(table,rows.lastOrNull()?:"DONE"))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return true
        }
        return false
    }
    private fun invalidate(c:Context,db:SQLiteDatabase,stop:()->Boolean):Boolean {
        var progress=false
        val current=NexusPersonalUnderstanding.revision(c)
        val domains=db.rawQuery("SELECT DISTINCT domain FROM preference_library_candidates ORDER BY domain",null).use{r->
            buildList{while(r.moveToNext())add(r.getString(0))}
        }
        for(domain in domains){
            if(stop())return progress
            data class Cursor(val complete:Long,val target:Long,val after:String)
            val state=db.rawQuery("SELECT completed,target,after_term FROM preference_library_change_cursor WHERE domain=?",arrayOf(domain)).use{r->
                if(r.moveToFirst())Cursor(r.getLong(0),r.getLong(1),r.getString(2)) else Cursor(0,0,"")}
            if(state.complete>=current)continue
            val target=if(state.target>state.complete)state.target else current
            val terms=NexusPersonalUnderstanding.changedDependencies(c,domain,state.complete,state.after,128)
            db.beginTransactionNonExclusive()
            try{
                for(term in terms)db.execSQL("INSERT OR REPLACE INTO preference_library_fanout(domain,term,revision,last_sha) VALUES(?,?,?,'')",
                    arrayOf(domain,term,target))
                db.execSQL("INSERT OR REPLACE INTO preference_library_change_cursor(domain,completed,target,after_term) VALUES(?,?,?,?)",
                    if(terms.size<128)arrayOf(domain,target,target,"") else arrayOf(domain,state.complete,target,terms.last()))
                db.setTransactionSuccessful();progress=true
            }finally{db.endTransaction()}
        }
        return progress
    }
    private fun fanout(db:SQLiteDatabase):Boolean{
        data class Task(val domain:String,val term:String,val revision:Long,val after:String)
        val task=db.rawQuery("SELECT domain,term,revision,last_sha FROM preference_library_fanout ORDER BY revision,domain,term LIMIT 1",null).use{r->
            if(r.moveToFirst())Task(r.getString(0),r.getString(1),r.getLong(2),r.getString(3)) else null
        }?:return false
        db.beginTransactionNonExclusive()
        try {
            val rows=db.rawQuery("SELECT sha FROM preference_library_terms WHERE domain=? AND term=? AND sha>? ORDER BY sha LIMIT 256",
                arrayOf(task.domain,task.term,task.after)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
            for(sha in rows)db.execSQL("INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(?)",arrayOf(sha))
            if(rows.size<256)db.delete("preference_library_fanout","domain=? AND term=? AND revision=?",
                arrayOf(task.domain,task.term,task.revision.toString()))
            else db.execSQL("UPDATE preference_library_fanout SET last_sha=? WHERE domain=? AND term=? AND revision=?",
                arrayOf(rows.last(),task.domain,task.term,task.revision))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    fun advance(c:Context,stop:()->Boolean):Boolean {
        if(stop())return false
        NexusRegistry(c).retainedResultIndex().use{h->
            val db=h.writableDatabase
            var progress=invalidate(c,db,stop)
            if(!stop())progress=fanout(db)||progress
            if(!stop())progress=bootstrap(db)||progress
            val rows=db.rawQuery("SELECT sha,revision FROM preference_library_dirty WHERE retry_after<=? ORDER BY revision LIMIT 24",
                arrayOf(System.currentTimeMillis().toString())).use{r->buildList{while(r.moveToNext())add(r.getString(0) to r.getLong(1))}}
            for((sha,token) in rows){
                if(stop())return progress
                try {
                    // Only existing independently verified Registry/device or
                    // Download publication evidence permits this derivative.
                    val work=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha)
                    val terms=work?.takeUnless{visual(c,it)}?.let{NexusPersonalUnderstanding.dependencyTerms(c,it)}
                    val dep=if(terms==null)0 else NexusPersonalUnderstanding.dependencyRevision(c,checkNotNull(work))
                    val estimate=if(terms==null)null else NexusPersonalUnderstanding.predict(c,checkNotNull(work))
                    if(terms!=null&&NexusPersonalUnderstanding.dependencyRevision(c,checkNotNull(work))!=dep)continue
                    db.beginTransactionNonExclusive()
                    try {
                        val same=db.rawQuery("SELECT 1 FROM preference_library_dirty WHERE sha=? AND revision=?",arrayOf(sha,token.toString())).use{it.moveToFirst()}
                        if(!same){db.setTransactionSuccessful();continue}
                        db.delete("preference_library_terms","sha=?",arrayOf(sha))
                        if(work!=null&&terms!=null){
                            val domain=work.domain.lowercase(Locale.ROOT)
                            db.execSQL("INSERT OR REPLACE INTO preference_library_candidates(sha,domain,descriptor,dependency_revision,score,estimate_json) VALUES(?,?,?,?,?,?)",
                                arrayOf(sha,domain,descriptorHash(work),dep,estimate?.rating,estimate?.let(::encode)))
                            for(term in terms)db.execSQL("INSERT OR IGNORE INTO preference_library_terms(sha,domain,term) VALUES(?,?,?)",
                                arrayOf(sha,domain,term))
                        }else db.delete("preference_library_candidates","sha=?",arrayOf(sha))
                        db.delete("preference_library_dirty","sha=? AND revision=?",arrayOf(sha,token.toString()))
                        db.setTransactionSuccessful();progress=true
                    }finally{db.endTransaction()}
                }catch(error:Exception){
                    Log.w("NexusPreferenceEvidence","Nonvisual suggestion projection retained for retry",error)
                    db.execSQL("UPDATE preference_library_dirty SET retry_after=? WHERE sha=? AND revision=?",
                        arrayOf(System.currentTimeMillis()+60000,sha,token))
                }
            }
            return progress
        }
    }
}
