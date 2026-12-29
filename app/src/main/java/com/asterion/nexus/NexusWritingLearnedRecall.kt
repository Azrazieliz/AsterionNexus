package com.asterion.nexus

import android.content.Context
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
    private fun acquire(literal:String,sha:String,persist:Boolean):Vector?{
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
            if(persist)rejected.add(sha);null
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
}
