package com.asterion.nexus

import android.content.Context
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
    internal fun rectangles(w:Int,h:Int,sha:String)=NexusE08VisualApertures.rectangles(w,h,sha).map{it.values()}

    internal fun aperture(file:File,w:Int,h:Int,r:NexusE08VisualApertures.Rect):ByteArray{
        val region=NexusE08VisualApertures.decode(w,h,r)
        val local=ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){decoder,info,_->
            if(info.size.width!=w||info.size.height!=h||info.isAnimated)throw Unsupported()
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setTargetSize(region.width,region.height)
            decoder.setCrop(android.graphics.Rect(region.left,region.top,region.right,region.bottom))
        }
        try{
            require(local.width==region.right-region.left&&local.height==region.bottom-region.top)
            return sampleRgb(local)
        }finally{local.recycle()}
    }

    internal fun sampleRgb(bitmap:Bitmap):ByteArray{
        val small=Bitmap.createScaledBitmap(bitmap,64,64,true)
        try{
            val packed=IntArray(4096);small.getPixels(packed,0,64,0,0,64,64)
            val sampled=ByteArray(3*4096)
            for(c in 0..2)for(i in packed.indices)sampled[c*4096+i]=(packed[i] ushr (16-8*c)).toByte()
            return sampled
        }finally{if(small!==bitmap)small.recycle()}
    }

    data class StaticRaster(val width:Int,val height:Int,val mime:String)
    /** Capability comes from decoding genuine image bytes, not a filename
     * extension or a three-format roster belonging to a different native
     * decoder. Animated sources must enter their real temporal path. */
    fun inspect(file:File,signal:CancellationSignal):StaticRaster{
        signal.throwIfCanceled();var observed:StaticRaster?=null
        try{
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){decoder,info,_->
                if(info.isAnimated||!info.mimeType.startsWith("image/"))throw Unsupported()
                val width=info.size.width;val height=info.size.height
                if(width<=0||height<=0)throw Unsupported()
                observed=StaticRaster(width,height,info.mimeType)
                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(1,1)
            }.recycle()
            signal.throwIfCanceled();return observed?:throw Unsupported()
        }catch(e:ImageDecoder.DecodeException){throw Unsupported()}
        catch(_:OutOfMemoryError){throw NexusResidentBudget.MemoryPressure()}
    }
    fun extent(file:File,signal:CancellationSignal):Pair<Int,Int> =
        inspect(file,signal).let{it.width to it.height}
    fun capture(file:File,sha:String,bytes:Long,signal:CancellationSignal,current:()->Unit,first:Long?=null,
                expectedExtent:Pair<Int,Int>?=null,verifiedSource:(()->Boolean)?=null,context:Context?=null,reservedBytes:Long=0L):List<Window>{
        fun verify()=verifiedSource?.invoke()?:NexusOriginalStore.matches(file,bytes,sha){signal.throwIfCanceled()}
        current();require(verify())
        val (width,height)=if(verifiedSource!=null&&expectedExtent!=null)expectedExtent else extent(file,signal)
        if(expectedExtent!=null)require(expectedExtent==(width to height))
        try{
            val result=ArrayList<Window>()
            val coverage=first?.let{NexusE08VisualApertures.Coverage(width,height,sha)}
            val rects=if(first==null)NexusE08VisualApertures.rectangles(width,height,sha)
                else requireNotNull(coverage).batch(first)
            val cached=if(context!=null&&coverage!=null&&verifiedSource!=null)
                NexusE08VisualTileCache.prepare(context,file,sha,width,height,coverage,signal,current,::verify,reservedBytes)else null
            for((index,rect) in rects.withIndex()){
                current();signal.throwIfCanceled()
                val sampled=if(cached!=null&&first!=null)try{
                    cached.read(first+index)?:aperture(file,width,height,rect)
                }catch(_:Exception){signal.throwIfCanceled();NexusE08VisualTileCache.remove(file);aperture(file,width,height,rect)}
                else aperture(file,width,height,rect)
                for(phase in 0..3)result.add(Window(rect.values(),width,height,phase,sampled))
            }
            current();require(verify())
            return result
        }catch(e:ImageDecoder.DecodeException){throw Unsupported()}
        catch(_:OutOfMemoryError){throw NexusResidentBudget.MemoryPressure()}
    }
    fun request(asset:ByteArray,id:String,binding:String,sha:String,windows:List<Window>,maximum:Long,parent:JSONObject?,tier:NexusE08CapacityTiers.Tier=NexusE08CapacityTiers.get("historic"),paired:JSONArray?=null):JSONObject{
        require(asset.size==tier.rawBytes&&hash(asset)==tier.rawSha&&windows.isNotEmpty()&&windows.size<=16)
        val template=JSONObject(String(asset,Charsets.UTF_8));val arch=template.getJSONObject("architecture")
        val src=arch.getJSONObject("source").put("approvalBinding",binding).put("visualWindows",JSONArray(windows.map{it.evidence(sha)}))
        require(src.optString("recognitionCapacityTier","historic")==tier.id)
        parent?.let{src.put("visualParent",it)}
        val plan=JSONObject().put("steps",16).put("checkpoint_every",4).put("seed",binding.take(12).toLong(16))
            .put("learning_rate",.001).put("weight_decay",.01).put("gradient_clip",1.0).put("maximum_sample_bytes",1 shl 20)
            .put("device","cpu").put("stages",template.getJSONArray("stages"))
        return JSONObject().put("schema","asterion.initial-native-acquisition/1").put("job",id).put("profile","E08")
            .put("authority",JSONObject().put("partition","construction").put("learningAllowed",true).put("sealedTruth",false)
                .put("originals",JSONArray().put(sha)).put("maximumStorageBytes",maximum))
            .put("proposal",JSONObject().put("architecture",arch).put("acquisition",plan))
            .put("samples",JSONArray(windows.mapIndexed{i,w->w.row(sha,i)})).also{NexusE08PairedGrowth.apply(it,paired);NexusE08CapacityTiers.bindWork(it)}
    }
}
