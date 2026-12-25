package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Measured pixels from the verified original, never inferred labels.
 * Native derives the masked input and held-out RGB/contrast targets. */
internal object NexusE08VisualSamples {
    const val ASSET="asterion/recognition-library-graphs-v1.json"
    const val ASSET_SHA="4c2cea31b07b8d4f67f2ab98e1b503b1f72e4e487dc2e7076e16fb4eedd639b6"
    const val STAGE="recognition.masked-visual"
    private val p=NexusCorpusProtocol
    class Unsupported:IllegalArgumentException("The selected original cannot be decoded into a still visual observation.")
    data class Window(val rect:List<Int>,val width:Int,val height:Int,val phase:Int,val pixels:ByteArray){
        fun evidence(sha:String)=JSONObject().put("originalSha256",sha).put("orientedExtent",JSONArray(listOf(width,height)))
            .put("rect",JSONArray(rect)).put("phase",phase).put("pixelSha256",hash(pixels))
        fun row(sha:String,index:Int)=JSONObject().put("stage","stage-0").put("evidence",JSONArray().put(sha))
            .put("fields",JSONObject().put("window",index).put("originalRgb",JSONObject()
                .put("shape",JSONArray(listOf(1,3,64,64))).put("dtype","f32le")
                .put("values",JSONArray(pixels.map{it.toInt() and 255}))))
    }
    private fun hash(raw:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    internal fun rectangles(w:Int,h:Int,sha:String):List<List<Int>>{
        require(w>0&&h>0&&p.sha.matches(sha))
        val full=listOf(0,0,w,h)
        val tiles=(0..3).map{i->
            val l=if(i%2==0)0 else w/2;val t=if(i/2==0)0 else h/2
            val r=if(i%2==0)maxOf(1,w/2) else w;val b=if(i/2==0)maxOf(1,h/2) else h
            listOf(l,t,r-l,b-t)
        }
        // Three deterministic detail apertures and global composition;
        // every original selects a rotated subset rather than always center.
        return (listOf(full)+(0 until 3).map{tiles[(sha.take(2).toInt(16)+it)%4]}).distinct()
    }
    fun capture(file:File,sha:String,bytes:Long,signal:CancellationSignal,current:()->Unit):List<Window>{
        current();require(NexusOriginalStore.matches(file,bytes,sha){signal.throwIfCanceled()})
        var width=0;var height=0
        val preview=try{ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){decoder,info,_->
            if(info.isAnimated||info.mimeType !in setOf("image/png","image/jpeg","image/webp"))throw Unsupported()
            width=info.size.width;height=info.size.height
            if(width<=0||height<=0)throw Unsupported()
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            // The global/detail crops are explicitly derived representations;
            // original data remains independently verified and unmodified.
            decoder.setTargetSize(256,256)
        }}catch(e:ImageDecoder.DecodeException){throw Unsupported()}
        try{
            val result=ArrayList<Window>()
            for(rect in rectangles(width,height,sha)){
                current()
                val x=(rect[0].toLong()*256/width).toInt().coerceIn(0,255)
                val y=(rect[1].toLong()*256/height).toInt().coerceIn(0,255)
                val right=((rect[0].toLong()+rect[2])*256/width).toInt().coerceIn(x+1,256)
                val bottom=((rect[1].toLong()+rect[3])*256/height).toInt().coerceIn(y+1,256)
                val local=Bitmap.createBitmap(preview,x,y,right-x,bottom-y)
                val small=Bitmap.createScaledBitmap(local,64,64,true)
                try{
                    val packed=IntArray(4096);small.getPixels(packed,0,64,0,0,64,64)
                    val sampled=ByteArray(3*4096)
                    for(c in 0..2)for(i in packed.indices)sampled[c*4096+i]=(packed[i] ushr (16-8*c)).toByte()
                    for(phase in 0..3)result.add(Window(rect,width,height,phase,sampled))
                }finally{if(small!==local&&small!==preview)small.recycle();if(local!==preview)local.recycle()}
            }
            current();return result
        }finally{preview.recycle()}
    }
    fun request(asset:ByteArray,id:String,binding:String,sha:String,windows:List<Window>,maximum:Long,parent:JSONObject?):JSONObject{
        require(hash(asset)==ASSET_SHA&&windows.isNotEmpty()&&windows.size<=16)
        val template=JSONObject(String(asset,Charsets.UTF_8));val arch=template.getJSONObject("architecture")
        val src=arch.getJSONObject("source").put("approvalBinding",binding).put("visualWindows",JSONArray(windows.map{it.evidence(sha)}))
        parent?.let{src.put("visualParent",it)}
        val plan=JSONObject().put("steps",16).put("checkpoint_every",4).put("seed",binding.take(12).toLong(16))
            .put("learning_rate",.001).put("weight_decay",.01).put("gradient_clip",1.0).put("maximum_sample_bytes",1 shl 20)
            .put("device","cpu").put("stages",template.getJSONArray("stages"))
        return JSONObject().put("schema","asterion.initial-native-acquisition/1").put("job",id).put("profile","E08")
            .put("authority",JSONObject().put("partition","construction").put("learningAllowed",true).put("sealedTruth",false)
                .put("originals",JSONArray().put(sha)).put("maximumStorageBytes",maximum))
            .put("proposal",JSONObject().put("architecture",arch).put("acquisition",plan))
            .put("samples",JSONArray(windows.mapIndexed{i,w->w.row(sha,i)}))
    }
}
