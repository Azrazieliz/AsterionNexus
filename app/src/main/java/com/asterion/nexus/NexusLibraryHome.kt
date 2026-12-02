package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.azrael.pixivdumpsync.AsterionContentSuggestions
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NexusLibraryHome(
    modifier: Modifier,
    refresh: Boolean,
    onRoute: (String) -> Unit,
    onRead: (Uri, String, String, Int) -> Unit,
    customization:Boolean=false,
    onCloseCustomization:()->Unit={}
) {
    val activity = LocalContext.current as Activity
    val registry = remember(activity) { NexusRegistry(activity) }
    val prefs = remember(activity) { activity.getSharedPreferences("nexus_home", Context.MODE_PRIVATE) }
    var continuation by remember { mutableStateOf(prefs.getBoolean("continuation", true)) }
    var status by remember { mutableStateOf("") }
    var opening by remember { mutableStateOf(false) }
    val tasks = rememberCoroutineScope()
    val reading by produceState(emptyList<NexusRegistry.Continuation>(), refresh, continuation) {
        value = if (continuation) withContext(Dispatchers.IO) {
            runCatching { registry.recentContinuation(false, 4) }.getOrDefault(emptyList())
        } else emptyList()
    }
    val recentArtwork by produceState(emptyList<NexusRegistry.Item>(),refresh) {
        value=withContext(Dispatchers.IO){runCatching{
            val connected=FgTeraboxClient.accounts(activity).map{it.scope}.toSet()
            registry.searchPage("",0,48,"Images").filter{it.sourceKind!="cloud-verified"||it.accountKey in connected}.take(6)
        }.getOrDefault(emptyList())}
    }
    val cloudHome by produceState(emptyList<FgTeraboxSearchIndex.HomeMedia>(),refresh){
        value=withContext(Dispatchers.IO){
            val result=ArrayList<FgTeraboxSearchIndex.HomeMedia>()
            for(account in FgTeraboxClient.accounts(activity)){
                try{
                    val client=FgTeraboxClient.forScope(activity,account.scope)
                    for(kind in listOf("image","video","book","comic","pdf")){
                        result.addAll(FgTeraboxSearchIndex.cachedHomeMedia(activity,client,kind,if(kind=="image")6 else 4))
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){/* One disconnected account must not hide another. */}
            }
            result.sortedByDescending{it.modified}
        }
    }
    val cloudArtwork=cloudHome.filter{it.kind=="image"}.take(6)
    val cloudVideos=cloudHome.filter{it.kind=="video"}.take(4)
    val cloudBooks=cloudHome.filter{it.kind in setOf("book","comic","pdf")}.take(4)
    val watching by produceState(emptyList<NexusRegistry.Continuation>(), refresh, continuation) {
        value = if (continuation) withContext(Dispatchers.IO) {
            runCatching { registry.recentContinuation(true, 4) }.getOrDefault(emptyList())
        } else emptyList()
    }
    if(customization)androidx.compose.material3.AlertDialog(
        onDismissRequest=onCloseCustomization,
        title={Text("Home content")},
        text={Column{
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("Continue reading and watching",Modifier.weight(1f))
                androidx.compose.material3.Switch(checked=continuation,onCheckedChange={
                    continuation=it;prefs.edit().putBoolean("continuation",it).apply()
                })
            }
        }},confirmButton={TextButton(onClick=onCloseCustomization){Text("Close")}})
    LazyVerticalStaggeredGrid(modifier=modifier,columns=StaggeredGridCells.Fixed(2),
        contentPadding=PaddingValues(0.dp),horizontalArrangement=Arrangement.spacedBy(2.dp),
        verticalItemSpacing=2.dp){
        item(span=StaggeredGridItemSpan.FullLine){
            Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=12.dp)){
                Text("Library",fontWeight=FontWeight.SemiBold,fontSize=27.sp,color=NexusVisual.text)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    TextButton(onClick={onRoute("Folders")}){Text("Folders")}
                    TextButton(onClick={onRoute("Videos")}){Text("Videos")}
                    TextButton(onClick={onRoute("Books")}){Text("Books")}
                }
            }
        }
        if(cloudArtwork.isNotEmpty()){
            item(span=StaggeredGridItemSpan.FullLine){
                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("From your artwork library",Modifier.weight(1f),color=NexusVisual.text,fontWeight=FontWeight.Medium,fontSize=18.sp)
                    TextButton(onClick={onRoute("Images")}){Text("All")}
                }
            }
            staggeredItems(cloudArtwork,key={homeMediaKey(it)}){entry->HomeCloudMediaTile(entry,onRead)}
        }else if(recentArtwork.isNotEmpty()){
            item(span=StaggeredGridItemSpan.FullLine){
                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("Recent artwork",Modifier.weight(1f),color=NexusVisual.text,fontWeight=FontWeight.Medium,fontSize=18.sp)
                    TextButton(onClick={onRoute("Images")}){Text("All")}
                }
            }
            staggeredItems(recentArtwork,key={"recent:"+it.locationId}){entry->
                val preview by produceState<Bitmap?>(null,entry.locationId,entry.accountKey,entry.sha256){
                    value=kotlinx.coroutines.runInterruptible(Dispatchers.IO){NexusContentThumbnail.load(activity,entry)}
                }
                val ratio=preview?.let{it.width.toFloat()/it.height.coerceAtLeast(1)}?.coerceIn(.35f,3.8f)?:1f
                Box(Modifier.fillMaxWidth().aspectRatio(ratio).background(NexusVisual.imageBackdrop)
                    .clickable{onRead(NexusLibraryProvider.uriForItem(activity,entry),entry.mime,entry.displayName,-1)},
                    contentAlignment=Alignment.Center){
                    if(preview!=null)Image(preview!!.asImageBitmap(),entry.displayName,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                    else Text(entry.displayName,Modifier.padding(8.dp),maxLines=2,overflow=TextOverflow.Ellipsis,color=NexusVisual.muted)
                }
            }
        }
        if (reading.isNotEmpty()) {
            item(span=StaggeredGridItemSpan.FullLine) {
                Column{
                Text("Continue reading",Modifier.padding(14.dp),color=NexusVisual.text,fontSize=18.sp,fontWeight=FontWeight.Medium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(reading, key = { "reading:${it.uri()}" }) { entry ->
                        ContinuationPreview(entry,false,true) {
                            onRead(entry.uri(),entry.mime(),entry.name(),entry.position().toInt())
                        }
                    }
                }
                }
            }
        }
        if (watching.isNotEmpty()) {
            item(span=StaggeredGridItemSpan.FullLine) {
                Column{
                Text("Continue watching",Modifier.padding(14.dp),color=NexusVisual.text,fontSize=18.sp,fontWeight=FontWeight.Medium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(watching, key = { "watching:${it.uri()}" }) { entry ->
                        ContinuationPreview(entry,true,!opening) {
                    opening = true
                    status = ""
                    tasks.launch {
                        try {
                            withContext(Dispatchers.IO) { checkPlaybackSource(activity, entry) }
                            val original = NexusFileOpen.PlaybackItem(entry.uri(), entry.mime(), entry.name(), entry.identity())
                            NexusFileOpen.openPlaybackQueue(activity, listOf(original), 0, entry.position())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            status = failure.message ?: "Could not resume this video"
                        } finally {
                            opening = false
                        }
                    }
                        }
                    }
                }
                }
            }
        }
        if(watching.isEmpty()&&cloudVideos.isNotEmpty()){
            item(span=StaggeredGridItemSpan.FullLine){
                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("Videos",Modifier.weight(1f),color=NexusVisual.text,fontWeight=FontWeight.Medium,fontSize=18.sp)
                    TextButton(onClick={onRoute("Videos")}){Text("All")}
                }
            }
            // Every portrait video row has exactly two equal lanes. Unlike
            // artwork, dimensions do not alter the number of columns.
            cloudVideos.chunked(2).forEachIndexed{row,entries->
                item(key="home-videos:"+row,span=StaggeredGridItemSpan.FullLine){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)){
                        entries.forEach{entry->Box(Modifier.weight(1f)){HomeCloudMediaTile(entry,onRead)}}
                        if(entries.size==1)Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        if(reading.isEmpty()&&cloudBooks.isNotEmpty()){
            item(span=StaggeredGridItemSpan.FullLine){
                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("Books",Modifier.weight(1f),color=NexusVisual.text,fontWeight=FontWeight.Medium,fontSize=18.sp)
                    TextButton(onClick={onRoute("Books")}){Text("All")}
                }
            }
            staggeredItems(cloudBooks,key={homeMediaKey(it)}){entry->HomeCloudMediaTile(entry,onRead)}
        }
        if (status.isNotBlank()) item(span=StaggeredGridItemSpan.FullLine) { Text(status, style = MaterialTheme.typography.bodySmall) }
        if(reading.isEmpty()&&watching.isEmpty()&&recentArtwork.isEmpty()&&cloudHome.isEmpty())item(span=StaggeredGridItemSpan.FullLine){
            Box(Modifier.fillMaxWidth().padding(12.dp),contentAlignment=Alignment.Center){
                TextButton(onClick={onRoute("Folders")}){Text("Browse library")}
            }
        }
    }
}

