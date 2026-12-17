package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlin.math.roundToInt

private data class CropTile(val bitmap:Bitmap,val sample:NexusCanvasCrop.Sample)

/** BitmapRegionDecoder matches the production raster's encoded orientation.
 * Never substitute an EXIF-adjusted gallery thumbnail for crop coordinates. */
@Suppress("DEPRECATION")
private fun loadCanvasTile(source:NexusCanvasOriginal,window:NexusCanvasCrop.Window,size:IntSize):CropTile {
    val budget=NexusDecodeBudget.region()
    val sample=checkNotNull(window.tile(size.width,size.height,budget.perDecodePixels))
    val area=sample.raw
    val decoder=checkNotNull(BitmapRegionDecoder.newInstance(source.current().path,false))
    try{
        check(decoder.width==source.width&&decoder.height==source.height)
        if(Thread.currentThread().isInterrupted)throw InterruptedException()
        val bitmap=checkNotNull(decoder.decodeRegion(Rect(area.left,area.top,area.right,area.bottom),
            BitmapFactory.Options().apply{
                inPreferredConfig=Bitmap.Config.ARGB_8888
                inScaled=false
                inSampleSize=sample.step
            }))
        try{
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            if(sample.step==1)check(bitmap.width==area.width&&bitmap.height==area.height)
            check(bitmap.width.toLong()*bitmap.height<=budget.perDecodePixels)
            source.current()
            return CropTile(bitmap,sample)
        }catch(failure:Throwable){bitmap.recycle();throw failure}
    }finally{decoder.recycle()}
}

