package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Compact actual learned encoder evidence from the existing indexed literary
 * window study. It works independently of the proposition parser. The model
 * sees literal text, not owner ratings or prior conclusions. The deterministic
 * signed projection retains approximate distances between the encoder's
 * acquired channels without copying the high-dimensional field or original
 * words into Knowledge; the encoder/revision space never mixes editions. */
internal object NexusLiteraryContextRepresentation {
    const val PREFIX="native-literary-context:"
    const val AUTHORITY="nexus-native-literary-context/1"
    private const val BINS=128
    private val p=NexusCorpusProtocol
    data class Window(val closure:String,val width:Int,val content:DoubleArray,val transition:DoubleArray,
                      val tokenCount:Int,val usable:Boolean,val receipt:String)
    /** A stable signed random projection of acquired activation coordinates,
     * not a manually authored genre/personality classifier. */
    private fun mix(value:Long):Long{
        var v=value
        v=(v xor (v ushr 30))*0xbf58476d1ce4e5b9UL.toLong()
        v=(v xor (v ushr 27))*0x94d049bb133111ebUL.toLong()
        return v xor (v ushr 31)
    }
    fun window(pin:NexusPrivateReviewSource.Binding,sha:String,value:JSONObject):Window{
        require(value.getString("schema")=="asterion.writing-context-representation/1"&&
            value.getString("namespace")==pin.namespace&&value.getString("revision")==pin.revision&&
            value.getString("literalSha256")==sha&&value.getBoolean("acquiredContextActivations")&&
            !value.getBoolean("semanticIdentityEstablished")&&!value.getBoolean("independentAcceptance")&&!value.getBoolean("canonicalWrite"))
        val closure=value.getString("encoderClosure");require(p.sha.matches(closure))
        val width=value.getInt("width");val count=value.getInt("tokenCount")
        require(width>=2&&count>=3&&value.getInt("observedTokens")==count-2&&
            value.getInt("executedEncoderRows") in count..value.getInt("admittedEncoderRows"))
        fun project(name:String):DoubleArray{
            val rows=value.getJSONArray(name);require(rows.length()==width)
            val projected=DoubleArray(BINS)
            val seed=closure.substring(0,16).toULong(16).toLong()
            for(i in 0 until width){
                val actual=rows.getDouble(i);require(actual.isFinite())
                val key=mix(seed xor ((i.toLong()+1)*0x9e3779b97f4a7c15UL.toLong()))
                val bin=(key and (BINS-1).toLong()).toInt()
                val sign=if((key and BINS.toLong())==0L)1.0 else -1.0
                projected[bin]+=sign*actual
            }
            return projected
        }
        return Window(closure,width,project("content"),project("transition"),count,
            value.getBoolean("usable"),p.digest(value))
    }
    /** The caller commits this with the exact source window and cursor.
     * Weighted summaries scale by actual covered original scalars; never
     * store the full activation, prose or inferred semantic claim here. */
    fun add(body:JSONObject,window:Window,scalars:Int){
        if(!window.usable)return
        require(scalars>0)
        val state=body.optJSONObject("contextAggregate")?:JSONObject().put("closure",window.closure)
            .put("width",window.width).put("windows",0).put("scalars",0L).put("tokens",0L)
            .put("content",JSONArray(List(BINS){0.0})).put("transition",JSONArray(List(BINS){0.0}))
        require(state.getString("closure")==window.closure&&state.getInt("width")==window.width)
        fun merge(name:String,values:DoubleArray){
            val old=state.getJSONArray(name);require(old.length()==BINS&&values.size==BINS)
            state.put(name,JSONArray(List(BINS){i->(old.getDouble(i)+scalars*values[i]).also{require(it.isFinite())}}))
        }
        merge("content",window.content);merge("transition",window.transition)
        state.put("windows",Math.addExact(state.getLong("windows"),1L)).put("scalars",Math.addExact(state.getLong("scalars"),scalars.toLong()))
            .put("tokens",Math.addExact(state.getLong("tokens"),(window.tokenCount-2).toLong()))
        body.put("contextAggregate",state)
    }
    /** No partial sample is represented as whole-book understanding, and
     * a failed or empty vector is not evidence that a trait is absent. */
    fun receipt(sha:String,body:JSONObject):JSONObject?{
        val state=body.optJSONObject("contextAggregate")?:return null
        val windows=Math.addExact(body.optLong("observedWindows"),body.optLong("unresolvedWindows"))
        if(body.optInt("covered")!=body.getInt("chapterCount")||windows<=0||state.getLong("windows")!=windows||
            state.getLong("scalars")<=0||body.optBoolean("contextUnavailable"))return null
        fun normalized(key:String):JSONArray?{
            val rows=state.getJSONArray(key);require(rows.length()==BINS)
            val values=DoubleArray(BINS){rows.getDouble(it).also{v->require(v.isFinite())}}
            val norm=sqrt(values.sumOf{it*it})
            if(!norm.isFinite()||norm<=1e-12)return null
            return JSONArray(values.map{it/norm})
        }
        val content=normalized("content")?:return null
        return JSONObject().put("schema","nexus.native-literary-context-profile/1").put("authority",AUTHORITY)
            .put("source",sha).put("sourceLocation",body.getLong("location")).put("indexStamp",body.getLong("indexStamp"))
            .put("sourceMime",body.optString("sourceMime",NexusLiteraryIndex.EPUB)).put("study",body.getString("study"))
            .put("producer",body.getString("producerSha")).put("producerRevision",body.getString("producerRevision"))
            .put("encoderClosure",state.getString("closure")).put("encoderWidth",state.getInt("width"))
            .put("expectedWindows",windows).put("coveredWindows",state.getLong("windows")).put("coveredScalars",state.getLong("scalars"))
            .put("coveredSections",body.getInt("covered")).put("expectedSections",body.getInt("chapterCount"))
            .put("actualEncodedTokens",state.getLong("tokens")).put("projection","signed-acquired-channel-sketch/1")
            .put("content",content).put("transition",normalized("transition")?:JSONObject.NULL)
            .put("wholeLiteralCoverage",true).put("ownerAccepted",false).put("semanticIdentityEstablished",false)
            .apply{body.optString("sourceProfile").takeIf{it.isNotEmpty()}?.let{
                put("sourceProfile",it).put("sourceMethod",NexusDocumentTextIndex.METHOD)
                put("sourceTextScope","complete exact reader-native prose projection; not graphic elements or original pagination")
            }}
    }
    fun vectors(receipt:JSONObject):List<NexusLiteraryRepresentation.Vector>{
        require(receipt.getString("schema")=="nexus.native-literary-context-profile/1"&&receipt.getString("authority")==AUTHORITY&&
            receipt.getBoolean("wholeLiteralCoverage")&&!receipt.getBoolean("ownerAccepted")&&!receipt.getBoolean("semanticIdentityEstablished")&&
            receipt.getLong("expectedWindows")==receipt.getLong("coveredWindows")&&receipt.getLong("coveredWindows")>0&&
            receipt.getInt("coveredSections")==receipt.getInt("expectedSections")&&receipt.getLong("coveredScalars")>0&&
            receipt.getString("projection")=="signed-acquired-channel-sketch/1"&&
            listOf("source","producer","encoderClosure").all{p.sha.matches(receipt.getString(it))})
        val revision=p.digest(JSONObject().put("projection",receipt.getString("projection")).put("producer",receipt.getString("producer"))
            .put("revision",receipt.getString("producerRevision")).put("encoderClosure",receipt.getString("encoderClosure"))
            .put("width",receipt.getInt("encoderWidth")))
        return listOf("content","transition").mapNotNull{role->
            val row=receipt.optJSONArray(role)?:return@mapNotNull null
            require(row.length()==BINS)
            val values=List(BINS){i->row.getDouble(i).also{require(it.isFinite())}}
            require(abs(values.sumOf{it*it}-1.0)<1e-6)
            NexusLiteraryRepresentation.Vector(PREFIX+role,revision,values)
        }
    }
}
