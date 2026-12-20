package com.asterion.nexus

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Loaded rows are a count, not a promise of a complete remote catalogue. */
@Composable
internal fun NexusSearchReadout(count:Int,detail:String,partial:Boolean,working:Boolean,
        expanded:Boolean,toggle:()->Unit,actions:@Composable RowScope.()->Unit={}){
    val accent=if(partial)MaterialTheme.colorScheme.error else NexusVisual.silver
    Column(Modifier.fillMaxWidth().padding(bottom=6.dp)){
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
            Row(Modifier.weight(1f).clickable(onClickLabel=if(expanded)"Hide source status" else "Show source status",
                onClick=toggle).padding(horizontal=8.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.width(3.dp).height(30.dp).background(accent,RoundedCornerShape(2.dp)))
                Column(Modifier.weight(1f).padding(horizontal=10.dp)){
                    Text(if(count==1)"1 match loaded" else "$count matches loaded",
                        color=NexusVisual.text,fontWeight=FontWeight.SemiBold,fontSize=15.sp)
                    Text(detail,color=if(partial)accent else NexusVisual.muted,fontSize=12.sp,
                        maxLines=2,overflow=TextOverflow.Ellipsis)
                }
                NexusActionMark(if(expanded)"Close" else "Info",NexusVisual.silver,18)
            }
            actions()
        }
        if(working)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp),color=NexusVisual.silver,trackColor=NexusVisual.panel)
        else HorizontalDivider(color=NexusVisual.border.copy(alpha=.55f))
    }
}

/** All paths, sizes and dates stay behind one local disclosure. The open
 * handler always belongs to the exact selected source, never these pixels. */
@Composable
internal fun NexusSearchOriginal(name:String,kind:String,source:String,location:String,
        mime:String,bytes:Long,modified:Long,bitmap:Bitmap?,tile:Boolean,onOpen:()->Unit,
        fileActions:(()->Unit)?=null,selection:Boolean?=null){
    var details by remember(name,location,source,modified,bytes){mutableStateOf(false)}
    val title=if(kind=="Folder")name else name.replace('_',' ')
    val visual=kind in setOf("Book","Video","Image")
    val ratio=when(kind){"Video"->16f/9f;"Book"->.74f;else->1f}
    val openLabel=when(selection){true->"Remove from assembly";false->"Select for assembly"
        null->if(kind=="Folder")"Open folder" else "Open original"}
    @Composable fun picture(frame:Modifier){
        Box(frame.clip(RoundedCornerShape(9.dp)).background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
            if(bitmap!=null){
                Image(bitmap.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                if(kind=="Video")Surface(Modifier.align(Alignment.BottomStart).padding(6.dp),
                    shape=RoundedCornerShape(5.dp),color=NexusVisual.canvas.copy(alpha=.85f)){
                    Text("▶  Video",Modifier.padding(horizontal=6.dp,vertical=3.dp),color=NexusVisual.text,fontSize=11.sp)
                }
            }else Column(horizontalAlignment=Alignment.CenterHorizontally){
                NexusMediaGlyph(kind.lowercase(java.util.Locale.ROOT),NexusVisual.muted,Modifier.size(23.dp))
                if(visual)Text(kind,color=NexusVisual.muted,fontSize=11.sp)
            }
        }
    }
    @Composable fun caption(modifier:Modifier){
        Row(modifier,verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f).padding(start=4.dp,top=6.dp,bottom=6.dp)){
                Text(title,color=NexusVisual.text,fontWeight=FontWeight.Medium,fontSize=14.sp,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                if(source.isNotBlank())Text(source,color=NexusVisual.muted,fontSize=12.sp,
                    maxLines=if(tile)1 else 2,overflow=TextOverflow.Ellipsis)
            }
            selection?.let{Checkbox(checked=it,onCheckedChange=null,modifier=Modifier.padding(end=4.dp))}
            IconButton(onClick={details=true}){
                NexusActionMark("Info",NexusVisual.silver,17,"Details for "+name)
            }
        }
    }
    val surface=Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
    val target=if(selection==null)surface.clickable(onClickLabel=openLabel,onClick=onOpen)
        else surface.toggleable(value=selection,role=androidx.compose.ui.semantics.Role.Checkbox,onValueChange={onOpen()})
    if(tile&&visual)Column(target){
        picture(Modifier.fillMaxWidth().aspectRatio(ratio))
        caption(Modifier.fillMaxWidth())
    }else Row(target.padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
        picture(if(visual)Modifier.height(68.dp).width((68f*ratio).dp) else Modifier.size(44.dp))
        caption(Modifier.weight(1f).padding(start=6.dp))
    }
    if(details)AlertDialog(onDismissRequest={details=false},title={Text(name,maxLines=3,overflow=TextOverflow.Ellipsis)},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(source.isNotBlank())Text(source)
            if(location.isNotBlank())Text(location)
            if(kind!="Folder")Text(listOfNotNull(mime.takeIf{it.isNotBlank()},
                bytes.takeIf{it>=0}?.let{java.text.NumberFormat.getIntegerInstance().format(it)+" bytes"}).joinToString(" · "))
            if(modified>0)Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(modified)))
            fileActions?.let{showActions->
                TextButton(onClick={details=false;showActions()}){Text("File actions")}
            }
        }},
        confirmButton={TextButton(onClick={details=false;onOpen()}){Text(openLabel)}},
        dismissButton={TextButton(onClick={details=false}){Text("Close")}})
}
