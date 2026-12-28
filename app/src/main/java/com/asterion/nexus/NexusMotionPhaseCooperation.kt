package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import org.json.JSONArray

/** Exact source-bound authored phase intent, not an observed trajectory. */
internal object NexusMotionPhaseCooperation {
    private val p=NexusCorpusProtocol
    fun accepts(row:JSONObject)=row.optString("profile")=="K06"&&row.optBoolean("motionPhaseIntent")
    /** Timing-only intent may inform a learned motion guide; it cannot
     * replace independently acquired visual or responsive trajectories. */
    fun hasTrajectory(row:JSONObject)=row.optString("profile")=="K06"&&
        (row.optBoolean("visual")||NexusResponsiveMotion.accepts(row)||NexusSignedRigMotion.accepts(row))
    fun validated(value:JSONObject?,source:String):Boolean=value!=null&&
        value.optString("schema")=="asterion.creator-motion-phase-synthesis/1"&&p.sha.matches(source)&&value.optString("sourceRoot")==source&&
        value.optBoolean("sourceRolesUnanimous")&&value.optBoolean("timingOnly")&&!value.optBoolean("canonicalTruth",true)&&
        !value.optBoolean("motionPathEstablished",true)&&(value.optJSONArray("timelines")?.length()?:0)>0

    fun source(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        require(accepts(row))
        val pin=NexusKnowledgeFiles.binding(row)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K06")
            val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer","/payload/data/motionPhaseIntent").put("limit",1).toString()))
            val records=result.getJSONArray("records")
            require(result.getBoolean("complete")&&records.length()==1&&records.getJSONObject(0).getString("id")==id&&records.getJSONObject(0).getBoolean("present"))
            val value=records.getJSONObject(0).getJSONObject("value")
            require(validated(value,row.optString("motionPhaseSourceRoot").ifBlank{row.getString("conceptSourceSha256")}))
            val source=JSONObject()
            for(key in listOf("namespace","revision","sha256","manifestChunk","profile"))source.put(key,row.get(key))
            source.put("phaseIntent",value)
        }
    }
    /** Actual acquired typed context uses only timing values and authored
     * labels, with pinned source provenance. No kinematic quantities added. */
    fun context(sources:List<JSONObject>):JSONArray=JSONArray(sources.map{source->
        val value=source.getJSONObject("phaseIntent");val timelines=value.getJSONArray("timelines")
        val compact=JSONArray()
        for(i in 0 until timelines.length()){
            val timeline=timelines.getJSONObject(i);val groups=timeline.getJSONArray("orderedPhaseEvents");val events=JSONArray()
            for(j in 0 until groups.length()){
                val group=groups.getJSONObject(j);val names=group.getJSONArray("events")
                events.put(JSONObject().put("normalizedPhase",group.getJSONArray("normalizedPhase"))
                    .put("simultaneousAuthoredEvents",JSONArray((0 until names.length()).map{k->names.getJSONObject(k).getString("event")})))
            }
            compact.put(JSONObject().put("target",timeline.getString("target")).put("phaseEvents",events))
        }
        JSONObject().put("source",source.getString("sha256")).put("revision",source.getString("revision"))
            .put("originalSourceRoot",value.getString("sourceRoot")).put("timingOnly",true).put("timelines",compact)
    })
    /** Preserve owner instruction and whole source phase timelines. */
    fun condition(brief:String,sources:List<JSONObject>,capacity:Int):String{
        var composed=brief
        for(source in sources){
            val value=source.getJSONObject("phaseIntent");val timelines=value.getJSONArray("timelines")
            for(i in 0 until timelines.length()){
                val timeline=timelines.getJSONObject(i);val groups=timeline.getJSONArray("orderedPhaseEvents")
                val events=ArrayList<String>()
                for(j in 0 until groups.length()){
                    val group=groups.getJSONObject(j);val phase=group.getJSONArray("normalizedPhase")
                    require(phase.length()==2&&phase.getLong(1)>0&&phase.getLong(0) in 0..phase.getLong(1))
                    val names=group.getJSONArray("events")
                    val labels=(0 until names.length()).map{k->names.getJSONObject(k).getString("event")}
                    events.add(phase.getLong(0).toString()+"/"+phase.getLong(1)+": "+labels.joinToString(" + "))
                }
                val line="\nSelected Motion phase intent for "+timeline.getString("target")+" (relative cycle, not trajectory): "+events.joinToString("; ")
                if(p.utf8(composed).size.toLong()+p.utf8(line).size<=capacity.toLong()-2)composed+=line
            }
        }
        return composed
    }
}
