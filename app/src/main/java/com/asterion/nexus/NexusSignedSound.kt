package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** One fixed section of the existing native Sound score. A K05 Artist
 * reference without an actual E05 task is not treated as an instruction. */
internal object NexusSignedSound {
    private val roles=setOf("K05")
    private val fields=setOf("schema","tool","title","instruction","score","bpm","beats","bars","sections","seed","learnedDefaults","originals")
    data class Task(val pin:NexusPrivateReviewSource.Binding,val title:String,val direction:String,val score:String,
                    val bpm:Int,val beats:Int,val bars:Int,val seed:String)
    private fun integer(d:JSONObject,key:String):Int{
        val value=d.get(key)
        require(value is Int || value is Long){"A signed score clock must use whole numbers."}
        val n=(value as Number).toLong()
        require(n in 1..Int.MAX_VALUE.toLong())
        return n.toInt()
    }
    internal fun task(data:JSONObject,tool:String,pin:NexusPrivateReviewSource.Binding):Task?{
        require(tool=="E05" && pin.profile in roles)
        if(data.opt("schema")!="asterion.knowledge-run/1" || data.opt("tool")!=tool || !data.has("instruction"))return null
        require(data.keys().asSequence().all{it in fields}){"This route cannot discard other score material."}
        require(!data.has("originals") || data.getJSONArray("originals").length()==0)
        require(!data.has("sections") || integer(data,"sections")==1){"This score requests multiple sections."}
        if(data.has("learnedDefaults")){
            val defaults=data.getJSONObject("learnedDefaults")
            require(defaults.keys().asSequence().all{k->k in setOf("bpm","beats","bars","seed","sections") && defaults.get(k)==data.opt(k)})
        }
        val direction=data.get("instruction")
        require(direction is String && direction.isNotBlank())
        val score=if(data.has("score")){
            val phrase=data.get("score")
            require(phrase is String && phrase.isNotBlank() && phrase.lineSequence().count()==1)
            phrase
        }else{
            val from=NexusSoundEstimate.taskScore(true,direction,"")
            require(from.problem==null && from.fromBrief && from.score.isNotBlank())
            from.score
        }
        require('|' !in score){"This route needs a single fixed phrase, not alternatives."}
        val bpm=integer(data,"bpm");val beats=integer(data,"beats");val bars=integer(data,"bars")
        NexusSoundEstimate.sections(listOf(score),bpm,beats,bars)
        val seed=if(!data.has("seed"))"1" else when(val v=data.get("seed")){
            is String->v
            is Int,is Long->v.toString()
            else->error("Unsupported sound seed.")
        }
        require(seed.isNotBlank())
        val title=(data.opt("title") as? String)?.trim()?.takeIf{it.isNotEmpty()}?.take(100) ?: "Sound task"
        return Task(pin,title,direction,score,bpm,beats,bars,seed)
    }
    fun choices(c:Context,project:String,s:CancellationSignal)=NexusSignedTaskReader.choices(c,"E05",project,s,roles,::task)
    fun run(c:Context,producer:NexusPrivateReviewSource.Binding,project:String,selected:Task,s:CancellationSignal):NexusIntegratedResults.Saved{
        require(producer.kind=="integrated" && producer.profile=="E05")
        require(NexusSignedTaskReader.read(c,selected.pin,"E05",project,s,roles,::task)==selected){"The selected Sound task changed. Choose it again."}
        val info=NexusSoundEstimate.inspect(c,producer,null,s)
        val limit=NexusSoundWorkIdentity.DEFAULT_MAX_WAVE
        val check=NexusSoundEstimate.preview(info,selected.direction,selected.score,selected.bpm.toString(),selected.beats.toString(),
            selected.bars.toString(),limit shr 20,false,false)
        check.problem?.let{error(it)}
        val row=if(selected.pin.kind=="knowledge")NexusKnowledgeFiles.metadata(c,selected.pin)else null
        val artist=row?.takeIf{NexusVisualKnowledge.accepts(it,"E05")}
        val result=NexusArrangement.run(c,producer,selected.direction,listOf(selected.score),selected.bpm,selected.beats,selected.bars,
            selected.seed,artist,s,maximumWave=limit,project=project,signedTask=selected.pin){}
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,result))
        require(saved==result && saved.profile=="E05" && saved.revision==producer.revision && saved.producer==producer.sha &&
            saved.namespace==producer.namespace && saved.project.orEmpty()==project && saved.mime=="audio/wav")
        NexusIntegratedResults.verify(file,saved,s)
        return saved
    }
}
