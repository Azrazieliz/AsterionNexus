package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import java.nio.FloatBuffer

/** Re-rank the existing translator's own completed alternatives. Never cut a
 * guessed English suffix out of a joint translation, feed OCR back as approved
 * wording, or borrow a neighbour from a different book, edition or chapter. */
internal object NexusProseContext {
    const val MARKER = ":passage-pair-v1"
    const val EDITION_MARKER=":edition-context-v2"
    data class Following(val sourceContainer:String,val offset:Int,val original:String){
        val fingerprint get()=NexusLorePolicy.digest(sourceContainer+":"+offset+":"+NexusLorePolicy.digest(original))
    }
    data class Learned(val source:String,val english:String,val observations:Int,
                       val mode:String="whole-source-recurrence",val evidenceDigest:String?=null,val contrastingContexts:Int=0)
    data class Window(val prior:Prior?,val following:Following?,val learned:List<Learned> = emptyList(),
                      val earlier:List<Prior> = emptyList()){
        init{require(earlier.isEmpty()||prior!=null&&earlier.none{it.key==prior?.key}&&earlier.distinctBy{it.key}.size==earlier.size)}
        val history get()=earlier+listOfNotNull(prior)
        val fingerprint get()=NexusLorePolicy.digest((prior?.fingerprint?:"none")+":"+(following?.fingerprint?:"none")+":"+
            learned.joinToString("\u0000"){hint->
                NexusLorePolicy.digest(hint.source)+":"+NexusLorePolicy.digest(hint.english)+":"+hint.observations+
                    (if(hint.evidenceDigest==null)"" else ":"+hint.mode+":"+hint.evidenceDigest+":"+hint.contrastingContexts)
            }+(if(earlier.isEmpty())"" else ":history:"+NexusProseContext.historyFingerprint(history)))
    }
    fun historyFingerprint(history:List<Prior>)=NexusLorePolicy.digest(history.joinToString("\u0000"){it.fingerprint})
    fun admittedSuffix(history:List<Prior>,fits:(List<Prior>)->Boolean):List<Prior>{
        var start=0
        while(start+1<history.size&&!fits(history.subList(start,history.size)))start++
        return history.subList(start,history.size).toList()
    }
    data class Prior(val key:String,val original:String,val english:String) {
        val fingerprint get()=NexusLorePolicy.digest(key+":"+NexusLorePolicy.digest(original)+":"+NexusLorePolicy.digest(english))
    }
    data class Candidate(val english:String,val tokens:List<Long>,val rank:Double)
    data class Pick(val english:String,val compared:Int=0,val contextMode:String="standalone",val learnedApplied:Int=0)
    data class Evidence(val prior:Prior,val compared:Int)

