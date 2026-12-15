package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.*

/** Reads approved retained output pixels without changing either result.
 * A displayed region is not an inference, original-pixel receipt or visual
 * quality score. Portably decoded RGBA may be color/precision converted. */
internal object NexusImageDetailRegion {
    private val p=NexusCorpusProtocol
    data class Size(val width:Int,val height:Int)
    data class Anchor(val left:Int,val top:Int,val width:Int,val height:Int)
    data class Source(val saved:NexusIntegratedResults.Saved,val path:File,val size:Size,
                      val stamp:Long,val device:Long,val inode:Long){
        fun current(c:Context):File{
            val (item,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved))
            require(item==saved&&file==path&&file.canonicalFile==file&&file.length()==saved.bytes&&file.lastModified()==stamp)
            val now=android.system.Os.stat(file.path)
            require(now.st_dev==device&&now.st_ino==inode&&now.st_size==saved.bytes)
            return file
        }
    }
    fun at(size:Size,width:Int,height:Int,x:Int,y:Int):Anchor{
        require(width in 1..size.width&&height in 1..size.height&&x in 0..1000&&y in 0..1000)
        // Fraction selects a viewport within each image, with real exact
        // integer offsets. Matching extents always select matching pixels.
        val left=((size.width-width).toLong()*x/1000).toInt()
        val top=((size.height-height).toLong()*y/1000).toInt()
        return Anchor(left,top,width,height)
    }
    fun bounds(vararg sizes:Size,available:Long):Size{
        require(sizes.isNotEmpty()&&available>=0L)
        // Two visible ARGB previews, transient decoder and UI copies. This
        // limits a display tile, not the accepted source dimensions.
        val side=minOf(640,sqrt(available/48.0).toInt())
        require(side>=32){"Not enough working memory to open a detail tile"}
        return Size(minOf(side,sizes.minOf{it.width}),minOf(side,sizes.minOf{it.height}))
    }
    fun source(c:Context,f:NexusIntegratedResults.Saved,signal:CancellationSignal):Source{
        require(f.profile in setOf("E01","E02")&&f.mime=="image/png"&&p.sha.matches(f.sha))
        val (found,original)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,f))
        require(f==found)
        val id=android.system.Os.stat(original.path)
        val modified=original.lastModified()
        NexusIntegratedResults.verify(original,f,signal)
        val config=BitmapFactory.Options().apply{inJustDecodeBounds=true;inScaled=false}
        BitmapFactory.decodeFile(original.path,config)
        require(config.outWidth>0&&config.outHeight>0&&config.outMimeType=="image/png")
        return Source(f,original,Size(config.outWidth,config.outHeight),modified,id.st_dev,id.st_ino)
            .also{it.current(c)}
    }
    data class Difference(val pixels:Int,val changed:Int,val meanChannelDelta:Double)
    fun difference(width:Int,height:Int,check:()->Unit,a:(Int,IntArray)->Unit,b:(Int,IntArray)->Unit):Difference{
        require(width>0&&height>0)
        val pixels=Math.multiplyExact(width,height)
        val first=IntArray(width);val second=IntArray(width)
        var changed=0;var absolute=0L
        for(y in 0 until height){
            check();a(y,first);b(y,second)
            for(x in 0 until width){
                val lhs=first[x];val rhs=second[x]
                if(lhs==rhs)continue
                changed++
                for(shift in 0..24 step 8)
                    absolute+=kotlin.math.abs(((lhs ushr shift) and 255)-((rhs ushr shift) and 255))
            }
        }
        return Difference(pixels,changed,absolute/(4.0*pixels))
    }

    @Suppress("DEPRECATION")
    fun tile(c:Context,source:Source,area:Anchor,signal:CancellationSignal):Bitmap{
        val opened=source.current(c)
        signal.throwIfCanceled()
        val decoder=checkNotNull(BitmapRegionDecoder.newInstance(opened.path,false))
        try{
            require(decoder.width==source.size.width&&decoder.height==source.size.height)
            val rect=Rect(area.left,area.top,area.left+area.width,area.top+area.height)
            val output=checkNotNull(decoder.decodeRegion(rect,BitmapFactory.Options().apply{
                inPreferredConfig=Bitmap.Config.ARGB_8888;inSampleSize=1;inScaled=false
            }))
            try{
                signal.throwIfCanceled()
                require(output.width==area.width&&output.height==area.height)
                source.current(c)
                return output
            }catch(failure:Throwable){output.recycle();throw failure}
        }finally{decoder.recycle()}
    }
}

private data class DetailPair(val anchors:List<NexusImageDetailRegion.Anchor>,val bits:List<Bitmap>,
                              val difference:NexusImageDetailRegion.Difference?)

