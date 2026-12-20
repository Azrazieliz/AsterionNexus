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
                    val width:Int,val height:Int,val seed:String,val edit:NexusSignedCanvasEdit.Source?=null)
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
    private fun resolve(data:JSONObject,tool:String,pin:NexusPrivateReviewSource.Binding,native:NativePackage):Task?{
        if(data.opt("schema")!="asterion.knowledge-run/1"||data.opt("tool")!=tool)return null
        // Never reinterpret an embedded edit as an ordinary image.
        if(data.has("edit")||data.optJSONArray("originals")?.length()?.let{it>0}==true)
            return NexusSignedCanvasEdit.plan(native,data,tool,pin)
        return task(data,tool,pin)
    }

    fun choices(c:Context,tool:String,project:String,s:CancellationSignal):Choices{
        val all=NexusSignedTaskReader.choicesNative(c,tool,project,s,roles,::resolve)
        return Choices(all.tasks,all.unavailable)
    }

    fun run(c:Context,producer:NexusPrivateReviewSource.Binding,project:String,chosen:Task,s:CancellationSignal):NexusIntegratedResults.Saved{
        require(producer.kind=="integrated" && NexusImageEntry.applies(producer.profile))
        fun guard(){
            s.throwIfCanceled()
            if(chosen.pin.kind=="knowledge"){
                val row=files.metadata(c,chosen.pin)
                require(files.requireStudySelection(c,row)==chosen.pin&&row.optString("project","").let{it.isEmpty()||it==project})
            }else require(NexusFirstFiles.binding(NexusFirstFiles.receipt(c,chosen.pin.key))==chosen.pin)
        }
        val row=if(chosen.pin.kind=="knowledge")files.metadata(c,chosen.pin)else null
        val conditions=if(row!=null && NexusVisualKnowledge.accepts(row,producer.profile)){
            require(NexusCanvasKnowledgeScope.applies(chosen.pin.profile,chosen.edit!=null)){
                "The task includes a visual condition that the regional renderer cannot apply."
            }
            listOf(row)
        }else emptyList()
        val approved=if(chosen.width>4096||chosen.height>4096)NexusCanvasCapacity.Plan(
            NexusCanvasCapacity.inspect(c,producer,s),chosen.width,chosen.height,chosen.edit!=null) else null
        fun render(inputs:Pair<NexusCanvasOriginal?,NexusCanvasEditRegion.Mask?>):NexusIntegratedResults.Saved{
            val source=inputs.first
            guard()
            val rect=chosen.edit?.crop?.let{android.graphics.Rect(it.left,it.top,it.right,it.bottom)}
            require((source==null)==(rect==null&&inputs.second==null))
            var saved:NexusIntegratedResults.Saved?=null
            NexusProgressiveCanvas.run(c,producer,chosen.direction,chosen.width,chosen.height,chosen.seed,conditions,null,rect,s,
                approved=approved,project=project,signedSource=chosen.pin,retainedEdit=source,
                beforeSignedSave=::guard,signedMask=inputs.second,onSaved={saved=it}){}
            return checkNotNull(saved){"The canvas did not reopen its saved PNG."}
        }
        if(chosen.edit==null){
            require(NexusSignedTaskReader.readNative(c,chosen.pin,producer.profile,project,s,roles,::resolve)==chosen){
                "The selected image task changed. Choose it again."
            }
            return render(null to null)
        }
        val root=java.io.File(c.cacheDir.canonicalFile,NexusSignedCanvasEdit.STAGE).also{
            require(it.canonicalFile==it&&(it.isDirectory||it.mkdir()||it.isDirectory))
        }
        return NexusPortableStage.open(root,s::throwIfCanceled).use{stage->
            val staged=checkNotNull(NexusSignedTaskReader.readNative(c,chosen.pin,producer.profile,project,s,roles){data,t,p,n->
                require(resolve(data,t,p,n)==chosen){"The signed edit changed. Choose it again."}
                NexusSignedCanvasEdit.original(c,n,chosen,stage.directory,s) to
                    NexusSignedCanvasEdit.rasterMask(n,chosen,stage.directory,s)
            })
            NexusSignedCanvasEdit.checkedMask(staged.second,chosen,s).use{mask->render(staged.first to mask)}
        }
    }
}
