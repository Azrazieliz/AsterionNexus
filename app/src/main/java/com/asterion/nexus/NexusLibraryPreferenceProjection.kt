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
        val raw=JSONArray().put(NexusPersonalUnderstanding.PREDICTION_GENERATION).put(w.domain).put(w.identity).put(w.cohort)
            .put(JSONArray(w.facets.map{JSONArray().put(it.role).put(it.key).put(it.value).toString()}.sorted()))
            .put(JSONObject(w.context.toSortedMap()))
            .put(JSONArray(w.representations.map{r->JSONArray().put(r.space).put(r.revision).put(r.sourceSha256).put(r.receipt).toString()}.sorted())).toString()
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString(""){"%02x".format(it)}
    }
    private fun encode(e:NexusPersonalUnderstanding.Estimate)=JSONObject().put("rating",e.rating).put("confidence",e.confidence)
        .put("revision",e.revision).put("support",e.support).put("reason",e.reason)
        .put("evidenceReferences",JSONArray(e.evidenceReferences))
        .put("subject",e.familiarSubject?:JSONObject.NULL).put("creator",e.familiarCreator?:JSONObject.NULL)
        .put("series",e.familiarSeries?:JSONObject.NULL).put("family",e.family?:JSONObject.NULL).toString()
    private fun decode(raw:String)=JSONObject(raw).let{o->
        val r=o.getJSONArray("evidenceReferences")
        fun bool(key:String)=if(o.isNull(key))null else o.getBoolean(key)
        NexusPersonalUnderstanding.Estimate(o.getInt("rating"),o.getDouble("confidence"),o.getLong("revision"),
            o.getInt("support"),o.getString("reason"),List(r.length()){r.getString(it)},bool("subject"),bool("creator"),bool("series"),if(o.isNull("family"))null else o.getString("family"))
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

    /** Upgrade only retained suggestion derivatives, not originals or
     * recognition. A per-implementation keyset survives interruption and
     * leaves the genuine owner evidence cursor untouched. */
    private fun refreshModel(db:SQLiteDatabase):Boolean {
        val name="prediction-model:"+NexusPersonalUnderstanding.PREDICTION_GENERATION
        db.beginTransactionNonExclusive()
        try{
            val after=db.rawQuery("SELECT cursor FROM preference_library_cursor WHERE name=?",arrayOf(name)).use{r->if(r.moveToFirst())r.getString(0)else ""}
            if(after=="DONE"){db.setTransactionSuccessful();return false}
            val rows=db.rawQuery("SELECT sha FROM preference_library_candidates WHERE sha>? ORDER BY sha LIMIT 24",arrayOf(after)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
            for(sha in rows)db.execSQL("INSERT OR IGNORE INTO preference_library_dirty(sha) VALUES(?)",arrayOf(sha))
            db.execSQL("INSERT OR REPLACE INTO preference_library_cursor(name,cursor) VALUES(?,?)",arrayOf(name,rows.lastOrNull()?:"DONE"))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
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
            val terms=NexusPersonalUnderstanding.changedDependencies(c,domain,state.complete,state.after,128,target)
            db.beginTransactionNonExclusive()
            try{
                for(term in terms){
                    db.execSQL("INSERT OR IGNORE INTO preference_library_fanout(domain,term,revision,last_sha,pending_revision) VALUES(?,?,?,'',0)",
                        arrayOf(domain,term,target))
                    // A newer judgement may arrive during a million-original
                    // fanout. Keep its latest revision pending, never reset the
                    // active cursor and starve the rest of the actual Library.
                    db.execSQL("UPDATE preference_library_fanout SET pending_revision=max(pending_revision,?) WHERE domain=? AND term=? AND revision<?",
                        arrayOf(target,domain,term,target))
                }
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
            val range=com.ailm.android.runtime.CorePreferenceEvidence.dependencyRange(task.term)
            val rows=if(range==null)db.rawQuery("SELECT sha FROM preference_library_terms WHERE domain=? AND term=? AND sha>? ORDER BY sha LIMIT 256",
                arrayOf(task.domain,task.term,task.after)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
            else db.rawQuery("""SELECT DISTINCT sha FROM preference_library_terms
                WHERE domain=? AND (term=? OR (term>=? AND term<?)) AND sha>? ORDER BY sha LIMIT 256""",
                arrayOf(task.domain,task.term,range.first,range.second,task.after)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
            for(sha in rows)db.execSQL("INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(?)",arrayOf(sha))
            if(rows.size<256){
                val pending=db.rawQuery("SELECT pending_revision FROM preference_library_fanout WHERE domain=? AND term=? AND revision=?",
                    arrayOf(task.domain,task.term,task.revision.toString())).use{r->if(r.moveToFirst())r.getLong(0)else 0L}
                if(pending>task.revision)db.execSQL("UPDATE preference_library_fanout SET revision=?,last_sha='',pending_revision=0 WHERE domain=? AND term=? AND revision=?",
                    arrayOf(pending,task.domain,task.term,task.revision))
                else db.delete("preference_library_fanout","domain=? AND term=? AND revision=?",arrayOf(task.domain,task.term,task.revision.toString()))
            }else db.execSQL("UPDATE preference_library_fanout SET last_sha=? WHERE domain=? AND term=? AND revision=?",
                arrayOf(rows.last(),task.domain,task.term,task.revision))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    /** Only domains with enough actual independent rated cohorts to make
     * the existing held-out qualification feasible. This is acquisition of
     * factual descriptors, not training from an unrated work's prediction. */
    private fun studyDomains(c:Context):Set<String> = buildSet {
        addAll(NexusLocalMediaPreference.supportedDomains(c))
        if(NexusPersonalUnderstanding.studyPopulationReady(c,"Books"))add("books")
        if(NexusPersonalUnderstanding.studyPopulationReady(c,"Audio",NexusPersonalAcousticPreference.SPACE,
                NexusPersonalAcousticPreference.REVISION)||NexusPersonalUnderstanding.studyPopulationReady(c,"Audio",NexusPersonalAcousticPreference.TEXTURE_SPACE,
                NexusPersonalAcousticPreference.TEXTURE_REVISION))add("audio")
    }
    private fun requestStudy(c:Context,sha:String,domain:String){
        val work=NexusPersonalUnderstanding.Work(domain,"sha:$sha")
        when(domain){
            "books"->{
                if(NexusLiteraryIndex.current(c,sha)==null)return
                NexusLiteraryStudy.request(c,sha)
            }
            "audio"->if(NexusPersonalUnderstanding.ownerRating(c,work)==null)NexusPreferenceEvidence.queueUnratedAcoustic(c,sha)
            else->NexusLocalMediaPreference.queue(c,sha,domain)
        }
    }
    /** Once a domain first has usable genuine support, visit only its
     * already-projected uncertain candidates with a persistent SHA cursor.
     * Newly indexed or corrected works are handled by ordinary dirty intake. */
    private fun backfillStudy(c:Context,db:SQLiteDatabase,domains:Set<String>,stop:()->Boolean):Boolean{
        var progress=false
        for(domain in domains){
            if(stop())return progress
            val cursorKey=if(domain=="audio"&&NexusPersonalUnderstanding.studyPopulationReady(c,"Audio",NexusPersonalAcousticPreference.TEXTURE_SPACE,
                NexusPersonalAcousticPreference.TEXTURE_REVISION))"audio-texture:"+NexusPersonalAcousticPreference.TEXTURE_REVISION else domain
            val cursor=db.rawQuery("SELECT cursor FROM preference_library_study_cursor WHERE domain=?",arrayOf(cursorKey)).use{r->
                if(r.moveToFirst())r.getString(0) else ""}
            if(cursor=="DONE")continue
            val rows=db.rawQuery("SELECT sha FROM preference_library_candidates WHERE domain=? AND uncertain=1 AND sha>? ORDER BY sha LIMIT 12",
                arrayOf(domain,cursor)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
            var last=cursor
            for(sha in rows){
                if(stop())break
                requestStudy(c,sha,domain);last=sha
            }
            db.execSQL("INSERT OR REPLACE INTO preference_library_study_cursor(domain,cursor) VALUES(?,?)",
                arrayOf(cursorKey,if(rows.isEmpty())"DONE" else last))
            progress=rows.isEmpty()||last!=cursor||progress
        }
        return progress
    }

    /** Upgrade existing projected Books TXT once, without replaying every
     * Library observation. The normal dirty path still requires owner rating
     * or independently supported uncertain prediction before admission. */
    private fun seedPlainBooks(db:SQLiteDatabase):Boolean{
        val name="books-native-text-v1"
        val cursor=db.rawQuery("SELECT cursor FROM preference_library_study_cursor WHERE domain=?",arrayOf(name)).use{r->if(r.moveToFirst())r.getString(0)else ""}
        if(cursor=="DONE")return false
        val rows=db.rawQuery("""SELECT p.sha FROM preference_library_candidates p WHERE p.domain='books' AND p.sha>?
            AND (EXISTS(SELECT 1 FROM originals o WHERE o.sha256=p.sha AND lower(o.mime)='text/plain')
            OR EXISTS(SELECT 1 FROM device_content_proofs d WHERE d.sha256=p.sha AND lower(d.mime)='text/plain'))
            ORDER BY p.sha LIMIT 24""",arrayOf(cursor)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        db.beginTransactionNonExclusive()
        try{
            for(sha in rows)db.execSQL("INSERT OR IGNORE INTO preference_library_dirty(sha) VALUES(?)",arrayOf(sha))
            db.execSQL("INSERT OR REPLACE INTO preference_library_study_cursor(domain,cursor) VALUES(?,?)",arrayOf(name,rows.lastOrNull()?:"DONE"))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }

    /** One incremental replay of rated existing local video/GLB candidates;
     * the dirty path independently rechecks source, current rating and domain. */
    private fun seedLocalMedia(db:SQLiteDatabase):Boolean{
        val name="local-media-observation-v1"
        val cursor=db.rawQuery("SELECT cursor FROM preference_library_study_cursor WHERE domain=?",arrayOf(name)).use{r->if(r.moveToFirst())r.getString(0)else ""}
        if(cursor=="DONE")return false
        val rows=db.rawQuery("""SELECT DISTINCT r.sha256 FROM file_ratings r JOIN originals o ON o.sha256=r.sha256
            WHERE r.sha256>? AND (o.mime LIKE 'video/%' OR o.mime='model/gltf-binary') ORDER BY r.sha256 LIMIT 32""",arrayOf(cursor)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        db.beginTransactionNonExclusive()
        try{
            for(sha in rows)db.execSQL("INSERT OR IGNORE INTO preference_library_dirty(sha) VALUES(?)",arrayOf(sha))
            db.execSQL("INSERT OR REPLACE INTO preference_library_study_cursor(domain,cursor) VALUES(?,?)",arrayOf(name,rows.lastOrNull()?:"DONE"))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }

    /** Re-admit older projected Books with fully qualified PDF/DOCX indexes.
     * Actual owner rating or independently supported uncertainty is still
     * required at requestStudy; no blanket document ingestion. */
    private fun seedNativeDocumentBooks(db:SQLiteDatabase):Boolean{
        val name="books-native-document-v1"
        val cursor=db.rawQuery("SELECT cursor FROM preference_library_study_cursor WHERE domain=?",arrayOf(name)).use{r->if(r.moveToFirst())r.getString(0)else ""}
        if(cursor=="DONE")return false
        val rows=db.rawQuery("""SELECT p.sha FROM preference_library_candidates p WHERE p.domain='books' AND p.sha>?
            AND (EXISTS(SELECT 1 FROM originals o WHERE o.sha256=p.sha AND lower(o.mime) IN ('application/pdf','application/vnd.openxmlformats-officedocument.wordprocessingml.document'))
            OR EXISTS(SELECT 1 FROM device_content_proofs d WHERE d.sha256=p.sha AND lower(d.mime) IN ('application/pdf','application/vnd.openxmlformats-officedocument.wordprocessingml.document')))
            ORDER BY p.sha LIMIT 24""",arrayOf(cursor)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        db.beginTransactionNonExclusive()
        try{
            for(sha in rows)db.execSQL("INSERT OR IGNORE INTO preference_library_dirty(sha) VALUES(?)",arrayOf(sha))
            db.execSQL("INSERT OR REPLACE INTO preference_library_study_cursor(domain,cursor) VALUES(?,?)",arrayOf(name,rows.lastOrNull()?:"DONE"))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }

    /** Revisit only previously registered ordinary E03 outputs once for
     * compatible exact retained observations; no original reads. */
    private fun seedRetainedGeometry(db:SQLiteDatabase):Boolean{
        val name="retained-geometry-observation-v1"
        val cursor=db.rawQuery("SELECT cursor FROM preference_library_study_cursor WHERE domain=?",arrayOf(name)).use{r->if(r.moveToFirst())r.getString(0)else ""}
        if(cursor=="DONE")return false
        val rows=db.rawQuery("""SELECT DISTINCT l.sha256 FROM locations l JOIN originals o ON o.sha256=l.sha256
            WHERE l.source_kind='nexus-geometry' AND o.mime='model/gltf-binary' AND l.sha256>? ORDER BY l.sha256 LIMIT 24""",
            arrayOf(cursor)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        db.beginTransactionNonExclusive()
        try{
            for(sha in rows)db.execSQL("INSERT OR IGNORE INTO preference_library_dirty(sha) VALUES(?)",arrayOf(sha))
            db.execSQL("INSERT OR REPLACE INTO preference_library_study_cursor(domain,cursor) VALUES(?,?)",arrayOf(name,rows.lastOrNull()?:"DONE"))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    fun advance(c:Context,stop:()->Boolean):Boolean {
        if(stop())return false
        NexusRegistry(c).retainedResultIndex().use{h->
            val db=h.writableDatabase
            val study=studyDomains(c)
            var progress=invalidate(c,db,stop)
            if(!stop())progress=fanout(db)||progress
            if(!stop())progress=backfillStudy(c,db,study,stop)||progress
            if(!stop())progress=refreshModel(db)||progress
            if(!stop())progress=bootstrap(db)||progress
            if(!stop())progress=seedPlainBooks(db)||progress
            if(!stop())progress=seedNativeDocumentBooks(db)||progress
            if(!stop())progress=seedLocalMedia(db)||progress
            if(!stop())progress=seedRetainedGeometry(db)||progress
            val rows=db.rawQuery("SELECT sha,revision FROM preference_library_dirty WHERE retry_after<=? ORDER BY revision LIMIT 24",
                arrayOf(System.currentTimeMillis().toString())).use{r->buildList{while(r.moveToNext())add(r.getString(0) to r.getLong(1))}}
            for((sha,token) in rows){
                if(stop())return progress
                try {
                    // Only existing independently verified Registry/device or
                    // Download publication evidence permits this derivative.
                    val work=NexusPreferenceEvidence.reconcileProjectedDescriptor(c,sha)
                    val terms=work?.takeUnless{visual(c,it)}?.let{NexusPersonalUnderstanding.dependencyTerms(c,it)}
                    val dep=if(terms==null)0 else NexusPersonalUnderstanding.dependencyRevision(c,checkNotNull(work))
                    val estimate=if(terms==null)null else NexusPersonalUnderstanding.predict(c,checkNotNull(work))
                    val uncertain=estimate==null||estimate.confidence<0.5
                    val domain=work?.domain?.lowercase(Locale.ROOT)
                    if(terms!=null&&domain!=null&&!stop()){
                        val directlyJudged=NexusPersonalUnderstanding.hasActiveExactComparison(c,checkNotNull(work))||
                            NexusPersonalUnderstanding.hasActiveExactFeature(c,work)
                        if(domain=="books"){
                            // A complete index can change for an existing exact
                            // book without changing its personal rating. Always
                            // reconcile previously admitted studies; new studies
                            // require actual owner judgement or qualified support.
                            NexusLiteraryStudy.refreshExisting(c,sha)
                            if(NexusPersonalUnderstanding.ownerRating(c,checkNotNull(work))!=null||
                                directlyJudged||(uncertain&&domain in study))requestStudy(c,sha,domain)
                        }else if(directlyJudged||uncertain&&domain in study)requestStudy(c,sha,domain)
                        else if(domain!="audio"&&NexusPersonalUnderstanding.ownerRating(c,checkNotNull(work))!=null)requestStudy(c,sha,domain)
                    }
                    if(terms!=null&&NexusPersonalUnderstanding.dependencyRevision(c,checkNotNull(work))!=dep)continue
                    db.beginTransactionNonExclusive()
                    try {
                        val same=db.rawQuery("SELECT 1 FROM preference_library_dirty WHERE sha=? AND revision=?",arrayOf(sha,token.toString())).use{it.moveToFirst()}
                        if(!same){db.setTransactionSuccessful();continue}
                        db.delete("preference_library_terms","sha=?",arrayOf(sha))
                        if(work!=null&&terms!=null){
                            val origin=work.domain.lowercase(Locale.ROOT)
                            db.execSQL("INSERT OR REPLACE INTO preference_library_candidates(sha,domain,descriptor,dependency_revision,score,estimate_json,uncertain) VALUES(?,?,?,?,?,?,?)",
                                arrayOf(sha,origin,descriptorHash(work),dep,estimate?.rating,estimate?.let(::encode),if(uncertain)1 else 0))
                            for(term in terms)db.execSQL("INSERT OR IGNORE INTO preference_library_terms(sha,domain,term) VALUES(?,?,?)",
                                arrayOf(sha,origin,term))
                        }else db.delete("preference_library_candidates","sha=?",arrayOf(sha))
                        db.delete("preference_library_dirty","sha=? AND revision=?",arrayOf(sha,token.toString()))
                        db.setTransactionSuccessful();progress=true
                    }finally{db.endTransaction()}
                    if(work!=null&&terms!=null&&!stop()){
                        val threshold=com.ailm.android.runtime.PersonalRatingReviewThreshold.read(c)
                        val manual=com.ailm.android.runtime.CorePreferenceEvidence.port?.ownerJudgement(sha)?.score
                        if((manual?:estimate?.rating)?.let{it<threshold}==true)
                            // Registry captured the actual changed forecast
                            // transactionally. Only wake the consumer here.
                            NexusAutomaticRatingDeletion.nudge(c)
                    }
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