private fun homeMediaKey(entry:FgTeraboxSearchIndex.HomeMedia):String=
    com.openlocal.office.core.FgDerivedPreviewCache.cloudIdentity(entry.scope,entry.path,entry.objectId,entry.size,entry.modified,"home-item")

/** Render attributable, existing cloud media. Full source identity is used by
 * the shared preview pipeline, and a missing preview is never called loaded. */
@Composable
private fun HomeCloudMediaTile(entry:FgTeraboxSearchIndex.HomeMedia,onRead:(Uri,String,String,Int)->Unit){
    val context=LocalContext.current
    val uri=remember(homeMediaKey(entry)){entry.uri()}
    val mime=remember(entry.kind,entry.path){
        when(entry.kind){
            "comic"->if(entry.path.endsWith(".cbr",true))"application/vnd.comicbook-rar" else "application/vnd.comicbook+zip"
            "book"->"application/epub+zip"
            "pdf"->"application/pdf"
            else->FgTeraboxClient.mime(entry.path)
        }
    }
    val preview by produceState<Bitmap?>(null,homeMediaKey(entry)){
        value=try{
            kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                val client=FgTeraboxClient.forScope(context,entry.scope)
                client.requireScope(entry.scope)
                val image=if(entry.kind in setOf("book","comic","pdf"))
                    com.openlocal.office.core.ReaderCovers.load(context,uri,entry.name,entry.size,entry.modified,entry.objectId)
                else NexusMediaPreviews.load(context,uri,homeMediaKey(entry),entry.size,entry.modified,entry.parent,entry.page,entry.objectId)
                client.requireScope(entry.scope)
                image
            }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){null}
        catch(_:OutOfMemoryError){null}
    }
    val ratio=when(entry.kind){
        "video"->16f/9f
        "image"->preview?.let{it.width.toFloat()/it.height.coerceAtLeast(1)}?.coerceIn(.35f,3.8f)?:1f
        else->.70f
    }
    Column(Modifier.fillMaxWidth().clickable{onRead(uri,mime,entry.name,-1)}){
        val size=if(preview!=null||entry.kind=="video")Modifier.aspectRatio(ratio)
            else Modifier.height(72.dp)
        Box(Modifier.fillMaxWidth().then(size).background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
            if(preview!=null){
                Image(preview!!.asImageBitmap(),entry.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                if(entry.kind=="video")Text("▶",color=androidx.compose.ui.graphics.Color.White,fontSize=24.sp)
            }else Text(entry.name,Modifier.padding(8.dp),maxLines=3,overflow=TextOverflow.Ellipsis,color=NexusVisual.muted,fontSize=12.sp)
        }
        if(entry.kind!="image"&&preview!=null)Text(entry.name,Modifier.padding(horizontal=7.dp,vertical=5.dp),
            color=NexusVisual.text,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}

/** Actual existing media covers, never a downloaded library duplicate. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinuationPreview(entry:NexusRegistry.Continuation,video:Boolean,enabled:Boolean,onOpen:()->Unit){
    val context=LocalContext.current
    val activity=context as Activity
    val preview by produceState<Bitmap?>(null,entry.identity(),entry.uri(),entry.position()){
        value=withContext(Dispatchers.IO){
            runCatching{
                val uri=entry.uri()
                if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
                    val file=FgTeraboxDocumentsProvider.scopedFile(uri)
                    val client=FgTeraboxClient.forScope(context,file.scope)
                    client.requireScope(file.scope)
                    val parent=file.path.substringBeforeLast('/').ifEmpty{"/"}
                    if(video){
                        val identity=entry.identity().split(':')
                        val revision=identity.takeIf{it.size==4&&it[0]==file.scope}
                        NexusMediaPreviews.load(context,uri,entry.identity(),file.size,
                            revision?.get(3)?.toLongOrNull()?:0L,parent,-1,
                            objectId=revision?.get(1).orEmpty())
                    }
                    else {
                        val revision=entry.identity().split(':').takeIf{it.size==4&&it[0]==file.scope}
                        com.openlocal.office.core.ReaderCovers.load(context,uri,entry.name(),file.size,
                            revision?.get(3)?.toLongOrNull()?:0L,revision?.get(1).orEmpty())
                    }
                }else {
                    val item=NexusRegistry(context).find(uri.lastPathSegment)
                    item?.let{NexusContentThumbnail.load(context,it)}
                }
            }.getOrNull()
        }
    }
    Column(Modifier.width(if(video)252.dp else 142.dp).clip(RoundedCornerShape(3.dp))
        .combinedClickable(enabled=enabled,onClick=onOpen,onLongClick={
            NexusFileDetails.show(activity,entry.uri(),entry.mime(),entry.name())
        })){
        val previewSize=if(preview!=null)Modifier.aspectRatio(if(video)16f/9f else .70f)
            else Modifier.height(72.dp)
        Box(Modifier.fillMaxWidth().then(previewSize)
            .background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
            if(preview!=null)Image(preview!!.asImageBitmap(),entry.name(),Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else Text(entry.name(),Modifier.padding(6.dp),maxLines=3,overflow=TextOverflow.Ellipsis,
                color=NexusVisual.muted,fontSize=12.sp)
            if(video&&preview!=null)Text("▶",Modifier.align(Alignment.Center),color=androidx.compose.ui.graphics.Color.White,fontSize=26.sp)
        }
        val progress=(entry.position().toDouble()/entry.total().coerceAtLeast(1L)).coerceIn(0.0,1.0).toFloat()
        if(entry.total()>0)LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth().height(2.dp),
            color=NexusVisual.silver,trackColor=NexusVisual.panel)
    }
}

internal fun checkPlaybackSource(context: Context, entry: NexusRegistry.Continuation) {
    val uri = entry.uri()
    if (uri.authority != FgTeraboxDocumentsProvider.AUTHORITY) return
    val file = FgTeraboxDocumentsProvider.scopedFile(uri)
    val client = FgTeraboxClient.forScope(context, file.scope)
    val metadata = client.fileDetails(file.path)
    val expected = entry.identity().split(':')
    val revisionMatches = if (expected.size == 4 && expected[0] == file.scope) {
        val modified = metadata.optLong("server_mtime", 0L)
        metadata.optString("fs_id") == expected[1] &&
            (modified == 0L || expected[3] == "0" || modified.toString() == expected[3])
    } else true
    client.requireScope(file.scope)
    check(metadata.optString("path") == file.path && metadata.optInt("isdir", 0) == 0 &&
        metadata.optLong("size", -1L) == file.size && revisionMatches) {
        "The original changed. Open the current file from Library."
    }
}
