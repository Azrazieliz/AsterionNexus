package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Study actual text that the ordinary verified private EPUB index already
 * holds. No speculative acquisition, download, translation or reader change.
 * Measurements describe observed text; only the owner's independent rating
 * is appreciation evidence. Never reproduce source passages in original briefs. */
internal object NexusLiteraryStudy {
    private const val AUTHORITY="nexus-private-epub-descriptors/1"
    private const val CHUNK=32768
    private val p=NexusCorpusProtocol
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus-literary-study.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE study(sha TEXT PRIMARY KEY,phase TEXT NOT NULL,due INTEGER NOT NULL,updated INTEGER NOT NULL,body TEXT NOT NULL)")
            db.execSQL("CREATE INDEX literary_due ON study(phase,due,updated)")
        }
        override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int)=error("No migration defined")
    }
    private fun save(c:Context,sha:String,phase:String,body:JSONObject,due:Long=0){
        val helper=Store(c.applicationContext)
        try{
            val row=ContentValues().apply{put("sha",sha);put("phase",phase);put("due",due);put("updated",System.currentTimeMillis());put("body",body.toString())}
            require(helper.writableDatabase.insertWithOnConflict("study",null,row,SQLiteDatabase.CONFLICT_REPLACE)>=0)
        }finally{helper.close()}
    }
    /** Called by genuine resolved book-rating ingress/backfill or uncertain
     * already-owned exact Books projection supported by independent ratings
     * elsewhere. Exact SHA is identity, not a synthetic vote. */
    fun request(c:Context,sha:String){
        require(p.sha.matches(sha))
        val db=Store(c.applicationContext)
        try{
            val row=ContentValues().apply{
                put("sha",sha);put("phase","pending");put("due",0L);put("updated",System.currentTimeMillis())
                put("body",JSONObject().put("chapter",0).put("offset",1).toString())
            }
            db.writableDatabase.insertWithOnConflict("study",null,row,SQLiteDatabase.CONFLICT_IGNORE)
        }finally{db.close()}
        NexusLiterarySemantics.request(c,sha)
    }
    internal class Measure(row:JSONObject=JSONObject()){
        var words=row.optLong("words");private set
        var letters=row.optLong("letters");private set
        var terminals=row.optLong("terminals");private set
        var quoted=row.optLong("quotedWords");private set
        var first=row.optLong("firstPersonWords");private set
        var third=row.optLong("thirdPersonWords");private set
        private var token=row.optString("token")
        private var longToken=row.optBoolean("longToken")
        private var insideQuote=row.optBoolean("insideQuote")
        private var quoteToken=row.optBoolean("quoteToken")
        private var terminalRun=row.optBoolean("terminalRun")
        private fun flush(){
            if(token.isEmpty()&&!longToken)return
            words++
            if(quoteToken)quoted++
            if(!longToken)when(token.lowercase(java.util.Locale.ROOT)){
                "i","me","my","mine","myself","we","us","our","ours","ourselves"->first++
                "he","him","his","himself","she","her","hers","herself","they","them","their","theirs","themselves"->third++
            }
            token="";longToken=false
        }
        fun consume(text:String){
            text.codePoints().forEachOrdered{cp->
                if(Character.isLetterOrDigit(cp)){
                    letters++
                    if(token.isEmpty()&&!longToken)quoteToken=insideQuote
                    if(!longToken){
                        token+=String(Character.toChars(cp))
                        if(token.length>16){token="";longToken=true}
                    }
                    terminalRun=false
                }else{
                    flush()
                    when(cp){
                        34->insideQuote=!insideQuote
                        0x201c,0x00ab,0x300c,0x300e->insideQuote=true
                        0x201d,0x00bb,0x300d,0x300f->insideQuote=false
                    }
                    val end=when(cp){46,33,63,0x2026,0x3002,0xff01,0xff1f->true;else->false}
                    if(end&&!terminalRun){terminals++;terminalRun=true}
                    else if(!end&&!Character.isWhitespace(cp)&&cp!=34&&cp!=0x201d&&cp!=0x00bb)terminalRun=false
                }
            }
        }
        fun chapterEnd(){flush();insideQuote=false;terminalRun=false}
        fun json()=JSONObject().put("words",words).put("letters",letters).put("terminals",terminals)
            .put("quotedWords",quoted).put("firstPersonWords",first).put("thirdPersonWords",third)
            .put("token",token).put("longToken",longToken).put("insideQuote",insideQuote).put("quoteToken",quoteToken)
            .put("terminalRun",terminalRun)
        fun facets(english:Boolean):List<NexusPersonalUnderstanding.Facet>{
            if(words==0L)return emptyList()
            val out=mutableListOf<NexusPersonalUnderstanding.Facet>()
            if(terminals>0){
                val mean=words.toDouble()/terminals
                out.add(NexusPersonalUnderstanding.Facet("narrative","indexed_words_per_sentence_terminal",
                    when{mean<12->"short units";mean<24->"medium units";else->"long units"}))
            }
            val ratio=quoted.toDouble()/words
            out.add(NexusPersonalUnderstanding.Facet("narrative","indexed_quoted_word_share",
                when{ratio<0.08->"low quoted speech";ratio<0.25->"moderate quoted speech";else->"quote rich"}))
            if(english&&first+third>0){
                val r=first.toDouble()/(first+third).toDouble()
                out.add(NexusPersonalUnderstanding.Facet("narrative","indexed_english_pronoun_balance",
                    when{r<0.2->"third-person pronouns dominant";r>0.6->"first-person pronouns dominant";else->"mixed personal pronouns"}))
            }
            return out
        }
    }
    fun advance(c:Context,stop:()->Boolean):Boolean {
        if(stop())return false
        val signal=CancellationSignal()
        val watcher=Thread{
            try{while(!Thread.currentThread().isInterrupted){if(stop()){signal.cancel();break};Thread.sleep(250)}}catch(_:InterruptedException){}
        }.apply{isDaemon=true;start()}
        return try{advance(c,signal)}finally{watcher.interrupt()}
    }
    fun advance(c:Context,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val app=c.applicationContext
        val turns=app.getSharedPreferences("nexus-literary-study-turn",Context.MODE_PRIVATE)
        val semantic=turns.getBoolean("semantic",false)
        check(turns.edit().putBoolean("semantic",!semantic).commit())
        // One exact operation per slice. Native observation is independent
        // of a long structural backlog, and unavailable native editions do
        // not block the cheaper genuine factual study.
        return if(semantic)NexusLiterarySemantics.advance(app,signal)||advanceMeasured(app,signal)
            else advanceMeasured(app,signal)||NexusLiterarySemantics.advance(app,signal)
    }
    private fun advanceMeasured(c:Context,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val app=c.applicationContext
        val helper=Store(app)
        val work=try{helper.readableDatabase.rawQuery("SELECT sha,body FROM study WHERE phase<>'done' AND due<=? ORDER BY updated LIMIT 1",
            arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getString(0) to JSONObject(it.getString(1))else null}}
        finally{helper.close()}?:return false
        val (sha,body)=work
        val original=NexusRegistry(app).find(sha)
        if(original==null||original.mime!="application/epub+zip"){
            save(app,sha,"waiting",body,System.currentTimeMillis()+TimeUnit.HOURS.toMillis(6));return false
        }
        val index=NexusBookIndex.DB(app)
        val cursor=body.optInt("chapter");val offset=body.optInt("offset",1)
        val measure=Measure(body.optJSONObject("measure")?:JSONObject())
        try{
            val db=index.readableDatabase
            val book=db.rawQuery("SELECT state,chapter_count,declared_languages,source_location,updated FROM books WHERE sha=? AND mime='application/epub+zip'",arrayOf(sha)).use{
                if(!it.moveToFirst())null else JSONObject().put("state",it.getString(0)).put("count",it.getInt(1))
                    .put("languages",it.getString(2)?:"[]").put("sourceLocation",it.getLong(3)).put("indexStamp",it.getLong(4))
            }
            if(book==null||book.getString("state")!="complete"||book.getInt("count")<=0){
                save(app,sha,"waiting",body,System.currentTimeMillis()+TimeUnit.MINUTES.toMillis(15));return false
            }
            val count=book.getInt("count")
            // Existing index binds its exact source identity; never infer
            // completeness from a title, an OCR preview or a catalogue record.
            val location=book.getLong("sourceLocation")
            if(location<=0||NexusRegistry(app).findLocation(location,sha)==null){
                save(app,sha,"waiting",body,System.currentTimeMillis()+TimeUnit.HOURS.toMillis(6));return false
            }
            val stamp=book.getLong("indexStamp")
            if(body.has("indexStamp")&&body.getLong("indexStamp")!=stamp){
                // Content projection revision changed while it was being
                // studied. Never combine unverified old/new measurements.
                save(app,sha,"pending",JSONObject().put("chapter",0).put("offset",1));return true
            }
            if(!body.has("indexStamp")){
                val observed=db.rawQuery("SELECT count(*) FROM chapters WHERE sha=? AND chapter>=0 AND chapter<? AND source_method='native_text' AND coverage IN ('native_text','empty')",
                    arrayOf(sha,count.toString())).use{it.moveToFirst();it.getInt(0)}
                if(observed!=count){
                    save(app,sha,"waiting",body,System.currentTimeMillis()+TimeUnit.HOURS.toMillis(6));return false
                }
                body.put("indexStamp",stamp)
            }
            if(cursor>=count){
                require(cursor==count)
                val language=JSONArray(book.getString("languages"))
                val english=(0 until language.length()).any{language.optString(it).equals("en",true)||language.optString(it).startsWith("en-",true)}
                val coverage=body.optInt("covered")
                if(coverage!=count){
                    // Partial provenance is not promoted into a whole-book
                    // descriptor. The separate existing index may fill gaps.
                    save(app,sha,"waiting",JSONObject().put("chapter",0).put("offset",1),
                        System.currentTimeMillis()+TimeUnit.HOURS.toMillis(12));return false
                }
                val facets=measure.facets(english)
                val receipt=JSONObject().put("authority",AUTHORITY).put("source",sha).put("sourceLocation",location).put("indexStamp",stamp)
                    .put("coverage",coverage).put("expected",count).put("declaredEnglish",english).put("measure",measure.json())
                if(facets.isNotEmpty()){
                    val digest=p.digest(receipt)
                    // stamp persists before event submission so interrupted
                    // deliveries retain the same event identity and payload.
                    val receiptStamp=body.optLong("receiptStamp").takeIf{it>0}?:System.currentTimeMillis()
                    body.put("receiptStamp",receiptStamp);save(app,sha,"submitting",body)
                    signal.throwIfCanceled()
                    NexusPersonalUnderstanding.recordObservedFacets(app,"sha:"+sha,"Books",facets,AUTHORITY,
                        p.canonical(receipt),"literary:"+digest,receiptStamp)
                }
                body.put("receipt",receipt);save(app,sha,"done",body);return true
            }
            val chunk=db.rawQuery("SELECT c.coverage,c.source_method,substr(t.body,?,?) FROM chapters c JOIN book_text t ON t.docid=c.rowid WHERE c.sha=? AND c.chapter=?",
                arrayOf(offset.toString(),CHUNK.toString(),sha,cursor.toString())).use{
                if(!it.moveToFirst())null else Triple(it.getString(0),it.getString(1),it.getString(2).orEmpty())
            }
            signal.throwIfCanceled()
            if(chunk==null||chunk.second!="native_text"||chunk.first !in setOf("native_text","empty")){
                body.put("chapter",cursor+1).put("offset",1)
            }else{
                measure.consume(chunk.third)
                val length=chunk.third.codePointCount(0,chunk.third.length)
                if(length<CHUNK){
                    measure.chapterEnd();body.put("chapter",cursor+1).put("offset",1).put("covered",body.optInt("covered")+1)
                }else body.put("offset",Math.addExact(offset,length))
            }
            body.put("measure",measure.json());save(app,sha,"pending",body);return true
        }finally{index.close()}
    }
}
