package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.exactReviewSourceRevision
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Ordinary Library discovery: learn reusable *observed* rendering treatment
 * directly from the actual original images. Existing artist associations or
 * coarse image measurements only nominate a source cohort; none is accepted
 * as a creator identity, canonical style name, personal preference or quality.
 * Native full-original study decides whether any technique transfers across
 * works. No exceptional annotation, generated output, or external research
 * is needed. Incremental source changes wake just the affected cohorts. */
internal object NexusLibraryStyleDiscovery {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.ordinary-library-style-study/1"
    const val THEME_SCHEMA="nexus.ordinary-library-theme-study/1"
    private const val PAUSE=30L*60*1000
    private data class View(val image:Int,val sha:String,val bytes:Long,val revision:String,
                            val cohort:String,val nomination:String,val subjects:Set<String>,val perceptual:String,
                            val width:Int,val height:Int,val location:String,val uri:Uri){
        val diversity get()=subjects.sorted().joinToString("|").ifBlank{"unresolved:"+perceptual+":"+width+":"+height}
        fun wire()=JSONObject().put("imageId",image).put("originalSha256",sha).put("bytes",bytes)
            .put("sourceRevision",revision).put("cohort",cohort).put("nomination",nomination)
            .put("subjectHints",JSONArray(subjects.sorted())).put("perceptual",perceptual)
            .put("width",width).put("height",height).put("location",location)
            .put("subjectIdentityEstablished",false)
    }
    private class Queue(private val theme:Boolean){
    private val prefix=if(theme)"nx_library_theme_" else "nx_library_style_"
    private val profile=if(theme)"K03" else "K04"
    private val proofKey=if(theme)"libraryTheme" else "libraryStyle"
    private fun install(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='${prefix}frontier'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("CREATE TABLE IF NOT EXISTS ${prefix}frontier(slot INTEGER PRIMARY KEY,last_image INTEGER NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO ${prefix}frontier VALUES(1,0)")
            db.execSQL("CREATE TABLE IF NOT EXISTS ${prefix}pending(image INTEGER PRIMARY KEY)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS ${prefix}sources(image INTEGER PRIMARY KEY,
                cohort TEXT NOT NULL, sha TEXT NOT NULL, diversity TEXT NOT NULL, witness TEXT NOT NULL)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS ${prefix}grouping ON ${prefix}sources(cohort,diversity,image)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS ${prefix}groups(cohort TEXT PRIMARY KEY,namespace TEXT NOT NULL,
                due INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'candidate',attempt TEXT NOT NULL DEFAULT '')""")
            db.execSQL("CREATE INDEX IF NOT EXISTS ${prefix}due ON ${prefix}groups(due,state)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS ${prefix}search(cohort TEXT PRIMARY KEY,
                after_image INTEGER NOT NULL,picks TEXT NOT NULL)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS ${prefix}studied(cohort TEXT NOT NULL,sha TEXT NOT NULL,
                PRIMARY KEY(cohort,sha)) WITHOUT ROWID""")
            for(table in listOf("fusion_image_fingerprints","fusion_image_artists","fusion_native_series_membership","nexus_artwork_catalog_bindings","images")){
                for(op in listOf("INSERT","UPDATE","DELETE")){
                    val ref=if(op=="DELETE")"OLD" else "NEW"
                    val event=if(table=="images"&&op=="UPDATE")"UPDATE OF active,uri,size_bytes,modified_at_ms,last_modified_ms" else op
                    db.execSQL("""CREATE TRIGGER IF NOT EXISTS ${prefix}${table}_$op AFTER $event ON $table BEGIN
                        INSERT OR IGNORE INTO ${prefix}pending VALUES($ref.image_id);
                    END""")
                }
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun seed(db:SQLiteDatabase):Boolean{
        val after=db.rawQuery("SELECT last_image FROM ${prefix}frontier WHERE slot=1",null).use{check(it.moveToFirst());it.getInt(0)}
        if(after<0)return false
        val rows=db.rawQuery("SELECT image_id FROM fusion_image_fingerprints WHERE image_id>? ORDER BY image_id LIMIT 128",arrayOf(after.toString())).use{r->
            buildList{while(r.moveToNext())add(r.getInt(0))}
        }
        db.beginTransactionNonExclusive()
        try{
            for(id in rows)db.execSQL("INSERT OR IGNORE INTO ${prefix}pending VALUES(?)",arrayOf(id))
            db.execSQL("UPDATE ${prefix}frontier SET last_image=? WHERE slot=1",arrayOf(rows.lastOrNull()?:-1))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return rows.isNotEmpty()
    }
    /** Retrieve anonymous possible treatment groups using the existing pixel
     * descriptor accumulated at fingerprinting. No ratings are involved.
     * Exclude spatial balance/subject placement features. Coarse bins are
     * solely a bounded nomination index, never a learned style classification. */
    private fun coarseNomination(raw:String?):String?{
        if(raw==null)return null
        return runCatching{
            val a=JSONArray(raw)
            require(a.length()==12)
            val axes=(if(theme)listOf(6,7,8,9)else listOf(0,1,2,3,4,5)).map{a.getDouble(it).also{v->require(v.isFinite()&&v in -1.0..1.0)}}
            axes.joinToString(":"){if(it< -1.0/3)"l" else if(it>1.0/3)"h" else "m"}
        }.getOrNull()
    }
    private fun live(c:Context,db:SQLiteDatabase,id:Int,s:CancellationSignal):View?{
        s.throwIfCanceled()
        val f=db.rawQuery("""SELECT sha256,perceptual_hash,pixel_width,pixel_height,personal_visual_json
            FROM fusion_image_fingerprints WHERE image_id=?""",arrayOf(id.toString())).use{r->
            if(!r.moveToFirst())null else listOf(r.getString(0),r.getString(1),r.getString(2),r.getString(3),r.getString(4))
        }?:return null
        val sha=f[0]?:return null
        val hash=f[1]?:return null
        val width=f[2]?.toIntOrNull()?:return null;val height=f[3]?.toIntOrNull()?:return null
        if(!p.sha.matches(sha)||hash.isBlank()||width<=0||height<=0)return null
        val location=StandaloneRuntime.nexusRatingSource(id)?:return null
        val bytes=location.bytes?.takeIf{it>0}?:return null
        val source=StandaloneRuntime.E08SemanticOriginal(id,sha,bytes)
        if(location.sha256!=sha||!StandaloneRuntime.e08SemanticOriginalCurrent(source))return null
        val revision=exactReviewSourceRevision(id,location)?:return null
        val account=location.account
        val uri=if(account==null)Uri.parse(location.uri).takeUnless{it.authority==FgTeraboxDocumentsProvider.AUTHORITY}
            else {
                if(!NduSettings.hasAccount(c,account))return null
                val path=location.path?:return null;val remote=location.remoteId?.toString()?:return null
                val modified=location.modified?:return null;val checksum=location.checksum?:return null
                if(modified<=0||!checksum.matches(Regex("[a-fA-F0-9]{32}")))return null
                FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,remote,modified,checksum)
            }?:return null
        val artist=db.rawQuery("SELECT DISTINCT artist_id FROM fusion_image_artists WHERE image_id=? ORDER BY artist_id",arrayOf(id.toString())).use{r->
            buildList{while(r.moveToNext())add(r.getString(0))}
        }
        // Ambiguous creator attribution falls back to anonymous technical
        // similarity. Neither absence nor disagreement turns into a label.
        val cue=if(theme){
            val composition=coarseNomination(f[4])?:return null
            val extent=if(width.toDouble()/height<0.8)"portrait" else if(width.toDouble()/height>1.25)"landscape" else "square"
            "anonymous-composition-nomination:"+extent+":"+composition
        }else artist.singleOrNull()?.let{"library-attribution:"+it}
            ?:coarseNomination(f[4])?.let{"anonymous-pixel-nomination:"+it}?:return null
        val subjects=db.rawQuery("""SELECT DISTINCT character_id FROM fusion_native_series_membership
            WHERE image_id=? AND source_sha=? AND source_revision=? ORDER BY character_id""",arrayOf(id.toString(),sha,revision)).use{r->
            buildSet{while(r.moveToNext())add(r.getString(0).substringBefore('-'))}
        }
        return View(id,sha,bytes,revision,p.digest(profile.lowercase()+"-cohort/1:"+cue),cue.substringBefore(':'),subjects,hash,width,height,
            p.digest(uri.toString()),uri)
    }
    private fun refresh(c:Context,db:SQLiteDatabase,s:CancellationSignal):Boolean{
        val ids=db.rawQuery("SELECT image FROM ${prefix}pending ORDER BY image LIMIT 32",null).use{r->
            buildList{while(r.moveToNext())add(r.getInt(0))}
        }
        for(id in ids){
            // Preserve a pending correction inserted concurrently. Compare
            // the actual source and hints under the database write lock.
            s.throwIfCanceled()
            db.beginTransactionNonExclusive()
            try{
                val current=live(c,db,id,s)
                val old=db.rawQuery("SELECT cohort,witness FROM ${prefix}sources WHERE image=?",arrayOf(id.toString())).use{r->
                    if(r.moveToFirst())r.getString(0) to r.getString(1) else null
                }
                if(current==null||old?.second!=current.wire().toString()){
                    db.delete("${prefix}sources","image=?",arrayOf(id.toString()))
                    old?.let{
                        db.execSQL("UPDATE ${prefix}groups SET due=0 WHERE cohort=?",arrayOf(it.first))
                        db.delete("${prefix}search","cohort=?",arrayOf(it.first))
                    }
                    if(current!=null){
                        val ns=UUID.nameUUIDFromBytes(p.utf8((if(theme)"library-theme/" else "library-style/")+current.cohort)).toString()
                        db.execSQL("INSERT OR IGNORE INTO ${prefix}groups(cohort,namespace) VALUES(?,?)",arrayOf(current.cohort,ns))
                        db.execSQL("INSERT INTO ${prefix}sources VALUES(?,?,?,?,?)",arrayOf(id,current.cohort,current.sha,current.diversity,current.wire().toString()))
                        db.execSQL("UPDATE ${prefix}groups SET due=0 WHERE cohort=?",arrayOf(current.cohort))
                        db.execSQL("DELETE FROM ${prefix}search WHERE cohort=? AND after_image>=?",arrayOf(current.cohort,id))
                    }
                }
                db.delete("${prefix}pending","image=?",arrayOf(id.toString()))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        return ids.isNotEmpty()
    }
    private fun bitDistance(a:String,z:String):Int{
        if(a.length!=z.length||a.isEmpty())return Int.MAX_VALUE
        var distance=0
        for(i in a.indices){
            val x=a[i].digitToIntOrNull(16)?:return Int.MAX_VALUE
            val y=z[i].digitToIntOrNull(16)?:return Int.MAX_VALUE
            distance+=Integer.bitCount(x xor y)
        }
        return distance
    }
    private fun separate(a:View,z:View):Boolean=a.sha!=z.sha&&a.location!=z.location&&
        a.subjects.intersect(z.subjects).isEmpty()&&bitDistance(a.perceptual,z.perceptual)>4
    /** Exact source population for native fitting. Subject names are not
     * required. Known overlap is withheld; unresolved independent depictions
     * may demonstrate transfer, never semantic identity independence. */
    private data class Search(val views:List<View>,val more:Boolean)
    private fun select(c:Context,db:SQLiteDatabase,cohort:String,s:CancellationSignal):Search{
        val resumed=db.rawQuery("SELECT after_image,picks FROM ${prefix}search WHERE cohort=?",arrayOf(cohort)).use{r->
            if(r.moveToFirst())r.getInt(0) to JSONArray(r.getString(1)) else 0 to JSONArray()
        }
        val out=mutableListOf<View>()
        var after=resumed.first
        for(i in 0 until resumed.second.length()){
            val old=resumed.second.getJSONObject(i)
            val current=live(c,db,old.getInt("imageId"),s)?.takeIf{it.cohort==cohort&&p.same(it.wire(),old)}
            if(current==null||out.any{!separate(it,current)}||
                db.rawQuery("SELECT 1 FROM ${prefix}studied WHERE cohort=? AND sha=?",arrayOf(cohort,current.sha)).use{it.moveToFirst()}){
                // One candidate changed. Keep the actual population, not
                // stale pointers to a previous source revision.
                out.clear();after=0;break
            }
            out.add(current)
        }
        if(out.size>=4)return Search(out,true)
        // Prefer different known subject families; unlabelled works remain
        // eligible. The first distinct source per family is considered in
        // each page; later views become eligible once that source is studied.
        val page=db.rawQuery("""SELECT s.image FROM ${prefix}sources s
            WHERE s.cohort=? AND s.image>? AND NOT EXISTS(SELECT 1 FROM ${prefix}studied u WHERE u.cohort=s.cohort AND u.sha=s.sha)
            AND s.image=(SELECT min(x.image) FROM ${prefix}sources x WHERE x.cohort=s.cohort AND x.diversity=s.diversity
                AND NOT EXISTS(SELECT 1 FROM ${prefix}studied u WHERE u.cohort=x.cohort AND u.sha=x.sha))
            ORDER BY s.image LIMIT 64""",arrayOf(cohort,after.toString()),s).use{rows->
            buildList{while(rows.moveToNext())add(rows.getInt(0))}
        }
        for(id in page){
            s.throwIfCanceled();after=id
            val current=live(c,db,id,s)?.takeIf{it.cohort==cohort}?:continue
            if(out.all{separate(it,current)})out.add(current)
            // Bound one work slice, not the population. Each successful
            // fit exposes the next sources to the same file-owned learner.
            if(out.size>=4)break
        }
        db.execSQL("INSERT OR REPLACE INTO ${prefix}search VALUES(?,?,?)",
            arrayOf(cohort,after,JSONArray(out.map{it.wire()}).toString()))
        return Search(out,page.size==64||after!=(page.lastOrNull()?:after))
    }
    @Synchronized fun runSlice(c:Context,s:CancellationSignal):Boolean=LocalDatabase(c).use{local->
        val db=local.writableDatabase;install(db)
        val changed=seed(db) or refresh(c,db,s)
        val group=db.rawQuery("""SELECT g.cohort,g.namespace,g.attempt FROM ${prefix}groups g WHERE g.due<=?
            AND (SELECT count(DISTINCT x.diversity) FROM ${prefix}sources x WHERE x.cohort=g.cohort AND
                NOT EXISTS(SELECT 1 FROM ${prefix}studied u WHERE u.cohort=x.cohort AND u.sha=x.sha))>=3
            ORDER BY g.due,g.cohort LIMIT 1""",arrayOf(System.currentTimeMillis().toString())).use{r->
            if(r.moveToFirst())Triple(r.getString(0),r.getString(1),r.getString(2))else null
        }?:return@use changed
        val (cohort,ns,previousAttempt)=group
        fun state(value:String,delay:Long,attempt:String=previousAttempt){
            db.execSQL("UPDATE ${prefix}groups SET due=?,state=?,attempt=? WHERE cohort=?",
                arrayOf<Any>(if(delay==Long.MAX_VALUE)Long.MAX_VALUE else System.currentTimeMillis()+delay,value,attempt,cohort))
        }
        val current=NexusKnowledgeFiles.current(c,ns)
        if(current==null){
            // Preserve all observations already enrolled, without reopening
            // media merely to establish a prohibited creation candidate.
            state("observed-only",Long.MAX_VALUE);return@use true
        }
        val search=select(c,db,cohort,s)
        val selected=search.views
        if(selected.size<3){
            state(if(search.more)"searching-diverse-originals" else "awaiting-diverse-originals",
                if(search.more)0 else Long.MAX_VALUE)
            return@use changed||search.more
        }
        val originals=selected.map{it.sha}
        val proof=JSONObject().put("schema",if(theme)THEME_SCHEMA else SCHEMA).put("cohort",cohort)
            .put("observations",JSONArray(selected.map{it.wire()})).put("teachingOriginals",JSONArray(originals.dropLast(1)))
            .put("selectionOriginal",originals.last()).put("artistIdentityEstablished",false)
            .put("independentlyAccepted",false)
        val batch=p.digest(proof)
        if(current!=null&&current.optJSONObject("autonomousStudy")?.optString("group")!=cohort){
            state("namespace-conflict",Long.MAX_VALUE,batch);return@use changed
        }
        fun done(){
            db.beginTransactionNonExclusive()
            try{
                for(sha in originals)db.execSQL("INSERT OR IGNORE INTO ${prefix}studied VALUES(?,?)",arrayOf(cohort,sha))
                db.delete("${prefix}search","cohort=?",arrayOf(cohort))
                state("candidate",0,batch)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        // Durable consumption follows verified signed publication. Recover
        // an interrupted acknowledgement without reprocessing originals.
        if(current?.optJSONObject("autonomousStudy")?.optJSONObject(proofKey)?.let(p::digest)==batch||
            current!=null&&NexusKnowledgeFiles.studyBatchResult(c,ns,batch)!=null){done();return@use true}
        if(current!=null&&!NexusKnowledgeFiles.canEvolveLocally(c,current)){
            state("awaiting-file-signer",PAUSE,batch);return@use changed
        }
        if(previousAttempt==batch&&db.rawQuery("SELECT state FROM ${prefix}groups WHERE cohort=?",arrayOf(cohort)).use{it.moveToFirst();it.getString(0)=="inconclusive"}){
            // The identical inadequate population is not another learning
            // event. The next batch tries new distinct sources when present.
            done();return@use true
        }
        val provenance=JSONObject().put("schema","nexus.observed-knowledge-study/1").put("profile",profile).put("namespace",ns)
            .put("group",cohort).put("qualityAccepted",false).put(proofKey,proof)
            .put("observations",proof.getJSONArray("observations"))
        fun recheck(){
            s.throwIfCanceled()
            require(selected.all{live(c,db,it.image,s)?.let{now->p.same(it.wire(),now.wire())}==true}){"Library style originals or nomination changed"}
            require(NexusKnowledgeFiles.current(c,ns)?.getString("sha256")==current?.getString("sha256")){"Style predecessor changed"}
        }
        try{
            recheck()
            val producer=current?.let(NexusKnowledgeFiles::binding)?:NexusApprovedCreateEdition.open(c,"E09",null,s)
            val perform={
                NexusPhoneBudget.exclusive(c,s){
                    NexusVisualKnowledge.create(c,profile,(if(theme)"Observed Library composition " else "Observed Library treatment ")+cohort.take(10),selected.map{it.uri},
                        current,emptyList(),s,0,"",emptyList(),emptyList(),producer,intakeBatch=batch.takeIf{current!=null},
                        beforeCommit=::recheck,autonomousStudy=provenance.takeIf{current==null},exactOriginals=originals){}
                }
            }
            val result=if(current==null)NexusIntegratedExecutables.learningLease(c,"E09",perform)else perform()
            require(result.optString("namespace")==ns&&result.optString("profile")==profile)
            done();true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(failure:Exception){
            s.throwIfCanceled()
            if(failure is Inconclusive||failure.message.orEmpty().contains("independent example disagrees with the visual collection")||failure.message.orEmpty().contains("E_INCONCLUSIVE: ordinary Theme")||failure.message.orEmpty().contains("E_INCONCLUSIVE: no independent ordinary Theme")||failure.message.orEmpty().contains("E_INCONCLUSIVE: frozen ordinary Theme")){
                // Insufficient/contradictory treatment remains an exact
                // historical observation, not an accepted Style. The next
                // ordinary originals form a different learning attempt.
                state("inconclusive",0,batch)
                // A failed independent trial is real progress along the
                // source frontier, not a learned file. Continue to the
                // next distinct population in the same idle activation.
                return@use true
            }else state("retry",PAUSE,batch)
            changed
        }
    }
    }
    private val style=Queue(false)
    private val theme=Queue(true)
    fun runSlice(c:Context,s:CancellationSignal)=style.runSlice(c,s)
    fun runThemeSlice(c:Context,s:CancellationSignal)=theme.runSlice(c,s)
    internal fun transferable(report:JSONObject,roots:JSONArray):Boolean{
        val survey=report.optJSONObject("survey")?:return false
        if(survey.optInt("originals")!=roots.length()||survey.optInt("independentGroups")!=roots.length()||
            survey.optInt("selectionIndex")!=roots.length()-1||survey.optJSONArray("nearDuplicates")?.length()!=0)return false
        fun supported(row:JSONObject?):Boolean=row?.optJSONArray("directions")?.let{a->
            (0 until a.length()).any{i->
                val direction=a.getJSONObject(i);val cv=direction.optJSONObject("generalization")
                direction.optString("decision")=="updated"&&direction.optInt("fitWorks")>=2&&
                    cv!=null&&cv.optBoolean("finalControlPassed")&&!cv.optBoolean("finalControlConsumedBySelection",true)&&cv.optInt("selectionWorks")>=2
            }
        }==true
        val chroma=survey.optJSONObject("chromaLift")
        return supported(survey.optJSONObject("lift"))||supported(chroma?.optJSONObject("redGreen"))||supported(chroma?.optJSONObject("blueGreen"))
    }
    class Inconclusive:IllegalStateException("No cross-work native observable transfer")
}
