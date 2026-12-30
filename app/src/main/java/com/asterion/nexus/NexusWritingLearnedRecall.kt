package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import kotlin.math.*

/** A second, acquired continuity route when the parser cannot resolve a
 * relationship or the vocabulary changed. Each vector is the actual signed
 * Writer encoder's contextual activation over a complete exact passage,
 * never an assumed claim or a learned owner preference. It can rank source
 * passages across different surface wording, not establish story truth.
 * Actual selected literal bytes still enter the ordinary writing capture. */
internal class NexusWritingLearnedRecall(
    private val context:Context, private val base:File, private val pin:NexusPrivateReviewSource.Binding,
    private val native:NativePackage, private val signal:CancellationSignal, private val available:()->Long
) {
    companion object {
        const val POLICY="acquired-context-contrast/1"
        const val SPAN_POLICY="acquired-context-span/2"
        const val RANGED_POLICY="acquired-context-span/3"
        internal data class Focus(val start:Int,val end:Int,val sha:String,val blank:Boolean=false){
            init{require(start>=0&&end>start&&sha.matches(Regex("[0-9a-f]{64}")))}
            fun wire()=JSONObject().put("startByte",start).put("endByte",end).put("sha256",sha)
            fun state()=wire().apply{if(blank)put("blank",true)}
            fun verify(text:String){
                val raw=NexusCorpusProtocol.utf8(text);require(end<=raw.size)
                val piece=raw.copyOfRange(start,end);val literal=String(piece,Charsets.UTF_8)
                require(NexusCorpusProtocol.utf8(literal).contentEquals(piece)&&NexusCorpusProtocol.digest(literal)==sha&&literal.isBlank()==blank)
            }
            companion object {fun read(value:JSONObject)=Focus(value.getInt("startByte"),value.getInt("endByte"),value.getString("sha256"),value.optBoolean("blank"))}
        }
        internal data class Match(val scores:Map<Int,Double>,val focus:Map<Int,Focus>)
        internal data class Region(val start:Int,val end:Int,val text:String)
        /** Nonoverlapping Unicode byte ranges. Favor a sentence edge within
         * the latter half of the device-sized aperture, never discard text. */
        internal fun region(raw:ByteArray,start:Int,capacity:Int):Region{
            require(start in raw.indices&&capacity>=4&&(raw[start].toInt() and 0xc0)!=0x80)
            var end=minOf(raw.size,start+minOf(capacity,raw.size-start))
            while(end<raw.size&&(raw[end].toInt() and 0xc0)==0x80)end--
            require(end>start)
            val text=String(raw,start,end-start,Charsets.UTF_8)
            require(NexusCorpusProtocol.utf8(text).contentEquals(raw.copyOfRange(start,end)))
            if(end<raw.size){
                var pos=0;var boundary=0
                while(pos<text.length){val cp=text.codePointAt(pos);pos+=Character.charCount(cp)
                    if(pos>=text.length/2&&cp in setOf(46,33,63,10,0x3002,0xff01,0xff1f))boundary=pos}
                if(boundary>0){val piece=text.substring(0,boundary);return Region(start,start+NexusCorpusProtocol.utf8(piece).size,piece)}
            }
            return Region(start,end,text)
        }
        private fun similarity(query:Vector,candidate:Vector):Double?{
            val content=cosine(query.content,candidate.content)?:return null
            val change=cosine(query.transition,candidate.transition)
            return if(change==null)content else .8*content+.2*change
        }
        /** Contrast exact local states rather than dilute a crucial detail
         * through a whole-scene average. Multiple query contexts may find
         * different source states. Uniform acquired activations abstain. */
        internal fun rankRegions(queries:List<Vector>,windows:Map<Int,List<Pair<Focus,Vector>>>):Match{
            val scores=linkedMapOf<Int,Double>();val anchors=linkedMapOf<Int,Focus>()
            for(query in queries){
                val cohort=windows.mapNotNull{(section,rows)->rows.mapNotNull{(f,v)->similarity(query,v)?.let{Triple(section,f,it)}}
                    .maxWithOrNull(compareBy<Triple<Int,Focus,Double>>{it.third}.thenByDescending{it.second.start})}
                contrast(cohort,scores,anchors)
            }
            return Match(scores,anchors)
        }
        private fun contrast(cohort:List<Triple<Int,Focus,Double>>,scores:MutableMap<Int,Double>,anchors:MutableMap<Int,Focus>){
            if(cohort.size<2)return
            val ordered=cohort.map{it.third}.sorted();val k=ordered.size/2
            val median=if(ordered.size%2==0)(ordered[k-1]+ordered[k])/2 else ordered[k]
            if(ordered.last()-median<=1e-9)return
            for((section,focus,score) in cohort){
                if(score<=0||score-median<=1e-9)continue
                val margin=((score-median)/(1-median).coerceAtLeast(1e-9)).coerceIn(0.0,1.0)
                if(margin>(scores[section]?:0.0)){scores[section]=margin;anchors[section]=focus}
            }
        }
        internal data class Vector(val content:DoubleArray,val transition:DoubleArray,val executedRows:Int=0,val admittedRows:Int=0){
            val bytes get()=16L*content.size+256
            init{require(content.isNotEmpty()&&transition.size==content.size&&content.all(Double::isFinite)&&transition.all(Double::isFinite)&&
                executedRows>=0&&admittedRows>=executedRows)}
        }
        private fun cosine(a:DoubleArray,b:DoubleArray):Double?{
            if(a.size!=b.size)return null
            var xy=0.0;var xx=0.0;var yy=0.0
            for(i in a.indices){xy+=a[i]*b[i];xx+=a[i]*a[i];yy+=b[i]*b[i]}
            if(xx<=1e-20||yy<=1e-20)return null
            return (xy/sqrt(xx*yy)).coerceIn(-1.0,1.0).takeIf(Double::isFinite)
        }
        /** Contrast to the actual in-manuscript cohort, not a population
         * threshold. Uniform/near-identical representations abstain. A
         * candidate's direction contributes less than contextual content;
         * the result remains retrieval evidence only, not entailment. */
        internal fun rank(query:Vector,candidates:Map<Int,Vector>):Map<Int,Double>{
            val scores=candidates.mapNotNull{(section,vector)->
                val content=cosine(query.content,vector.content)?:return@mapNotNull null
                val direction=cosine(query.transition,vector.transition)
                section to if(direction==null)content else .8*content+.2*direction
            }
            return rankScores(scores)
        }
        private fun rankScores(scores:List<Pair<Int,Double>>):Map<Int,Double>{
            if(scores.size<2)return emptyMap()
            val ordered=scores.map{it.second}.sorted();val middle=ordered.size/2
            val median=if(ordered.size%2==0)(ordered[middle-1]+ordered[middle])/2 else ordered[middle]
            if(ordered.last()-median<=1e-9)return emptyMap()
            return scores.mapNotNull{(section,score)->
                val margin=score-median
                if(margin<=1e-9||score<=0.0)null else section to (margin/(1-median).coerceAtLeast(1e-9)).coerceIn(0.0,1.0)
            }.toMap()
        }
    }
    private val p=NexusCorpusProtocol
    private val directory=File(base,"acquired-context-recall").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdir()))
    }
    private val retained=LinkedHashMap<String,Vector>(16,.75f,true)
    private var held=0L
    private val rejected=hashSetOf<String>()
    private var closure:String?=null
    private var methodUnavailable=false

    private fun manifestClosure():String{
        closure?.let{return it}
        signal.throwIfCanceled()
        val actual=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
            .put("namespace",pin.namespace).put("revision",pin.revision).toString()))
        require(actual.getBoolean("complete")&&actual.getString("profile")=="E07")
        return actual.getJSONObject("exports").getJSONObject("produce/document").getString("closureHash")
            .also{require(p.sha.matches(it));closure=it}
    }
    private fun parse(value:JSONObject,sha:String):Vector?{
        require(value.getString("schema")=="asterion.writing-context-representation/1"&&
            value.getString("namespace")==pin.namespace&&value.getString("revision")==pin.revision&&
            value.getString("encoderClosure")==manifestClosure()&&value.getString("literalSha256")==sha&&
            value.getBoolean("acquiredContextActivations")&&!value.getBoolean("semanticIdentityEstablished")&&
            !value.getBoolean("independentAcceptance")&&!value.getBoolean("canonicalWrite"))
        val n=value.getInt("width");val count=value.getInt("tokenCount")
        require(n>=2&&count>=3&&value.getInt("observedTokens")==count-2&&
            value.getInt("executedEncoderRows") in count..value.getInt("admittedEncoderRows"))
        if(!value.getBoolean("usable"))return null
        fun vector(name:String):DoubleArray{
            val rows=value.getJSONArray(name);require(rows.length()==n)
            return DoubleArray(n){rows.getDouble(it).also{v->require(v.isFinite())}}
        }
        return Vector(vector("content"),vector("transition"),value.getInt("executedEncoderRows"),value.getInt("admittedEncoderRows"))
    }
    private fun resize(grant:Long){
        val cursor=retained.entries.iterator()
        while(held>grant&&cursor.hasNext()){held-=cursor.next().value.bytes;cursor.remove()}
    }
    private fun memo(sha:String,value:Vector):Vector{
        val grant=(available()/24).coerceAtLeast(0L)
        resize(grant)
        if(value.bytes<=grant){
            retained.remove(sha)?.let{held-=it.bytes}
            resize(grant-value.bytes);retained[sha]=value;held+=value.bytes
        }
        return value
    }
    private fun path(sha:String):AtomicFile{
        require(p.sha.matches(sha))
        require(p.sha.matches(pin.sha))
        return AtomicFile(File(directory,pin.sha+"-"+sha+".latent"))
    }
    private fun maximum()=(available()/32).coerceIn(1,Int.MAX_VALUE.toLong())
    private fun cached(sha:String):Vector?{
        signal.throwIfCanceled()
        if(sha in rejected)return null
        retained[sha]?.let{return it}
        val file=path(sha)
        val legacy=AtomicFile(File(directory,sha+".latent"))
        val raw=try{NexusPhoneReview.load(file,maximumBytes=maximum(),checkCapacity=true)
            ?:NexusPhoneReview.load(legacy,maximumBytes=maximum(),checkCapacity=true)}
            catch(stop:OperationCanceledException){throw stop}
            catch(_:NexusResidentBudget.MemoryPressure){signal.throwIfCanceled();return null}
            catch(_:Exception){signal.throwIfCanceled();rejected.add(sha);return null}
            ?:return null
        return try{
            // A legacy source-only pathname may belong to a different
            // signed Writer. Leave it intact; a new edition has not yet
            // acquired this exact activation.
            if(raw.getString("producer")!=pin.sha)return null
            val actual=raw.getJSONObject("activation")
            require(p.digest(actual)==raw.getString("digest"))
            parse(actual,sha)?.let{vector->
                if(!file.baseFile.isFile){
                    val bytes=p.utf8(p.canonical(raw)).size
                    if(bytes.toLong()<=maximum()&&NexusPhoneBudget.spendable(directory)>=bytes+8192L)
                        try{NexusPhoneReview.save(file,raw,maximumBytes=maximum().toInt())}
                        catch(stop:OperationCanceledException){throw stop}catch(_:Exception){signal.throwIfCanceled()}
                }
                memo(sha,vector)
            }
        }catch(stop:OperationCanceledException){throw stop}catch(_:Exception){signal.throwIfCanceled();rejected.add(sha);null}
    }
    private fun acquire(literal:String,sha:String,persist:Boolean,retriable:Boolean=false):Vector?{
        signal.throwIfCanceled()
        if(methodUnavailable||literal.isEmpty()||p.digest(literal)!=sha)return null
        // Ordinary native work/memory grants still govern the invocation.
        // Never truncate a long source to make a complete-source claim.
        if(p.utf8(literal).size.toLong()>maximum())return null
        return try{
            NexusPhoneBudget.ready(context,signal)
            val receipt=JSONObject(native.request(JSONObject().put("method","nativeWritingRepresentation")
                .put("expected",pin.revision).put("literal",literal).put("literalSha256",sha).toString()))
            signal.throwIfCanceled()
            val vector=parse(receipt,sha)?:return null
            if(persist){
                rejected.remove(sha)
                val row=JSONObject().put("producer",pin.sha).put("digest",p.digest(receipt)).put("activation",receipt)
                val bytes=p.utf8(p.canonical(row)).size
                if(bytes.toLong()<=maximum()&&NexusPhoneBudget.spendable(directory)>=bytes+8192L)
                    NexusPhoneReview.save(path(sha),row,maximumBytes=maximum().toInt())
                memo(sha,vector)
            }else vector
        }catch(stop:OperationCanceledException){throw stop}catch(e:Exception){
            signal.throwIfCanceled()
            // An older native serving interface may not expose the optional
            // representation. Continue lexical/typed recall in that case.
            if(e.message.orEmpty().contains("unknown method",true)||e.message.orEmpty().contains("unsupported",true))methodUnavailable=true
            if(persist&&!retriable)rejected.add(sha);null
        }
    }

    /** At most one newly encoded earlier passage per actual continuation.
     * Each subsequent section contributes another exact source instead of
     * re-running the encoder on the whole preceding manuscript. A reopened
     * project reads compact local activations; no semantic rescans occur.
     * Lack of grant or uncertain latent comparisons does not stop writing. */
    fun evidence(query:String,candidates:List<NexusWritingMemory.Passage>,typed:Map<Int,Map<String,Double>>,
                 literal:(NexusWritingMemory.Passage)->String):Map<Int,Double>{
        if(candidates.size<2||query.isBlank()||methodUnavailable)return emptyMap()
        val probe=acquire(query,p.digest(query),persist=false)?:return emptyMap()
        val scores=ArrayList<Pair<Int,Double>>();val missing=ArrayList<NexusWritingMemory.Passage>()
        for(passage in candidates){
            signal.throwIfCanceled()
            val value=cached(passage.sha)
            if(value==null){if(passage.sha !in rejected)missing.add(passage);continue}
            similarity(probe,value)?.let{scores.add(passage.section to it)}
        }
        val next=missing.maxWithOrNull(compareBy<NexusWritingMemory.Passage>{
            // Existing typed/lexical relevance orders *measurement* only.
            // A learned contrast can subsequently retrieve unrelated
            // wording, without manufacturing a semantic label.
            typed[it.section].orEmpty().values.sum()+it.profile.frequencies.values.sum().toDouble()
        }.thenBy{it.section})
        if(next!=null){
            val value=try{acquire(literal(next),next.sha,persist=true)}
                catch(stop:OperationCanceledException){throw stop}catch(_:Exception){signal.throwIfCanceled();null}
            value?.let{similarity(probe,it)}?.let{scores.add(next.section to it)}
        }
        return rankScores(scores)
    }
    private fun frontier(passage:NexusWritingMemory.Passage)=AtomicFile(File(directory,passage.sha+".regions"))
    private fun loadRegions(passage:NexusWritingMemory.Passage):List<Focus>{
        val row=NexusPhoneReview.load(frontier(passage),maximumBytes=maximum(),checkCapacity=true)?:return emptyList()
        require(row.getString("schema")==SPAN_POLICY&&row.getString("source")==passage.sha&&row.getLong("size")==passage.bytes)
        if(row.getString("producer")!=pin.sha||row.getString("closure")!=manifestClosure())return emptyList()
        val raw=row.getJSONArray("regions");val regions=(0 until raw.length()).map{Focus.read(raw.getJSONObject(it))}
        require(regions.zipWithNext().all{(a,z)->a.end==z.start}&&(regions.isEmpty()||regions.first().start==0&&regions.last().end<=passage.bytes))
        return regions
    }
    private data class Frontier(val count:Long,val end:Int)
    private fun spanDb():SQLiteDatabase{
        val file=File(directory,"regions.sqlite")
        require(file.canonicalFile==file.absoluteFile)
        return SQLiteDatabase.openOrCreateDatabase(file,null).also{db->
            db.execSQL("CREATE TABLE IF NOT EXISTS source_frontier(source TEXT,producer TEXT,closure TEXT,source_bytes INTEGER NOT NULL,next_byte INTEGER NOT NULL,regions INTEGER NOT NULL,PRIMARY KEY(source,producer,closure))")
            db.execSQL("CREATE TABLE IF NOT EXISTS source_regions(source TEXT,producer TEXT,closure TEXT,start_byte INTEGER,end_byte INTEGER NOT NULL,sha TEXT NOT NULL,blank INTEGER NOT NULL,PRIMARY KEY(source,producer,closure,start_byte))")
        }
    }
    private fun keys(passage:NexusWritingMemory.Passage)=arrayOf(passage.sha,pin.sha,manifestClosure())
    private fun state(db:SQLiteDatabase,passage:NexusWritingMemory.Passage):Frontier?=
        db.rawQuery("SELECT source_bytes,next_byte,regions FROM source_frontier WHERE source=? AND producer=? AND closure=?",keys(passage)).use{cursor->
            if(!cursor.moveToFirst())null else{
                require(cursor.getLong(0)==passage.bytes)
                val end=cursor.getInt(1);val count=cursor.getLong(2)
                require(end>=0&&end.toLong()<=passage.bytes&&count>=0&&(count==0L)==(end==0))
                Frontier(count,end)
            }
        }
    private fun writeSpan(db:SQLiteDatabase,passage:NexusWritingMemory.Passage,focus:Focus){
        val k=keys(passage)
        db.execSQL("INSERT INTO source_regions(source,producer,closure,start_byte,end_byte,sha,blank) VALUES(?,?,?,?,?,?,?)",
            arrayOf<Any>(k[0],k[1],k[2],focus.start,focus.end,focus.sha,if(focus.blank)1 else 0))
    }
    private fun ensureState(db:SQLiteDatabase,passage:NexusWritingMemory.Passage):Frontier{
        state(db,passage)?.let{return it}
        // Old signed local cursor remains intact; import it exactly once
        // in the same transaction that installs the indexed frontier.
        val legacy=loadRegions(passage)
        db.beginTransactionNonExclusive()
        try{
            val existing=state(db,passage)
            if(existing!=null){db.setTransactionSuccessful();return existing}
            var end=0
            for(focus in legacy){signal.throwIfCanceled();require(focus.start==end);writeSpan(db,passage,focus);end=focus.end}
            val k=keys(passage)
            db.execSQL("INSERT INTO source_frontier(source,producer,closure,source_bytes,next_byte,regions) VALUES(?,?,?,?,?,?)",
                arrayOf<Any>(k[0],k[1],k[2],passage.bytes,end,legacy.size))
            db.setTransactionSuccessful()
            return Frontier(legacy.size.toLong(),end)
        }finally{db.endTransaction()}
    }
    private fun appendRegion(db:SQLiteDatabase,passage:NexusWritingMemory.Passage,previous:Frontier,focus:Focus):Boolean{
        require(focus.start==previous.end&&focus.end.toLong()<=passage.bytes)
        // Existing source observation and exact cached vector must already
        // survive interruption before advancing its contiguous byte cursor.
        if(!focus.blank&&!path(focus.sha).baseFile.isFile)return false
        if(NexusPhoneBudget.spendable(directory)<8192L)return false
        db.beginTransactionNonExclusive()
        try{
            val actual=state(db,passage)
            if(actual!=previous){db.setTransactionSuccessful();return false}
            writeSpan(db,passage,focus)
            val k=keys(passage)
            db.execSQL("UPDATE source_frontier SET next_byte=?,regions=? WHERE source=? AND producer=? AND closure=?",
                arrayOf<Any>(focus.end,Math.addExact(previous.count,1L),k[0],k[1],k[2]))
            db.setTransactionSuccessful();return true
        }finally{db.endTransaction()}
    }
    private fun forSpans(db:SQLiteDatabase,passage:NexusWritingMemory.Passage,expected:Frontier,consume:(Focus)->Unit){
        var end=0;var count=0L
        db.rawQuery("SELECT start_byte,end_byte,sha,blank FROM source_regions WHERE source=? AND producer=? AND closure=? AND start_byte<? ORDER BY start_byte",
            keys(passage)+expected.end.toString()).use{cursor->
            while(cursor.moveToNext()){
                signal.throwIfCanceled()
                val focus=Focus(cursor.getInt(0),cursor.getInt(1),cursor.getString(2),cursor.getInt(3)!=0)
                require(focus.start==end&&focus.end<=expected.end)
                consume(focus);end=focus.end;count++
            }
        }
        require(end==expected.end&&count==expected.count)
    }
    /** The native decoder has a limited simultaneous input. Use actual
     * decoder extent as a local state aperture; each unstudied source region
     * remains eligible on subsequent continuations. Reuse learned source
     * activations rather than re-reading full previous chapters. */
    fun focusedEvidence(direction:String,previous:String,candidates:List<NexusWritingMemory.Passage>,
                        typed:Map<Int,Map<String,Double>>,
                        sourceRegion:((NexusWritingMemory.Passage,Int,Int)->Region)?=null,
                        literal:(NexusWritingMemory.Passage)->String):Match{
        if(methodUnavailable||candidates.size<2)return Match(emptyMap(),emptyMap())
        val aperture=(NexusIntegratedExecutables.writingWindow(context).second-8).coerceAtLeast(4)
        val probes=ArrayList<Vector>()
        for(query in listOf(direction,previous).distinct()){
            if(query.isBlank())continue
            val probe=acquire(query,p.digest(query),persist=false)
            if(probe!=null){probes+=probe;continue}
            if(methodUnavailable)break
            // A long previous section's ending is an explicit local state
            // query, never a representation of the complete section.
            val raw=p.utf8(query);var from=(raw.size-aperture).coerceAtLeast(0)
            while(from<raw.size&&(raw[from].toInt() and 0xc0)==0x80)from++
            if(from<raw.size){val part=String(raw,from,raw.size-from,Charsets.UTF_8)
                acquire(part,p.digest(part),persist=false)?.let(probes::add)}
        }
        if(probes.isEmpty())return Match(emptyMap(),emptyMap())
        val database=try{spanDb()}catch(stop:OperationCanceledException){throw stop}
            catch(_:Exception){signal.throwIfCanceled();return Match(emptyMap(),emptyMap())}
        database.use{db->
            val states=linkedMapOf<Int,Frontier>()
            for(candidate in candidates){
                signal.throwIfCanceled()
                try{states[candidate.section]=ensureState(db,candidate)}
                catch(stop:OperationCanceledException){throw stop}catch(_:Exception){signal.throwIfCanceled()}
            }
            // One actual admitted encoder's worth of useful newly studied
            // rows is a soft expenditure target, not a fixed source count.
            // Short/cached regions may progress multiple earlier sources;
            // a costly region ends the acquisition round at its actual
            // measured expense. Reopening resumes each source byte cursor.
            val rowTarget=probes.maxOf{it.admittedRows}.coerceAtLeast(1).toLong()
            var spent=0L
            val agenda=candidates.filter{candidate->states[candidate.section]?.let{it.end.toLong()<candidate.bytes}==true}
                .sortedWith(compareBy<NexusWritingMemory.Passage>{states.getValue(it.section).count}
                    .thenByDescending{typed[it.section].orEmpty().values.sum()+it.profile.frequencies.values.sum()}
                    .thenBy{it.section})
            for(next in agenda){
                if(spent>=rowTarget||methodUnavailable)break
                signal.throwIfCanceled();NexusPhoneBudget.ready(context,signal)
                try{
                    val preceding=states.getValue(next.section);val cursor=preceding.end
                    val raw=if(sourceRegion==null){val source=literal(next);val bytes=p.utf8(source)
                        require(bytes.size.toLong()==next.bytes&&p.digest(source)==next.sha);bytes}else null
                    var size=minOf(aperture,(rowTarget-spent).coerceIn(4L,Int.MAX_VALUE.toLong()).toInt())
                    while(size>=4){
                        val part=sourceRegion?.invoke(next,cursor,size)?:region(checkNotNull(raw),cursor,size)
                        require(part.start==cursor&&part.end>cursor&&part.end.toLong()<=next.bytes&&p.utf8(part.text).size==part.end-part.start)
                        val digest=p.digest(part.text)
                        val focus=Focus(part.start,part.end,digest,part.text.isBlank())
                        if(focus.blank){
                            if(appendRegion(db,next,preceding,focus))states[next.section]=Frontier(preceding.count+1,focus.end)
                            spent+=maxOf(1,part.text.codePointCount(0,part.text.length));break
                        }
                        val cached=cached(digest)
                        val vector=cached?:acquire(part.text,digest,persist=true,retriable=true)
                        if(vector!=null){
                            if(appendRegion(db,next,preceding,focus))states[next.section]=Frontier(preceding.count+1,focus.end)
                            spent+=if(cached!=null)maxOf(1,part.text.codePointCount(0,part.text.length)) else maxOf(1,vector.executedRows)
                            break
                        }
                        // Failed actual decode windows consume attempt work
                        // but never advance source custody, or retry without
                        // bound as the phone's usable resources shrink.
                        spent+=maxOf(1,size).toLong()
                        if(methodUnavailable||size==4||spent>=rowTarget)break
                        size=(size/2).coerceAtLeast(4)
                    }
                }catch(stop:OperationCanceledException){throw stop}catch(_:Exception){signal.throwIfCanceled();spent++}
            }

            // Stream each exact cached vector once against the small
            // admitted query roster. Retain only one scalar and one source
            // focus per section/probe. Later chapters remain candidates
            // even when all earlier vectors cannot coexist in RAM.
            val cohorts=List(probes.size){ArrayList<Triple<Int,Focus,Double>>()}
            for(candidate in candidates){
                signal.throwIfCanceled()
                val expected=states[candidate.section]?:continue
                val best=arrayOfNulls<Pair<Focus,Double>>(probes.size)
                try{
                    forSpans(db,candidate,expected){focus->
                        if(!focus.blank){
                            val vector=cached(focus.sha)
                            if(vector!=null)for(i in probes.indices){
                                val score=similarity(probes[i],vector)?:continue
                                val prior=best[i]
                                if(prior==null||score>prior.second||score==prior.second&&focus.start<prior.first.start)
                                    best[i]=focus to score
                            }
                        }
                    }
                    for(i in best.indices)best[i]?.let{cohorts[i].add(Triple(candidate.section,it.first,it.second))}
                }catch(stop:OperationCanceledException){throw stop}catch(_:Exception){signal.throwIfCanceled()}
            }
            val scores=linkedMapOf<Int,Double>();val anchors=linkedMapOf<Int,Focus>()
            for(cohort in cohorts)contrast(cohort,scores,anchors)
            return Match(scores,anchors)
        }
    }

}
