package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

/** An actual retained downstream use triggers a separately enrolled K02
 * Laboratory. Every signed baseline/challenger is applied by the exact native
 * transfer export to the same full-resolution, independently held pair. An
 * unavailable image or insufficient resource grant defers rather than making
 * a reduced-resolution claim. No ordinary generation or rating is a target. */
internal object NexusMethodologyOutcomeTrials {
    const val SCHEMA="asterion.k02-independent-transfer-trials/1"
    private const val METRIC="rgba-code-absolute-error"
    private val p=NexusCorpusProtocol
    private fun policy(def:JSONObject):JSONObject?{
        val learning=def.optJSONObject("measurementLearning")?:return null
        val rule=learning.optJSONObject("productionWitness")?:return null
        return rule.takeIf{learning.optString("kind")=="methodology-outcome"&&learning.optString("units")=="normalized-rgba-code-mae"&&
            it.optString("schema")==SCHEMA&&it.optString("metric")==METRIC&&it.optString("application")=="visual.condition/strength"&&
            it.optString("controlRole")=="independent-held-out"}
    }
    private fun candidates(rule:JSONObject)=rule.getJSONArray("strengths").let{a->(0 until a.length()).map{a.getDouble(it)}}.also{
        require(it.size>=2&&it.distinct().size==it.size&&it.all{strength->strength.isFinite()&&strength in 0.0..1.0})
    }
    /** Only an actual independently measured successor can change the
     * ordinary default. This is condition strength, not a new artistic score.
     * Explicit Laboratory controls still pass their own values. */
    fun selectedStrength(methodology:JSONObject?,owner:String,actualModel:String,actualCondition:String):Double?{
        val fields=methodology?.optJSONObject("editableFields")?:return null
        val eligible=fields.keys().asSequence().mapNotNull{field->val def=fields.getJSONObject(field);policy(def)?.let{def to it}}.toList()
        if(eligible.size!=1)return null
        val (def,rule)=eligible.single();if(def.optString("authority")!=owner)return null;val path=def.getString("pointer")
        val current=pointer(methodology,path) as? JSONObject?:return null
        val estimate=current.optJSONObject("estimate")?:return null
        if(estimate.optString("comparisonPolicy")!="held-out-matched-no-regression/1"||estimate.optString("policyKey")!=p.digest(rule)||
            !p.sha.matches(estimate.optString("policyDigest"))||estimate.optString("trialModel")!=actualModel||!p.sha.matches(actualModel)||estimate.optString("conditionModel")!=actualCondition||!p.sha.matches(actualCondition)||estimate.optInt("sourceWorks")<2)return null
        val strength=estimate.optDouble("parameter",Double.NaN)
        return strength.takeIf{it in candidates(rule)}
    }
    private fun pointer(root:JSONObject,path:String):Any?{
        if(!path.startsWith('/'))return null
        var value:Any?=root
        for(field in path.substring(1).split('/').map{it.replace("~1","/").replace("~0","~")})value=(value as? JSONObject)?.opt(field)?:return null
        return value
    }
    data class Outcome(val evidence:JSONObject?,val complete:Boolean)
    fun collect(c:Context,row:JSONObject,descriptor:JSONObject,receipt:JSONObject,receiptSha:String,signal:CancellationSignal):Outcome?{
        val pin=NexusKnowledgeFiles.binding(row)
        if(pin.profile!="K02"||receipt.optString("profile") !in setOf("E01","E02"))return null
        if(NexusKnowledgeObservationQueue.references(receipt).none{it.profile==pin.profile&&it.namespace==pin.namespace&&it.revision==pin.revision&&it.sha==pin.sha})return null
        val fields=descriptor.optJSONObject("fields")?:return null
        val enrolled=fields.keys().asSequence().mapNotNull{key->policy(fields.getJSONObject(key))?.let{Triple(key,fields.getJSONObject(key),it)}}.toList()
        if(enrolled.size!=1)return null // one coherent default, never competing controls
        val (field,definition,rule)=enrolled.single()
        val strengths=candidates(rule);val baseline=rule.getDouble("baselineStrength");require(baseline==1.0&&baseline in strengths)
        val teacher=rule.getJSONArray("teachingRoots").let{a->(0 until a.length()).map{a.getString(it)}.toSet()}
        require(teacher.isNotEmpty()&&teacher.all(p.sha::matches))
        val pairs=rule.getJSONArray("cases").let{a->(0 until a.length()).map{a.getJSONObject(it).let{it.getString("inputSha256") to it.getString("targetSha256")}}}
        val originals=pairs.flatMap{listOf(it.first,it.second)}
        require(pairs.size>=2&&originals.distinct().size==originals.size&&originals.all{p.sha.matches(it)&&it !in teacher})
        require(rule.getDouble("minimumAbsoluteImprovement") in 0.0..1.0&&rule.getDouble("minimumAbsoluteImprovement")>0)
        val policyKey=p.digest(rule)
        val packet=NexusPhoneBudget.exclusive(c,signal){NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(op:String)=JSONObject().put("method","nativeQuery").put("namespace",pin.namespace).put("revision",pin.revision).put("operation",op)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K02")
            val export=manifest.getJSONObject("exports").optJSONObject("visual.apply")?:return@read null
            val mechanism=export.getString("object")
            val trialModel=export.getString("closureHash");val conditionModel=manifest.getJSONObject("exports").getJSONObject("visual.condition").getString("closureHash");require(p.sha.matches(trialModel)&&p.sha.matches(conditionModel))
            val prior=definition.optJSONObject("value")?.optJSONObject("estimate")
            if(prior?.optString("comparisonPolicy")=="held-out-matched-no-regression/1"&&prior.optString("policyKey")==policyKey&&prior.optString("trialModel")==trialModel&&prior.optString("conditionModel")==conditionModel)
                return@read JSONObject().put("alreadyMeasured",true)
            val traces=JSONArray()
            for((source,target) in pairs){
                signal.throwIfCanceled()
                // Evaluator-isolated immutable originals are not pulled from
                // the ordinary generated output or acquired speculatively.
                val before=NexusRasterSurvey.original(c,source,signal,review=true)
                val desired=NexusRasterSurvey.original(c,target,signal,review=true)
                val stampA=NexusPrivateFileStamp(android.system.Os.lstat(before.path));val stampB=NexusPrivateFileStamp(android.system.Os.lstat(desired.path))
                val image=decode(before);try{
                    val control=decode(desired);try{
                        require(image.width==control.width&&image.height==control.height)
                        val count=Math.multiplyExact(image.width,image.height)
                        require(NexusJournalWire.admitLocal(count.toLong(),192))
                        val a=IntArray(count);val z=IntArray(count)
                        image.getPixels(a,0,image.width,0,0,image.width,image.height);control.getPixels(z,0,image.width,0,0,image.width,image.height)
                        val shape=JSONArray().put(1).put(4).put(image.height).put(image.width)
                        val values=JSONArray();for(shift in listOf(16,8,0,24))for(i in a.indices){if(i%2048==0)signal.throwIfCanceled();values.put(((a[i] ushr shift)and 255)/127.5-1.0)}
                        val media=JSONObject().put("shape",shape).put("values",values)
                        for(strength in strengths){
                            signal.throwIfCanceled()
                            val request=JSONObject().put("method","nativeInvoke").put("operation","visual.apply").put("inputs",JSONObject().put("strength",strength).put("media",media))
                            val response=JSONObject(native.request(request.toString()))
                            require(response.getString("namespace")==pin.namespace&&response.getString("revision")==pin.revision&&response.getString("mechanism")==mechanism&&
                                response.getBoolean("validatedPure")&&!response.getBoolean("acquisitionGranted"))
                            val result=response.getJSONObject("result");val out=result.getJSONObject("media")
                            require(out.getJSONArray("shape").toString()==shape.toString())
                            val output=out.getJSONArray("values");require(output.length().toLong()==4L*count)
                            val measured=codeError(a,z,output,image.width,image.height,signal::throwIfCanceled)
                            traces.put(JSONObject().put("inputSha256",source).put("targetSha256",target).put("namespace",pin.namespace).put("revision",pin.revision)
                                .put("operation","visual.apply").put("strength",strength).put("coverage","complete-original-pixels").put("validatedPure",true)
                                .put("width",image.width).put("height",image.height).put("pixels",count).put("absoluteCodeError",measured.absolute).put("alphaPreserved",measured.alphaPreserved)
                                .put("invocationDigest",p.digest(response.getJSONObject("receipt"))).put("resultDigest",measured.resultDigest).put("qualityAccepted",false))
                        }
                    }finally{control.recycle()}
                }finally{image.recycle()}
                require(stampA==NexusPrivateFileStamp(android.system.Os.lstat(before.path))&&stampB==NexusPrivateFileStamp(android.system.Os.lstat(desired.path)))
            }
            JSONObject().put("schema",SCHEMA).put("knowledgeNamespace",pin.namespace).put("knowledgeRevision",pin.revision).put("receiptSha256",receiptSha)
                .put("field",field).put("policyKey",policyKey).put("trialModel",trialModel).put("conditionModel",conditionModel).put("trials",traces)
                .put("evidence",JSONArray((originals+receiptSha).distinct())).put("qualityAccepted",false)
        }} ?:return Outcome(null,false)
        if(packet.optBoolean("alreadyMeasured"))return Outcome(null,true)
        signal.throwIfCanceled();require(NexusKnowledgeFiles.current(c,pin.namespace)?.let(NexusKnowledgeFiles::binding)==pin)
        return Outcome(packet,true)
    }
    internal data class Measured(val absolute:Long,val alphaPreserved:Boolean,val resultDigest:String)
    /** Exact output digest incrementally hashes dimensions and native floating
     * sample bits. Avoid a second whole-image JSON serialization merely to
     * retain an observation. Pixel error uses the ordinary output code path. */
    internal fun codeError(source:IntArray,target:IntArray,values:JSONArray,width:Int,height:Int,checkpoint:()->Unit={}):Measured{
        val count=Math.multiplyExact(width,height)
        require(width>0&&height>0&&source.size==count&&target.size==count&&values.length().toLong()==4L*count)
        val digest=MessageDigest.getInstance("SHA-256");val bytes=java.nio.ByteBuffer.allocate(8)
        fun feed(bits:Long){bytes.clear();bytes.putLong(bits);digest.update(bytes.array())}
        feed(width.toLong());feed(height.toLong())
        var difference=0L;var alpha=true
        for((channel,shift) in listOf(16,8,0,24).withIndex())for(i in source.indices){
            if(i%2048==0)checkpoint()
            val value=values.getDouble(channel*count+i);require(value.isFinite()&&value in -1.0..1.0);feed(value.toBits())
            val decoded=Math.round((value+1)*127.5).toInt()
            if(channel==3&&decoded!=((source[i] ushr shift)and 255))alpha=false
            difference+=abs(decoded-((target[i] ushr shift)and 255))
        }
        return Measured(difference,alpha,p.hex(digest.digest()))
    }
    private fun decode(file:File):Bitmap{
        val info=BitmapFactory.Options().apply{inJustDecodeBounds=true;inScaled=false};BitmapFactory.decodeFile(file.path,info)
        val pixels=Math.multiplyExact(info.outWidth.toLong(),info.outHeight.toLong())
        require(info.outWidth>0&&info.outHeight>0&&pixels<=Int.MAX_VALUE/4&&NexusJournalWire.admitLocal(pixels,192))
        return checkNotNull(BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inScaled=false;inPremultiplied=false;inPreferredConfig=Bitmap.Config.ARGB_8888})).also{
            require(it.width==info.outWidth&&it.height==info.outHeight)
        }
    }
}
