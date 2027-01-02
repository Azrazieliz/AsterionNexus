package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import java.security.MessageDigest

/** Edition-local, exact bilingual occurrence evidence.
 *
 * The native translator's completed sentences are observations, not approved
 * lexical alignments. A recurring phrase pair is only a soft consistency
 * candidate after several distinct source contexts, exact target continuity,
 * contrary-context search and negative controls. It never enters the owner
 * glossary or another work's learning as a fact about an entity.
 */
internal object NexusProseTermEvidence {
    private val wordPattern=Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*")
    private data class Word(val value:String,val start:Int,val end:Int)
    private fun words(text:String)=wordPattern.findAll(text).map{Word(it.value,it.range.first,it.range.last+1)}.toList()
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException("Prose terminology paused")}
    /** Completed context-conditioned output may guide reading continuity, but
     * is not a new independent observation of a term it was prompted to use.
     * Retain original provenance; only independently decoded original
     * passages or explicit wording can establish new positive support. */
    private const val independent = "('native-direct','owner-wording','approved-exact-term')"
    fun directOrigin(mode:String?,learnedApplied:Int,owner:Boolean,approved:Boolean)=when{
        owner->"owner-wording"
        approved->"approved-exact-term"
        mode=="standalone"&&learnedApplied==0->"native-direct"
        else->"context-dependent"
    }
    private val sourceScripts=setOf(Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA,Character.UnicodeScript.HANGUL)
    private val sourceMarks=setOf(0x30fc,0x3005,0x309d,0x309e,0x30fd,0x30fe)
    private fun sourceUnit(code:Int)=Character.UnicodeScript.of(code) in sourceScripts||code in sourceMarks
    /** Two-codepoint retrieval anchors only. Learned source fragments are
     * the actual maximal recurrent extent, not restricted to two letters. */
    private fun sourceAnchors(text:String):Set<String>{
        val result=linkedSetOf<String>();var before=-1;var i=0
        while(i<text.length){
            val cp=text.codePointAt(i);val end=i+Character.charCount(cp)
            if(sourceUnit(cp)){
                if(before>=0)result.add(text.substring(before,end))
                before=i
            }else before=-1
            i=end
        }
        return result
    }
    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_term_contexts(
            id INTEGER PRIMARY KEY,run TEXT NOT NULL,language TEXT NOT NULL,source_hash TEXT NOT NULL,target_hash TEXT NOT NULL,
            source TEXT NOT NULL,target TEXT NOT NULL,origin TEXT NOT NULL,
            UNIQUE(run,language,source_hash,target_hash))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_term_source_anchors(run TEXT NOT NULL,language TEXT NOT NULL,
            anchor TEXT NOT NULL,context INTEGER NOT NULL,PRIMARY KEY(run,language,anchor,context))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_term_target_anchors(run TEXT NOT NULL,language TEXT NOT NULL,
            anchor TEXT NOT NULL,context INTEGER NOT NULL,PRIMARY KEY(run,language,anchor,context))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_term_distinct_sources(run TEXT NOT NULL,language TEXT NOT NULL,
            source_hash TEXT NOT NULL,PRIMARY KEY(run,language,source_hash))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_term_totals(run TEXT NOT NULL,language TEXT NOT NULL,
            distinct_sources INTEGER NOT NULL,PRIMARY KEY(run,language))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_term_backfill(run TEXT NOT NULL,language TEXT NOT NULL,
            part INTEGER NOT NULL,sequence INTEGER NOT NULL,PRIMARY KEY(run,language))""")
        installIndependentEvidence(db)
    }
    /** Existing retained passages are not changed. Restart ONLY the derived
     * evidence cursor; old records with no exact direct-decode witness remain
     * historical observations rather than new independent positives. */
    fun installIndependentEvidence(db:SQLiteDatabase){
        db.execSQL("""CREATE INDEX IF NOT EXISTS prose_term_independent ON
            prose_term_contexts(run,language,source_hash) WHERE origin IN $independent""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_term_independent_sources(
            run TEXT NOT NULL,language TEXT NOT NULL,source_hash TEXT NOT NULL,
            PRIMARY KEY(run,language,source_hash))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_term_independent_totals(
            run TEXT NOT NULL,language TEXT NOT NULL,distinct_sources INTEGER NOT NULL,
            PRIMARY KEY(run,language))""")
    }
    fun migrateIndependentEvidence(db:SQLiteDatabase){
        installIndependentEvidence(db)
        db.execSQL("""INSERT OR IGNORE INTO prose_term_independent_sources
            SELECT DISTINCT run,language,source_hash FROM prose_term_contexts WHERE origin IN $independent""")
        db.execSQL("""INSERT OR REPLACE INTO prose_term_independent_totals
            SELECT run,language,COUNT(*) FROM prose_term_independent_sources GROUP BY run,language""")
        db.execSQL("DELETE FROM prose_term_backfill")
    }
    /** Only a newly completed exact occurrence reaches this transaction.
     * Identical source/target copies cannot multiply distinct-context evidence;
     * different target wording for an identical source is retained to oppose
     * an otherwise misleading recurrence. */
    fun observe(db:SQLiteDatabase,run:String,language:String,source:String,target:String,origin:String,stop:()->Boolean){
        active(stop);require(db.inTransaction()&&language in setOf("ja","ko","zh"))
        require(origin in setOf("native-complete","owner-wording","approved-exact-term","retained-complete","native-direct","context-dependent"))
        val anchors=sourceAnchors(source);val targetWords=words(target)
        if(anchors.isEmpty()||targetWords.isEmpty())return
        val sourceHash=NexusLorePolicy.digest(source);val targetHash=NexusLorePolicy.digest(target)
        val id=db.compileStatement("""INSERT OR IGNORE INTO prose_term_contexts(run,language,source_hash,target_hash,source,target,origin)
            VALUES(?,?,?,?,?,?,?)""").use{q->
            listOf(run,language,sourceHash,targetHash,source,target,origin).forEachIndexed{i,value->q.bindString(i+1,value)}
            q.executeInsert()
        }
        if(origin in setOf("native-direct","owner-wording","approved-exact-term")){
            val first=db.compileStatement("INSERT OR IGNORE INTO prose_term_independent_sources VALUES(?,?,?)").use{q->
                q.bindString(1,run);q.bindString(2,language);q.bindString(3,sourceHash);q.executeInsert()
            }
            if(first>=0)db.execSQL("""INSERT INTO prose_term_independent_totals VALUES(?,?,1)
                ON CONFLICT(run,language) DO UPDATE SET distinct_sources=distinct_sources+1""",arrayOf(run,language))
        }
        if(id<0){
            // Exact repeated data does not contribute another sample. An
            // independently decoded or explicitly corrected receipt can
            // strengthen its provenance, never silently weaken it.
            if(origin in setOf("native-direct","owner-wording","approved-exact-term"))
                db.execSQL("""UPDATE prose_term_contexts SET origin=?
                    WHERE run=? AND language=? AND source_hash=? AND target_hash=?
                      AND (origin NOT IN $independent OR
                           (?='owner-wording' AND origin<>'owner-wording') OR
                           (?='approved-exact-term' AND origin='native-direct'))""",
                    arrayOf(origin,run,language,sourceHash,targetHash,origin,origin))
            return
        }
        val distinct=db.compileStatement("INSERT OR IGNORE INTO prose_term_distinct_sources VALUES(?,?,?)").use{q->
            q.bindString(1,run);q.bindString(2,language);q.bindString(3,sourceHash);q.executeInsert()
        }
        if(distinct>=0)db.execSQL("""INSERT INTO prose_term_totals VALUES(?,?,1)
            ON CONFLICT(run,language) DO UPDATE SET distinct_sources=distinct_sources+1""",arrayOf(run,language))
        fun index(table:String,values:Set<String>){
            db.compileStatement("INSERT INTO "+table+" VALUES(?,?,?,?)").use{q->
                q.bindString(1,run);q.bindString(2,language);q.bindLong(4,id)
                for(value in values){active(stop);q.bindString(3,value);q.executeInsert()}
            }
        }
        index("prose_term_source_anchors",anchors)
        index("prose_term_target_anchors",targetWords.mapTo(linkedSetOf()){it.value})
    }
    /** Existing ordinary exact passage receipts are admissible after
     * source/revision fencing by Recorder. Resume a finite work slice of
     * historical contexts; never recount a duplicate or claim historical
     * owner approval where its authority was not retained here. */
    fun backfill(db:SQLiteDatabase,run:String,language:String,stop:()->Boolean){
        active(stop);require(db.inTransaction())
        val cursor=db.rawQuery("SELECT part,sequence FROM prose_term_backfill WHERE run=? AND language=?",
            arrayOf(run,language)).use{if(it.moveToFirst())it.getInt(0) to it.getInt(1) else -1 to -1}
        var last=cursor
        db.rawQuery("""SELECT p.part,p.sequence,p.original,p.english,w.mode,w.learned_applied
            FROM prose_segments p LEFT JOIN prose_context_windows w ON w.run=p.run AND w.address=p.address
            WHERE p.run=? AND (p.part>? OR (p.part=? AND p.sequence>?))
            ORDER BY p.part,p.sequence LIMIT 64""",arrayOf(run,cursor.first.toString(),cursor.first.toString(),cursor.second.toString())).use{rows->
            while(rows.moveToNext()){
                active(stop)
                val origin=if(!rows.isNull(4)&&rows.getString(4)=="standalone"&&rows.getInt(5)==0)
                    "native-direct" else "retained-complete"
                observe(db,run,language,rows.getString(2),rows.getString(3),origin,stop)
                last=rows.getInt(0) to rows.getInt(1)
            }
        }
        if(last!=cursor)db.execSQL("INSERT OR REPLACE INTO prose_term_backfill VALUES(?,?,?,?)",
            arrayOf(run,language,last.first,last.second))
    }
    private fun uniqueAt(text:String,literal:String):Int{
        val at=text.indexOf(literal)
        return if(at<0||text.indexOf(literal,at+1)>=0)-1 else at
    }
    private data class Candidate(val source:String,val english:String,val firstWord:String,val support:Int)
    private fun forSource(db:SQLiteDatabase,run:String,language:String,anchor:String)=db.rawQuery(
        """SELECT c.source_hash,c.target_hash,c.source,c.target,c.origin FROM prose_term_source_anchors a
            JOIN prose_term_contexts c ON c.id=a.context AND c.run=a.run AND c.language=a.language
            WHERE a.run=? AND a.language=? AND a.anchor=? AND c.origin IN $independent
            ORDER BY c.source_hash,c.target_hash""",arrayOf(run,language,anchor))
    private fun derive(db:SQLiteDatabase,run:String,language:String,current:String,anchor:String,
                       total:Int,stop:()->Boolean):List<Candidate>{
        val at=uniqueAt(current,anchor);if(at<0)return emptyList()
        var left=at;var right=at+anchor.length
        while(left>0){val cp=current.codePointBefore(left);if(!sourceUnit(cp))break;left-=Character.charCount(cp)}
        while(right<current.length){val cp=current.codePointAt(right);if(!sourceUnit(cp))break;right+=Character.charCount(cp)}
        var firstTarget="";var firstWords=emptyList<Word>();var lengths=IntArray(0)
        var lastSource:String?=null;var distinct=0
        forSource(db,run,language,anchor).use{rows->
            while(rows.moveToNext()){
                active(stop)
                val sourceHash=rows.getString(0);val source=rows.getString(2);val target=rows.getString(3)
                // A repeated anchor within a context has no independent
                // unique correspondence. Do not choose an arbitrary occurrence.
                val before=uniqueAt(source,anchor);if(before<0)return emptyList()
                var a=at;var b=before
                while(a>left&&b>0){
                    val x=current.codePointBefore(a);val y=source.codePointBefore(b)
                    if(x!=y)break
                    a-=Character.charCount(x);b-=Character.charCount(y)
                }
                left=a
                a=at+anchor.length;b=before+anchor.length
                while(a<right&&b<source.length){
                    val x=current.codePointAt(a);val y=source.codePointAt(b)
                    if(x!=y)break
                    a+=Character.charCount(x);b+=Character.charCount(y)
                }
                right=a
                if(sourceHash!=lastSource){distinct++;lastSource=sourceHash}
                val nextWords=words(target);if(nextWords.isEmpty())return emptyList()
                if(firstWords.isEmpty()){
                    firstTarget=target;firstWords=nextWords
                    lengths=IntArray(firstWords.size){firstWords.size-it}
                }else{
                    // Maximum exact contiguous target words beginning at
                    // each first-context offset. Intersect across ALL previous
                    // distinct source/target contexts, including contradictions.
                    var below=IntArray(nextWords.size+1)
                    var row=IntArray(nextWords.size+1)
                    for(i in firstWords.indices.reversed()){
                        if(i%64==0)active(stop)
                        var best=0
                        for(j in nextWords.indices.reversed()){
                            row[j]=if(firstWords[i].value==nextWords[j].value)below[j+1]+1 else 0
                            best=maxOf(best,row[j])
                        }
                        lengths[i]=minOf(lengths[i],best)
                        val old=below;below=row;row=old
                    }
                    if(lengths.none{it>0})return emptyList()
                }
            }
        }
        // Three genuinely distinct originals, plus at least two distinct
        // observed non-supporting originals. Negative target controls below
        // additionally prove these are not a corpus-wide generic phrase.
        if(distinct<3||total-distinct<2)return emptyList()
        val fragment=current.substring(left,right)
        val found=ArrayList<Candidate>()
        for(i in lengths.indices){
            val n=lengths[i];if(n<=0)continue
            // Retain only maximal shared target word ranges.
            if((0 until i).any{j->lengths[j]>0&&j+lengths[j]>=i+n})continue
            val phrase=firstTarget.substring(firstWords[i].start,firstWords[i+n-1].end)
            if(phrase.isNotBlank()&&phrase.length<=512)
                found.add(Candidate(fragment,phrase,firstWords[i].value,distinct))
        }
        return found.distinctBy{it.source to it.english}
    }
    /** Independent exact source/target occurrence checks. Intersecting
     * token sequences alone is not lexical alignment; both positive literal
     * support and actual target-negative contexts are required. */
    private fun qualify(db:SQLiteDatabase,run:String,language:String,anchor:String,candidate:Candidate,
                        total:Int,stop:()->Boolean):NexusProseContext.Learned?{
        val pattern=try{NexusLorePolicy.targetPattern(candidate.english)}catch(_:IllegalArgumentException){return null}
        val digest=MessageDigest.getInstance("SHA-256")
        fun record(value:String){
            val b=value.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(8).putLong(b.size.toLong()).array());digest.update(b)
        }
        listOf(run,language,candidate.source,candidate.english,total.toString()).forEach(::record)
        var seen:String?=null;var support=0
        forSource(db,run,language,anchor).use{rows->
            while(rows.moveToNext()){
                active(stop)
                val sh=rows.getString(0);val source=rows.getString(2);val target=rows.getString(3)
                if(!source.contains(candidate.source)||!pattern.containsMatchIn(target))return null
                if(sh!=seen){support++;seen=sh}
                record(sh);record(rows.getString(1));record(rows.getString(4))
            }
        }
        if(support!=candidate.support||support<3||total-support<2)return null
        // The complete target-word anchor roster is local and indexed.
        // Any independently observed target phrase without the candidate
        // source literal disproves this exclusive correspondence. No
        // truncated positive/negative roster can certify a phrase.
        db.rawQuery("""SELECT c.target FROM prose_term_target_anchors a
            JOIN prose_term_contexts c ON c.id=a.context AND c.run=a.run AND c.language=a.language
            WHERE a.run=? AND a.language=? AND a.anchor=? AND c.origin IN $independent
              AND instr(c.source,?)=0 AND instr(c.target,?)>0""",
            arrayOf(run,language,candidate.firstWord,candidate.source,candidate.english)).use{rows->
            while(rows.moveToNext()){
                active(stop)
                if(pattern.containsMatchIn(rows.getString(0)))return null
            }
        }
        record(support.toString());record("no-observed-exclusive-target-conflict");record((total-support).toString())
        val proof=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
        return NexusProseContext.Learned(candidate.source,candidate.english,support,
            "cross-context-exclusive-literal",proof,total-support)
    }
    fun learned(db:SQLiteDatabase,run:String,language:String,source:String,stop:()->Boolean):List<NexusProseContext.Learned>{
        active(stop)
        val total=db.rawQuery("SELECT distinct_sources FROM prose_term_independent_totals WHERE run=? AND language=?",
            arrayOf(run,language)).use{if(it.moveToFirst())it.getInt(0)else 0}
        if(total<5)return emptyList()
        val result=LinkedHashMap<Pair<String,String>,NexusProseContext.Learned>()
        for(anchor in sourceAnchors(source)){
            active(stop)
            // Overlapping anchors can supply contradictory alignments.
            // Do not permanently skip them or truncate historical evidence.
            val candidates=derive(db,run,language,source,anchor,total,stop)
            val qualified=candidates.mapNotNull{qualify(db,run,language,anchor,it,total,stop)}
            // Multiple compatible target fragments are ambiguous alignment;
            // do not pick one by lexical order or apparent name spelling.
            if(qualified.size==1){
                val value=qualified.single();result[value.source to value.english]=value
            }
        }
        return result.values.groupBy{it.source}.values.mapNotNull{values->values.singleOrNull()}
            .sortedWith(compareByDescending<NexusProseContext.Learned>{it.source.length}.thenByDescending{it.observations}.thenBy{it.source})
    }
}
