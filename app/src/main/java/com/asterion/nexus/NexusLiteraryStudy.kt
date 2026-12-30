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
        reconcileMeasured(c,sha,true)
        NexusLiterarySemantics.request(c,sha)
    }
    /** Existing admitted studies always follow a newly completed exact index,
     * even when a prediction is already confident. No new study is admitted
     * through this route. */
    fun refreshExisting(c:Context,sha:String){
        if(reconcileMeasured(c,sha,false))NexusLiterarySemantics.request(c,sha)
    }
    private data class IndexRevision(val location:Long,val stamp:Long,val mime:String=NexusLiteraryIndex.EPUB)
    private fun currentIndex(c:Context,sha:String):IndexRevision?{
        return NexusLiteraryIndex.current(c,sha)?.let{IndexRevision(it.location,it.stamp,it.mime)}
    }
    private fun fresh()=JSONObject().put("chapter",0).put("offset",1).put("measurementProtocol",2)
    private fun boundRevision(body:JSONObject):IndexRevision?{
        val receipt=body.optJSONObject("receipt")
        val location=body.optLong("sourceLocation").takeIf{it>0}?:receipt?.optLong("sourceLocation")?.takeIf{it>0}
        val stamp=body.optLong("indexStamp").takeIf{it>0}?:receipt?.optLong("indexStamp")?.takeIf{it>0}
        return if(stamp!=null&&location!=null)IndexRevision(location,stamp,body.optString("sourceMime",receipt?.optString("sourceMime",NexusLiteraryIndex.EPUB)?:NexusLiteraryIndex.EPUB)) else null
    }
    private fun reset(previous:JSONObject,current:IndexRevision):JSONObject{
        val next=fresh().put("requestedStamp",current.stamp).put("requestedLocation",current.location).put("requestedMime",current.mime)
        // Clear only the obsolete measured facet authority. Keep independent
        // owner judgments and semantic facts untouched. Submission is durable
        // and replayable, even if the previous measurement was submitting.
        val priorReceipt=previous.optJSONObject("receipt")
        val priorTime=previous.optLong("receiptStamp")
        val earlier=previous.optLong("invalidateAt")
        if(priorTime>0||earlier>0){
            val stamp=maxOf(System.currentTimeMillis(),Math.addExact(maxOf(priorTime,earlier),1L))
            val receipt=JSONObject().put("authority",AUTHORITY).put("sourceLocation",current.location)
                .put("indexStamp",current.stamp).put("sourceMime",current.mime).put("observationState","stale-authority-cleared")
            priorReceipt?.let{receipt.put("supersedes",p.digest(it))}
            next.put("invalidateAt",stamp).put("invalidationReceipt",receipt)
        }
        return next
    }
    internal fun revisionChanged(retained:JSONObject,location:Long,stamp:Long,mime:String=NexusLiteraryIndex.EPUB):Boolean{
        val current=IndexRevision(location,stamp,mime)
        val requested=IndexRevision(retained.optLong("requestedLocation"),retained.optLong("requestedStamp"),retained.optString("requestedMime",NexusLiteraryIndex.EPUB))
        val prior=boundRevision(retained)
        return (prior!=null&&prior!=current)||(prior==null&&requested!=current&&
                (retained.has("indexStamp")||retained.has("requestedStamp")))
    }
    @Synchronized private fun reconcileMeasured(c:Context,sha:String,admit:Boolean):Boolean{
        require(p.sha.matches(sha))
        val helper=Store(c.applicationContext)
        val retained=try{helper.readableDatabase.rawQuery("SELECT body FROM study WHERE sha=?",arrayOf(sha)).use{
            if(it.moveToFirst())JSONObject(it.getString(0))else null
        }}finally{helper.close()}
        if(retained==null){
            if(admit)save(c,sha,"pending",fresh())
            return admit
        }
        val current=currentIndex(c,sha)?:return true
        if(revisionChanged(retained,current.location,current.stamp,current.mime)){
            save(c,sha,"pending",reset(retained,current))
        }else if(admit&&retained.optBoolean("ownerSupportDeferred")){
            retained.remove("ownerSupportDeferred");save(c,sha,"pending",retained)
        }else if(boundRevision(retained)==null&&!retained.has("requestedStamp")){
            // An exact index completion wakes a previously unbound waiter.
            save(c,sha,"pending",reset(retained,current))
        }
        return true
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
    @Synchronized private fun advanceMeasured(c:Context,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val app=c.applicationContext
        val helper=Store(app)
        val work=try{helper.readableDatabase.rawQuery("SELECT sha,body FROM study WHERE phase<>'done' AND due<=? ORDER BY updated LIMIT 1",
            arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getString(0) to JSONObject(it.getString(1))else null}}
        finally{helper.close()}?:return false
        val (sha,body)=work
        if(!NexusPreferenceEvidence.literaryStudyAllowed(app,sha)){
            body.put("ownerSupportDeferred",true)
            save(app,sha,"waiting",body,System.currentTimeMillis()+TimeUnit.HOURS.toMillis(12));return false
        }
        body.remove("ownerSupportDeferred")
        val pin=NexusLiteraryIndex.current(app,sha)
        if(pin==null){
            save(app,sha,"waiting",body,System.currentTimeMillis()+TimeUnit.MINUTES.toMillis(15));return false
        }
        val index=NexusBookIndex.DB(app)
        val cursor=body.optInt("chapter");val offset=body.optInt("offset",1)
        val measure=Measure(body.optJSONObject("measure")?:JSONObject())
        try{
            val db=index.readableDatabase
            val count=pin.count
            val location=pin.location
            val stamp=pin.stamp
            val current=IndexRevision(location,stamp,pin.mime)
            if(body.has("indexStamp")&&boundRevision(body)!=current||body.has("requestedStamp")&&
                IndexRevision(body.optLong("requestedLocation"),body.optLong("requestedStamp"),body.optString("requestedMime",NexusLiteraryIndex.EPUB))!=current){
                // Content projection revision changed while it was being
                // studied. Never combine unverified old/new measurements.
                save(app,sha,"pending",reset(body,current));return true
            }
            if(body.has("invalidateAt")&&!body.optBoolean("invalidationSubmitted")){
                val receipt=body.getJSONObject("invalidationReceipt").put("source",sha)
                val at=body.getLong("invalidateAt")
                signal.throwIfCanceled()
                if(currentIndex(app,sha)!=current)return true
                NexusPersonalUnderstanding.recordObservedFacets(app,"sha:"+sha,"Books",emptyList(),AUTHORITY,
                    p.canonical(receipt),"literary-revision-clear:"+p.digest(receipt)+":"+at,at)
                body.put("invalidationSubmitted",true);save(app,sha,"pending",body);return true
            }
            if(!body.has("indexStamp")){
                val observed=db.rawQuery("SELECT count(*) FROM chapters c JOIN book_text t ON t.docid=c.rowid WHERE c.sha=? AND c.chapter>=0 AND c.chapter<? AND c.source_method=? AND c.coverage IN ('native_text','empty')",
                    arrayOf(sha,count.toString(),pin.sourceMethod)).use{it.moveToFirst();it.getInt(0)}
                if(observed!=count){
                    save(app,sha,"waiting",body,System.currentTimeMillis()+TimeUnit.HOURS.toMillis(6));return false
                }
                body.put("indexStamp",stamp).put("sourceLocation",location).put("sourceMime",pin.mime)
            }
            if(cursor>=count){
                require(cursor==count)
                val language=JSONArray(pin.languages)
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
                    .apply{if(NexusLiteraryIndex.sectioned(pin.mime))put("sourceMime",pin.mime).put("coverageUnit",NexusLiteraryIndex.coverageUnit(pin.mime))
                        pin.sourceProfile?.let{put("sourceMethod",pin.sourceMethod).put("sourceProfile",it).put("sourceTextScope","complete exact reader-native prose projection; not graphic elements or original pagination")}}
                    .put("coverage",coverage).put("expected",count).put("declaredEnglish",english).put("measure",measure.json())
                if(currentIndex(app,sha)!=current){return true}
                if(facets.isNotEmpty()){
                    if(!NexusPreferenceEvidence.literaryStudyAllowed(app,sha))return false
                    val digest=p.digest(receipt)
                    // stamp persists before event submission so interrupted
                    // deliveries retain the same event identity and payload.
                    val receiptStamp=body.optLong("receiptStamp").takeIf{it>0}?:
                        maxOf(System.currentTimeMillis(),Math.addExact(body.optLong("invalidateAt"),1L))
                    body.put("receiptStamp",receiptStamp).put("receipt",receipt);save(app,sha,"submitting",body)
                    signal.throwIfCanceled()
                    if(currentIndex(app,sha)!=current||!NexusPreferenceEvidence.literaryStudyAllowed(app,sha))return true
                    NexusPersonalUnderstanding.recordObservedFacets(app,"sha:"+sha,"Books",facets,AUTHORITY,
                        p.canonical(receipt),"literary:"+digest+(if(body.optInt("measurementProtocol")>=2)":$receiptStamp" else ""),receiptStamp)
                }
                body.put("receipt",receipt);save(app,sha,"done",body);return true
            }
            val chunk=db.rawQuery("SELECT c.coverage,c.source_method,substr(t.body,?,?) FROM chapters c JOIN book_text t ON t.docid=c.rowid WHERE c.sha=? AND c.chapter=?",
                arrayOf(offset.toString(),CHUNK.toString(),sha,cursor.toString())).use{
                if(!it.moveToFirst())null else Triple(it.getString(0),it.getString(1),it.getString(2).orEmpty())
            }
            signal.throwIfCanceled()
            if(chunk==null||chunk.second!=pin.sourceMethod||chunk.first !in setOf("native_text","empty")){
                body.put("chapter",cursor+1).put("offset",1)
            }else{
                measure.consume(chunk.third)
                val length=chunk.third.codePointCount(0,chunk.third.length)
                if(length<CHUNK){
                    if(pin.mime==NexusLiteraryIndex.EPUB||cursor+1==count)measure.chapterEnd()
                    else if(pin.mime!=NexusLiteraryIndex.TXT)measure.consume(" ") // independently extracted page/block boundary; not a chapter
                    body.put("chapter",cursor+1).put("offset",1).put("covered",body.optInt("covered")+1)
                }else body.put("offset",Math.addExact(offset,length))
            }
            if(currentIndex(app,sha)!=current)return true
            body.put("measure",measure.json());save(app,sha,"pending",body);return true
        }finally{index.close()}
    }
}
