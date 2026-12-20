package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** The runtime first admits one signed original and exact rectangle or raster mask.
 * The app never reads a URI, public link or package chunk named by task data. */
internal object NexusSignedCanvasEdit {
    const val STAGE="nexus-signed-canvas-stage-v1"
    private const val RESOURCE="@canvas/signed-edit-original"
    private const val MASK_RESOURCE="@canvas/signed-edit-mask"
    private val p=NexusCorpusProtocol
    data class Mask(val sha:String,val bytes:Long)
    data class Source(val sha:String,val bytes:Long,val crop:NexusCanvasCrop?,val mask:Mask?=null){
        init{require((crop==null)!=(mask==null))}
    }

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
        val edit=admitted.getJSONObject("edit")
        require(p.sha.matches(sha)&&sha==signed.get("sha256")&&bytes==p.integer(signed,"bytes",1,Long.MAX_VALUE)&&
            p.same(edit,data.getJSONObject("edit")))
        val mask=if(edit.get("policy")==NexusCanvasEditRegion.Mask.POLICY){
            require(edit.length()==3&&edit.get("encoding")==NexusCanvasEditRegion.Mask.ENCODING&&
                data.getJSONArray("originals").length()==2)
            val mask=admitted.getJSONObject("mask")
            val signedMask=data.getJSONArray("originals").getJSONObject(1)
            val maskSha=mask.getString("sha256")
            val maskBytes=p.integer(mask,"bytes",1,Int.MAX_VALUE.toLong())
            require(mask.get("resource")==MASK_RESOURCE&&p.sha.matches(maskSha)&&maskSha!=sha&&edit.get("maskSha256")==maskSha&&
                mask.getString("sha256")==signedMask.getString("sha256")&&
                maskBytes==p.integer(signedMask,"bytes",1,Int.MAX_VALUE.toLong())&&maskBytes==w.toLong()*h)
            Mask(maskSha,maskBytes)
        }else{
            require(!admitted.has("mask")&&data.getJSONArray("originals").length()==1)
            null
        }
        val crop=if(mask==null)NexusCanvasEditEvidence.crop(edit,w,h) else null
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
        return NexusSignedCanvas.Task(pin,title,instruction,w,h,seed,Source(sha,bytes,crop,mask))
    }

    fun original(c:Context,native:NativePackage,task:NexusSignedCanvas.Task,dir:File,s:CancellationSignal):NexusCanvasOriginal{
        val selected=checkNotNull(task.edit)
        val file=File(dir,selected.sha+".source")
        stream(native,RESOURCE,file,selected.sha,selected.bytes,s)
        return NexusCanvasOriginal.signedStage(c,file,selected.sha,selected.bytes,task.width,task.height,s)
    }

    fun rasterMask(native:NativePackage,task:NexusSignedCanvas.Task,dir:File,s:CancellationSignal):File?{
        val mask=task.edit?.mask?:return null
        val file=File(dir,mask.sha+".mask")
        stream(native,MASK_RESOURCE,file,mask.sha,mask.bytes,s)
        return file
    }

    fun checkedMask(file:File?,task:NexusSignedCanvas.Task,s:CancellationSignal):NexusCanvasEditRegion.Mask?{
        val bound=task.edit?.mask
        require((file==null)==(bound==null))
        if(file==null)return null
        return NexusCanvasEditRegion.Mask.open(file,task.width,task.height,checkNotNull(bound).sha,s::throwIfCanceled)
    }

    private fun stream(native:NativePackage,resource:String,file:File,expected:String,length:Long,s:CancellationSignal){
        require(file.canonicalFile==file&&file.createNewFile())
        val hash=MessageDigest.getInstance("SHA-256")
        FileOutputStream(file).use{out->
            var position=0L
            while(position<length){
                s.throwIfCanceled()
                val remaining=length-position
                if(position%(8L shl 20)==0L)require(NexusPhoneBudget.spendable(checkNotNull(file.parentFile))>=minOf(remaining,8L shl 20)){
                    "Not enough private working storage for the exact embedded original."
                }
                val end=position+minOf(64L shl 10,remaining)
                val page=native.range(resource,position,end)
                require(page.size.toLong()==end-position){"The embedded original is incomplete."}
                out.write(page);hash.update(page);position=end
            }
            out.fd.sync()
        }
        require(file.length()==length&&p.hex(hash.digest())==expected){"The embedded resource differs from the signed edit."}
    }
}
