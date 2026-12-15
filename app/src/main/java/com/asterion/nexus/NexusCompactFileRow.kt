package com.asterion.nexus

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** Compact technical-file presentation shared by cloud and local browsing.
 * Every action opens the actual original or its existing native details.
 * It does not generate image placeholders or acquire archive contents just
 * to draw a listing. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NexusCompactFileRow(
    name:String,mime:String,length:Long,modified:Long,folder:Boolean=false,
    account:String?=null,selected:Boolean=false,onOpen:()->Unit,
    onSelect:(()->Unit)?=null,onDetails:(()->Unit)?=null,audioKey:String?=null,
    png:android.net.Uri?=null,observed:NexusObservedDeviceImage?=null
){
    val audio=if(!folder&&mime.startsWith("audio/"))NexusObservedAudio.current(audioKey) else null
    val artwork=audio?.artwork()?.takeUnless{it.isRecycled}
    val extension=name.substringAfterLast('.',"").take(12).uppercase(Locale.ROOT)
    val hasCard=if(png!=null&&!folder)NexusCardMarker.present(png,observed) else false
    val kind=remember(folder,name,mime,hasCard){
        when{
            folder->"Folder"
            hasCard->"Character card marker"
            NexusAsterionPackage.supports(name,mime)->"Asterion file"
            NexusGltfActivity.supports(mime,name)->if(extension in setOf("PMX","PMD"))"MMD model" else "3D scene"
            NexusMesh.supported(mime,name)->"Geometry"
            NexusArchiveOperation.supported(mime,name)->"Archive"
            mime.startsWith("audio/")->"Audio"
            mime.startsWith("image/")->"Image"
            mime.startsWith("video/")->"Video"
            mime.startsWith("text/")->"Text"
            mime.contains("pdf",true)->"Document"
            else->"File"
        }
    }
    val size=remember(length){when{
        length<0->"Size unavailable"
        length<1024->"$length B"
        length<1024L*1024->String.format(Locale.ROOT,"%.1f KiB",length/1024.0)
        length<1024L*1024*1024->String.format(Locale.ROOT,"%.1f MiB",length/1048576.0)
        else->String.format(Locale.ROOT,"%.2f GiB",length/1073741824.0)
    }}
    val date=remember(modified){if(modified>0)
        java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(modified))
        else ""}
    Row(Modifier.fillMaxWidth().background(if(selected)NexusVisual.raisedPanel else NexusVisual.imageBackdrop)
        .combinedClickable(onClick=onOpen,onLongClick=onSelect)
        .semantics{
            contentDescription="$kind: $name"
            if(selected)stateDescription="Selected"
        }
        .padding(start=10.dp,end=4.dp,top=9.dp,bottom=9.dp),
        verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.size(44.dp).background(NexusVisual.panel,RoundedCornerShape(8.dp)),
            contentAlignment=Alignment.Center){
            if(artwork!=null)Image(artwork.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else if(folder)NexusMediaGlyph("folder",NexusVisual.silver,Modifier.size(25.dp))
            else Text(extension.ifBlank{kind.uppercase(Locale.ROOT)}.take(6),fontSize=10.sp,
                color=NexusVisual.silver,maxLines=1)
        }
        Column(Modifier.weight(1f).padding(start=11.dp,end=5.dp)){
            val title=audio?.title()?.takeIf{it.isNotBlank()&&it!=name}
            Text(title?:name,color=NexusVisual.text,fontSize=14.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(audio!=null){
                val credits=listOf(audio.artist(),audio.album()).filter{it.isNotBlank()}.joinToString(" · ")
                if(credits.isNotBlank())Text(credits,color=NexusVisual.silver,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(title!=null)Text(name,color=NexusVisual.muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            val facts=buildList{
                if(!folder){
                    audio?.let{NexusVideoHandoff.time(it.durationMs())}?.let{add(it)}
                    add(if(kind=="Audio"&&extension.isNotBlank())"Audio · "+extension else kind)
                    add(size)
                    if(date.isNotBlank())add(date)
                }
                account?.takeIf{it.isNotBlank()}?.let{add(it)}
            }
            if(facts.isNotEmpty())Text(facts.joinToString(" · "),color=NexusVisual.muted,fontSize=11.sp,
                maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if(selected)Text("Selected",color=NexusVisual.silver,fontSize=11.sp,modifier=Modifier.padding(4.dp))
        if(onDetails!=null)IconButton(onClick=onDetails){NexusActionMark("More",NexusVisual.silver,18,"Details for "+name)}
        else if(folder)NexusActionMark("Chevron",NexusVisual.muted,16)
    }
    HorizontalDivider(color=NexusVisual.border.copy(alpha=.45f))
}
