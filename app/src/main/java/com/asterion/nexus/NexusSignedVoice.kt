package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** A signed K01 task supplies literal words to one exact admitted Voice.
 * It cannot enroll recordings, transfer a voice, write a consent approval,
 * change language inventory, or route to a reviewed edition. */
internal object NexusSignedVoice {
    private val p=NexusCorpusProtocol
    private val roles=setOf("K01")
    private val fields=setOf("schema","tool","title","text","producer","seed","learnedDefaults","originals")
    private val producerFields=setOf("profile","namespace","revision","sha256","bytes")

    data class Producer(val namespace:String,val revision:String,val sha:String,val bytes:Long){
        fun matches(pin:NexusPrivateReviewSource.Binding):Boolean=
            pin.kind=="integrated" && pin.profile=="E06" && pin.namespace==namespace && pin.revision==revision &&
                pin.sha==sha && pin.bytes==bytes
    }
    data class Task(val pin:NexusPrivateReviewSource.Binding,val producer:Producer,val title:String,val text:String,val seed:String)

    internal fun task(data:JSONObject,tool:String,pin:NexusPrivateReviewSource.Binding):Task?{
        require(tool=="E06" && pin.profile in roles)
        if(data.opt("schema")!="asterion.knowledge-run/1" || data.opt("tool")!=tool || !data.has("text"))return null
        require(data.keys().asSequence().all{it in fields}){"Extra recordings, voices or audio instructions require an independently approved production path."}
        require(!data.has("originals") || data.getJSONArray("originals").length()==0)
        if(data.has("learnedDefaults")){
            val defaults=data.getJSONObject("learnedDefaults")
            require(defaults.keys().asSequence().all{k->k=="seed" && defaults.get(k)==data.opt(k)})
        }
        val binding=data.getJSONObject("producer")
        require(binding.keys().asSequence().toSet()==producerFields && binding.get("profile")=="E06")
        val n=binding.get("bytes")
        require(n is Int || n is Long){"The producer extent must be an exact whole number."}
        val exact=Producer(binding.getString("namespace"),binding.getString("revision"),binding.getString("sha256"),(n as Number).toLong())
        require(p.uuid.matches(exact.namespace) && p.sha.matches(exact.revision) && p.sha.matches(exact.sha) && exact.bytes>0L)
        val text=data.get("text")
        require(text is String && text.length in 1..131072 && text.isNotBlank() && text==text.trim() &&
            text.none{it.code<32 || it=='\u0085' || it=='\u2028' || it=='\u2029'}){
            "This route needs one complete literal spoken phrase, without control characters or line breaks."
        }
        val literal=NexusVoiceScript.rows(text,true)
        require(literal.size==1 && literal.single().getString("text")==text)
        val seed=if(!data.has("seed"))"1" else when(val v=data.get("seed")){
            is String->v
            is Int,is Long->v.toString()
            else->error("Unsupported signed Voice seed.")
        }
        require(seed.isNotBlank())
        val title=(data.opt("title") as? String)?.trim()?.takeIf{it.isNotEmpty()}?.take(100) ?: "Spoken phrase"
        return Task(pin,exact,title,text,seed)
    }
    fun choices(c:Context,producer:NexusPrivateReviewSource.Binding,project:String,s:CancellationSignal):NexusSignedTaskReader.Choices<Task>{
        require(NexusControlAssetWork.general(c,"E06")==producer){"The general Voice edition changed. Reopen Voice."}
        val options=NexusSignedTaskReader.choices(c,"E06",project,s,roles,::task)
        val matched=options.tasks.filter{it.producer.matches(producer)}
        return NexusSignedTaskReader.Choices(matched,options.unavailable+options.tasks.size-matched.size)
    }
    fun run(c:Context,producer:NexusPrivateReviewSource.Binding,project:String,selected:Task,s:CancellationSignal):NexusIntegratedResults.Saved{
        require(selected.producer.matches(producer) && NexusControlAssetWork.general(c,"E06")==producer){
            "The exact Voice edition named by this task is not the current approved edition."
        }
        require(NexusSignedTaskReader.read(c,selected.pin,"E06",project,s,roles,::task)==selected){
            "The selected Voice task changed. Choose it again."
        }
        val result=NexusVoicePhrases.produce(c,producer,selected.text,selected.seed,0,null,false,s,
            project=project,literalText=true,signedTask=selected.pin){}
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,result))
        require(saved==result && saved.profile=="E06" && saved.revision==producer.revision && saved.producer==producer.sha &&
            saved.namespace==producer.namespace && saved.project.orEmpty()==project && saved.mime=="audio/wav")
        NexusIntegratedResults.verify(file,saved,s)
        return saved
    }
}
