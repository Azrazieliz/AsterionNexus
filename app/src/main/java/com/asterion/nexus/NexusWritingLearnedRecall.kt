package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import org.json.JSONArray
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
                if(cohort.size<2)continue
                val ordered=cohort.map{it.third}.sorted();val k=ordered.size/2
                val median=if(ordered.size%2==0)(ordered[k-1]+ordered[k])/2 else ordered[k]
                if(ordered.last()-median<=1e-9)continue
                for((section,focus,score) in cohort){
                    if(score<=0||score-median<=1e-9)continue
                    val margin=((score-median)/(1-median).coerceAtLeast(1e-9)).coerceIn(0.0,1.0)
                    if(margin>(scores[section]?:0.0)){scores[section]=margin;anchors[section]=focus}
                }
            }
            return Match(scores,anchors)
        }
        internal data class Vector(val content:DoubleArray,val transition:DoubleArray){
            val bytes get()=16L*content.size+256
            init{require(content.isNotEmpty()&&transition.size==content.size&&content.all(Double::isFinite)&&transition.all(Double::isFinite))}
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
        return Vector(vector("content"),vector("transition"))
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
        return AtomicFile(File(directory,sha+".latent"))
    }
    private fun maximum()=(available()/32).coerceIn(1,Int.MAX_VALUE.toLong())
    private fun cached(sha:String):Vector?{
        signal.throwIfCanceled()
        if(sha in rejected)return null
        retained[sha]?.let{return it}
        val file=path(sha)
        val raw=try{NexusPhoneReview.load(file,maximumBytes=maximum(),checkCapacity=true)}
            catch(stop:OperationCanceledException){throw stop}catch(_:Exception){signal.throwIfCanceled();rejected.add(sha);return null}
            ?:return null
        return try{
            require(raw.getString("producer")==pin.sha)
            val actual=raw.getJSONObject("activation")
            require(p.digest(actual)==raw.getString("digest"))
            parse(actual,sha)?.let{memo(sha,it)}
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
        val vectors=linkedMapOf<Int,Vector>();val missing=ArrayList<NexusWritingMemory.Passage>()
        var resident=0L;val grant=(available()/12).coerceAtLeast(0L)
        for(passage in candidates){
            signal.throwIfCanceled()
            val value=cached(passage.sha)
            if(value==null){if(passage.sha !in rejected)missing.add(passage);continue}
            if(value.bytes>grant-resident)continue
            resident+=value.bytes;vectors[passage.section]=value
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
            if(value!=null&&value.bytes<=grant-resident)vectors[next.section]=value
        }
        if(vectors.size<2)return emptyMap()
        val probe=acquire(query,p.digest(query),persist=false)?:return emptyMap()
        return rank(probe,vectors)
    }
    private fun frontier(passage:NexusWritingMemory.Passage)=AtomicFile(File(directory,passage.sha+".regions"))
    private fun loadRegions(passage:NexusWritingMemory.Passage):List<Focus>{
        val row=NexusPhoneReview.load(frontier(passage),maximumBytes=maximum(),checkCapacity=true)?:return emptyList()
        require(row.getString("schema")==SPAN_POLICY&&row.getString("source")==passage.sha&&row.getLong("size")==passage.bytes&&
            row.getString("producer")==pin.sha&&row.getString("closure")==manifestClosure())
        val raw=row.getJSONArray("regions");val regions=(0 until raw.length()).map{Focus.read(raw.getJSONObject(it))}
        require(regions.zipWithNext().all{(a,z)->a.end==z.start}&&(regions.isEmpty()||regions.first().start==0&&regions.last().end<=passage.bytes))
        return regions
    }
    private fun saveRegions(passage:NexusWritingMemory.Passage,regions:List<Focus>){
        val row=JSONObject().put("schema",SPAN_POLICY).put("source",passage.sha).put("size",passage.bytes)
            .put("producer",pin.sha).put("closure",manifestClosure()).put("regions",JSONArray(regions.map(Focus::state)))
        val bytes=p.utf8(p.canonical(row)).size
        if(bytes.toLong()<=maximum()&&NexusPhoneBudget.spendable(directory)>=bytes+8192L)
            NexusPhoneReview.save(frontier(passage),row,maximumBytes=maximum().toInt())
    }
    /** The native decoder has a limited simultaneous input. Use actual
     * decoder extent as a local state aperture; each unstudied source region
     * remains eligible on subsequent continuations. Reuse learned source
     * activations rather than re-reading full previous chapters. */
    fun focusedEvidence(direction:String,previous:String,candidates:List<NexusWritingMemory.Passage>,
                        typed:Map<Int,Map<String,Double>>,literal:(NexusWritingMemory.Passage)->String):Match{
        if(methodUnavailable||candidates.size<2)return Match(emptyMap(),emptyMap())
        val budget=(available()/12).coerceAtLeast(0L);if(budget<=0)return Match(emptyMap(),emptyMap())
        val states=linkedMapOf<Int,List<Focus>>()
        val known=linkedMapOf<Int,MutableList<Pair<Focus,Vector>>>()
        var resident=0L
        for(candidate in candidates){
            signal.throwIfCanceled()
            val spans=try{loadRegions(candidate)}catch(stop:OperationCanceledException){throw stop}catch(_:Exception){signal.throwIfCanceled();continue}
            states[candidate.section]=spans
            val acquired=ArrayList<Pair<Focus,Vector>>()
            for(f in spans){
                if(f.blank)continue
                val v=cached(f.sha)?:continue
                if(v.bytes>budget-resident)break
                acquired+=f to v;resident+=v.bytes
            }
            if(acquired.isNotEmpty())known[candidate.section]=acquired
        }
        val aperture=(NexusIntegratedExecutables.writingWindow(context).second-8).coerceAtLeast(4)
        // One new exact region, favor unrepresented source scenes then
        // incomplete older scenes. Different continuations eventually
        // reach beyond the first passage, independent of parsed claims.
        val next=candidates.filter{candidate->states[candidate.section]?.let{(it.lastOrNull()?.end?:0).toLong()<candidate.bytes}==true}
            .minWithOrNull(compareBy<NexusWritingMemory.Passage>{states.getValue(it.section).size}
                .thenByDescending{typed[it.section].orEmpty().values.sum()+it.profile.frequencies.values.sum()}
                .thenBy{it.section})
        if(next!=null&&next.bytes<=maximum()){
            try{
                val source=literal(next);val raw=p.utf8(source)
                require(raw.size.toLong()==next.bytes&&p.digest(source)==next.sha)
                val preceding=states.getValue(next.section);val cursor=preceding.lastOrNull()?.end?:0
                var size=aperture
                while(size>=4){
                    val part=region(raw,cursor,size);val digest=p.digest(part.text)
                    val focus=Focus(part.start,part.end,digest,part.text.isBlank())
                    if(focus.blank){
                        // Literal blank coverage advances without fabricating
                        // model evidence or a retrievable focal state.
                        saveRegions(next,preceding+focus);break
                    }
                    val vector=cached(digest)?:acquire(part.text,digest,persist=true,retriable=true)
                    if(vector!=null){
                        // No durable cursor past a vector that was only held
                        // in transient memory. Retry after process recovery.
                        if(path(digest).baseFile.isFile)saveRegions(next,preceding+focus)
                        if(vector.bytes<=budget-resident)known.getOrPut(next.section){ArrayList()}.add(focus to vector)
                        break
                    }
                    // If the actual device/native graph cannot admit a
                    // proposed aperture yet, attempt a smaller exact region.
                    // Failed windows never advance the durable frontier.
                    if(methodUnavailable||size==4)break
                    size=(size/2).coerceAtLeast(4)
                }
            }catch(stop:OperationCanceledException){throw stop}catch(_:Exception){signal.throwIfCanceled()}
        }
        if(known.size<2)return Match(emptyMap(),emptyMap())
        val probes=ArrayList<Vector>()
        for(query in listOf(direction,previous).distinct()){
            if(query.isBlank())continue
            val probe=acquire(query,p.digest(query),persist=false)
            if(probe!=null){probes+=probe;continue}
            if(methodUnavailable)break
            // A long previously generated section may not fit as one
            // probe. Its ending is explicitly a local state query, not a
            // representation of the full section or a semantic conclusion.
            val raw=p.utf8(query);var from=(raw.size-aperture).coerceAtLeast(0)
            while(from<raw.size&&(raw[from].toInt() and 0xc0)==0x80)from++
            if(from<raw.size){val part=String(raw,from,raw.size-from,Charsets.UTF_8)
                acquire(part,p.digest(part),persist=false)?.let(probes::add)}
        }
        return rankRegions(probes,known)
    }

}
