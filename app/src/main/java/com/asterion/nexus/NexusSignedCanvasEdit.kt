package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** The runtime first admits one signed original and the selected rectangle.
 * The app never reads a URI, public link or package chunk named by task data. */
internal object NexusSignedCanvasEdit {
    const val STAGE="nexus-signed-canvas-stage-v1"
    private const val RESOURCE="@canvas/signed-edit-original"
    private val p=NexusCorpusProtocol
    data class Source(val sha:String,val bytes:Long,val crop:NexusCanvasCrop)

    fun plan(native:NativePackage,data:JSONObject,tool:String,pin:NexusPrivateReviewSource.Binding):NexusSignedCanvas.Task{
        val q=JSONObject().put("method","nativeCanvas").put("mode","signed-edit")
            .put("expected",pin.revision).put("tool",tool)
        val admitted=JSONObject(native.request(q.toString()))
        return task(admitted,data,tool,pin)
    }

    internal fun task(admitted:JSONObject,data:JSONObject,tool:String,pin:NexusPrivateReviewSource.Binding):NexusSignedCanvas.Task{
        require(admitted.get("schema")=="asterion.signed-canvas-edit/1"&&admitted.get("tool")==tool&&
            admitted.get("namespace")==pin.namespace&&admitted.get("revision")==pin.revision&&admitted.get("resource")==RESOURCE)
        val w=p.integer(admitted,"width",1,Int.MAX_VALUE.toLong()).toInt()
        val h=p.integer(admitted,"height",1,Int.MAX_VALUE.toLong()).toInt()
        NexusCanvasCapacity.pixels(w,h)
        val original=admitted.getJSONObject("original")
        val bytes=p.integer(original,"bytes",1,Long.MAX_VALUE)
        val sha=original.getString("sha256")
        val signed=data.getJSONArray("originals").getJSONObject(0)
        require(p.sha.matches(sha)&&data.getJSONArray("originals").length()==1&&
            sha==signed.get("sha256")&&bytes==p.integer(signed,"bytes",1,Long.MAX_VALUE)&&
            p.same(admitted.getJSONObject("edit"),data.getJSONObject("edit")))
        val crop=NexusCanvasEditEvidence.crop(admitted.getJSONObject("edit"),w,h)
        val title=(data.opt("title") as? String)?.trim()?.takeIf{it.isNotEmpty()}?.take(100)
            ?: pin.profile+" image edit"
        val instruction=admitted.getString("instruction")
        val keys=listOf("text","instruction").filter{data.has(it)}
        require(instruction.isNotBlank()&&keys.isNotEmpty()&&keys.all{data.get(it)==instruction}&&
            data.get("schema")=="asterion.knowledge-run/1"&&data.get("tool")==tool&&
            p.integer(data,"width",1,Int.MAX_VALUE.toLong())==w.toLong()&&
            p.integer(data,"height",1,Int.MAX_VALUE.toLong())==h.toLong()&&data.get("seed")==admitted.get("seed"))
        val seed=when(val value=admitted.get("seed")){
            is String->value
            is Int,is Long->value.toString()
            else->error("Unsupported signed image seed.")
        }
        require(seed.isNotBlank())
        return NexusSignedCanvas.Task(pin,title,instruction,w,h,seed,Source(sha,bytes,crop))
    }

    fun original(c:Context,native:NativePackage,task:NexusSignedCanvas.Task,dir:File,s:CancellationSignal):NexusCanvasOriginal{
        val selected=checkNotNull(task.edit)
        val file=File(dir,selected.sha+".source")
        require(file.canonicalFile==file&&file.createNewFile())
        val hash=MessageDigest.getInstance("SHA-256")
        FileOutputStream(file).use{out->
            var position=0L
            while(position<selected.bytes){
                s.throwIfCanceled()
                val remaining=selected.bytes-position
                if(position%(8L shl 20)==0L)require(NexusPhoneBudget.spendable(dir)>=minOf(remaining,8L shl 20)){
                    "Not enough private working storage for the exact embedded original."
                }
                val end=position+minOf(64L shl 10,remaining)
                val page=native.range(RESOURCE,position,end)
                require(page.size.toLong()==end-position){"The embedded original is incomplete."}
                out.write(page);hash.update(page);position=end
            }
            out.fd.sync()
        }
        require(file.length()==selected.bytes&&p.hex(hash.digest())==selected.sha){"The embedded original differs from the signed edit."}
        return NexusCanvasOriginal.signedStage(c,file,selected.sha,selected.bytes,task.width,task.height,s)
    }
}