@Composable internal fun NexusCanvasSelection(source:NexusCanvasOriginal,area:NexusCanvasCrop?,text:String,
                                             enabled:Boolean,whole:Boolean,locked:Boolean=false,
                                             technical:Boolean=true,change:(String)->Unit){
    key(source.sha){
        var draw by rememberSaveable{mutableStateOf(true)}
        var numeric by rememberSaveable{mutableStateOf(false)}
        var viewport by remember{mutableStateOf(IntSize.Zero)}
        var gesture by remember{mutableStateOf<NexusCanvasCrop?>(null)}
        var tile by remember(source){mutableStateOf<CropTile?>(null)}
        var loading by remember(source){mutableStateOf(false)}
        var failed by remember(source){mutableStateOf(false)}
        var retry by remember{mutableIntStateOf(0)}
        val latestChange by rememberUpdatedState(change)
        val vw=viewport.width.coerceAtLeast(1).toFloat()
        val vh=viewport.height.coerceAtLeast(1).toFloat()
        val fit=minOf(vw/source.width,vh/source.height)
        val base=minOf(fit,1f)
        val maxScale=maxOf(8f/base,fit/base)
        val fitted=NexusImageTransform.Value(fit/base,0f,0f)
        var transform by remember(viewport,source){mutableStateOf(fitted)}
        fun window():NexusCanvasCrop.Window{
            val scale=base.toDouble()*transform.scale
            return NexusCanvasCrop.Window(source.width,source.height,
                (vw-source.width*scale)/2+transform.x,(vh-source.height*scale)/2+transform.y,scale)
        }
        fun move(zoom:Float,pan:Offset=Offset.Zero,anchor:Offset=Offset(vw/2,vh/2)){
            transform=NexusImageTransform.apply(transform,zoom,pan.x,pan.y,anchor.x,anchor.y,
                vw,vh,source.width*base,source.height*base,maxScale)
        }
        val view=window()
        LaunchedEffect(source,view,viewport,retry,enabled){
            if(viewport==IntSize.Zero||!enabled){
                tile=null;loading=false
                return@LaunchedEffect
            }
            failed=false;loading=true
            try{
                if(tile!=null)delay(115)
                tile=runInterruptible(Dispatchers.IO){loadCanvasTile(source,view,viewport)}
            }catch(e:CancellationException){throw e}
            catch(_:Exception){tile=null;failed=true}
            catch(_:OutOfMemoryError){tile=null;failed=true}
            finally{loading=false}
        }

        val current=gesture?:area
        val description=if(current==null)"No editable area selected"
            else "Editable ${current.width} × ${current.height} pixels · ${source.width.toLong()*source.height-current.area} protected"
        if(enabled){
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                if(!locked)FilterChip(selected=draw,onClick={draw=true},label={Text("Select")})
                if(!locked)FilterChip(selected=!draw,onClick={draw=false},label={Text("Pan")})
                TextButton(onClick={transform=fitted}){Text("Fit")}
                TextButton(onClick={move(1f/base/transform.scale)}){Text("1:1")}
                TextButton(onClick={move(2f)}){Text("Zoom in")}
                TextButton(onClick={move(0.5f)}){Text("Zoom out")}
            }
            val edge=MaterialTheme.colorScheme.primary
            val stageHeight=(LocalConfiguration.current.screenHeightDp*0.44f).coerceIn(208f,428f)
            Box(Modifier.fillMaxWidth().height(stageHeight.dp)
                .clipToBounds().background(Color(0xff090a0d)).onSizeChanged{viewport=it}){
                Canvas(Modifier.fillMaxSize().semantics{
                    contentDescription="Original in stored orientation. $description. Exact pixel fields available below."
                }.pointerInput(source,viewport,draw,locked){
                    awaitEachGesture{
                        val start=awaitFirstDown(requireUnconsumed=false)
                        var shifting=locked||!draw
                        var moving=false
                        val from=start.position
                        try{
                            while(true){
                                val event=awaitPointerEvent()
                                val held=event.changes.count{it.pressed}
                                if(held==0){
                                    if(!shifting&&tile!=null&&!failed)gesture?.let{latestChange(it.coordinates)}
                                    break
                                }
                                if(event.changes.any{it.isConsumed})break
                                if(held>1){shifting=true;gesture=null}
                                if(shifting){
                                    val anchor=event.calculateCentroid(useCurrent=false)
                                    if(anchor!=Offset.Unspecified)move(event.calculateZoom(),event.calculatePan(),anchor)
                                }else{
                                    val to=event.changes.first().position
                                    if(!moving&&(to-from).getDistance()>=viewConfiguration.touchSlop)moving=true
                                    if(moving)gesture=window().drag(from.x.toDouble(),from.y.toDouble(),to.x.toDouble(),to.y.toDouble())
                                }
                                if(shifting||moving)event.changes.forEach{it.consume()}
                            }
                        }finally{gesture=null}
                    }
                }){
                    tile?.let{shown->
                        val raw=shown.sample.raw
                        val left=view.x(raw.left).roundToInt()
                        val top=view.y(raw.top).roundToInt()
                        drawImage(shown.bitmap.asImageBitmap(),dstOffset=IntOffset(left,top),
                            dstSize=IntSize((view.x(raw.right).roundToInt()-left).coerceAtLeast(1),
                                (view.y(raw.bottom).roundToInt()-top).coerceAtLeast(1)),
                            filterQuality=if(view.scale>=1&&shown.sample.step==1)FilterQuality.None else FilterQuality.Low)
                    }
                    current?.let{r->
                        val l=view.x(r.left).toFloat();val t=view.y(r.top).toFloat()
                        val right=view.x(r.right).toFloat();val bottom=view.y(r.bottom).toFloat()
                        val shade=Color.Black.copy(alpha=0.59f)
                        val y=t.coerceIn(0f,size.height)
                        val end=bottom.coerceIn(y,size.height)
                        drawRect(shade,Offset.Zero,Size(size.width,y))
                        drawRect(shade,Offset(0f,end),Size(size.width,size.height-end))
                        drawRect(shade,Offset(0f,y),Size(l.coerceIn(0f,size.width),end-y))
                        val x=right.coerceIn(0f,size.width)
                        drawRect(shade,Offset(x,y),Size(size.width-x,end-y))
                        val cropSize=Size(right-l,bottom-t)
                        drawRect(Color.Black,Offset(l,t),cropSize,style=Stroke(3.dp.toPx()))
                        drawRect(edge,Offset(l,t),cropSize,style=Stroke(1.5.dp.toPx()))
                    }
                }
                if(loading)LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.BottomCenter))
                if(failed)TextButton(onClick={retry++},modifier=Modifier.align(Alignment.Center)){
                    Text("Preview unavailable · Retry")
                }
            }
            val step=tile?.sample?.step
            Text((if(locked)"Signed edit area. Drag to move the view." else if(draw)"Drag over the pixels to change." else "Drag to move the image.")+
                " Pinch to zoom. Stored orientation · ${(view.scale*100).roundToInt()}%"+
                if(step!=null&&step>1)" · 1/$step preview" else "",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(description,style=MaterialTheme.typography.bodyMedium)
        if(enabled&&!locked){
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())){
                if(technical) TextButton(onClick={numeric=!numeric}){Text(if(numeric)"Hide coordinates" else "Exact pixels")}
                if(whole)TextButton(onClick={change("0 0 ${source.width} ${source.height}")}){Text("Whole image")}
                if(text.isNotBlank())TextButton(onClick={change("")}){Text("Clear area")}
            }
            if(numeric&&technical){
                OutlinedTextField(text,{change(it.take(96))},Modifier.fillMaxWidth(),singleLine=true,
                    isError=text.isNotBlank()&&area==null,label={Text("Left  top  right  bottom")},
                    supportingText={Text("Pixels from the top left. Right and bottom edges are exclusive.")})
            }
        }
    }
}
