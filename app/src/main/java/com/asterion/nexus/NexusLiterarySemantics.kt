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
    private class Db(c:Context):SQLiteOpenHelper(c,"nexus-literary-semantic-study.db",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE work(sha TEXT PRIMARY KEY,phase TEXT NOT NULL,due INTEGER NOT NULL,updated INTEGER NOT NULL,body TEXT NOT NULL)")
            db.execSQL("CREATE INDEX literary_semantic_due ON work(phase,due,updated)")
            db.execSQL("CREATE TABLE windows(study TEXT NOT NULL,chapter INTEGER NOT NULL,start INTEGER NOT NULL,body TEXT NOT NULL,PRIMARY KEY(study,chapter,start))")
            db.execSQL("CREATE TABLE patterns(study TEXT NOT NULL,category TEXT NOT NULL,count INTEGER NOT NULL,PRIMARY KEY(study,category))")
            snapshots(db)
        }
        private fun snapshots(db:SQLiteDatabase){db.execSQL("CREATE TABLE IF NOT EXISTS studies(study TEXT PRIMARY KEY,phase TEXT NOT NULL,body TEXT NOT NULL)")}
        override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int){require(a==1&&b==2);snapshots(db)}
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
    fun request(c:Context,sha:String){
        require(p.sha.matches(sha))
        val retained=read(c){db->db.rawQuery("SELECT phase,body FROM work WHERE sha=?",arrayOf(sha)).use{
            if(it.moveToFirst())it.getString(0) to JSONObject(it.getString(1))else null
        }}
        if(retained==null){
            write(c){it.insertWithOnConflict("work",null,values(sha,"pending",fresh(),0),SQLiteDatabase.CONFLICT_IGNORE)};return
        }
        if(retained.first !in setOf("done","partial"))return
        val index=NexusBookIndex.DB(c.applicationContext)
        val stamp=try{index.readableDatabase.rawQuery("SELECT updated FROM books WHERE sha=?",arrayOf(sha)).use{
            if(it.moveToFirst())it.getLong(0)else null
        }}finally{index.close()}
        if(stamp!=null&&stamp!=retained.second.optLong("indexStamp"))write(c){put(it,sha,"pending",retained.second)}
    }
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
    internal data class Report(val parser:String,val state:String,val count:Long,val patterns:List<Pair<JSONObject,Long>>,val crossWindow:Boolean)
    internal fun report(pin:NexusPrivateReviewSource.Binding,literalSha:String,observed:JSONObject):Report{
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
        return Report(parser,state,total,patterns,observed.getBoolean("crossWindowSemanticContinuityUnverified"))
    }
    private fun observe(c:Context,pin:NexusPrivateReviewSource.Binding,literal:String,digest:String,signal:CancellationSignal):Report=
        NexusPhoneBudget.exclusive(c,signal){
            NexusVisualKnowledge.read(c,pin,signal){native->
                val q=JSONObject().put("method","nativeLiteraryObservation").put("expected",pin.revision)
                    .put("literal",literal).put("literalSha256",digest)
                report(pin,digest,JSONObject(native.request(q.toString())))
            }
        }
    private fun finish(c:Context,sha:String,body:JSONObject,signal:CancellationSignal):Boolean{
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
            .put("ownerAccepted",false)
        body.put("receipt",receipt)
        if(complete){
            // Exact typed category and descriptive share only: no inferred
            // narrator's personality, taste, diagnosis or plot coherence.
            val facets=patterns.map{pattern->
                val share=pattern.getLong("count").toDouble()/total.toDouble()
                val category=JSONObject().put("predicate",pattern.getString("predicate"))
                    .put("roles",pattern.getJSONArray("argumentRoles")).put("commitment",pattern.getString("commitment"))
                    .put("negative",pattern.getBoolean("negative"))
                val key="native_claim_share:"+p.canonical(category)
                NexusPersonalUnderstanding.Facet("narrative",key,when{share<0.05->"under 5 percent";share<0.2->"5 to 20 percent";else->"20 percent or more"})
            }
            val stamp=body.optLong("receiptStamp").takeIf{it>0}?:System.currentTimeMillis()
            body.put("receiptStamp",stamp);write(c){put(it,sha,"submitting",body)}
            signal.throwIfCanceled()
            NexusPersonalUnderstanding.recordObservedFacets(c,"sha:"+sha,"Books",facets,AUTHORITY,p.canonical(receipt),
                "native-literary:"+p.digest(receipt),stamp)
        }
        write(c){put(it,sha,if(complete)"done"else "partial",body,System.currentTimeMillis()+TimeUnit.HOURS.toMillis(12))}
        return true
    }
    fun advance(c:Context,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val queued=read(c){db->db.rawQuery("SELECT sha,body,phase FROM work WHERE due<=? AND phase<>'done' ORDER BY updated LIMIT 1",
            arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())Triple(it.getString(0),JSONObject(it.getString(1)),it.getString(2))else null}}?:return false
        val (sha,prior,phase)=queued
        val pin=try{actualProducer(c,signal)}catch(e:OperationCanceledException){throw e}
        catch(e:Exception){defer(c,sha,prior,"Acquired E07 observation unavailable: "+e.message.orEmpty().take(400),120);return false}
        val index=NexusBookIndex.DB(c.applicationContext)
        val book=try{index.readableDatabase.rawQuery("SELECT state,chapter_count,source_location,updated FROM books WHERE sha=? AND mime='application/epub+zip'",arrayOf(sha)).use{
            if(!it.moveToFirst())null else JSONObject().put("state",it.getString(0)).put("count",it.getInt(1)).put("location",it.getLong(2)).put("stamp",it.getLong(3))
        }}finally{index.close()}
        if(book==null||book.getString("state")!="complete"||book.getInt("count")<=0||book.getLong("location")<=0||
            NexusRegistry(c).findLocation(book.getLong("location"),sha)==null){
            defer(c,sha,prior,"Exact indexed EPUB source not complete or no longer available",30);return false
        }
        val study=p.digest(JSONObject().put("source",sha).put("indexStamp",book.getLong("stamp")).put("location",book.getLong("location"))
            .put("producer",pin.sha).put("revision",pin.revision))
        val body=if(prior.optString("study")==study)prior else fresh().put("study",study).put("indexStamp",book.getLong("stamp"))
            .put("location",book.getLong("location")).put("chapterCount",book.getInt("count"))
            .put("producerSha",pin.sha).put("producerRevision",pin.revision)
        if(prior.optString("study")!=study){
            val retained=read(c){db->db.rawQuery("SELECT phase,body FROM studies WHERE study=?",arrayOf(study)).use{
                if(it.moveToFirst())it.getString(0) to JSONObject(it.getString(1))else null
            }}
            // Previous exact study remains reusable after edition rollback.
            write(c){put(it,sha,retained?.first?:"pending",retained?.second?:body)};return true
        }
        // No repeated processing of the same unsuccessful acquired edition.
        if((phase=="partial"||body.optJSONObject("receipt")?.optBoolean("wholeBookObservationAvailable")==false)&&body.optString("producerSha")==pin.sha){
            body.put("unavailableReason","Previous acquired parser left unresolved windows; waiting for a different edition")
            write(c){put(it,sha,"partial",body,System.currentTimeMillis()+TimeUnit.HOURS.toMillis(12))};return false
        }
        if(body.optString("unavailableEdition")==pin.sha){
            defer(c,sha,body,"This exact acquired E07 edition lacks a complete native literary observer; waiting for a different edition",120);return false
        }
        val chapter=body.getInt("chapter");val start=body.getLong("offset")
        if(chapter>=body.getInt("chapterCount"))return finish(c,sha,body,signal)
        val maxScalars=maxOf(1,NexusIntegratedExecutables.writingWindow(c).first/4)
        val reader=NexusBookIndex.DB(c.applicationContext)
        val local=try{reader.readableDatabase.rawQuery("SELECT c.coverage,c.source_method,substr(t.body,?,?) FROM chapters c JOIN book_text t ON t.docid=c.rowid WHERE c.sha=? AND c.chapter=?",
            arrayOf(start.toString(),maxScalars.toString(),sha,chapter.toString())).use{
            if(!it.moveToFirst())null else Triple(it.getString(0),it.getString(1),it.getString(2).orEmpty())
        }}finally{reader.close()}
        if(local==null||local.second!="native_text"||local.first !in setOf("native_text","empty")){
            defer(c,sha,body,"Complete native text observation unavailable for this chapter",60);return false
        }
        val chunk=window(local.third,maxScalars)
        if(chunk.literal.isBlank()){
            write(c){db->
                if(chunk.scalars>0){
                    val blank=JSONObject().put("source",sha).put("study",study).put("chapter",chapter+1).put("scalarStart",start-1)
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
        val observed=try{observe(c,pin,chunk.literal,digest,signal)}catch(e:OperationCanceledException){throw e}
        catch(e:Exception){
            // Do not advance an unavailable or interrupted native call.
            // Retain the exact source cursor for a genuine retry.
            val message=e.message.orEmpty()
            if(message.contains("E_UNSUPPORTED")||message.contains("E_INCOMPLETE")||message.contains("unknown method",true))
                body.put("unavailableEdition",pin.sha)
            defer(c,sha,body,"Native literary observation deferred: "+message.take(300),60);return false
        }
        signal.throwIfCanceled()
        // Check the source projection didn't change while the native call ran.
        val verify=NexusBookIndex.DB(c.applicationContext)
        val current=try{verify.readableDatabase.rawQuery("SELECT updated,source_location FROM books WHERE sha=?",arrayOf(sha)).use{
            it.moveToFirst()&&it.getLong(0)==body.getLong("indexStamp")&&it.getLong(1)==body.getLong("location")
        }}finally{verify.close()}
        if(!current){write(c){put(it,sha,"pending",fresh())};return true}
        if(body.has("parser"))require(body.getString("parser")==observed.parser)else body.put("parser",observed.parser)
        val witness=JSONObject().put("schema","nexus.native-literary-window/1").put("source",sha).put("study",study)
            .put("chapter",chapter+1).put("scalarStart",start-1).put("scalars",chunk.scalars).put("literalSha256",digest)
            .put("parser",observed.parser).put("state",observed.state).put("claimCount",observed.count)
            .put("crossWindowSemanticContinuityUnverified",observed.crossWindow)
            .put("profile",JSONArray(observed.patterns.map{(k,n)->p.copy(k).put("count",n)}))
        write(c){db->
            // Exact category counts and cursor advance commit together. No
            // prior prediction or generated text can strengthen this record.
            db.execSQL("INSERT INTO windows(study,chapter,start,body) VALUES(?,?,?,?)",arrayOf<Any>(study,chapter,start,p.canonical(witness)))
            observed.patterns.forEach{(category,n)->
                val key=p.canonical(category)
                db.execSQL("INSERT OR IGNORE INTO patterns(study,category,count) VALUES(?,?,0)",arrayOf(study,key))
                db.execSQL("UPDATE patterns SET count=count+? WHERE study=? AND category=?",arrayOf<Any>(n,study,key))
            }
            body.put("claimCount",Math.addExact(body.optLong("claimCount"),observed.count))
            val field=if(observed.state=="observed")"observedWindows"else "unresolvedWindows"
            body.put(field,Math.addExact(body.optLong(field),1L)).put("crossWindow",body.optBoolean("crossWindow")||observed.crossWindow)
            body.remove("unavailableReason")
            if(chunk.atEnd)body.put("chapter",chapter+1).put("offset",1L).put("covered",body.optInt("covered")+1)
            else body.put("offset",Math.addExact(start,chunk.scalars.toLong()))
            put(db,sha,"pending",body)
        }
        return true
    }
}
