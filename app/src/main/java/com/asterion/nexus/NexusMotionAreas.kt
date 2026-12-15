package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The exact opening source and the actual studied pixels, not a list
 * position or URI that can later resolve to different content. */
internal data class NexusMotionAreas(val sha:String,val rgba:String,val mask:Int){
    init{require(mask in 1..65535&&rgba.length==32*32*8)}

    fun view():Bitmap{
        val pixels=IntArray(32*32){i->Integer.rotateRight(rgba.substring(8*i,8*i+8).toLong(16).toInt(),8)}
        return Bitmap.createBitmap(pixels,32,32,Bitmap.Config.ARGB_8888)
    }
}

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
    val signal=remember(uri){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(uri){
        if(state==null)try{
            val frame=withContext(Dispatchers.IO){NexusVisualKnowledge.projection(c,uri,signal)}
            signal.throwIfCanceled()
            val sha=frame.getString("sha256")
            val rgba=frame.getString("rgba")
            update(restored?.reopen(uri.toString(),sha,rgba)?:NexusMotionAreas(sha,rgba,65535))
            pending(false)
        }catch(cancel:CancellationException){throw cancel}
        catch(e:Exception){problem=e.message?:"Cannot open this frame."}
    }
    Text("Include the areas whose movement should guide Animation. The grid stays fixed on screen. Separate Motion studies may share a clock if overlapping movements agree.")
    if(state!=null){
        val frame=remember(state.sha,state.rgba){state.view().asImageBitmap()}
        Box(Modifier.widthIn(max=336.dp).fillMaxWidth().aspectRatio(1f)){
            Image(frame,"Opening frame under the study grid",Modifier.fillMaxSize())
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
    TextButton(enabled=enabled,onClick={opened=false;update(null);pending(false)}){Text("Use full frame instead")}
}
