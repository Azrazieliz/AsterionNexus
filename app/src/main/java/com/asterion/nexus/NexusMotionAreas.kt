package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/** The exact opening source and the actual studied pixels, not a list
 * position or URI that can later resolve to different content. */
internal data class NexusMotionAreas(val sha:String,val rgba:String,val mask:Int){
    init{require(mask in 1..65535&&rgba.length==32*32*8)}

    fun trackingView():Bitmap{
        val pixels=IntArray(32*32){i->Integer.rotateRight(rgba.substring(8*i,8*i+8).toLong(16).toInt(),8)}
        return Bitmap.createBitmap(pixels,32,32,Bitmap.Config.ARGB_8888)
    }
}

private data class MotionRegionView(val sha:String,val rgba:String,val bitmap:Bitmap,val detailed:Boolean)

@Composable
internal fun MotionRegionPicker(c:Context,uri:Uri,state:NexusMotionAreas?,enabled:Boolean,
                                restored:NexusKnowledgeDraft.Regions?,
                                pending:(Boolean)->Unit,update:(NexusMotionAreas?)->Unit){
    var opened by remember{mutableStateOf(state!=null)}
    var problem by remember{mutableStateOf<String?>(null)}
    if(!opened){
        OutlinedButton(enabled=enabled,onClick={opened=true;problem=null;pending(true)}){
            Text(if(restored==null)"Choose motion regions" else "Reopen ${Integer.bitCount(restored.mask)} saved regions")
        }
        if(restored==null)Text("All 16 regions are included by default.")
        else{
            Text("Check the original frame again to recover the exact selection.")
            TextButton(enabled=enabled,onClick={update(null);pending(false)}){Text("Use full frame instead")}
        }
        return
    }
    val viewport=with(LocalDensity.current){336.dp.roundToPx()}
        .coerceAtMost(c.resources.displayMetrics.widthPixels).coerceAtLeast(1)
    val signal=remember(uri,viewport){CancellationSignal()}
    var preview by remember(signal){mutableStateOf<MotionRegionView?>(null)}
    val currentState by rememberUpdatedState(state)
    val currentRestored by rememberUpdatedState(restored)
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        problem=null
        pending(true)
        // Keep ownership across the worker-to-main cancellation boundary.
        // withContext may discard a completed worker result on cancellation.
        val unshown=AtomicReference<Bitmap?>()
        try{
            val opening=withContext(Dispatchers.IO){
                NexusVisualKnowledge.motionRegionFrame(c,uri,viewport,signal).also{unshown.set(it.preview)}
            }
            signal.throwIfCanceled()
            val checked=currentState?.also{require(it.sha==opening.sha&&it.rgba==opening.rgba){
                "The opening frame changed. Check the original again."
            }}?:currentRestored?.reopen(uri.toString(),opening.sha,opening.rgba)
                ?:NexusMotionAreas(opening.sha,opening.rgba,65535)
            // Budget or decoder refusal for display must not disable the grid.
            // Never construct a fallback from a changed or unverified frame.
            val bitmap=opening.preview?:checked.trackingView().also{unshown.set(it)}
            val display=MotionRegionView(opening.sha,opening.rgba,bitmap,opening.preview!=null)
            signal.throwIfCanceled()
            update(checked)
            // Published frames are owned by the active composition. Do not
            // recycle a bitmap that an Image may still be drawing.
            preview=display
            unshown.set(null)
            pending(false)
        }catch(cancel:CancellationException){throw cancel}
        catch(cancel:OperationCanceledException){throw CancellationException("Motion preview cancelled",cancel)}
        catch(_:OutOfMemoryError){problem="Not enough memory to preview this original."}
        catch(e:Exception){problem=e.message?:"Cannot open this frame."}
        finally{unshown.getAndSet(null)?.recycle()}
    }
    Text("Choose the areas whose movement should guide Animation. Motion tracking uses a separate 32 × 32 sample.")
    val displayed=preview?.takeIf{state!=null&&it.sha==state.sha&&it.rgba==state.rgba}
    if(state!=null&&displayed!=null){
        val frame=remember(displayed.bitmap){displayed.bitmap.asImageBitmap()}
        val description=if(displayed.detailed)"Opening frame under the study grid" else "32 × 32 tracking view under the study grid"
        if(!displayed.detailed)Text("A detailed preview is unavailable. You can still select regions on the verified 32 × 32 tracking view.")
        Box(Modifier.widthIn(max=336.dp).fillMaxWidth().aspectRatio(1f)){
            Image(frame,description,Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
            Column(Modifier.fillMaxSize()){
                repeat(4){r->
                    Row(Modifier.weight(1f).fillMaxWidth()){
                        repeat(4){col->
                            val bit=1 shl (4*r+col)
                            val selected=(state.mask and bit)!=0
                            Box(Modifier.weight(1f).fillMaxHeight()
                                .background(Color.Black.copy(alpha=if(selected)0.06f else 0.72f))
                                .border(1.dp,Color.White.copy(alpha=0.65f))
                                .semantics{contentDescription="Motion row ${r+1}, column ${col+1}"}
                                .toggleable(selected,enabled=enabled&&state.mask!=bit,role=Role.Checkbox){
                                    update(state.copy(mask=state.mask xor bit))
                                },contentAlignment=Alignment.Center){
                                if(selected)Text("✓",color=Color.White,modifier=Modifier.background(Color.Black.copy(alpha=0.65f)).padding(3.dp))
                            }
                        }
                    }
                }
            }
        }
        Text("${Integer.bitCount(state.mask)} of 16 selected. At least one selected region must track in every interval.")
        Row{
            TextButton(enabled=enabled,onClick={update(state.copy(mask=65535))}){Text("Select all")}
            TextButton(enabled=enabled,onClick={update(state.copy(mask=state.mask and -state.mask))}){Text("Keep first only")}
        }
    }else if(problem==null)LinearProgressIndicator(Modifier.fillMaxWidth())else Text(problem.orEmpty())
    TextButton(enabled=enabled,onClick={signal.cancel();opened=false;update(null);pending(false)}){Text("Use full frame instead")}
}
