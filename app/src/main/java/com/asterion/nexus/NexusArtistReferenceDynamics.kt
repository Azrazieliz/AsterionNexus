package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Original-recording dynamic distribution only. No performance copying,
 * style identity, score, note sequence or vocal imitation is inferred. */
internal object NexusArtistReferenceDynamics {
    private val p=NexusCorpusProtocol
    fun accepts(row:JSONObject)=row.optString("profile")=="K05"&&row.optBoolean("artistReferenceDynamics")
    fun compact(report:JSONObject?,roots:Set<String>):JSONObject?{
        if(report==null||report.optString("schema")!="asterion.creator-artist-dynamics-synthesis/1"||
            !report.optBoolean("fitExcludedHoldout")||report.optBoolean("artistIdentityEstablished",true)||
            report.optBoolean("canonicalTruth",true)||!report.optBoolean("sourceAudioPreserved"))return null
        val held=report.getString("withheldSource");val fit=report.getJSONArray("fitSources")
        val roster=(0 until fit.length()).map(fit::getString)
        if(held !in roots||!p.sha.matches(held)||roster.size<2||roster.toSet().size!=roster.size||
            roster.any{it==held||it !in roots||!p.sha.matches(it)})return null
        val values=report.getJSONArray("metrics");val accepted=JSONArray();val seen=mutableSetOf<String>()
        for(i in 0 until values.length()){
            val row=values.getJSONObject(i);val metric=row.getString("metric")
            if(metric !in setOf("quietRelativeRms","medianRelativeRms","strongRelativeRms")||!seen.add(metric))return null
            val range=row.getJSONArray("fitObservedRange");val median=row.getDouble("fitMedian")
            if(range.length()!=2)return null
            val low=range.getDouble(0);val high=range.getDouble(1)
            if(low !in 0.0..1.0||high !in 0.0..1.0||median !in low..high)return null
            val observed=JSONObject().put("metric",metric).put("fitMedian",median).put("fitRange",range)
            val withheld=row.optDouble("heldValue",Double.NaN)
            if(withheld in 0.0..1.0)observed.put("withheldValue",withheld).put("withheldOutsideRange",withheld !in low..high)
            accepted.put(observed)
        }
        if(accepted.length()==0)return null
        return JSONObject().put("fitOriginals",JSONArray(roster)).put("withheldOriginal",held).put("dynamics",accepted)
            .put("measurement","frame-weighted relative RMS normalized by strongest original interval")
    }
    fun source(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        require(accepts(row))
        val pin=NexusKnowledgeFiles.binding(row)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K05")
            val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            fun read(pointer:String):Any{
                val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("pointer",pointer).put("limit",1).toString()))
                val records=result.getJSONArray("records")
                require(result.getBoolean("complete")&&records.length()==1&&records.getJSONObject(0).getString("id")==id&&records.getJSONObject(0).getBoolean("present"))
                return records.getJSONObject(0).get("value")
            }
            val roster=read("/payload/data/referenceCustody") as JSONArray
            val roots=(0 until roster.length()).map{roster.getJSONObject(it).getString("source")}.toSet()
            val report=read("/payload/data/artistReferenceDynamics") as JSONObject
            checkNotNull(compact(report,roots)).put("source",pin.sha).put("revision",pin.revision)
                .put("namespace",pin.namespace).put("manifestChunk",row.getString("manifestChunk"))
        }
    }
    /** Conditional broad dynamics only, never absolute note velocity,
     * waveform, fixed level or a target of mimicking an Artist. */
    fun condition(brief:String,source:JSONObject?,capacity:Int):String{
        if(source==null)return brief
        val values=source.getJSONArray("dynamics")
        val parts=List(values.length()){i->
            val row=values.getJSONObject(i);val range=row.getJSONArray("fitRange")
            val metric=when(row.getString("metric")){"quietRelativeRms"->"quiet";"medianRelativeRms"->"middle";else->"strong"}
            val held=if(row.has("withheldValue"))", held "+row.getDouble("withheldValue").toString() else ""
            metric+" "+row.getDouble("fitMedian")+" range "+range.getDouble(0)+"–"+range.getDouble(1)+held
        }
        val guidance="\nSelected Artist original acoustic dynamics, relative energy only, optional variation: "+parts.joinToString("; ")+"."
        return if(p.utf8(brief).size.toLong()+p.utf8(guidance).size<=capacity.toLong()-2)brief+guidance else brief
    }
}
