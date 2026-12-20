package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.util.UUID

/** Explicit instructions are not source passages. Never reinterpret signed text,
 * an outline, document original, edit or dialogue as a generation request. */
internal object NexusSignedWriting {
    private val roles=setOf("K01","K02","K03","K04","K05","K06")
    data class Task(val pin:NexusPrivateReviewSource.Binding,val title:String,val opening:String,val directions:List<String>)
    private val fields=setOf("schema","tool","title","instruction","directions","originals","learnedDefaults")
    internal fun task(data:JSONObject,tool:String,pin:NexusPrivateReviewSource.Binding):Task?{
        require(tool=="E07" && pin.profile in roles)
        if(data.opt("schema")!="asterion.knowledge-run/1" || data.opt("tool")!=tool)return null
        if(!data.has("instruction"))return null
        require(data.keys().asSequence().all{it in fields}){"Writing cannot drop source passages, edits or conditions."}
        require(!data.has("originals") || data.getJSONArray("originals").length()==0)
        require(!data.has("learnedDefaults") || data.getJSONObject("learnedDefaults").length()==0)
        val opening=data.get("instruction")
        require(opening is String && opening.isNotBlank())
        val directions=if(data.has("directions"))data.getJSONArray("directions").let{a->
            List(a.length()){i->(a.get(i) as String).also{require(it.isNotBlank())}}
        }else emptyList()
        val title=(data.opt("title") as? String)?.trim()?.takeIf{it.isNotEmpty()}?.take(100) ?: pin.profile+" writing task"
        return Task(pin,title,opening,directions)
    }
    fun choices(c:Context,project:String,s:CancellationSignal)=
        NexusSignedTaskReader.choices(c,"E07",project,s,roles,::task)
    fun run(c:Context,producer:NexusPrivateReviewSource.Binding,project:String,selected:Task,s:CancellationSignal):NexusIntegratedResults.Saved{
        require(producer.kind=="integrated" && producer.profile=="E07")
        require(NexusSignedTaskReader.read(c,selected.pin,"E07",project,s,roles,::task)==selected){"The signed writing task changed. Choose it again."}
        val plan=NexusWritingSequence.Plan(selected.opening,selected.directions,null,"")
        var planId:String?=null
        NexusWritingSequence.run(c,producer,project,plan,s,signedTask=selected.pin,onPlan={planId=it}){}
        val id=UUID.nameUUIDFromBytes(NexusCorpusProtocol.utf8(producer.profile+"/"+producer.sha+"/"+checkNotNull(planId))).toString()
        val locator=NexusIntegratedResults.Saved(id,"E07","","text/plain","output-0.txt",0L,"",0L)
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,locator))
        require(saved.id==id && saved.profile=="E07" && saved.mime=="text/plain" && saved.project.orEmpty()==project &&
            saved.namespace==producer.namespace && saved.revision==producer.revision && saved.producer==producer.sha)
        NexusIntegratedResults.verify(file,saved,s)
        return saved
    }
}
