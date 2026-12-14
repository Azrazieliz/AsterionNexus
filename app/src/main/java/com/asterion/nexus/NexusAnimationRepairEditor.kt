package com.asterion.nexus

import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable internal fun AnimationRepairEditor(pin:NexusPrivateReviewSource.Binding,parent:String,shot:E04Shot,
    repair:E04Repair?,enabled:Boolean,update:(E04Repair?)->Unit){
    var expanded by remember{mutableStateOf(repair!=null)}
    val app=LocalContext.current.applicationContext
    var frame by remember{mutableIntStateOf(repair?.first?:0)}
    var picture by remember(frame){mutableStateOf<Bitmap?>(null)}
    var error by remember(frame){mutableStateOf(false)}
    OutlinedButton(enabled=enabled,onClick={expanded=!expanded}){
        Text(if(expanded)"Hide area controls" else if(repair==null)"Protect part of this shot" else "Review protected area")
    }
    if(!expanded)return
    val signal=remember(frame){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        try{
            picture=withContext(Dispatchers.IO){
                val saved=NexusIntegratedResults.sequence(app,pin,parent)
                val index=saved.take.shots.indexOfFirst{it.id==shot.id}
                require(index>=0&&saved.take.shots[index].frames==shot.frames&&frame in 0 until shot.frames)
                val first=saved.take.shots.take(index).sumOf{it.frames}
                val codec=saved.codec
                NexusIntegratedResults.verify(saved.file,saved.saved,signal)
                codec.open(saved.file,saved.digest).use{reader->
                    repeat(first+frame){signal.throwIfCanceled();reader.next()}
                    val row=reader.next()
                    val pixels=IntArray(row.size/4){i->
                        val at=i*4
                        ((row[at+3].toInt() and 255) shl 24) or ((row[at].toInt() and 255) shl 16) or
                            ((row[at+1].toInt() and 255) shl 8) or (row[at+2].toInt() and 255)
                    }
                    Bitmap.createBitmap(pixels,codec.w,codec.h,Bitmap.Config.ARGB_8888)
                }
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error=true}
        catch(_:OutOfMemoryError){error=true}
    }
    Text("Parent frame "+frame+" of 0–"+(shot.frames-1)+". Tap opposite corners of the area that can change. All other output pixels must stay identical.")
    if(repair!=null)TextButton(enabled=enabled,onClick={update(null);expanded=false}){Text("Allow the entire shot")}
    var seek by remember(frame){mutableStateOf(frame.toString())}
    Row(verticalAlignment=Alignment.CenterVertically){
        OutlinedTextField(seek,{seek=it.filter{c->c in '0'..'9'}.take(10)},Modifier.weight(1f),
            label={Text("Preview frame")},singleLine=true,enabled=enabled)
        val target=seek.toIntOrNull()
        TextButton(enabled=enabled&&target!=null&&target in 0 until shot.frames,onClick={frame=checkNotNull(target)}){Text("Show")}
    }
    val image=picture
    if(image==null){
        Text(if(error)"Unable to verify the original shot." else "Reopening the protected original…")
        return
    }
    val w=image.width;val h=image.height
    val draft=repair?:E04Repair(w,h,0,shot.frames)
    val accent=MaterialTheme.colorScheme.primary
    var corner by remember(frame){mutableStateOf<Pair<Int,Int>?>(null)}
    Box(Modifier.fillMaxWidth().aspectRatio(w.toFloat()/h)){
        Image(image.asImageBitmap(),"Original frame; select allowed repair area",Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize().pointerInput(enabled,frame,draft,corner){
            if(enabled)detectTapGestures{tap->
                val x=(tap.x*w/size.width).toInt().coerceIn(0,w-1)
                val y=(tap.y*h/size.height).toInt().coerceIn(0,h-1)
                val start=corner
                if(start==null){
                    corner=x to y
                    // Immediately limit to the tapped pixel. A single tap,
                    // close or interruption cannot broaden the repair.
                    update(draft.copy(left=x,top=y,right=x+1,bottom=y+1))
                }else{
                    update(draft.copy(left=minOf(x,start.first),top=minOf(y,start.second),
                        right=maxOf(x,start.first)+1,bottom=maxOf(y,start.second)+1))
                    corner=null
                }
            }
        }){
            val dx=size.width/w;val dy=size.height/h
            if(repair!=null){
                val at=Offset(draft.left*dx,draft.top*dy)
                val rect=Size((draft.right-draft.left)*dx,(draft.bottom-draft.top)*dy)
                if(frame>=draft.first&&frame<draft.until)drawRect(accent.copy(alpha=0.2f),at,rect)
                drawRect(accent,at,rect,style=Stroke(2.dp.toPx()))
            }
        }
    }
    if(corner!=null)Text("Tap the other corner.")
    if(repair==null){
        TextButton(enabled=enabled,onClick={update(draft.copy(first=frame,until=frame+1))}){Text("Limit to this frame")}
        return
    }
    Text("Can change · x "+draft.left+"–"+(draft.right-1)+", y "+draft.top+"–"+(draft.bottom-1)+
        " · frames "+draft.first+"–"+(draft.until-1))
    Row{
        TextButton(enabled=enabled,onClick={update(draft.copy(first=frame,until=maxOf(draft.until,frame+1)))}){Text("Start here")}
        TextButton(enabled=enabled,onClick={update(draft.copy(first=minOf(draft.first,frame),until=frame+1))}){Text("End here")}
        TextButton(enabled=enabled,onClick={update(draft.copy(first=0,until=shot.frames))}){Text("All frames")}
    }
    Row(verticalAlignment=Alignment.CenterVertically){
        Checkbox(draft.threshold!=null,onCheckedChange={update(draft.copy(threshold=if(it)128 else null))},enabled=enabled)
        Text("Narrow this area on each frame using Animation’s learned edit mask")
    }
    draft.threshold?.let{minimum->
        Text("Keep only edit scores at or above "+minimum+" / 255. The estimate is not independently qualified. It cannot expand the box or time range.")
        Slider(minimum.toFloat(),{update(draft.copy(threshold=it.toInt().coerceIn(1,255)))},enabled=enabled,valueRange=1f..255f)
    }
    if(runCatching{draft.check(shot.frames,w,h)}.isFailure)
        Text("Narrow the area or time, or explicitly allow the whole shot.",color=MaterialTheme.colorScheme.error)
}
