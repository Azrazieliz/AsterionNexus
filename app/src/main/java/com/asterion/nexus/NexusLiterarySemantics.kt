package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Native acquired E07 literary observation of existing private indexed
 * EPUB text. This NEVER generates prose or treats an inferred feature as an
 * owner rating. Each exact scalar window is individually pinned and retained
 * as a compact typed category profile, not copied source words or identities. */
internal object NexusLiterarySemantics {
    private const val AUTHORITY="nexus-native-literary-observation/1"
    private val p=NexusCorpusProtocol
    private class Db(c:Context):SQLiteOpenHelper(c,"nexus-literary-semantic-study.db",null,8){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE work(sha TEXT PRIMARY KEY,phase TEXT NOT NULL,due INTEGER NOT NULL,updated INTEGER NOT NULL,body TEXT NOT NULL)")
            db.execSQL("CREATE INDEX literary_semantic_due ON work(phase,due,updated)")
            db.execSQL("CREATE TABLE windows(study TEXT NOT NULL,chapter INTEGER NOT NULL,start INTEGER NOT NULL,body TEXT NOT NULL,PRIMARY KEY(study,chapter,start))")
            db.execSQL("CREATE TABLE patterns(study TEXT NOT NULL,category TEXT NOT NULL,count INTEGER NOT NULL,PRIMARY KEY(study,category))")
            snapshots(db);relationships(db);publications(db);representationUpgrade(db);contextPublications(db);ordinarySchema(db)
        }
        private fun contextPublications(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS context_publications(sha TEXT PRIMARY KEY,stamp INTEGER NOT NULL,body TEXT NOT NULL,submitted INTEGER NOT NULL,due INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS context_publication_due ON context_publications(submitted,due,stamp)")
        }
        private fun snapshots(db:SQLiteDatabase){db.execSQL("CREATE TABLE IF NOT EXISTS studies(study TEXT PRIMARY KEY,phase TEXT NOT NULL,body TEXT NOT NULL)")}
        private fun relationships(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS relationships(study TEXT NOT NULL,chapter INTEGER NOT NULL,start INTEGER NOT NULL,category TEXT NOT NULL,count INTEGER NOT NULL,PRIMARY KEY(study,chapter,start,category))")
            db.execSQL("CREATE TABLE IF NOT EXISTS relation_windows(study TEXT NOT NULL,relation TEXT NOT NULL,chapter INTEGER NOT NULL,start INTEGER NOT NULL,count INTEGER NOT NULL,PRIMARY KEY(study,relation,chapter,start))")
            db.execSQL("CREATE TABLE IF NOT EXISTS speaker_windows(study TEXT NOT NULL,speaker TEXT NOT NULL,chapter INTEGER NOT NULL,start INTEGER NOT NULL,PRIMARY KEY(study,speaker,chapter,start))")
            db.execSQL("CREATE TABLE IF NOT EXISTS entity_windows(study TEXT NOT NULL,entity TEXT NOT NULL,chapter INTEGER NOT NULL,start INTEGER NOT NULL,PRIMARY KEY(study,entity,chapter,start))")
        }
        private fun publications(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS publications(sha TEXT PRIMARY KEY,stamp INTEGER NOT NULL,body TEXT NOT NULL)")
        }
        private fun representationUpgrade(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS representation_frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),after_sha TEXT NOT NULL,complete INTEGER NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO representation_frontier VALUES(1,'',0)")
            db.execSQL("CREATE TABLE IF NOT EXISTS representation_retry(sha TEXT PRIMARY KEY,due INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS representation_retry_due ON representation_retry(due,sha)")
        }
        private fun ordinarySchema(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS ordinary_admissions(sha TEXT PRIMARY KEY,location INTEGER NOT NULL,stamp INTEGER NOT NULL,mime TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS ordinary_frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),stamp INTEGER NOT NULL,sha TEXT NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO ordinary_frontier VALUES(1,0,'')")
            db.execSQL("CREATE TABLE IF NOT EXISTS ordinary_document_frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),stamp INTEGER NOT NULL,sha TEXT NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO ordinary_document_frontier VALUES(1,0,'')")
            db.execSQL("CREATE TABLE IF NOT EXISTS ordinary_retry(sha TEXT PRIMARY KEY,due INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS ordinary_retry_due ON ordinary_retry(due,sha)")
            db.execSQL("CREATE TABLE IF NOT EXISTS ordinary_profiles(sha TEXT PRIMARY KEY,location INTEGER NOT NULL,stamp INTEGER NOT NULL,mime TEXT NOT NULL,space TEXT NOT NULL,receipt TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS ordinary_terms(sha TEXT NOT NULL,space TEXT NOT NULL,category TEXT NOT NULL,share REAL NOT NULL,PRIMARY KEY(sha,category)) WITHOUT ROWID")
            db.execSQL("CREATE INDEX IF NOT EXISTS ordinary_terms_category ON ordinary_terms(space,category,sha)")
        }
        override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int){
            require(a in 1..7&&b==8);snapshots(db);relationships(db);publications(db);representationUpgrade(db);contextPublications(db);ordinarySchema(db)
            if(a>=4)return
            // Old completed studies actually submitted complete observations.
            // Retain the latest stamped one without reprocessing its windows.
            db.rawQuery("SELECT body FROM studies WHERE phase='done' UNION SELECT body FROM work WHERE phase='done'",null).use{cursor->
                while(cursor.moveToNext()){
                    val row=JSONObject(cursor.getString(0));val receipt=row.optJSONObject("receipt")?:continue
                    val stamp=row.optLong("receiptStamp")
                    if(stamp<=0||!receipt.optBoolean("wholeBookObservationAvailable"))continue
                    val sha=receipt.getString("source")
                    val value=JSONObject().put("receipt",receipt).put("submitted",true)
                    db.execSQL("INSERT OR IGNORE INTO publications(sha,stamp,body) VALUES(?,?,?)",arrayOf<Any>(sha,stamp,p.canonical(value)))
                    db.execSQL("UPDATE publications SET stamp=?,body=? WHERE sha=? AND stamp<?",arrayOf<Any>(stamp,p.canonical(value),sha,stamp))
                }
            }
        }
    }
    private fun <T> read(c:Context,block:(SQLiteDatabase)->T):T{
        val h=Db(c.applicationContext);return try{block(h.readableDatabase)}finally{h.close()}
    }
    private fun <T> write(c:Context,block:(SQLiteDatabase)->T):T{
        val h=Db(c.applicationContext)
        try{
            val db=h.writableDatabase;db.beginTransaction()
            try{val result=block(db);db.setTransactionSuccessful();return result}finally{db.endTransaction()}
        }finally{h.close()}
    }
    private fun fresh()=JSONObject().put("chapter",0).put("offset",1)
    private fun values(sha:String,phase:String,body:JSONObject,due:Long)=ContentValues().apply{
        put("sha",sha);put("phase",phase);put("due",due);put("updated",System.currentTimeMillis());put("body",p.canonical(body))
    }
    private fun put(db:SQLiteDatabase,sha:String,phase:String,body:JSONObject,due:Long=0){
        require(db.insertWithOnConflict("work",null,values(sha,phase,body,due),SQLiteDatabase.CONFLICT_REPLACE)>=0)
        if(body.has("study"))db.execSQL("INSERT OR REPLACE INTO studies(study,phase,body) VALUES(?,?,?)",
            arrayOf(body.getString("study"),phase,p.canonical(body)))
    }
    private fun defer(c:Context,sha:String,body:JSONObject,reason:String,minutes:Long){
        body.put("unavailableReason",reason)
        write(c){put(it,sha,"waiting",body,System.currentTimeMillis()+TimeUnit.MINUTES.toMillis(minutes))}
    }
    /** Ordinary exact text observation is descriptive evidence, independent
     * of owner taste. Admit only complete current verified Books originals.
     * This marker never creates a rating, preference event or filing label. */
    private fun verifiedBooks(c:Context,sha:String)=runCatching{
        NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)?.domain?.equals("Books",true)==true
    }.getOrDefault(false)
    private fun ordinaryAllowed(c:Context,sha:String):Boolean{
        val current=NexusLiteraryIndex.current(c,sha)?:return false
        if(!verifiedBooks(c,sha))return false
        return read(c){db->db.rawQuery("SELECT 1 FROM ordinary_admissions WHERE sha=? AND location=? AND stamp=? AND mime=?",
            arrayOf(sha,current.location.toString(),current.stamp.toString(),current.mime)).use{it.moveToFirst()}}
    }
    @JvmStatic fun requestOrdinary(c:Context,sha:String):Boolean{
        val source=NexusLiteraryIndex.current(c,sha)?:return false
        if(!verifiedBooks(c,sha))return false
        write(c){db->
            db.execSQL("INSERT OR REPLACE INTO ordinary_admissions VALUES(?,?,?,?)",arrayOf<Any>(sha,source.location,source.stamp,source.mime))
            val stale=db.rawQuery("SELECT 1 FROM ordinary_profiles WHERE sha=? AND (location<>? OR stamp<>? OR mime<>?)",
                arrayOf(sha,source.location.toString(),source.stamp.toString(),source.mime)).use{it.moveToFirst()}
            if(stale){db.delete("ordinary_profiles","sha=?",arrayOf(sha));db.delete("ordinary_terms","sha=?",arrayOf(sha))}
        }
        if(source.sourceProfile!=null&&NexusPreferenceEvidence.literaryStudyAllowed(c,sha))NexusLiteraryStudy.request(c,sha)
        else request(c,sha)
        // Recover already measured compatible profiles without touching the
        // text or creating another E07 task.
        publication(c,sha)?.second?.optJSONObject("receipt")?.takeIf{sameIndex(it,source.location,source.stamp,source.mime)}
            ?.let{indexOrdinaryProfile(c,sha,it)}
        return true
    }
    /** One chronological keyset over the existing index, not original
     * acquisition and not a full scan on each launch. New index revisions
     * advance this same frontier. */
    private fun ordinaryAdmissionSlice(c:Context,signal:CancellationSignal):Boolean{
        fun admit(sha:String){
            signal.throwIfCanceled()
            try{
                if(p.sha.matches(sha))requestOrdinary(c,sha)
                write(c){it.delete("ordinary_retry","sha=?",arrayOf(sha))}
            }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){
                signal.throwIfCanceled()
                write(c){it.execSQL("INSERT OR REPLACE INTO ordinary_retry VALUES(?,?)",arrayOf<Any>(sha,System.currentTimeMillis()+TimeUnit.MINUTES.toMillis(15)))}
            }
        }
        val retry=read(c){db->db.rawQuery("SELECT sha FROM ordinary_retry WHERE due<=? ORDER BY due,sha LIMIT 1",arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getString(0)else null}}
        if(retry!=null)admit(retry)
        val edge=read(c){db->db.rawQuery("SELECT stamp,sha FROM ordinary_frontier WHERE slot=1",null).use{it.moveToFirst();it.getLong(0) to it.getString(1)}}
        val page=NexusBookIndex.DB(c.applicationContext).use{h->h.readableDatabase.rawQuery(
            """SELECT updated,sha FROM books WHERE state='complete' AND chapter_count>0 AND next_chapter=chapter_count
                AND lower(mime) IN ('application/epub+zip','text/plain','application/pdf','application/vnd.openxmlformats-officedocument.wordprocessingml.document')
                AND (updated>? OR (updated=? AND sha>?)) ORDER BY updated,sha LIMIT 24""",
            arrayOf(edge.first.toString(),edge.first.toString(),edge.second)).use{r->buildList{while(r.moveToNext())add(r.getLong(0) to r.getString(1))}}}
        // A separate exact native-document projection frontier repairs the
        // previously excluded formats without replaying existing EPUB/TXT
        // admission. Both frontiers continue on every ordinary slice.
        val docEdge=read(c){db->db.rawQuery("SELECT stamp,sha FROM ordinary_document_frontier WHERE slot=1",null).use{it.moveToFirst();it.getLong(0) to it.getString(1)}}
        val profiles=NexusLiteraryIndex.nativeProseProfiles()
        val docPage=NexusBookIndex.DB(c.applicationContext).use{h->h.readableDatabase.rawQuery(
            """SELECT b.updated,b.sha FROM books b JOIN native_document_index d ON d.sha=b.sha AND d.location=b.source_location
                WHERE b.state='complete' AND b.chapter_count>0 AND b.next_chapter=b.chapter_count AND d.ready=1 AND d.issued=1 AND d.total=b.chapter_count
                AND d.profile IN (${profiles.joinToString(","){"?"}}) AND (b.updated>? OR (b.updated=? AND b.sha>?))
                ORDER BY b.updated,b.sha LIMIT 12""",
            (profiles+listOf(docEdge.first.toString(),docEdge.first.toString(),docEdge.second)).toTypedArray()).use{r->buildList{while(r.moveToNext())add(r.getLong(0) to r.getString(1))}}}
        for((stamp,sha) in docPage){
            admit(sha)
            write(c){it.execSQL("UPDATE ordinary_document_frontier SET stamp=?,sha=? WHERE slot=1",arrayOf<Any>(stamp,sha))}
        }
        for((stamp,sha) in page){
            admit(sha)
            write(c){it.execSQL("UPDATE ordinary_frontier SET stamp=?,sha=? WHERE slot=1",arrayOf<Any>(stamp,sha))}
        }
        return retry!=null||page.isNotEmpty()||docPage.isNotEmpty()
    }
    /** Reopen exact native descriptive evidence without raw text or
     * subjective preferences. Partial claims remain explicitly scoped. */
    fun ordinaryObservation(c:Context,sha:String):JSONObject?{
        if(!ordinaryAllowed(c,sha))return null
        val source=NexusLiteraryIndex.current(c,sha)?:return null
        val receipt=publication(c,sha)?.second?.optJSONObject("receipt")?.takeIf{
            sameIndex(it,source.location,source.stamp,source.mime)&&it.optString("observationState")!="stale-authority-cleared"
        }?:return null
        val context=contextPublication(c,sha)?.second?.optJSONObject("receipt")?.takeIf{
            sameIndex(it,source.location,source.stamp,source.mime)&&it.optBoolean("wholeLiteralCoverage")
        }
        return JSONObject().put("schema","nexus.ordinary-native-text-observation/1").put("source",sha)
            .put("sourceLocation",source.location).put("indexStamp",source.stamp).put("sourceMime",source.mime)
            .put("nativeClaims",receipt).put("nativeContext",context?:JSONObject.NULL)
            .put("semanticIdentityAccepted",false).put("ownerRating",JSONObject.NULL).put("deletionAuthority",false)
    }
    /** Exact typed native claim distributions support related-observation
     * retrieval. A shared parser category is never a common title, author,
     * character identity, narrative truth or a preference judgement. */
    private fun indexOrdinaryProfile(c:Context,sha:String,receipt:JSONObject){
        if(!ordinaryAllowed(c,sha)||!receipt.optBoolean("wholeBookObservationAvailable")||receipt.optBoolean("ownerAccepted"))return
        val source=NexusLiteraryIndex.current(c,sha)?:return
        if(!sameIndex(receipt,source.location,source.stamp,source.mime))return
        val space=p.digest(listOf(receipt.getString("producer"),receipt.getString("producerRevision"),receipt.getString("parserProgramDigest")).joinToString("\u0000"))
        val digest=p.digest(receipt)
        val rows=receipt.getJSONArray("profile");val total=receipt.getLong("claimCount")
        if(total<=0||rows.length()==0)return
        write(c){db->
            if(db.rawQuery("SELECT 1 FROM ordinary_profiles WHERE sha=? AND receipt=?",arrayOf(sha,digest)).use{it.moveToFirst()})return@write
            db.delete("ordinary_terms","sha=?",arrayOf(sha))
            var count=0L
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val n=row.getLong("count");require(n>0)
                count=Math.addExact(count,n)
                val term=p.digest(JSONObject().put("predicate",row.getString("predicate")).put("roles",row.getJSONArray("argumentRoles"))
                    .put("commitment",row.getString("commitment")).put("negative",row.getBoolean("negative")))
                db.execSQL("INSERT INTO ordinary_terms VALUES(?,?,?,?)",arrayOf<Any>(sha,space,term,n.toDouble()/total))
            }
            require(count==total&&currentIndex(c,sha,source.location,source.stamp,source.mime))
            db.execSQL("INSERT OR REPLACE INTO ordinary_profiles VALUES(?,?,?,?,?,?)",arrayOf<Any>(sha,source.location,source.stamp,source.mime,space,digest))
        }
    }
    fun ordinaryRelated(c:Context,sha:String,limit:Int):JSONArray{
        require(limit>0)
        if(ordinaryObservation(c,sha)==null)return JSONArray()
        val output=JSONArray()
        run {
            val page=read(c){db->db.rawQuery("""SELECT t.sha,SUM(MIN(t.share,q.share)),p.location,p.stamp,p.mime,p.receipt
                FROM ordinary_terms q JOIN ordinary_terms t ON t.space=q.space AND t.category=q.category AND t.sha<>q.sha
                JOIN ordinary_profiles p ON p.sha=t.sha WHERE q.sha=? GROUP BY t.sha
                ORDER BY SUM(MIN(t.share,q.share)) DESC,t.sha LIMIT 24""",arrayOf(sha)).use{r->
                buildList{while(r.moveToNext())add(JSONObject().put("source",r.getString(0)).put("observedClaimOverlap",r.getDouble(1))
                    .put("sourceLocation",r.getLong(2)).put("indexStamp",r.getLong(3)).put("sourceMime",r.getString(4)).put("receipt",r.getString(5)))}
            }}
            for(candidate in page){
                val other=candidate.getString("source")
                val actual=ordinaryObservation(c,other)?.getJSONObject("nativeClaims")?:continue
                if(p.digest(actual)!=candidate.getString("receipt"))continue
                // The actual category overlap is normalized, not a
                // calibrated probability of equivalence or genre membership.
                require(candidate.getDouble("observedClaimOverlap") in 0.0..1.00000000001)
                output.put(candidate.put("sourceIdentityAccepted",false).put("genreAccepted",false).put("personalAppreciationInferred",false))
                if(output.length()>=limit)break
            }
        }
        return output
    }
    fun request(c:Context,sha:String){
        require(p.sha.matches(sha))
        val retained=read(c){db->db.rawQuery("SELECT phase,body FROM work WHERE sha=?",arrayOf(sha)).use{
            if(it.moveToFirst())it.getString(0) to JSONObject(it.getString(1))else null
        }}
        if(retained==null){
            write(c){it.insertWithOnConflict("work",null,values(sha,"pending",fresh(),0),SQLiteDatabase.CONFLICT_IGNORE)};return
        }
        val current=NexusLiteraryIndex.current(c,sha)
        if(current!=null){
            val changed=current.stamp!=retained.second.optLong("indexStamp")||current.location!=retained.second.optLong("location")||
                current.mime!=retained.second.optString("sourceMime",NexusLiteraryIndex.EPUB)
            if(!changed&&retained.first=="observed"&&NexusPreferenceEvidence.literaryStudyAllowed(c,sha)){
                write(c){db->
                    db.update("work",values(sha,"submitting",retained.second,0),"sha=? AND phase='observed' AND body=?",arrayOf(sha,p.canonical(retained.second)))
                    db.execSQL("UPDATE context_publications SET due=0 WHERE sha=? AND submitted=0",arrayOf(sha))
                }
                return
            }
            val terminal=!changed&&retained.first in setOf("done","partial","observed")
            val contextualUpgrade=terminal&&retained.second.optInt("observationProtocol")<3&&NexusPreferenceEvidence.literaryStudyAllowed(c,sha)&&
                publication(c,sha)?.second?.let{saved->saved.optBoolean("submitted")&&
                    saved.getJSONObject("receipt").optString("observationState")!="stale-authority-cleared"&&
                    sameIndex(saved.getJSONObject("receipt"),current.location,current.stamp,current.mime)}==true
            // A new supported owner event can awaken an already measured
            // context publication; this is metadata only, never another
            // native source pass.
            if(terminal&&retained.second.has("contextAggregate")&&NexusPreferenceEvidence.literaryStudyAllowed(c,sha))
                write(c){it.execSQL("UPDATE context_publications SET due=0 WHERE sha=? AND submitted=0",arrayOf(sha))}
            val needsUpgrade=retained.second.optInt("observationProtocol")<2||retained.first=="partial"&&retained.second.optInt("semanticPublicationVersion")<2||contextualUpgrade
            if((changed||retained.second.optString("unavailableReason")=="Current owner judgment or independent book support unavailable"&&(NexusPreferenceEvidence.literaryStudyAllowed(c,sha)||ordinaryAllowed(c,sha)))&&retained.first !in setOf("done","partial","observed")){
                // A verified index revision wakes a delayed worker immediately;
                // do not mutate a possibly executing cursor. Its next source
                // revision gate selects the new study and stale authority.
                write(c){db->db.execSQL("UPDATE work SET due=0 WHERE sha=? AND phase=? AND body=?",
                    arrayOf(sha,retained.first,p.canonical(retained.second)))}
            }else if(retained.first in setOf("done","partial","observed")&&(changed||needsUpgrade))write(c){db->
                // Do not overwrite an active producer's newer cursor. Keep
                // historic study snapshots immutable on index replacement.
                db.update("work",values(sha,"pending",if(changed)fresh()else if(contextualUpgrade)fresh().put("contextOnly",true)else retained.second,0),
                    "sha=? AND phase=? AND body=?",arrayOf(sha,retained.first,p.canonical(retained.second)))
            }
            else if(retained.first=="done"&&!changed){
                // If this receipt was skipped during the one-time bank
                // upgrade for lack of current support, a later actual
                // rating/comparison can wake just its retained metadata.
                val published=publication(c,sha)?.second
                val receipt=published?.optJSONObject("receipt")
                if(published?.optBoolean("submitted")==true&&receipt!=null&&
                    sameIndex(receipt,current.location,current.stamp,current.mime)&&
                    NexusPreferenceEvidence.literaryStudyAllowed(c,sha)){
                    val vectors=NexusLiteraryRepresentation.from(receipt)
                    val work=NexusPersonalUnderstanding.Work("Books","sha:"+sha)
                    if(vectors.any{!NexusPersonalUnderstanding.hasRepresentation(c,work,it.space,it.revision)})
                        write(c){db->db.execSQL("INSERT OR IGNORE INTO representation_retry VALUES(?,0)",arrayOf(sha))}
                }
            }
        }
    }
    private fun currentIndex(c:Context,sha:String,location:Long,stamp:Long,mime:String):Boolean =
        NexusLiteraryIndex.current(c,sha)?.let{it.location==location&&it.stamp==stamp&&it.mime==mime}==true
    private fun actualProducer(c:Context,signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        signal.throwIfCanceled()
        val pin=NexusControlAssetWork.general(c,"E07")
        require(pin.profile=="E07"&&pin.kind=="integrated")
        NexusIntegratedExecutables.retained(c,pin)
        return pin
    }
    internal data class Window(val literal:String,val scalars:Int,val atEnd:Boolean)
    /** Prefer a nearby sentence boundary if possible without dropping any
     * scalars. All pages remain eligible; this is only an acquired runtime
     * working-window budget. No whitespace or punctuation is discarded. */
    internal fun window(raw:String,maximum:Int):Window{
        require(maximum>0)
        val count=raw.codePointCount(0,raw.length)
        require(count<=maximum)
        if(count<maximum)return Window(raw,count,true)
        var scalar=0;var char=0;var lastBoundary=0;var boundaryChar=0
        while(char<raw.length){
            val cp=raw.codePointAt(char);char+=Character.charCount(cp);scalar++
            val punctuation=when(cp){46,33,63,0x2026,0x3002,0xff01,0xff1f->true;else->false}
            if(punctuation&&scalar>=maximum/2){
                lastBoundary=scalar;boundaryChar=char
            }
        }
        return if(lastBoundary>0)Window(raw.substring(0,boundaryChar),lastBoundary,false)else Window(raw,count,false)
    }
    internal data class Report(val parser:String,val state:String,val count:Long,val patterns:List<Pair<JSONObject,Long>>,val crossWindow:Boolean,val relationships:List<Pair<JSONObject,Long>>?=null)
    internal fun report(pin:NexusPrivateReviewSource.Binding,literalSha:String,observed:JSONObject,bookSha:String?=null):Report{
        require(observed.getString("schema")=="asterion.personal-literary-observation/1"&&observed.getString("revision")==pin.revision&&
            observed.getString("namespace")==pin.namespace&&observed.getString("literalSha256")==literalSha&&
            !observed.getBoolean("independentAcceptance")&&!observed.getBoolean("canonicalWrite"))
        val parser=observed.getString("parserProgramDigest");require(p.sha.matches(parser))
        val state=observed.getString("state");require(state in setOf("observed","unresolved"))
        val total=observed.getLong("claimCount");require(total>=0)
        val rows=observed.getJSONArray("profile")
        val patterns=(0 until rows.length()).map{i->
            val row=rows.getJSONObject(i)
            val predicate=row.getString("predicate");require(predicate.isNotBlank())
            val roles=row.getJSONArray("argumentRoles")
            val roleList=(0 until roles.length()).map(roles::getString);require(roleList.all{it.isNotBlank()})
            val commitment=row.getString("commitment");require(commitment in setOf("asserted","quoted","hypothetical"))
            val n=row.getLong("count");require(n>0)
            JSONObject().put("predicate",predicate).put("argumentRoles",JSONArray(roleList))
                .put("commitment",commitment).put("negative",row.getBoolean("negative")) to n
        }
        require(patterns.map{p.canonical(it.first)}.distinct().size==patterns.size&&
            patterns.fold(0L){n,row->Math.addExact(n,row.second)}==total)
        if(state=="unresolved")require(total==0L&&patterns.isEmpty())
        val relations=observed.optJSONArray("relationships")?.let{a->
            require(bookSha!=null&&observed.getString("bookSha256")==bookSha&&p.sha.matches(bookSha)&&
                observed.getString("relationshipSemantics")=="exact-opaque-entity-recurrence/1")
            (0 until a.length()).map{i->
                val row=a.getJSONObject(i)
                val predicate=row.getString("predicate");require(predicate.isNotBlank())
                val roles=row.getJSONArray("argumentRoles")
                val roleList=(0 until roles.length()).map(roles::getString);require(roleList.all{it.isNotBlank()})
                val ids=row.getJSONArray("entities");require(ids.length()==roles.length())
                val entities=(0 until ids.length()).map{j->if(ids.isNull(j))JSONObject.NULL else ids.getString(j).also{require(p.sha.matches(it))}}
                val scope=if(row.isNull("scopeDigest"))JSONObject.NULL else row.getString("scopeDigest").also{require(p.sha.matches(it))}
                val commitment=row.getString("commitment");require(commitment in setOf("asserted","quoted","hypothetical"))
                val n=row.getLong("count");require(n>0)
                val speaker=if(row.isNull("speakerDigest"))JSONObject.NULL else row.getString("speakerDigest").also{
                    require(p.sha.matches(it)&&commitment=="quoted")
                }
                JSONObject().put("predicate",predicate).put("argumentRoles",JSONArray(roleList)).put("entities",JSONArray(entities))
                    .put("commitment",commitment).put("negative",row.getBoolean("negative")).put("scopeDigest",scope).put("speakerDigest",speaker) to n
            }.also{relations->
                require(relations.map{p.canonical(it.first)}.distinct().size==relations.size&&relations.fold(0L){n,r->Math.addExact(n,r.second)}<=total)
                val parent=patterns.associate{p.canonical(it.first) to it.second}
                val byCategory=relations.groupBy{(r,_)->p.canonical(p.copy(r).also{it.remove("entities");it.remove("scopeDigest");it.remove("speakerDigest")})}
                require(byCategory.all{(k,rs)->rs.fold(0L){n,r->Math.addExact(n,r.second)}<= (parent[k]?:0L)})
            }
        }
        if(state=="unresolved")require(relations.isNullOrEmpty())
        return Report(parser,state,total,patterns,observed.getBoolean("crossWindowSemanticContinuityUnverified"),relations)
    }
    private data class Observation(val parser:Report?,val activation:NexusLiteraryContextRepresentation.Window?,
                                   val parserUnavailable:Boolean=false,val contextUnavailable:Boolean=false)
    private class ContextResource(cause:Exception):IllegalStateException(cause.message,cause)
    private fun unavailable(e:Exception):Boolean {
        val message=e.message.orEmpty()
        return message.contains("E_UNSUPPORTED")||message.contains("E_INCOMPLETE")||message.contains("unknown method",true)
    }
    private fun observe(c:Context,pin:NexusPrivateReviewSource.Binding,literal:String,digest:String,bookSha:String,signal:CancellationSignal,
                        observeContext:Boolean=false,skipParser:Boolean=false,contextProtocol:Boolean=false):Observation=
        NexusPhoneBudget.exclusive(c,signal){
            NexusVisualKnowledge.read(c,pin,signal){native->
                var noContext=false
                // Actual learned context first. If the device can't complete
                // this scope now, retry the same exact cursor rather than
                // lose coverage or repeat an expensive parser first.
                val activation=if(observeContext)try{
                    val q=JSONObject().put("method","nativeWritingRepresentation").put("expected",pin.revision)
                        .put("literal",literal).put("literalSha256",digest)
                    val value=JSONObject(native.request(q.toString()))
                    NexusLiteraryContextRepresentation.window(pin,digest,value)
                }catch(stop:OperationCanceledException){throw stop}catch(e:Exception){
                    signal.throwIfCanceled()
                    if(!unavailable(e)){
                        val message=e.message.orEmpty()
                        if(message.contains("E_BUDGET")||message.contains("E_RESOURCE")||message.contains("E_CAPACITY"))
                            throw ContextResource(e)
                        throw e
                    }
                    noContext=true;null
                }else null
                var noParser=false
                val parser=if(skipParser)null else try{
                    val q=JSONObject().put("method","nativeLiteraryObservation").put("expected",pin.revision)
                        .put("literal",literal).put("literalSha256",digest)
                    val raw=try{JSONObject(native.request(p.copy(q).put("bookSha256",bookSha).toString()))}
                        catch(e:Exception){
                            signal.throwIfCanceled()
                            val message=e.message.orEmpty()
                            if(!message.contains("bookSha256")||!(message.contains("unknown",true)||message.contains("unsupported",true)))throw e
                            JSONObject(native.request(q.toString()))
                        }
                    report(pin,digest,raw,bookSha)
                }catch(stop:OperationCanceledException){throw stop}catch(e:Exception){
                    signal.throwIfCanceled()
                    // Never treat failure to obtain symbolic claims as
                    // a failed contextual representation. With a valid
                    // acquired observation, unknown claims remain unknown.
                    if(!contextProtocol||activation==null)throw e
                    noParser=unavailable(e);null
                }
                Observation(parser,activation,noParser,noContext)
            }
        }
    private fun publication(c:Context,sha:String):Pair<Long,JSONObject>?=read(c){db->
        db.rawQuery("SELECT stamp,body FROM publications WHERE sha=?",arrayOf(sha)).use{
            if(it.moveToFirst())it.getLong(0) to JSONObject(it.getString(1))else null
        }
    }
    private fun savePublication(c:Context,sha:String,stamp:Long,receipt:JSONObject,submitted:Boolean){
        write(c){db->db.execSQL("INSERT OR REPLACE INTO publications(sha,stamp,body) VALUES(?,?,?)",
            arrayOf<Any>(sha,stamp,p.canonical(JSONObject().put("receipt",receipt).put("submitted",submitted))))}
    }
    private fun contextPublication(c:Context,sha:String):Pair<Long,JSONObject>?=read(c){db->
        db.rawQuery("SELECT stamp,body FROM context_publications WHERE sha=?",arrayOf(sha)).use{
            if(it.moveToFirst())it.getLong(0) to JSONObject(it.getString(1))else null
        }
    }
    private fun saveContextPublication(c:Context,sha:String,stamp:Long,receipt:JSONObject,submitted:Boolean){
        write(c){db->db.execSQL("INSERT OR REPLACE INTO context_publications(sha,stamp,body,submitted,due) VALUES(?,?,?,?,0)",
            arrayOf<Any>(sha,stamp,p.canonical(JSONObject().put("receipt",receipt).put("submitted",submitted)),if(submitted)1 else 0))}
    }
    private fun deferContextPublication(c:Context,sha:String,stamp:Long,minutes:Long){
        write(c){it.execSQL("UPDATE context_publications SET due=? WHERE sha=? AND stamp=? AND submitted=0",
            arrayOf<Any>(System.currentTimeMillis()+TimeUnit.MINUTES.toMillis(minutes),sha,stamp))}
    }
    private fun retainContext(c:Context,sha:String,receipt:JSONObject,stamp:Long){
        require(receipt.getString("source")==sha)
        val vectors=if(receipt.optBoolean("wholeLiteralCoverage"))NexusLiteraryContextRepresentation.vectors(receipt)else emptyList()
        val evidence=p.digest(receipt)
        NexusPersonalUnderstanding.retractRepresentationsForSource(c,sha,NexusLiteraryContextRepresentation.PREFIX,
            "native-literary-context-superseded:$evidence",stamp,vectors.map{it.space to it.revision}.toSet())
        for(v in vectors){
            val work=NexusPersonalUnderstanding.Work("Books","sha:"+sha)
            NexusPersonalUnderstanding.recordRepresentation(c,work,
                NexusPersonalUnderstanding.Representation(v.space,v.revision,sha,v.values,evidence),
                "native-literary-context:"+evidence+":"+v.space+":"+v.revision+":"+stamp,stamp)
        }
        NexusPreferenceEvidence.markLibraryChanged(c,sha)
    }
    private fun clearStaleContext(c:Context,sha:String,book:JSONObject,signal:CancellationSignal):Boolean{
        val previous=contextPublication(c,sha)?:return false
        val old=previous.second.getJSONObject("receipt")
        val current=sameIndex(old,book.getLong("location"),book.getLong("stamp"),book.optString("sourceMime",NexusLiteraryIndex.EPUB))
        if(current&&previous.second.getBoolean("submitted"))return false
        if(current&&old.optString("schema")!="nexus.native-literary-context-stale/1")return false
        val stamp=if(current)previous.first else maxOf(System.currentTimeMillis(),Math.addExact(previous.first,1L))
        val receipt=if(current)old else JSONObject().put("schema","nexus.native-literary-context-stale/1")
            .put("source",sha).put("sourceLocation",book.getLong("location")).put("indexStamp",book.getLong("stamp"))
            .put("sourceMime",book.getString("sourceMime")).put("wholeLiteralCoverage",false).put("supersedes",p.digest(old))
        if(!current)saveContextPublication(c,sha,stamp,receipt,false)
        signal.throwIfCanceled()
        if(!currentIndex(c,sha,book.getLong("location"),book.getLong("stamp"),book.getString("sourceMime")))return true
        // Exact changed source authority retracts only the affected latent
        // spaces; explicit ratings and semantic parser observations stay.
        retainContext(c,sha,receipt,stamp)
        saveContextPublication(c,sha,stamp,receipt,true)
        return true
    }
    private fun finishContext(c:Context,sha:String,body:JSONObject,signal:CancellationSignal):Boolean{
        val receipt=NexusLiteraryContextRepresentation.receipt(sha,body)?:return false
        val previous=contextPublication(c,sha)
        val same=previous?.takeIf{p.same(it.second.getJSONObject("receipt"),receipt)}
        if(same?.second?.optBoolean("submitted")==true)return true
        val stamp=same?.first?:maxOf(System.currentTimeMillis(),Math.addExact(previous?.first?:0L,1L))
        saveContextPublication(c,sha,stamp,receipt,false)
        signal.throwIfCanceled()
        if(!currentIndex(c,sha,body.getLong("location"),body.getLong("indexStamp"),body.optString("sourceMime",NexusLiteraryIndex.EPUB)))return false
        if(!NexusPreferenceEvidence.literaryStudyAllowed(c,sha)){
            write(c){it.execSQL("UPDATE context_publications SET due=? WHERE sha=? AND stamp=? AND submitted=0",arrayOf<Any>(Long.MAX_VALUE,sha,stamp))}
            return false
        }
        return try{
            retainContext(c,sha,receipt,stamp)
            saveContextPublication(c,sha,stamp,receipt,true)
            true
        }catch(stop:OperationCanceledException){throw stop}catch(_:Exception){
            signal.throwIfCanceled();deferContextPublication(c,sha,stamp,30);false
        }
    }
    /** Retry only a measured, exact, pending descriptor, never re-open the
     * source book merely because the owner model was temporarily unable to
     * persist its independent representation. */
    private fun advanceContextPublication(c:Context,signal:CancellationSignal):Boolean{
        val candidate=read(c){db->db.rawQuery("SELECT sha,stamp,body FROM context_publications WHERE submitted=0 AND due<=? ORDER BY due,stamp LIMIT 1",
            arrayOf(System.currentTimeMillis().toString())).use{r->if(r.moveToFirst())Triple(r.getString(0),r.getLong(1),JSONObject(r.getString(2)))else null}}
            ?:return false
        val (sha,stamp,saved)=candidate
        val receipt=saved.getJSONObject("receipt")
        signal.throwIfCanceled()
        if(!currentIndex(c,sha,receipt.getLong("sourceLocation"),receipt.getLong("indexStamp"),receipt.getString("sourceMime"))||
            receipt.optBoolean("wholeLiteralCoverage")&&!NexusPreferenceEvidence.literaryStudyAllowed(c,sha)){
            deferContextPublication(c,sha,stamp,60);return true
        }
        try{
            retainContext(c,sha,receipt,stamp)
            // Confirm the exact original pending descriptor is still live.
            val current=contextPublication(c,sha)
            if(current!=null&&current.first==stamp&&p.same(current.second.getJSONObject("receipt"),receipt))
                saveContextPublication(c,sha,stamp,receipt,true)
        }catch(stop:OperationCanceledException){throw stop}catch(_:Exception){
            signal.throwIfCanceled();deferContextPublication(c,sha,stamp,30)
        }
        return true
    }
    /** The new representation bank consumes only the exact *previously
     * verified* complete native descriptor. It never opens a missing book,
     * parses its text again or attributes an owner score. */
    private fun retainRepresentation(c:Context,sha:String,receipt:JSONObject,stamp:Long){
        require(receipt.getString("source")==sha)
        val vectors=NexusLiteraryRepresentation.from(receipt)
        if(receipt.optBoolean("wholeBookObservationAvailable")&&vectors.isEmpty())return
        val evidence=p.digest(receipt)
        NexusPersonalUnderstanding.retractRepresentationsForSource(c,sha,NexusLiteraryRepresentation.PREFIX,
            "native-literary-profile-superseded:"+evidence,stamp,vectors.map{it.space to it.revision}.toSet())
        for(v in vectors){
            val work=NexusPersonalUnderstanding.Work("Books","sha:"+sha)
            NexusPersonalUnderstanding.recordRepresentation(c,work,
                NexusPersonalUnderstanding.Representation(v.space,v.revision,sha,v.values,evidence),
                "native-literary-vector:"+evidence+":"+v.space+":"+v.revision+":"+stamp,stamp)
        }
        NexusPreferenceEvidence.markLibraryChanged(c,sha)
    }
    private var upgradeTurn=true
    private var publicationTurn=true
    private fun publicationSlice(c:Context,signal:CancellationSignal):Boolean{
        val contextFirst=publicationTurn;publicationTurn=!publicationTurn
        return if(contextFirst)advanceContextPublication(c,signal)||advanceRepresentationUpgrade(c,signal)
            else advanceRepresentationUpgrade(c,signal)||advanceContextPublication(c,signal)
    }
    /** One exact publication per alternate semantic slice. A one-way
     * indexed migration of retained receipt metadata only; no Library
     * traversal or repeated native observation. Transient failures get
     * their own due key so they cannot block later independent books. */
    private fun advanceRepresentationUpgrade(c:Context,signal:CancellationSignal):Boolean{
        val now=System.currentTimeMillis()
        val retry=read(c){db->db.rawQuery("SELECT sha FROM representation_retry WHERE due<=? ORDER BY due,sha LIMIT 1",
            arrayOf(now.toString())).use{if(it.moveToFirst())it.getString(0)else null}}
        val cursor=if(retry!=null)null else read(c){db->db.rawQuery("SELECT after_sha,complete FROM representation_frontier WHERE slot=1",null).use{
            if(it.moveToFirst()&&it.getInt(1)==0)it.getString(0)else null
        }}
        val sha=retry?:cursor?.let{after->read(c){db->db.rawQuery("SELECT sha FROM publications WHERE sha>? ORDER BY sha LIMIT 1",arrayOf(after)).use{
            if(it.moveToFirst())it.getString(0)else null
        }}}
        if(sha==null){
            if(cursor!=null)write(c){db->db.execSQL("UPDATE representation_frontier SET complete=1 WHERE slot=1 AND after_sha=?",arrayOf(cursor))}
            return false
        }
        signal.throwIfCanceled()
        try{
            val row=publication(c,sha);val receipt=row?.second?.optJSONObject("receipt")
            if(row!=null&&receipt!=null&&row.second.optBoolean("submitted")&&receipt.optBoolean("wholeBookObservationAvailable")&&
                NexusPreferenceEvidence.literaryStudyAllowed(c,sha)&&currentIndex(c,sha,receipt.getLong("sourceLocation"),
                    receipt.getLong("indexStamp"),receipt.optString("sourceMime",NexusLiteraryIndex.EPUB))){
                signal.throwIfCanceled()
                retainRepresentation(c,sha,receipt,row.first)
            }
            write(c){it.delete("representation_retry","sha=?",arrayOf(sha))}
        }catch(e:OperationCanceledException){throw e}
        catch(_:Exception){write(c){db->db.execSQL("INSERT OR REPLACE INTO representation_retry VALUES(?,?)",
            arrayOf<Any>(sha,now+TimeUnit.MINUTES.toMillis(30)))}}
        if(cursor!=null)write(c){db->db.execSQL("UPDATE representation_frontier SET after_sha=? WHERE slot=1 AND after_sha=?",arrayOf(sha,cursor))}
        return true
    }
    internal fun partialFacets(patterns:List<JSONObject>):List<NexusPersonalUnderstanding.Facet> =
        patterns.filter{it.getLong("count")>0}.map{pattern->
            val category=JSONObject().put("predicate",pattern.getString("predicate"))
                .put("roles",pattern.getJSONArray("argumentRoles")).put("commitment",pattern.getString("commitment"))
                .put("negative",pattern.getBoolean("negative"))
            NexusPersonalUnderstanding.Facet("narrative-observed","native_partial_claim_presence:"+p.canonical(category),"observed in verified resolved window")
        }.distinct()
    private fun sameIndex(receipt:JSONObject,location:Long,indexStamp:Long,mime:String)=
        receipt.optLong("sourceLocation")==location&&receipt.optLong("indexStamp")==indexStamp&&receipt.optString("sourceMime",NexusLiteraryIndex.EPUB)==mime
    /** Replace a stale semantic authority only after a new exact current
     * source/index is proven. Empty means no current semantic description,
     * not dislike or absence of any narrative trait. Durable before submit. */
    private fun clearStale(c:Context,sha:String,book:JSONObject,signal:CancellationSignal):Boolean{
        val previous=publication(c,sha)?:return false
        val old=previous.second.getJSONObject("receipt")
        val current=sameIndex(old,book.getLong("location"),book.getLong("stamp"),book.optString("sourceMime",NexusLiteraryIndex.EPUB))
        if(current&&previous.second.getBoolean("submitted"))return false
        if(current&&old.optString("observationState")!="stale-authority-cleared")return false
        val stamp=if(current)previous.first else maxOf(System.currentTimeMillis(),Math.addExact(previous.first,1L))
        val receipt=if(current)old else JSONObject().put("schema","nexus.native-literary-profile/1").put("authority",AUTHORITY)
            .put("source",sha).put("sourceLocation",book.getLong("location")).put("indexStamp",book.getLong("stamp"))
            .put("expectedChapters",book.getInt("count")).put("coveredChapters",0).put("observedWindows",0).put("unresolvedWindows",0)
            .put("claimCount",0).put("profile",JSONArray()).put("wholeBookObservationAvailable",false)
            .put("observationState","stale-authority-cleared").put("ownerAccepted",false)
            .put("supersedes",p.digest(old)).apply{if(NexusLiteraryIndex.sectioned(book.optString("sourceMime"))){
                put("sourceMime",book.getString("sourceMime")).put("expectedSections",remove("expectedChapters")).put("coveredSections",remove("coveredChapters"))
            }}
        if(!current)savePublication(c,sha,stamp,receipt,false)
        signal.throwIfCanceled()
        if(!currentIndex(c,sha,book.getLong("location"),book.getLong("stamp"),book.optString("sourceMime",NexusLiteraryIndex.EPUB)))return true
        NexusPersonalUnderstanding.recordObservedFacets(c,"sha:"+sha,"Books",emptyList(),AUTHORITY,p.canonical(receipt),
            "native-literary:"+p.digest(receipt)+":"+stamp,stamp)
        retainRepresentation(c,sha,receipt,stamp)
        savePublication(c,sha,stamp,receipt,true)
        return true
    }
    private fun finish(c:Context,sha:String,body:JSONObject,signal:CancellationSignal):Boolean{
        val preferenceAllowed=NexusPreferenceEvidence.literaryStudyAllowed(c,sha)
        if(!preferenceAllowed&&!ordinaryAllowed(c,sha)){defer(c,sha,body,"Current owner judgment or independent book support unavailable",720);return false}
        if(!currentIndex(c,sha,body.getLong("location"),body.getLong("indexStamp"),body.optString("sourceMime",NexusLiteraryIndex.EPUB))){
            write(c){put(it,sha,"pending",fresh())};return true
        }
        val contextual=if(body.optInt("observationProtocol")>=3)finishContext(c,sha,body,signal)else false
        if(body.optBoolean("contextOnly")){
            // This was an explicit incremental upgrade of a previously
            // submitted exact parser receipt. It never replaces that
            // descriptive authority with unresolved/empty parser observations.
            body.put("semanticPublicationVersion",2).put("contextPublicationVersion",1)
            if(!currentIndex(c,sha,body.getLong("location"),body.getLong("indexStamp"),body.optString("sourceMime",NexusLiteraryIndex.EPUB)))
                write(c){put(it,sha,"pending",fresh())}
            else {
                val completeTyped=publication(c,sha)?.second?.optJSONObject("receipt")?.optBoolean("wholeBookObservationAvailable")==true
                write(c){put(it,sha,if(contextual&&completeTyped)"done"else "partial",body,System.currentTimeMillis()+TimeUnit.HOURS.toMillis(12))}
            }
            return true
        }
        val study=body.getString("study")
        val patterns=read(c){db->db.rawQuery("SELECT category,count FROM patterns WHERE study=? ORDER BY category",arrayOf(study)).use{
            buildList{while(it.moveToNext())add(JSONObject(it.getString(0)).put("count",it.getLong(1)))}
        }}
        val total=patterns.fold(0L){n,row->Math.addExact(n,row.getLong("count"))}
        require(total==body.optLong("claimCount"))
        val observed=body.optLong("observedWindows");val unresolved=body.optLong("unresolvedWindows")
        val complete=body.optInt("covered")==body.getInt("chapterCount")&&unresolved==0L&&observed>0L&&total>0L
        val receipt=JSONObject().put("schema","nexus.native-literary-profile/1").put("authority",AUTHORITY)
            .put("study",study).put("source",sha).put("sourceLocation",body.getLong("location")).put("indexStamp",body.getLong("indexStamp"))
            .put("producer",body.getString("producerSha")).put("producerRevision",body.getString("producerRevision"))
            .put("parserProgramDigest",body.optString("parser")).put("coveredChapters",body.optInt("covered"))
            .put("expectedChapters",body.getInt("chapterCount")).put("observedWindows",observed).put("unresolvedWindows",unresolved)
            .put("claimCount",total).put("blankWindows",body.optLong("blankWindows")).put("profile",JSONArray(patterns)).put("wholeBookObservationAvailable",complete)
            .put("crossWindowSemanticContinuityUnverified",body.optBoolean("crossWindow")||observed+unresolved>1L)
            .put("ownerAccepted",false).put("observationState",if(complete)"whole-book"else if(total>0L)"partial-observed-presence"else "unresolved-empty")
            .put("coverageClaim","Resolved native windows only; no absence or causal inference").put("terminalUnavailableWindow",body.optJSONObject("terminalUnavailableWindow")?:JSONObject.NULL)
        val plain=NexusLiteraryIndex.sectioned(body.optString("sourceMime",NexusLiteraryIndex.EPUB))
        if(plain){
            receipt.put("sourceMime",body.getString("sourceMime")).put("coveredSections",receipt.remove("coveredChapters"))
                .put("expectedSections",receipt.remove("expectedChapters"))
            if(body.getString("sourceMime")!=NexusLiteraryIndex.TXT)receipt.put("coverageUnit",NexusLiteraryIndex.coverageUnit(body.getString("sourceMime")))
                .put("sourceTextScope","complete native-text index, not image or graphical content")
            body.optString("sourceProfile").takeIf{it.isNotEmpty()}?.let{
                receipt.put("sourceProfile",it).put("sourceMethod",NexusDocumentTextIndex.METHOD)
                    .put("sourceTextScope","complete exact reader-native prose projection; not graphic elements or original pagination")
            }
        }
        val relationsComplete=complete&&body.optLong("relationshipWindows")==observed
        val relationshipSummary=if(relationsComplete)read(c){db->
            val entityCounts=db.rawQuery("SELECT COUNT(*),COALESCE(SUM(CASE WHEN windows>1 THEN 1 ELSE 0 END),0),COALESCE(SUM(CASE WHEN chapters>1 THEN 1 ELSE 0 END),0) FROM (SELECT entity,COUNT(*) windows,COUNT(DISTINCT chapter) chapters FROM entity_windows WHERE study=? GROUP BY entity)",arrayOf(study)).use{
                require(it.moveToFirst());Triple(it.getLong(0),it.getLong(1),it.getLong(2))
            }
            val speakerCounts=db.rawQuery("SELECT COUNT(*),COALESCE(SUM(CASE WHEN windows>1 THEN 1 ELSE 0 END),0) FROM (SELECT speaker,COUNT(*) windows FROM speaker_windows WHERE study=? GROUP BY speaker)",arrayOf(study)).use{
                require(it.moveToFirst());it.getLong(0) to it.getLong(1)
            }
            val relationCounts=db.rawQuery("SELECT COUNT(*),COALESCE(SUM(CASE WHEN windows>1 THEN 1 ELSE 0 END),0),COALESCE(SUM(CASE WHEN chapters>1 THEN 1 ELSE 0 END),0),COALESCE(SUM(claims),0) FROM (SELECT relation,COUNT(*) windows,COUNT(DISTINCT chapter) chapters,SUM(count) claims FROM relation_windows WHERE study=? GROUP BY relation)",arrayOf(study)).use{
                require(it.moveToFirst());List(4){i->it.getLong(i)}
            }
            JSONObject().put("entities",entityCounts.first).put("recurringEntities",entityCounts.second).put("crossChapterEntities",entityCounts.third)
                .put("quotedSpeakerPseudonyms",speakerCounts.first).put("recurringQuotedSpeakers",speakerCounts.second).put("relationshipClaims",relationCounts[3]).put("distinctRelations",relationCounts[0]).put("recurringRelations",relationCounts[1]).put("crossChapterRelations",relationCounts[2]).put("recurrenceIsIdentityWitnessOnly",true).put("causalContinuityUnverified",true)
        }else null
        if(plain)relationshipSummary?.let{it.remove("crossChapterEntities");it.remove("crossChapterRelations")}
        receipt.put("relationshipWindowCoverage",body.optLong("relationshipWindows")).put("relationshipSummary",relationshipSummary?:JSONObject.NULL)
        body.put("receipt",receipt)
        indexOrdinaryProfile(c,sha,receipt)
        val previous=publication(c,sha)
        val earlier=previous?.second?.getJSONObject("receipt")
        val keepComplete=!complete&&earlier!=null&&previous?.second?.optBoolean("submitted")==true&&earlier.optBoolean("wholeBookObservationAvailable")&&
            sameIndex(earlier,body.getLong("location"),body.getLong("indexStamp"),body.optString("sourceMime",NexusLiteraryIndex.EPUB))
        if(keepComplete){
            body.put("retainedCompleteReceiptSha",p.digest(checkNotNull(earlier)))
        }else{
            // Exact typed category and descriptive share only: no inferred
            // narrator's personality, taste, diagnosis or plot coherence.
            val facets=if(!complete)partialFacets(patterns)else patterns.map{pattern->
                val share=pattern.getLong("count").toDouble()/total.toDouble()
                val category=JSONObject().put("predicate",pattern.getString("predicate"))
                    .put("roles",pattern.getJSONArray("argumentRoles")).put("commitment",pattern.getString("commitment"))
                    .put("negative",pattern.getBoolean("negative"))
                val key="native_claim_share:"+p.canonical(category)
                NexusPersonalUnderstanding.Facet("narrative",key,when{share<0.05->"under 5 percent";share<0.2->"5 to 20 percent";else->"20 percent or more"})
            }
            val relationshipFacets=relationshipSummary?.let{r->
                val entities=r.getLong("entities")
                if(entities==0L)emptyList()else{
                    fun band(x:Double)=when{ x<0.05->"under 5 percent";x<0.2->"5 to 20 percent";else->"20 percent or more"}
                    val basic=buildList{
                        add(NexusPersonalUnderstanding.Facet("narrative","native_entity_cross_window_recurrence",band(r.getLong("recurringEntities").toDouble()/entities)))
                        if(!plain)add(NexusPersonalUnderstanding.Facet("narrative","native_entity_cross_chapter_recurrence",band(r.getLong("crossChapterEntities").toDouble()/entities)))
                        add(NexusPersonalUnderstanding.Facet("narrative","native_relationship_claim_share",band(r.getLong("relationshipClaims").toDouble()/total)))
                    }
                    val distinct=r.getLong("distinctRelations")
                    val relations=buildList{
                        if(distinct>0){
                            add(NexusPersonalUnderstanding.Facet("narrative","native_relation_cross_window_recurrence",band(r.getLong("recurringRelations").toDouble()/distinct)))
                            if(!plain)add(NexusPersonalUnderstanding.Facet("narrative","native_relation_cross_chapter_recurrence",band(r.getLong("crossChapterRelations").toDouble()/distinct)))
                        }
                    }
                    val speakers=r.getLong("quotedSpeakerPseudonyms")
                    basic+relations+if(speakers==0L)emptyList()else listOf(
                        NexusPersonalUnderstanding.Facet("narrative","native_quoted_speaker_cross_window_recurrence",band(r.getLong("recurringQuotedSpeakers").toDouble()/speakers)))
                }
            }?:emptyList()
            val stored=previous?.takeIf{p.same(it.second.getJSONObject("receipt"),receipt)}
            val stamp=stored?.first?:maxOf(System.currentTimeMillis(),Math.addExact(previous?.first?:0L,1L))
            // The exact receipt and timestamp survive interruption on either
            // side of the preference transaction; event replay is idempotent.
            body.put("receiptStamp",stamp);write(c){put(it,sha,"submitting",body)}
            savePublication(c,sha,stamp,receipt,false)
            signal.throwIfCanceled()
            if(!currentIndex(c,sha,body.getLong("location"),body.getLong("indexStamp"),body.optString("sourceMime",NexusLiteraryIndex.EPUB))){
                write(c){put(it,sha,"pending",fresh())};return true
            }
            if(!NexusPreferenceEvidence.literaryStudyAllowed(c,sha)){
                if(ordinaryAllowed(c,sha)){
                    body.put("semanticPublicationVersion",2)
                    if(body.optInt("observationProtocol")>=3)body.put("contextPublicationVersion",1)
                    write(c){put(it,sha,"observed",body,Long.MAX_VALUE)}
                    return true
                }
                defer(c,sha,body,"Current owner judgment or independent book support unavailable",720);return false
            }
            NexusPersonalUnderstanding.recordObservedFacets(c,"sha:"+sha,"Books",facets+relationshipFacets,AUTHORITY,p.canonical(receipt),
                "native-literary:"+p.digest(receipt)+":"+stamp,stamp)
            retainRepresentation(c,sha,receipt,stamp)
            savePublication(c,sha,stamp,receipt,true)
        }
        body.put("semanticPublicationVersion",2)
        if(body.optInt("observationProtocol")>=3)body.put("contextPublicationVersion",1)
        if(!currentIndex(c,sha,body.getLong("location"),body.getLong("indexStamp"),body.optString("sourceMime",NexusLiteraryIndex.EPUB)))write(c){put(it,sha,"pending",fresh())}
        else write(c){put(it,sha,if(complete&&(body.optInt("observationProtocol")<3||contextual))"done"else "partial",
            body,System.currentTimeMillis()+TimeUnit.HOURS.toMillis(12))}
        return true
    }
    fun advance(c:Context,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val migrate=upgradeTurn;upgradeTurn=!upgradeTurn
        if(migrate&&publicationSlice(c,signal))return true
        if(migrate&&ordinaryAdmissionSlice(c,signal))return true
        val queued=read(c){db->db.rawQuery("SELECT sha,body,phase FROM work WHERE due<=? AND phase NOT IN ('done','observed') ORDER BY updated LIMIT 1",
            arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())Triple(it.getString(0),JSONObject(it.getString(1)),it.getString(2))else null}}
            ?:return if(!migrate)publicationSlice(c,signal)else false
        val (sha,prior,phase)=queued
        if(!NexusPreferenceEvidence.literaryStudyAllowed(c,sha)&&!ordinaryAllowed(c,sha)){defer(c,sha,prior,"Current owner judgment or independent book support unavailable",720);return false}
        val source=NexusLiteraryIndex.current(c,sha)
        if(source==null){
            defer(c,sha,prior,"Exact indexed Books source not complete or no longer available",30);return false
        }
        val book=JSONObject().put("count",source.count).put("location",source.location).put("stamp",source.stamp).put("sourceMime",source.mime)
        if(clearStaleContext(c,sha,book,signal))return true
        if(clearStale(c,sha,book,signal))return true
        if(phase=="submitting"&&prior.optLong("location")==book.getLong("location")&&prior.optLong("indexStamp")==source.stamp&&prior.optString("sourceMime",NexusLiteraryIndex.EPUB)==source.mime)
            return finish(c,sha,prior,signal)
        val pin=try{actualProducer(c,signal)}catch(e:OperationCanceledException){throw e}
        catch(e:Exception){defer(c,sha,prior,"Acquired E07 observation unavailable: "+e.message.orEmpty().take(400),120);return false}
        // An existing exact in-flight V2 study keeps its cursor and
        // protocol. A fresh acquisition (or targeted context-only upgrade)
        // may learn context even if the symbolic parser cannot read a work.
        val exactPrior=prior.optString("producerSha")==pin.sha&&prior.optString("producerRevision")==pin.revision&&
            prior.optLong("location")==source.location&&prior.optLong("indexStamp")==source.stamp&&
            prior.optString("sourceMime",NexusLiteraryIndex.EPUB)==source.mime
        val protocol=if(exactPrior&&prior.optInt("observationProtocol")==2)2 else 3
        val priorTyped=prior.optBoolean("contextOnly")&&publication(c,sha)?.second?.let{saved->
            val receipt=saved.getJSONObject("receipt")
            saved.optBoolean("submitted")&&receipt.optString("observationState")!="stale-authority-cleared"&&
                sameIndex(receipt,source.location,source.stamp,source.mime)
        }==true
        val contextOnly=prior.optBoolean("contextOnly")&&priorTyped&&(exactPrior||!prior.has("study"))
        val study=p.digest(JSONObject().put("source",sha).put("indexStamp",book.getLong("stamp")).put("location",book.getLong("location"))
            .put("producer",pin.sha).put("revision",pin.revision).put("observationProtocol",protocol)
            .apply{if(NexusLiteraryIndex.sectioned(source.mime))put("sourceMime",source.mime)
                source.sourceProfile?.let{put("sourceProfile",it).put("sourceMethod",source.sourceMethod)}
                if(contextOnly)put("contextOnly",true)})
        val body=if(prior.optString("study")==study)prior else fresh().put("observationProtocol",protocol).put("study",study).put("indexStamp",book.getLong("stamp"))
            .put("location",book.getLong("location")).put("chapterCount",book.getInt("count"))
            .put("producerSha",pin.sha).put("producerRevision",pin.revision).apply{
                if(NexusLiteraryIndex.sectioned(source.mime))put("sourceMime",source.mime)
                source.sourceProfile?.let{put("sourceProfile",it).put("sourceMethod",source.sourceMethod)}
                if(contextOnly)put("contextOnly",true)
            }
        if(prior.optString("study")!=study){
            if(!NexusLiteraryIndex.hasCompleteNativeText(c,sha,source)){defer(c,sha,prior,"Complete native book index coverage unavailable",60);return false}
            val retained=read(c){db->db.rawQuery("SELECT phase,body FROM studies WHERE study=?",arrayOf(study)).use{
                if(it.moveToFirst())it.getString(0) to JSONObject(it.getString(1))else null
            }}
            // Previous exact study remains reusable after edition rollback.
            val stored=retained?.second
            val receipt=stored?.optJSONObject("receipt")
            val committed=publication(c,sha)?.second
            val stillPublished=receipt!=null&&committed?.optBoolean("submitted")==true&&p.same(receipt,committed.getJSONObject("receipt"))
            val storedContext=stored?.takeIf{it.optInt("observationProtocol")>=3}?.let{NexusLiteraryContextRepresentation.receipt(sha,it)}
            val currentContext=if(storedContext==null)null else contextPublication(c,sha)?.second
            val contextStillPublished=storedContext==null||currentContext?.let{it.optBoolean("submitted")&&p.same(it.getJSONObject("receipt"),storedContext)}==true
            val resume=if(retained?.first in setOf("done","partial")&&(!stillPublished||!contextStillPublished))"submitting"else retained?.first?:"pending"
            write(c){put(it,sha,resume,stored?:body)};return true
        }
        // No repeated processing of the same unsuccessful acquired edition.
        if(phase=="partial"&&body.optInt("semanticPublicationVersion")>=2&&body.optString("producerSha")==pin.sha){
            body.put("unavailableReason","Previous acquired parser left unresolved windows; waiting for a different edition")
            write(c){put(it,sha,"partial",body,System.currentTimeMillis()+TimeUnit.HOURS.toMillis(12))};return false
        }
        if(body.optString("unavailableEdition")==pin.sha){
            if(body.optInt("semanticPublicationVersion")<2)return finish(c,sha,body,signal)
            defer(c,sha,body,"This exact acquired E07 edition lacks a complete native literary observer; waiting for a different edition",120);return false
        }
        val chapter=body.getInt("chapter");val start=body.getLong("offset")
        if(chapter>=body.getInt("chapterCount"))return finish(c,sha,body,signal)
        val nativeScalars=maxOf(1,(NexusIntegratedExecutables.writingWindow(c).first-(if(protocol>=3)4 else 0))/4)
        val maxScalars=if(protocol>=3)minOf(nativeScalars,body.optInt("contextWindowScalars",nativeScalars).coerceAtLeast(1))else nativeScalars
        val reader=NexusBookIndex.DB(c.applicationContext)
        val local=try{reader.readableDatabase.rawQuery("SELECT c.coverage,c.source_method,substr(t.body,?,?) FROM chapters c JOIN book_text t ON t.docid=c.rowid WHERE c.sha=? AND c.chapter=?",
            arrayOf(start.toString(),maxScalars.toString(),sha,chapter.toString())).use{
            if(!it.moveToFirst())null else Triple(it.getString(0),it.getString(1),it.getString(2).orEmpty())
        }}finally{reader.close()}
        if(local==null||local.second!=source.sourceMethod||local.first !in setOf("native_text","empty")){
            defer(c,sha,body,"Complete native text observation unavailable for this chapter",60);return false
        }
        val chunk=window(local.third,maxScalars)
        if(chunk.literal.isBlank()){
            write(c){db->
                if(chunk.scalars>0){
                    val blank=JSONObject().put("source",sha).put("study",study).put(if(NexusLiteraryIndex.sectioned(source.mime))"section"else "chapter",chapter+1).put("scalarStart",start-1)
                        .put("scalars",chunk.scalars).put("literalSha256",p.digest(chunk.literal)).put("state","blank")
                    db.execSQL("INSERT INTO windows(study,chapter,start,body) VALUES(?,?,?,?)",arrayOf<Any>(study,chapter,start,p.canonical(blank)))
                    body.put("blankWindows",Math.addExact(body.optLong("blankWindows"),1L))
                }
                if(chunk.atEnd)body.put("chapter",chapter+1).put("offset",1L).put("covered",body.optInt("covered")+1)
                else body.put("offset",Math.addExact(start,chunk.scalars.toLong()))
                put(db,sha,"pending",body)
            };return true
        }
        val digest=p.digest(chunk.literal)
        val observation=try{observe(c,pin,chunk.literal,digest,sha,signal,
            observeContext=protocol>=3&&!body.optBoolean("contextUnavailable"),
            skipParser=contextOnly||protocol>=3&&body.optBoolean("parserUnavailable"),contextProtocol=protocol>=3)}catch(e:OperationCanceledException){throw e}
        catch(e:ContextResource){
            signal.throwIfCanceled()
            // Bound actual acquired inference by the current device: smaller
            // complete source windows, not a shortened book. Exact source
            // position is unchanged. If a single source scalar can't be
            // studied by this edition, don't starve the independent parser.
            if(maxScalars>1)body.put("contextWindowScalars",maxOf(1,maxScalars/2))
            else{body.put("contextUnavailable",true);body.remove("contextWindowScalars")}
            if(contextOnly&&body.optBoolean("contextUnavailable"))return finish(c,sha,body,signal)
            write(c){put(it,sha,"pending",body)};return true
        }
        catch(e:Exception){
            // Do not advance an unavailable or interrupted native call.
            // Retain the exact source cursor for a genuine retry.
            val message=e.message.orEmpty()
            if(message.contains("E_UNSUPPORTED")||message.contains("E_INCOMPLETE")||message.contains("unknown method",true)){
                body.put("unavailableEdition",pin.sha).put("terminalUnavailableWindow",JSONObject().put(if(NexusLiteraryIndex.sectioned(source.mime))"section"else "chapter",chapter+1).put("scalarStart",start-1).put("literalSha256",digest))
                return finish(c,sha,body,signal)
            }
            defer(c,sha,body,"Native literary observation deferred: "+message.take(300),60);return false
        }
        signal.throwIfCanceled()
        // Check the source projection didn't change while the native call ran.
        val current=currentIndex(c,sha,body.getLong("location"),body.getLong("indexStamp"),source.mime)
        if(!current){write(c){put(it,sha,"pending",fresh())};return true}
        val observed=observation.parser
        observed?.let{parser->
            if(body.has("parser"))require(body.getString("parser")==parser.parser)else body.put("parser",parser.parser)
        }
        if(observation.parserUnavailable)body.put("parserUnavailable",true)
        if(observation.contextUnavailable)body.put("contextUnavailable",true)
        if(observed==null&&observation.activation==null&&(body.optBoolean("contextUnavailable")||contextOnly)){
            // Neither actual source observer is available for this edition.
            // Retain the unresolved position without pretending coverage.
            body.put("unavailableEdition",pin.sha).put("terminalUnavailableWindow",JSONObject()
                .put(if(NexusLiteraryIndex.sectioned(source.mime))"section"else "chapter",chapter+1).put("scalarStart",start-1).put("literalSha256",digest))
            return finish(c,sha,body,signal)
        }
        val witness=JSONObject().put("schema","nexus.native-literary-window/1").put("source",sha).put("study",study)
            .put(if(NexusLiteraryIndex.sectioned(source.mime))"section"else "chapter",chapter+1).put("scalarStart",start-1).put("scalars",chunk.scalars).put("literalSha256",digest)
            .put("parser",observed?.parser?:JSONObject.NULL).put("state",observed?.state?:"unresolved").put("claimCount",observed?.count?:0L)
            .put("crossWindowSemanticContinuityUnverified",observed?.crossWindow?:true)
            .put("profile",JSONArray(observed?.patterns.orEmpty().map{(k,n)->p.copy(k).put("count",n)}))
        observation.activation?.let{actual->witness.put("contextReceipt",actual.receipt).put("contextUsable",actual.usable).put("contextEncoder",actual.closure)}
        write(c){db->
            // Exact category counts and cursor advance commit together. No
            // prior prediction or generated text can strengthen this record.
            db.execSQL("INSERT INTO windows(study,chapter,start,body) VALUES(?,?,?,?)",arrayOf<Any>(study,chapter,start,p.canonical(witness)))
            observed?.relationships?.let{relationships->
                body.put("relationshipWindows",Math.addExact(body.optLong("relationshipWindows"),1L))
                relationships.forEach{(relation,n)->
                    db.execSQL("INSERT INTO relationships(study,chapter,start,category,count) VALUES(?,?,?,?,?)",
                        arrayOf<Any>(study,chapter,start,p.canonical(relation),n))
                    if(relation.isNull("scopeDigest"))return@forEach
                    // Speakers are tracked under a separate native pseudonym
                    // namespace. Never equate a speaker with an entity.
                    if(!relation.isNull("speakerDigest"))db.execSQL("INSERT OR IGNORE INTO speaker_windows(study,speaker,chapter,start) VALUES(?,?,?,?)",
                        arrayOf<Any>(study,relation.getString("speakerDigest"),chapter,start))
                    val ids=relation.getJSONArray("entities")
                    val distinct=(0 until ids.length()).mapNotNull{j->if(ids.isNull(j))null else ids.getString(j)}.distinct()
                    if(distinct.size>=2){
                        // Scope remains in the exact literal-backed witness, but
                        // recurrence compares the same roles, entities, polarity
                        // and commitment across windows without claiming scope identity.
                        val key=p.digest(p.copy(relation).also{it.remove("scopeDigest");it.remove("speakerDigest")})
                        db.execSQL("INSERT OR IGNORE INTO relation_windows(study,relation,chapter,start,count) VALUES(?,?,?,?,0)",
                            arrayOf<Any>(study,key,chapter,start))
                        db.execSQL("UPDATE relation_windows SET count=count+? WHERE study=? AND relation=? AND chapter=? AND start=?",
                            arrayOf<Any>(n,study,key,chapter,start))
                    }
                    for(j in 0 until ids.length())if(!ids.isNull(j))db.execSQL("INSERT OR IGNORE INTO entity_windows(study,entity,chapter,start) VALUES(?,?,?,?)",
                        arrayOf<Any>(study,ids.getString(j),chapter,start))
                }
            }
            observed?.patterns.orEmpty().forEach{(category,n)->
                val key=p.canonical(category)
                db.execSQL("INSERT OR IGNORE INTO patterns(study,category,count) VALUES(?,?,0)",arrayOf(study,key))
                db.execSQL("UPDATE patterns SET count=count+? WHERE study=? AND category=?",arrayOf<Any>(n,study,key))
            }
            observation.activation?.let{NexusLiteraryContextRepresentation.add(body,it,chunk.scalars)}
            body.put("claimCount",Math.addExact(body.optLong("claimCount"),observed?.count?:0L))
            val field=if(observed?.state=="observed")"observedWindows"else "unresolvedWindows"
            body.put(field,Math.addExact(body.optLong(field),1L)).put("crossWindow",body.optBoolean("crossWindow")||(observed?.crossWindow?:true))
            body.remove("unavailableReason")
            if(chunk.atEnd)body.put("chapter",chapter+1).put("offset",1L).put("covered",body.optInt("covered")+1)
            else body.put("offset",Math.addExact(start,chunk.scalars.toLong()))
            put(db,sha,"pending",body)
        }
        return true
    }
}
