package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.asterion.runtime.NativePackage
import org.json.JSONObject

/** A task is data, never a package-supplied grant or a command to another app.
 * An ordinary generation run may read a scoped, exact retained Knowledge edition.
 * Embedded edits, structured scenes and appearance-only files are not text tasks. */
internal object NexusSignedCanvas {
    private val files=NexusKnowledgeFiles
    private val p=NexusCorpusProtocol
    data class Task(val pin:NexusPrivateReviewSource.Binding,val title:String,val direction:String,
                    val width:Int,val height:Int,val seed:String)
    data class Choices(val tasks:List<Task>,val unavailable:Int)
    private val roles=setOf("K01","K02","K03","K04")
    private val fields=setOf("schema","tool","title","text","instruction","width","height","seed","learnedDefaults","originals")
    private fun integer(data:JSONObject,key:String,default:Int):Int{
        if(!data.has(key))return default
        val n=data.get(key)
        require(n is Int || n is Long){"Signed image dimensions must be whole numbers."}
        val value=(n as Number).toLong()
        require(value in 1..Int.MAX_VALUE.toLong())
        return value.toInt()
    }
    internal fun task(data:JSONObject,tool:String,pin:NexusPrivateReviewSource.Binding):Task? {
        require(pin.profile in roles && NexusImageEntry.applies(tool))
        if(data.opt("schema")!="asterion.knowledge-run/1" || data.opt("tool")!=tool)return null
        require(data.keys().asSequence().all{it in fields}){"This image task has instructions the learned canvas cannot apply."}
        require(!data.has("originals") || data.getJSONArray("originals").length()==0){"This task needs its embedded originals. It cannot run as a new image."}
        if(data.has("learnedDefaults")){
            val defaults=data.getJSONObject("learnedDefaults")
            require(defaults.keys().asSequence().all{key->key in setOf("width","height","seed") && defaults.get(key)==data.opt(key)})
        }
        val directions=listOf("text","instruction").filter{data.has(it)}.map{data.get(it)}
        if(directions.isEmpty())return null
        require(directions.all{it is String && it.isNotBlank()} && directions.distinct().size==1)
        val width=integer(data,"width",512);val height=integer(data,"height",512)
        NexusCanvasCapacity.pixels(width,height)
        val seed=if(!data.has("seed"))"1" else when(val v=data.get("seed")){
            is String->v
            is Int,is Long->v.toString()
            else->error("Unsupported signed image seed.")
        }
        require(seed.isNotBlank())
        val title=(data.opt("title") as? String)?.trim()?.takeIf{it.isNotEmpty()}?.take(100) ?: pin.profile+" image task"
        return Task(pin,title,directions.first() as String,width,height,seed)
    }
    private fun read(c:Context,pin:NexusPrivateReviewSource.Binding,tool:String,project:String,s:CancellationSignal):Task?{
        require(NexusImageEntry.applies(tool) && pin.profile in roles)
        s.throwIfCanceled()
        val row=when(pin.kind){
            "knowledge"->files.metadata(c,pin).also{
                require(files.requireStudySelection(c,it)==pin && it.optString("project","").let{pr->pr.isEmpty()||pr==project})
            }
            "first"->NexusFirstFiles.receipt(c,pin.key).also{
                require(it.get("published")==false && it.get("qualityAccepted")==false && NexusFirstFiles.binding(it)==pin)
            }
            else->error("Unapproved Knowledge source.")
        }
        val file=if(pin.kind=="knowledge")files.file(c,pin) else
            requireNotNull(NexusFirstFiles.baseline(c,pin.profile,pin.namespace,pin.revision,pin.sha,pin.bytes))
        val grant=NexusNativeTaskOptions.parse(row.getJSONObject("opening").toString())
        val options=p.copy(grant.trust).put("compute",false).put("edit",false).put("revision",pin.revision)
            .put("preservedBaselineSha256",pin.sha)
        NexusNativeTaskOptions.applyOpeningGrant(options,grant)
        NexusNativeHost.initialize(c);NexusResidentBudget.requireOpening(c,options)
        return NativePackage(file,options.toString()).use{n->
            s.setOnCancelListener(n::cancel)
            try{
                s.throwIfCanceled()
                val cap=JSONObject(n.request("""{"method":"capabilities"}"""))
                require(cap.get("authority")=="Authorized" && cap.get("namespace")==pin.namespace && cap.get("revision")==pin.revision &&
                    cap.get("profile")==pin.profile && cap.get("compute")==false && cap.get("edit")==false &&
                    cap.get("preservedBaselineSha256")==pin.sha)
                fun q(op:String)=JSONObject().put("method","nativeQuery").put("operation",op).put("namespace",pin.namespace).put("revision",pin.revision)
                val meta=JSONObject(n.request(q("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
                require(meta.getBoolean("complete") && meta.getString("profile")==pin.profile)
                val id=meta.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                val rows=JSONObject(n.request(q("get").put("kind","objects").put("id",id).put("limit",1).toString())).getJSONArray("records")
                require(rows.length()==1)
                val record=rows.getJSONObject(0)
                require(record.get("id")==id && record.get("type")=="asterion:profile")
                val data=record.getJSONObject("payload").getJSONObject("data")
                val signed=data.optJSONObject("knowledgeRun") ?: return@use null
                require(!data.has("originals") || data.getJSONArray("originals").length()==0)
                // Never discard signed dependency instructions or substitute a local dependency.
                if(signed.opt("tool")==tool)require(meta.getJSONArray("dependencies").length()==0){"This task requires signed dependencies that are not bound here."}
                s.throwIfCanceled()
                task(signed,tool,pin)
            }finally{s.setOnCancelListener(null)}
        }
    }
    fun choices(c:Context,tool:String,project:String,s:CancellationSignal):Choices{
        var unavailable=0
        val rows=files.entries(c,s){unavailable++}
        val first=NexusFirstFiles.entries(c)
        val pins=rows.filter{it.optString("profile") in roles&&it.optString("project","").let{pr->pr.isEmpty()||pr==project}}.map(files::binding)+
            first.filter{!it.optBoolean("incomplete") && it.optString("profile") in roles}.map(NexusFirstFiles::binding)
        val result=mutableListOf<Task>()
        for(pin in pins){
            try{read(c,pin,tool,project,s)?.let(result::add)}
            catch(stop:OperationCanceledException){throw stop}
            catch(stop:java.io.InterruptedIOException){throw stop}
            catch(_:Exception){s.throwIfCanceled();unavailable++}
        }
        return Choices(result,unavailable)
    }
    fun run(c:Context,producer:NexusPrivateReviewSource.Binding,project:String,chosen:Task,s:CancellationSignal):NexusIntegratedResults.Saved{
        require(producer.kind=="integrated" && NexusImageEntry.applies(producer.profile))
        require(read(c,chosen.pin,producer.profile,project,s)==chosen){"The selected image task changed. Choose it again."}
        val plan=if(chosen.width>4096||chosen.height>4096)NexusCanvasCapacity.Plan(
            NexusCanvasCapacity.inspect(c,producer,s),chosen.width,chosen.height,false) else null
        val row=if(chosen.pin.kind=="knowledge")files.metadata(c,chosen.pin)else null
        val conditions=if(row!=null && NexusVisualKnowledge.accepts(row,producer.profile))listOf(row)else emptyList()
        var saved:NexusIntegratedResults.Saved?=null
        NexusProgressiveCanvas.run(c,producer,chosen.direction,chosen.width,chosen.height,chosen.seed,conditions,null,null,s,
            approved=plan,project=project,signedSource=chosen.pin,onSaved={saved=it}){}
        return checkNotNull(saved){"The canvas did not reopen its saved PNG."}
    }
}
