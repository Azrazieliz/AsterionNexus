package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Ordinary Geometry only consumes an explicit, independently admitted
 * task with the two exact text inputs the native geometry producer accepts.
 * A style, training study or embedded source is not itself a runnable task. */
internal object NexusSignedGeometry {
    private const val TOOL="E03"
    private const val SCHEMA="asterion.knowledge-run/1"
    private val files=NexusKnowledgeFiles
    private val p=NexusCorpusProtocol
    private val roles=setOf("K02","K03","K04")
    private val fields=setOf("schema","tool","title","text","instruction","brief","construction","argument","originals")
    data class Task(val pin:NexusPrivateReviewSource.Binding,val title:String,val brief:String,val construction:String){
        fun input()=JSONObject().put("brief",brief).put("argument",construction)
        fun witness()=JSONObject().put("profile",pin.profile).put("namespace",pin.namespace)
            .put("revision",pin.revision).put("sha256",pin.sha).put("bytes",pin.bytes)
            .put("schema",SCHEMA).put("tool",TOOL)
    }

    private fun text(data:JSONObject,vararg names:String):String{
        val values=names.filter(data::has).map(data::get)
        val value=values.firstOrNull() as? String
        require(value!=null&&value.isNotBlank()&&'\u0000' !in value&&p.utf8(value).size<=1048576&&
            values.all{it==value}){"This geometry task needs one signed instruction and one signed construction description."}
        return value
    }

    internal fun task(data:JSONObject,tool:String,pin:NexusPrivateReviewSource.Binding):Task?{
        require(tool==TOOL&&pin.profile in roles)
        if(data.opt("schema")!=SCHEMA||data.opt("tool")!=TOOL)return null
        require(data.keys().asSequence().all{it in fields}){"The ordinary geometry runner cannot apply every instruction in this task."}
        require(!data.has("originals")||(data.optJSONArray("originals")?.length()==0)){
            "This task requires an embedded original. The ordinary geometry runner cannot replace it."
        }
        val brief=text(data,"text","instruction","brief")
        val construction=text(data,"construction","argument")
        val title=(data.opt("title") as? String)?.trim()?.takeIf{it.isNotEmpty()}?.take(100)
            ?: pin.profile+" geometry task"
        return Task(pin,title,brief,construction)
    }

    fun choices(c:Context,project:String,s:CancellationSignal)=
        NexusSignedTaskReader.choices(c,TOOL,project,s,roles,::task)

    fun requireCurrent(c:Context,selected:Task,project:String,s:CancellationSignal){
        require(NexusSignedTaskReader.read(c,selected.pin,TOOL,project,s,roles,::task)==selected){
            "The signed geometry task changed. Choose it again."
        }
    }

    /** In addition to its task text, an applicable learned visual study
     * contributes the real native condition. Do not silently drop it, stack
     * a different edition in the same slot, or mutate the approved defaults. */
    fun controls(c:Context,selected:Task,approved:JSONArray,signal:CancellationSignal):JSONArray{
        if(selected.pin.kind!="knowledge")return approved
        val row=files.metadata(c,selected.pin)
        if(!NexusVisualKnowledge.accepts(row,TOOL))return approved
        require(files.requireStudySelection(c,row)==selected.pin)
        val actual=NexusVisualKnowledge.production(c,TOOL,listOf(row),signal)
        require(actual.length()>0){"The selected learned geometry condition is unavailable."}
        return merge(approved,actual)
    }

    internal fun merge(approved:JSONArray,selected:JSONArray):JSONArray{
        fun rows(a:JSONArray)=List(a.length()){a.getJSONObject(it)}
        val merged=linkedMapOf<String,JSONObject>()
        for(row in rows(approved)+rows(selected)){
            val role=row.getString("profile")
            require(role in roles){"The geometry runner cannot apply this Knowledge type."}
            val prior=merged[role]
            require(prior==null||p.same(prior,row)){
                "The selected Knowledge conflicts with an approved geometry condition. Choose a compatible edition."
            }
            if(prior==null)merged[role]=row
        }
        return JSONArray(merged.values.toList())
    }
}