@Composable
internal fun NexusImageDetailReview(first:NexusIntegratedResults.Saved,second:NexusIntegratedResults.Saved){
    val c=LocalContext.current.applicationContext
    var expanded by remember(first,second){mutableStateOf(false)}
    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Close original-size detail" else "Compare original-size detail")}
    if(!expanded)return
    var x by rememberSaveable(first.sha,second.sha){mutableIntStateOf(500)}
    var y by rememberSaveable(first.sha,second.sha){mutableIntStateOf(500)}
    var viewB by rememberSaveable(first.sha,second.sha){mutableStateOf(false)}
    var attempts by remember(first,second){mutableIntStateOf(0)}
    val verification=remember(first,second,attempts){CancellationSignal()}
    var opened by remember(verification){mutableStateOf<List<NexusImageDetailRegion.Source>?>(null)}
    var error by remember(verification){mutableStateOf(false)}
    DisposableEffect(verification){onDispose{verification.cancel()}}
    LaunchedEffect(verification){
        try{
            opened=readResultWindow{
                listOf(first,second).map{NexusImageDetailRegion.source(c,it,verification)}
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){error=true}
    }
    val sources=opened
    if(error){
        Text("The exact original-size tiles are unavailable. The retained images are unchanged.",style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={attempts++}){Text("Retry detail")}
        return
    }
    if(sources==null){
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("Checking both retained PNGs before opening their pixels…",style=MaterialTheme.typography.labelSmall)
        return
    }
    val same=sources[0].size==sources[1].size
    Text(if(same)"Same pixel rectangle from both originals. Switch A/B without moving the crop."
         else "Source dimensions differ. Both tiles use the same position within their own frame, not a pixel registration.",
        style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted)
    var applied by remember(verification){mutableStateOf(x to y)}
    LaunchedEffect(x,y){delay(100);applied=x to y}
    val signal=remember(verification,applied){CancellationSignal()}
    var pair by remember(signal){mutableStateOf<DetailPair?>(null)}
    var tileFailed by remember(signal){mutableStateOf(false)}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        val held=ArrayList<Bitmap>(2)
        var transferred=false
        try{
            val result=readResultWindow{
                val vm=Runtime.getRuntime()
                val available=(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())).coerceAtLeast(0L)
                val m=NexusImageDetailRegion.bounds(*sources.map{it.size}.toTypedArray(),available=available)
                val regions=sources.map{NexusImageDetailRegion.at(it.size,m.width,m.height,applied.first,applied.second)}
                for(i in sources.indices)held.add(NexusImageDetailRegion.tile(c,sources[i],regions[i],signal))
                val delta=if(!same)null else NexusImageDetailRegion.difference(m.width,m.height,signal::throwIfCanceled,
                    {y,row->held[0].getPixels(row,0,m.width,0,y,m.width,1)},
                    {y,row->held[1].getPixels(row,0,m.width,0,y,m.width,1)})
                DetailPair(regions,held.toList(),delta)
            }
            pair=result
            transferred=true
        }catch(cancel:CancellationException){throw cancel}
        catch(_:OutOfMemoryError){tileFailed=true}
        catch(_:Exception){tileFailed=true}
        finally{if(!transferred)held.forEach{it.recycle()}}
    }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        FilterChip(!viewB,{viewB=false},{Text("Original A")})
        FilterChip(viewB,{viewB=true},{Text("Original B")})
    }
    val result=pair
    if(result==null){
        if(tileFailed)Text("The selected region could not be decoded. Select another position or retry.",style=MaterialTheme.typography.bodySmall)
        else LinearProgressIndicator(Modifier.fillMaxWidth())
    }else{
        val images=result.bits
        DisposableEffect(images){onDispose{images.forEach{it.recycle()}}}
        val i=if(viewB)1 else 0
        val area=result.anchors[i]
        Image(images[i].asImageBitmap(),if(viewB)"Original B detail" else "Original A detail",
            modifier=Modifier.fillMaxWidth().heightIn(min=96.dp,max=300.dp).background(NexusVisual.imageBackdrop),
            contentScale=ContentScale.Fit)
        Text("x "+area.left+", y "+area.top+" · "+area.width+" × "+area.height+" source pixels · displayed as an Android color preview",
            style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted)
        result.difference?.let{delta->
            Text(delta.changed.toString()+" of "+delta.pixels+" decoded preview pixels differ · mean channel difference "+
                String.format(java.util.Locale.ROOT,"%.1f",delta.meanChannelDelta)+
                " / 255. This compares the displayed colors, not native protected samples or image quality.",
                style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted)
        }
    }
    Text("Horizontal position",style=MaterialTheme.typography.labelMedium)
    Slider(value=x/1000f,onValueChange={x=(it*1000f).roundToInt()},
        modifier=Modifier.semantics{contentDescription="Horizontal source detail position"})
    Text("Vertical position",style=MaterialTheme.typography.labelMedium)
    Slider(value=y/1000f,onValueChange={y=(it*1000f).roundToInt()},
        modifier=Modifier.semantics{contentDescription="Vertical source detail position"})
}
