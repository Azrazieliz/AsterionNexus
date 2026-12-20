package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** Exact ordered fixed sections of the existing native Sound score. A K05
 * Artist reference without an actual E05 task is not an instruction. */
internal object NexusSignedSound {
    private val roles=setOf("K05")
    private val fields=setOf("schema","tool","title","instruction","score","bpm","beats","bars","sections","seed","learnedDefaults","originals")
    data class Task(val pin:NexusPrivateReviewSource.Binding,val title:String,val direction:String,val score:List<String>,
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
        if(data.has("learnedDefaults")){
            val defaults=data.getJSONObject("learnedDefaults")
            require(defaults.keys().asSequence().all{k->k in setOf("bpm","beats","bars","seed","sections") && defaults.get(k)==data.opt(k)})
        }
        val direction=data.get("instruction")
        require(direction is String && direction.isNotBlank())
        // The signed score string uses the existing E05 section separator.
        // Do not trim, omit blank sections, collapse author-specified lines
        // or choose an alternative on the author's behalf.
        val raw=if(data.has("score"))data.get("score") else direction
        require(raw is String && raw.length in 1..131072)
        val score=raw.split('\n',limit=129)
        require(score.size in 1..128 && (data.has("score") || score.size==1)){
            "Provide an explicit signed score with at most 128 sections."
        }
        require(score.all{it.isNotBlank()&&it==it.trim()&&'|' !in it&&
            it.none(Char::isISOControl)&&it.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8)==it}){
            "Use exact fixed sections on separate lines, with no blank lines or alternatives."
        }
        require(!data.has("sections") || integer(data,"sections")==score.size){
            "The signed section count does not match the ordered score."
        }
        val bpm=integer(data,"bpm");val beats=integer(data,"beats");val bars=integer(data,"bars")
        require(NexusSoundEstimate.sections(score,bpm,beats,bars).map{it.single()}==score){
            "The native Sound section syntax would change this signed score."
        }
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
        val sections=NexusSoundEstimate.sections(selected.score,selected.bpm,selected.beats,selected.bars)
        require(sections.map{it.single()}==selected.score){"The signed score changed."}
        info.layout.checkText(selected.direction,sections)
        val space=NexusSoundEstimate.space(info.layout,sections.size,selected.bpm,selected.beats,selected.bars,false,info.oneCopy)
        require(space.wave<=limit){"This exact score exceeds the ordinary Sound WAV limit."}
        val row=if(selected.pin.kind=="knowledge")NexusKnowledgeFiles.metadata(c,selected.pin)else null
        val artist=row?.takeIf{NexusVisualKnowledge.accepts(it,"E05")}
        val result=NexusArrangement.run(c,producer,selected.direction,selected.score,selected.bpm,selected.beats,selected.bars,
            selected.seed,artist,s,maximumWave=limit,project=project,signedTask=selected.pin){}
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,result))
        require(saved==result && saved.profile=="E05" && saved.revision==producer.revision && saved.producer==producer.sha &&
            saved.namespace==producer.namespace && saved.project.orEmpty()==project && saved.mime=="audio/wav")
        NexusIntegratedResults.verify(file,saved,s)
        return saved
    }
}
