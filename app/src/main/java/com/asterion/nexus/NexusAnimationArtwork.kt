package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

/** A retained E01/E02 result, not a document path, signer key or training
 * grant. Capture both the exact original bytes and the edition which made
 * them. A same-hash replacement under another ID is not a substitute. */
internal data class E04Artwork(
    val profile:String,val result:String,val file:String,val bytes:Long,val sha:String,
    val namespace:String,val producer:String,val revision:String
){
    init{
        val p=NexusCorpusProtocol
        require(profile in setOf("E01","E02")&&p.uuid.matches(result)&&file.matches(Regex("output-[0-9]+\\.png")))
        require(p.uuid.matches(namespace)&&bytes>0&&listOf(sha,producer,revision).all{p.sha.matches(it)})
    }
    fun json()=JSONObject().put("profile",profile).put("result",result).put("file",file).put("bytes",bytes)
        .put("sha256",sha).put("namespace",namespace).put("producer",producer).put("revision",revision)
    fun label()=profile+" · "+sha.take(12)+" · edition "+revision.take(10)
    companion object{
        fun read(row:JSONObject)=E04Artwork(row.getString("profile"),row.getString("result"),row.getString("file"),
            row.getLong("bytes"),row.getString("sha256"),row.getString("namespace"),row.getString("producer"),row.getString("revision"))
        private fun resolve(c:Context,selection:NexusIntegratedResults.Saved,signal:CancellationSignal,project:String?=null,
                            approving:Boolean=false):Pair<E04Artwork,File>{
            require(selection.mime=="image/png"&&selection.profile in setOf("E01","E02"))
            val files=NexusIntegratedResults
            val (saved,file)=files.resolve(c,files.uri(c,selection))
            if(approving)require(saved==selection){"That artwork receipt changed. Refresh and choose it again."}
            if(project!=null)require(saved.project==project){"A staged source must belong to this project"}
            require(saved.bytes==selection.bytes&&saved.sha==selection.sha&&saved.mime==selection.mime)
            val receipt=File(file.parentFile,"receipt.json")
            require(receipt.isFile&&receipt.canonicalFile==receipt&&NexusJournalWire.admitLocal(receipt.length(),copies=12))
            val row=JSONObject(receipt.readText())
            require(row.getString("schema")=="nexus.generated-content/1"&&row.getString("id")==saved.id&&row.getString("profile")==saved.profile)
            val pin=E04Artwork(saved.profile,saved.id,saved.file,saved.bytes,saved.sha,row.getString("namespace"),
                row.getString("executableSha256"),row.getString("revision"))
            files.verify(file,saved,signal)
            return pin to file
        }
        fun approve(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal,project:String?=null)=
            resolve(c,saved,signal,project,approving=true).first
    }

    /** Inference input only. Decode at a safe scale, fit rather than stretch,
     * retain transparent margins, and keep the original PNG immutable. */
    fun sample(c:Context,w:Int,h:Int,signal:CancellationSignal,matte:List<E04Point> = emptyList(),
               project:String?=null,bounds:((RectF)->Unit)?=null):ByteArray{
        val selected=NexusIntegratedResults.Saved(result,profile,"","image/png",file,bytes,sha,0L)
        val (current,source)=resolve(c,selected,signal,project)
        require(current==this){"The approved artwork changed. Restore it or explicitly choose another."}
        val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(source.path,opts)
        val width=opts.outWidth;val height=opts.outHeight
        require(width>0&&height>0&&opts.outMimeType=="image/png")
        val scale=minOf(w.toDouble()/width,h.toDouble()/height)
        val sampledWidth=width*scale;val sampledHeight=height*scale
        val available=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        require(w.toLong()*h*48<available/2){"Not enough safe working memory to project the artwork"}
        opts.inJustDecodeBounds=false
        opts.inSampleSize=1
        while(maxOf(width,height)/opts.inSampleSize/2>=maxOf(sampledWidth,sampledHeight).coerceAtLeast(1.0)){
            opts.inSampleSize=Math.multiplyExact(opts.inSampleSize,2)
        }
        opts.inPreferredConfig=Bitmap.Config.ARGB_8888
        opts.inScaled=false
        signal.throwIfCanceled()
        val decoded=checkNotNull(BitmapFactory.decodeFile(source.path,opts))
        try{
            val target=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            try{
                val x=(w-sampledWidth).toFloat()/2;val y=(h-sampledHeight).toFloat()/2
                val rect=RectF(x,y,w-x,h-y)
                bounds?.invoke(RectF(rect))
                val canvas=Canvas(target)
                if(matte.isNotEmpty()){
                    require(matte.size>=3)
                    val clip=android.graphics.Path()
                    for((i,point) in matte.withIndex()){
                        val px=x+point.u.toFloat()*rect.width()
                        val py=y+point.v.toFloat()*rect.height()
                        if(i==0)clip.moveTo(px,py)else clip.lineTo(px,py)
                    }
                    clip.close()
                    require(canvas.clipPath(clip)){"The outline falls outside the selected artwork"}
                }
                canvas.drawBitmap(decoded,null,rect,Paint(Paint.FILTER_BITMAP_FLAG))
                val row=IntArray(w)
                val picture=ByteArray(Math.multiplyExact(Math.multiplyExact(w,h),4))
                repeat(h){line->
                    signal.throwIfCanceled()
                    target.getPixels(row,0,w,0,line,w,1)
                    for((col,pixel) in row.withIndex()){
                        val offset=(line*w+col)*4
                        picture[offset]=(pixel ushr 16).toByte();picture[offset+1]=(pixel ushr 8).toByte()
                        picture[offset+2]=pixel.toByte();picture[offset+3]=(pixel ushr 24).toByte()
                    }
                }
                return picture
            }finally{target.recycle()}
        }finally{decoded.recycle()}
    }
}

@Composable internal fun AnimationArtPicker(enabled:Boolean,project:String?=null,onSelected:(E04Artwork)->Unit){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val accept by rememberUpdatedState(onSelected)
    val ready by rememberUpdatedState(enabled)
    var open by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    val signal=remember(project){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    TextButton(onClick={open=!open;error=""},enabled=enabled&&!busy){Text(if(open)"Close artwork" else "Choose retained artwork")}
    if(open){
        Text("Only choose artwork you may use for this animation. This won't train a model or share the source.")
        CreativeResultPicker(listOf("E01","E02"),"image/png",enabled&&!busy,project,personalRelevance=true){item->
                busy=true
                scope.launch{
                    try{
                        val art=withContext(Dispatchers.IO){E04Artwork.approve(app,item,signal,project)}
                        signal.throwIfCanceled()
                        if(ready){accept(art);open=false}
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){error="That artwork is no longer available at the selected revision."}
                    finally{busy=false}
                }
        }
        if(busy)Text("Checking the retained original…")
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
    }
}