    fun install(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE prose_context(run TEXT NOT NULL,address TEXT NOT NULL,
            preceding TEXT NOT NULL,fingerprint TEXT NOT NULL,compared INTEGER NOT NULL,
            PRIMARY KEY(run,address))""")
    }

    fun installEdition(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_spine_context(run TEXT NOT NULL,part INTEGER NOT NULL,
            member TEXT NOT NULL,PRIMARY KEY(run,part))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_context_windows(run TEXT NOT NULL,address TEXT NOT NULL,
            fingerprint TEXT NOT NULL,preceding TEXT,following_container TEXT,following_offset INTEGER,following_text TEXT,
            learned TEXT NOT NULL,mode TEXT NOT NULL,compared INTEGER NOT NULL,learned_applied INTEGER NOT NULL,
            PRIMARY KEY(run,address))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_recurrent_phrases(run TEXT NOT NULL,source TEXT NOT NULL,target TEXT NOT NULL,
            observations INTEGER NOT NULL,PRIMARY KEY(run,source,target))""")
        NexusProseTermEvidence.install(db)
        installHistory(db)
    }
    fun installHistory(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_context_history(run TEXT NOT NULL,address TEXT NOT NULL,
            ordinal INTEGER NOT NULL,preceding TEXT NOT NULL,source_digest TEXT NOT NULL,target_digest TEXT NOT NULL,
            PRIMARY KEY(run,address,ordinal))""")
    }
    /** The actual BookArchive spine, not central directory order. Existing
     * sealed source-part addresses are never silently moved. */
    fun bindSpine(db:SQLiteDatabase,run:String,spine:List<String>)=
        bindSpine(db,run,spine.size){spine[it]}
    /** Compare/insert ordered actual reader spine by ordinal. No complete
     * chapter-name List or set is needed for a giant reading edition. */
    fun bindSpine(db:SQLiteDatabase,run:String,count:Int,member:(Int)->String){
        require(count>0)
        db.beginTransactionNonExclusive()
        try{
            var found=0
            db.rawQuery("SELECT part,member FROM prose_spine_context WHERE run=? ORDER BY part",arrayOf(run)).use{r->
                while(r.moveToNext()){
                    if(Thread.currentThread().isInterrupted)throw InterruptedException()
                    check(found<count&&r.getInt(0)==found&&r.getString(1)==member(found)){"The actual source reading spine changed"}
                    found++
                }
            }
            if(found==0){
                db.compileStatement("INSERT INTO prose_spine_context(run,part,member) VALUES(?,?,?)").use{insert->
                    for(i in 0 until count){
                        if(Thread.currentThread().isInterrupted)throw InterruptedException()
                        insert.bindString(1,run);insert.bindLong(2,i.toLong());insert.bindString(3,member(i));insert.executeInsert()
                    }
                }
            }else check(found==count){"The actual source reading spine changed"}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun adjacentSpine(db:SQLiteDatabase,run:String,part:Int,member:String)=db.rawQuery(
        """SELECT 1 FROM prose_spine_context a JOIN prose_spine_context b ON b.run=a.run AND b.part=a.part-1
            WHERE a.run=? AND a.part=? AND a.member=?""",arrayOf(run,part.toString(),member)).use{it.moveToFirst()}

    /** Extract an exact following source fragment, bounded by the actual
     * tokenizer working budget. It is not a guessed semantic summary. */
    fun following(text:String,after:Int,container:String,fits:(String)->Boolean,stop:()->Boolean):Following?{
        if(after !in 0..text.length)return null
        var first=after
        while(first<text.length&&text[first].isWhitespace())first++
        if(first>=text.length)return null
        // Find a local sentence endpoint and probe growing exact Unicode
        // prefixes, not every character through the tokenizer. The window
        // is only contextual input; the complete original is still translated.
        var end=first;val positions=ArrayList<Int>(128);positions.add(first)
        while(end<text.length){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
            val cp=text.codePointAt(end);end+=Character.charCount(cp);positions.add(end)
            if(cp==0x3002||cp==0xff01||cp==0xff1f||cp==33||cp==63||cp==10||cp==13)break
            if(positions.size>1&&((positions.size-1) and (positions.size-2))==0&&
                !fits(text.substring(first,end)))break
        }
        var lo=1;var hi=positions.lastIndex;var accepted=0
        while(lo<=hi){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
            val mid=lo+(hi-lo)/2
            if(fits(text.substring(first,positions[mid]))){accepted=mid;lo=mid+1}else hi=mid-1
        }
        if(accepted<=0)return null
        val source=text.substring(first,positions[accepted])
        return Following(container,first,source).takeIf{it.original.isNotBlank()}
    }
    /** A recurrent short literal aligned phrase learned from genuine
     * prior distinct source occurrences. It is a soft candidate preference,
     * never an owner-approved glossary term or semantic name inference. */
    fun learned(db:SQLiteDatabase,run:String,source:String):List<Learned> = db.rawQuery("""
        SELECT a.source,a.target,a.observations FROM prose_recurrent_phrases a
        WHERE a.run=? AND a.observations>=2 AND instr(?,a.source)>0 AND NOT EXISTS(
          SELECT 1 FROM prose_recurrent_phrases b WHERE b.run=a.run AND b.source=a.source AND b.target<>a.target)
        ORDER BY length(a.source) DESC,a.observations DESC,a.source LIMIT 16""",arrayOf(run,source)).use{r->
        buildList{while(r.moveToNext())add(Learned(r.getString(0),r.getString(1),r.getInt(2)))}
    }
    /** Preserve old whole-occurrence recurrence and add newly derived
     * cross-context evidence only inside the same actual work/language.
     * Conflicting literal targets are kept ambiguous, never forced. */
    fun learned(db:SQLiteDatabase,run:String,source:String,language:String,stop:()->Boolean):List<Learned>{
        val previous=learned(db,run,source)
        val inferred=NexusProseTermEvidence.learned(db,run,language,source,stop)
        return (previous+inferred).groupBy{it.source}.values.mapNotNull{rows->
            if(rows.map{it.english}.distinct().size!=1)null
            else rows.firstOrNull{it.evidenceDigest!=null}?:rows.first()
        }.sortedWith(compareByDescending<Learned>{it.source.length}.thenByDescending{it.observations}.thenBy{it.source})
    }
    fun observe(db:SQLiteDatabase,run:String,original:String,english:String,language:String,origin:String,stop:()->Boolean){
        observe(db,run,original,english)
        NexusProseTermEvidence.observe(db,run,language,original,english,origin,stop)
    }
    fun observe(db:SQLiteDatabase,run:String,original:String,english:String){
        // Only a whole, short actual aligned source occurrence; no
        // unsupported phrase segmentation, lexical alignment or guessed names.
        if(original.codePointCount(0,original.length) !in 2..64||english.length !in 1..160||
            original.any{it in "。！？!?\n\r"}||!NexusTranslationQueue.hasCjk(original))return
        db.execSQL("INSERT INTO prose_recurrent_phrases(run,source,target,observations) VALUES(?,?,?,1) ON CONFLICT(run,source,target) DO UPDATE SET observations=observations+1",
            arrayOf(run,original,english))
    }
    fun retainWindow(db:SQLiteDatabase,run:String,address:String,window:Window,result:Pick){
        val learned=org.json.JSONArray(window.learned.map{hint->org.json.JSONObject().put("source",hint.source).put("english",hint.english)
            .put("observations",hint.observations).apply{
                if(hint.evidenceDigest!=null)put("mode",hint.mode).put("evidenceDigest",hint.evidenceDigest)
                    .put("contrastingContexts",hint.contrastingContexts)
            }})
        db.execSQL("""INSERT INTO prose_context_windows(run,address,fingerprint,preceding,following_container,following_offset,
            following_text,learned,mode,compared,learned_applied) VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
            arrayOf(run,address,window.fingerprint,window.prior?.key,window.following?.sourceContainer,window.following?.offset,
                window.following?.original,learned.toString(),result.contextMode,result.compared,result.learnedApplied))
        if(window.earlier.isNotEmpty())db.compileStatement("INSERT INTO prose_context_history VALUES(?,?,?,?,?,?)").use{q->
            q.bindString(1,run);q.bindString(2,address)
            for((i,prior) in window.history.withIndex()){
                q.bindLong(3,i.toLong());q.bindString(4,prior.key);q.bindString(5,NexusLorePolicy.digest(prior.original))
                q.bindString(6,NexusLorePolicy.digest(prior.english));q.executeInsert()
            }
        }
    }

    private data class Preceding(val part:Int,val member:String,val sequence:Int,val value:Prior)
    /** Follow the exact existing passage ancestry, including actual Reader
     * spine adjacency. A blank or unsupported boundary is a hard stop, not
     * permission to retrieve an unrelated distant paragraph. */
    private fun preceding(db:SQLiteDatabase, run:String, source:String, language:String, revision:String,
              part:Int, member:String, sequence:Int):Preceding? {
        if(!revision.contains("$MARKER:"))return null
        if(revision.contains(":epub-reading-order-")&&
            member.substringAfterLast('.').lowercase() !in setOf("xhtml","html","htm"))return null
        val beforePart=if(sequence>0)part else {
            if(part==0)return null
            val spine=revision.contains(EDITION_MARKER+":")&&revision.contains(":epub-reading-order-")&&adjacentSpine(db,run,part,member)
            val pages=revision.contains(EDITION_MARKER+":")&&revision.contains(":pdf-reflow-v5:")
            if(!revision.contains(":utf8-ranges-v5:")&&!spine&&!pages)return null
            part-1
        }
        val beforeSequence=if(sequence>0)sequence-1 else db.rawQuery(
            "SELECT count FROM prose_parts WHERE run=? AND part=?",arrayOf(run,beforePart.toString())
        ).use { c->
            check(c.moveToFirst()){"Previous paragraph evidence unavailable."}
            c.getInt(0)-1
        }
        if(beforeSequence<0)return null
        return db.rawQuery("""SELECT member,address,original,english FROM prose_segments
            WHERE run=? AND part=? AND sequence=?""",arrayOf(run,beforePart.toString(),beforeSequence.toString())).use { c->
            check(c.moveToFirst()){"Previous passage unavailable."}
            val previous=Prior(c.getString(1),c.getString(2),c.getString(3))
            check((beforePart!=part || c.getString(0)==member) && previous.english.isNotBlank() &&
                NexusProseReview.address(source,language,beforePart,c.getString(0),beforeSequence,previous.original)==previous.key)
            Preceding(beforePart,c.getString(0),beforeSequence,previous)
        }
    }
    fun prior(db:SQLiteDatabase,run:String,source:String,language:String,revision:String,
              part:Int,member:String,sequence:Int):Prior?=
        preceding(db,run,source,language,revision,part,member,sequence)?.value

    /** Walk the real preceding source occurrences until the actual native
     * source/target context admits no further adjacent span. Do not cap the
     * document's passage count or manufacture a narrative summary. The
     * immediate predecessor is retained for the established fallback. */
    fun priorHistory(db:SQLiteDatabase,run:String,source:String,language:String,revision:String,
                     part:Int,member:String,sequence:Int,stop:()->Boolean,
                     fits:(List<Prior>)->Boolean):List<Prior>{
        var cursor=preceding(db,run,source,language,revision,part,member,sequence)?:return emptyList()
        val recent=ArrayList<Prior>();recent.add(cursor.value)
        while(true){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException("Prose context paused")
            val older=preceding(db,run,source,language,revision,cursor.part,cursor.member,cursor.sequence)?:break
            check(older.part<cursor.part||older.part==cursor.part&&older.sequence<cursor.sequence)
            val proposed=(recent+older.value).asReversed()
            if(!fits(proposed))break
            recent.add(older.value);cursor=older
        }
        return recent.asReversed().toList()
    }

    fun evidence(db:SQLiteDatabase, run:String, address:String, prior:Prior?):Evidence? =
        db.rawQuery("SELECT preceding,fingerprint,compared FROM prose_context WHERE run=? AND address=?",
            arrayOf(run,address)).use { row->
            if(!row.moveToFirst())return@use null
            check(prior!=null && row.getString(0)==prior.key && row.getString(1)==prior.fingerprint &&
                row.getInt(2) in 2..4){"The surrounding passage changed. Reopen this draft."}
            Evidence(prior,row.getInt(2))
        }

    /** Log P(current wording and its EOS | exact source pair, known English
     * prefix). Decoder row i predicts token i+1. Do not score the supplied
     * prefix, the decoder start marker, or a stale padded tail. */
    fun score(logits:FloatBuffer, vocabulary:Int, prefixLength:Int, next:List<Long>,
              stop:()->Boolean,followingSource:Boolean=false):Double? {
        if(prefixLength<1 || next.size<(if(followingSource)1 else 2) || vocabulary !in 1..500_000)return null
        val rows=prefixLength.toLong()+next.size-(if(followingSource)0 else 1)
        if(rows*vocabulary!=logits.limit().toLong())return null
        var sum=0.0
        for((index,id) in next.withIndex()){
            if(Thread.currentThread().isInterrupted || (index%16==0 && stop()))throw InterruptedException()
            if(id<0 || id>=vocabulary.toLong())return null
            val first=(prefixLength-1+index)*vocabulary
            val chosen=logits.get(first+id.toInt()).toDouble()
            if(!chosen.isFinite())return null
            var peak=chosen
            for(i in 0 until vocabulary)peak=maxOf(peak,logits.get(first+i).toDouble())
            if(!peak.isFinite())return null
            var partition=0.0
            for(i in 0 until vocabulary)partition+=kotlin.math.exp(logits.get(first+i).toDouble()-peak)
            if(!partition.isFinite() || partition<1.0)return null
            sum+=chosen-peak-kotlin.math.ln(partition)
        }
        return sum/next.size
    }

    /** All surviving alternatives must share the same comparison. A missing
     * row or a decoder exporting last-step logits only retains standalone order. */
    fun select(original:String,terms:Map<String,String>,ordered:List<Candidate>,
               admissible:(String)->Boolean={true},compare:(List<Candidate>)->List<Double>?):Pick {
        require(ordered.size in 1..4 && ordered.all{it.rank.isFinite()})
        val eligible=ordered.filter { choice->
            choice.english.isNotBlank() && choice.english!=original.trim() &&
                choice.english.none { it.isISOControl() } && admissible(choice.english) &&
                try { NexusLorePolicy.checked(original,choice.english,terms);true }
                catch(_:IllegalArgumentException){false}
        }.distinctBy{it.english}
        if(eligible.isEmpty())throw NexusProseWording.Missing(ordered.first().english)
        if(eligible.size==1)return Pick(eligible.first().english)
        val scores=compare(eligible)
        if(scores==null || scores.size!=eligible.size || !scores.all(Double::isFinite))
            return Pick(eligible.first().english)
        // Equal evidence from standalone and contextual sequence likelihood;
        // preserve the original deterministic beam order for ties.
        val best=eligible.indices.maxBy { eligible[it].rank+scores[it] }
        return Pick(eligible[best].english,eligible.size)
    }
}
