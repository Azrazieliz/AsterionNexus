package com.asterion.nexus

import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Real requested composition fidelity, not a taste score, no personal
 * evidence or inferred semantic intent. Only exact, noncontradictory
 * clauses with genuine signed acquisition coverage participate. */
internal object NexusArtworkCompositionControls{
    const val SCHEMA="ordinary-whole-composition-controls/1"
    private val dimensions=linkedMapOf(
        "composition exposure " to setOf("dark","mid","light"),
        "composition contrast " to setOf("soft","balanced","strong"),
        "composition color " to setOf("muted","balanced","vivid"),
        "composition palette " to setOf("cool","neutral","warm"),
        "composition contrast focus " to setOf("left","center","right"),
        "composition vertical focus " to setOf("upper","middle","lower"),
        "composition edge direction " to setOf("horizontal","mixed","vertical"))
    private fun axis(term:String)=dimensions.entries.singleOrNull{(prefix,values)->term.startsWith(prefix)&&term.removePrefix(prefix) in values}?.key
    private fun strings(a:JSONArray)=List(a.length(),a::getString)
    fun requested(brief:String,vocabulary:JSONObject?):List<String>{
        val capability=vocabulary?:return emptyList()
        if(capability.optString("schema")!=SCHEMA||capability.optBoolean("actualControlAccuracyVerified",true)||
            capability.optBoolean("qualityAccepted",true)||capability.optInt("independentConsumedSourcesPerControl")<2)return emptyList()
        val known=strings(capability.getJSONArray("trainedVocabulary")).toSet()
        // A clause can occur on its own or separated by ';'. Never parse
        // negations, adjectives buried in prose or an arbitrary regex match
        // as a demanded control. Contradictions leave that axis untouched.
        val clauses=brief.split(';').map(String::trim).filter{axis(it)!=null}.distinct()
        return clauses.groupBy(::axis).values.filter{it.size==1}.map{it.single()}.filter{it in known}.sorted()
    }
    fun observe(file:File,w:Int,h:Int,tw:Int,th:Int,pin:NexusPrivateReviewSource.Binding,head:String,
        requested:List<String>,maximumWire:Long,signal:CancellationSignal,request:()->JSONObject,invoke:(String)->String):JSONObject?{
        if(requested.isEmpty())return null
        signal.throwIfCanceled()
        val source=NexusArtworkFeatureProjection.project(file,w,h,tw,th,signal)
        val q=request().put("width",tw).put("height",th).put("rgba",NexusArtworkFeatureProjection.wire(source))
            .put("fittedRegion",source.fitted).put("controls",JSONArray(requested))
        val encoded=q.toString()
        if(encoded.toByteArray(Charsets.UTF_8).size.toLong()>maximumWire)return null
        return try{
            val actual=JSONObject(invoke(encoded))
            val p=NexusCorpusProtocol
            require(actual.getString("schema")==SCHEMA&&actual.getString("revision")==pin.revision&&actual.getString("artworkHead")==head&&
                actual.getString("projectionRgbaSha256")==p.hex(MessageDigest.getInstance("SHA-256").digest(source.pixels))&&
                p.canonical(actual.getJSONArray("fittedRegion"))==p.canonical(source.fitted)&&
                p.canonical(actual.getJSONArray("projectionResolution"))==p.canonical(JSONArray(listOf(tw,th)))&&
                strings(actual.getJSONArray("requested"))==requested&&!actual.getBoolean("qualityAccepted")&&
                !actual.getBoolean("actualControlAccuracyVerified")&&actual.getString("artisticAcceptance")=="unreviewed")
            val status=actual.getJSONObject("status")
            require(status.keys().asSequence().toSet()==requested.toSet()&&requested.all{status.getString(it) in setOf("matched","unmet","unknown")})
            actual
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(e:Exception){
            signal.throwIfCanceled()
            val m=e.message.orEmpty()
            if(m.contains("E_RESOURCE")||m.contains("E_BUDGET")||m.contains("E_UNAVAILABLE")||m.contains("E_PENDING"))null else throw e
        }
    }
    /** A strict partial order: accept no new loss or uncertainty, and
     * improve at least one explicit control. No global numeric aesthetic
     * score, no improvement by just gaining observable technical fields. */
    fun prefers(before:JSONObject,after:JSONObject):Boolean{
        val a=before.optJSONObject("compositionControlObservation")?:return false
        val z=after.optJSONObject("compositionControlObservation")?:return false
        if(a.optString("schema")!=SCHEMA||z.optString("schema")!=SCHEMA||
            !a.optBoolean("comparisonAdmitted")||!z.optBoolean("comparisonAdmitted"))return false
        for(field in listOf("requested","revision","artworkHead","fittedRegion","projectionResolution")){
            if(NexusCorpusProtocol.canonical(a.opt(field))!=NexusCorpusProtocol.canonical(z.opt(field)))return false
        }
        val controls=strings(a.getJSONArray("requested"))
        val x=a.getJSONObject("status");val y=z.getJSONObject("status")
        return controls.all{term->
            val old=x.getString(term);val next=y.getString(term)
            old==next||next=="matched"||old=="unknown"&&next=="unmet"
        }&&controls.any{term->x.getString(term)!="matched"&&y.getString(term)=="matched"}
    }
}
