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
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var resumeEpoch by remember{mutableIntStateOf(0)}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_RESUME)resumeEpoch++}
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    val reading by produceState(emptyList<NexusRegistry.Continuation>(), refresh, continuation,resumeEpoch) {
        value = if (continuation) withContext(Dispatchers.IO) {
            runCatching { registry.recentContinuation(false, 4) }.getOrDefault(emptyList())
        } else emptyList()
    }
    var localMediaFailed by remember{mutableStateOf(false)}
    val recentMedia by produceState<Map<String,List<NexusRegistry.Item>>?>(null,refresh,resumeEpoch) {
        try{
            value=withContext(Dispatchers.IO){
                val connected=FgTeraboxClient.accounts(activity).map{it.scope}.toSet()
                listOf("Images","Videos","Books").associateWith{category->
                    // Do not surface temporary publication copies or evicted
                    // originals as device media. Keep verified cloud receipts
                    // as a fallback when a folder listing is not available.
                    val device=registry.searchDevicePage("",0,48,category)
                    val verified=if(connected.isEmpty())emptyList() else registry.searchPage("",0,48,category)
                        .filter{it.sourceKind=="cloud-verified"&&it.accountKey in connected}
                    (device+verified).distinctBy{it.sha256}.take(if(category=="Images")6 else 8)
                }
            }
            localMediaFailed=false
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){localMediaFailed=true}
    }
    val recentArtwork=recentMedia?.get("Images").orEmpty()
    var homeLoading by remember{mutableStateOf(true)}
    var unavailableAccounts by remember{mutableIntStateOf(0)}
    val cloudHome by produceState(emptyList<FgTeraboxSearchIndex.HomeMedia>(),refresh,resumeEpoch){
        homeLoading=true
        try{
            data class AccountFolders(val client:FgTeraboxClient,val paths:List<String>,val scope:String)
            val folders=withContext(Dispatchers.IO){
                val folderPrefs=activity.getSharedPreferences("nexus_folder_views",Context.MODE_PRIVATE)
                FgTeraboxClient.accounts(activity).map{account->
                    val remembered=folderPrefs.all.entries.mapNotNull{(key,value)->
                        if(!key.startsWith("folder:")||value !is String)return@mapNotNull null
                        val owner=folderPrefs.getString("scope:"+key.removePrefix("folder:"),"")
                        value.takeIf{owner==account.scope}
                    }.distinct().take(8)
                    AccountFolders(FgTeraboxClient.forScope(activity,account.scope),remembered,account.scope)
                }
            }
            val cached = withContext(Dispatchers.IO) {
                folders.flatMap { account ->
                    buildList<FgTeraboxSearchIndex.HomeMedia> {
                        addAll(FgTeraboxSearchIndex.cachedHomeDirectoryMedia(account.client,account.paths))
                        for(kind in listOf("image","video","book","comic","pdf")){
                            addAll(FgTeraboxSearchIndex.cachedHomeMedia(activity,account.client,kind,if(kind=="image")8 else 4))
                        }
                    }
                }
            }
            fun ordered(items:List<FgTeraboxSearchIndex.HomeMedia>) =
                items.distinctBy{it.scope+":"+it.path}.sortedByDescending{it.modified}
            value = ordered(cached)
            unavailableAccounts = 0
            for (account in folders.filter { owner -> cached.none { it.scope == owner.scope } }) {
                try {
                    val available = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                        FgTeraboxSearchIndex.homeDirectoryMedia(account.client, account.paths, true)
                    }
                    value = ordered(value + available)
                } catch (e:CancellationException) { throw e }
                catch (_:Exception) { unavailableAccounts++ }
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){unavailableAccounts++}
        finally{homeLoading=false}
    }
    val cloudArtwork=cloudHome.filter{it.kind=="image"}.take(6)
    val watching by produceState(emptyList<NexusRegistry.Continuation>(), refresh, continuation,resumeEpoch) {
        value = if (continuation) withContext(Dispatchers.IO) {
            runCatching { registry.recentContinuation(true, 4) }.getOrDefault(emptyList())
        } else emptyList()
    }
    val readingUris=reading.map{it.uri().toString()}.toSet()
    val watchingUris=watching.map{it.uri().toString()}.toSet()
    val cloudVideos=cloudHome.filter{it.kind=="video"&&it.uri().toString() !in watchingUris}.take(4)
    val cloudBooks=cloudHome.filter{it.kind in setOf("book","comic","pdf")&&it.uri().toString() !in readingUris}.take(4)
    fun recentRegistry(category:String,continuing:List<NexusRegistry.Continuation>,listed:Boolean):List<NexusRegistry.Item>{
        val continuingHashes=continuing.mapNotNull{entry->
            entry.uri().takeIf{it.authority==activity.packageName+".library"&&
                it.pathSegments.firstOrNull()=="original"}?.lastPathSegment
        }.toSet()
        return recentMedia?.get(category).orEmpty().filter{
            it.sha256 !in continuingHashes&&(!listed||it.sourceKind!="cloud-verified")
        }.take(4)
    }
    val recentVideos=recentRegistry("Videos",watching,cloudVideos.isNotEmpty())
    val recentBooks=recentRegistry("Books",reading,cloudBooks.isNotEmpty())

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
        contentPadding=PaddingValues(start=3.dp,end=3.dp,top=8.dp,bottom=72.dp),horizontalArrangement=Arrangement.spacedBy(3.dp),
        verticalItemSpacing=4.dp){
        // No permanent Library heading or redundant shortcut row on Home.
        // Real media and its own section actions provide the navigation.
        if (reading.isNotEmpty() || watching.isNotEmpty()) {
            item(span=StaggeredGridItemSpan.FullLine) {
                Column{
                    Text("Continue",Modifier.padding(vertical=10.dp,horizontal=6.dp),
                        color=NexusVisual.text,fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                    val entries = (reading.map { it to false } + watching.map { it to true })
                        .sortedByDescending { it.first.updatedAt() }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(entries, key = { (entry, video) -> "$video:${entry.uri()}" }) { (entry,video) ->
                            ContinuationPreview(entry,video,!video || !opening) {
                                if (!video) onRead(entry.uri(),entry.mime(),entry.name(),entry.position().toInt())
                                else {
                                    opening = true
                                    status = ""
                                    tasks.launch {
                                        try {
                                            withContext(Dispatchers.IO) { checkPlaybackSource(activity, entry) }
                                            val original = NexusFileOpen.PlaybackItem(entry.uri(), entry.mime(), entry.name(), entry.identity())
                                            NexusFileOpen.openPlaybackQueue(activity, listOf(original), 0, entry.position())
                                        } catch (e: CancellationException) { throw e }
                                        catch (e: Exception) { status = e.message ?: "Could not resume this video" }
                                        finally { opening = false }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if(cloudArtwork.isNotEmpty()){
            item(span=StaggeredGridItemSpan.FullLine){
                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("Recent artwork",Modifier.weight(1f),color=NexusVisual.text,fontWeight=FontWeight.Medium,fontSize=18.sp)
                    TextButton(onClick={onRoute("Images")}){Text("All")}
                }
            }
            item(key=homeMediaKey(cloudArtwork.first()),span=StaggeredGridItemSpan.FullLine){
                HomeCloudMediaTile(cloudArtwork.first(),onRead,prominent=true)
            }
            val trailingWide=cloudArtwork.size%2==0
            staggeredItems(cloudArtwork.drop(1).dropLast(if(trailingWide)1 else 0),key={homeMediaKey(it)}){
                entry->HomeCloudMediaTile(entry,onRead)
            }
            if(trailingWide)item(key=homeMediaKey(cloudArtwork.last()),span=StaggeredGridItemSpan.FullLine){
                HomeCloudMediaTile(cloudArtwork.last(),onRead,prominent=true)
            }
        }else if(recentArtwork.isNotEmpty()){
            item(span=StaggeredGridItemSpan.FullLine){
                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("Recent artwork",Modifier.weight(1f),color=NexusVisual.text,fontWeight=FontWeight.Medium,fontSize=18.sp)
                    TextButton(onClick={onRoute("Images")}){Text("All")}
                }
            }
            item(key="recent:"+recentArtwork.first().locationId,span=StaggeredGridItemSpan.FullLine){
                HomeRegistryMediaTile(recentArtwork.first(),onRead,prominent=true)
            }
            val trailingWide=recentArtwork.size%2==0
            staggeredItems(recentArtwork.drop(1).dropLast(if(trailingWide)1 else 0),key={"recent:"+it.locationId}){
                entry->HomeRegistryMediaTile(entry,onRead)
            }
            if(trailingWide)item(key="recent:"+recentArtwork.last().locationId,span=StaggeredGridItemSpan.FullLine){
                HomeRegistryMediaTile(recentArtwork.last(),onRead,prominent=true)
            }
        }
        if(cloudVideos.isNotEmpty()||recentVideos.isNotEmpty()){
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
            recentVideos.take((4-cloudVideos.size).coerceAtLeast(0)).chunked(2).forEach{entries->
                item(key="home-registry-videos:"+entries.first().locationId,span=StaggeredGridItemSpan.FullLine){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)){
                        entries.forEach{entry->Box(Modifier.weight(1f)){HomeRegistryMediaTile(entry,onRead)}}
                        if(entries.size==1)Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        if(cloudBooks.isNotEmpty()||recentBooks.isNotEmpty()){
            item(span=StaggeredGridItemSpan.FullLine){
                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("Books",Modifier.weight(1f),color=NexusVisual.text,fontWeight=FontWeight.Medium,fontSize=18.sp)
                    TextButton(onClick={onRoute("Books")}){Text("All")}
                }
            }
            if(cloudBooks.isNotEmpty())staggeredItems(cloudBooks,key={homeMediaKey(it)}){entry->HomeCloudMediaTile(entry,onRead)}
            staggeredItems(recentBooks.take((4-cloudBooks.size).coerceAtLeast(0)),key={"book:"+it.locationId}){
                entry->HomeRegistryMediaTile(entry,onRead)
            }
        }
        if (status.isNotBlank()) item(span=StaggeredGridItemSpan.FullLine) { Text(status, style = MaterialTheme.typography.bodySmall) }
        if(unavailableAccounts>0)item(span=StaggeredGridItemSpan.FullLine){
            Text("Some library accounts are unavailable",color=NexusVisual.muted,fontSize=12.sp,
                modifier=Modifier.padding(12.dp))
        }
        if(reading.isEmpty()&&watching.isEmpty()&&recentMedia?.values.orEmpty().all{it.isEmpty()}&&cloudHome.isEmpty())item(span=StaggeredGridItemSpan.FullLine){
            Column(Modifier.fillMaxWidth().padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally){
                if(homeLoading||(recentMedia==null&&!localMediaFailed))LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                else{
                    Text(if(localMediaFailed||unavailableAccounts>0)"Library media could not be loaded"
                        else "No media available in the folders checked",color=NexusVisual.muted,fontSize=14.sp)
                    TextButton(onClick={onRoute("Folders")}){Text("Browse library")}
                }
            }
        }
    }
}

private fun homeMediaKey(entry:FgTeraboxSearchIndex.HomeMedia):String=
    com.openlocal.office.core.FgDerivedPreviewCache.cloudIdentity(entry.scope,entry.path,entry.objectId,entry.size,entry.modified,"home-item")

/** Render attributable, existing cloud media. Full source identity is used by
 * the shared preview pipeline, and a missing preview is never called loaded. */
@Composable
private fun HomeCloudMediaTile(entry:FgTeraboxSearchIndex.HomeMedia,onRead:(Uri,String,String,Int)->Unit,
                              prominent:Boolean=false){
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
    val warm=remember(homeMediaKey(entry)){
        NexusMediaPreviews.cachedCloud(context,entry.scope,entry.path,entry.size,entry.modified,
            entry.objectId,entry.kind in setOf("book","comic","pdf"))
    }
    var loading by remember(homeMediaKey(entry)){mutableStateOf(warm==null)}
    val preview by key(homeMediaKey(entry)){produceState<Bitmap?>(warm,homeMediaKey(entry)){
        try {
        if(entry.kind in setOf("book","comic","pdf")){
            if(warm==null)value=try{
                kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                    com.openlocal.office.core.ReaderCovers.load(context,uri,entry.name,entry.size,entry.modified,entry.objectId)
                }
            }catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
            catch(_:OutOfMemoryError){null}
        }else NexusMediaPreviews.progressive(context,uri,homeMediaKey(entry),entry.size,entry.modified,
            entry.parent,entry.page,entry.objectId,warm){value=it}
        } finally { loading=false }
    }}
    val ratio=when(entry.kind){
        "video"->16f/9f
        "image"->if(prominent)16f/9f else .80f
        else->.70f
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable{onRead(uri,mime,entry.name,-1)}){
        HomeMediaFrame(preview,entry.name,entry.kind,loading,Modifier.fillMaxWidth().aspectRatio(ratio))
        if(entry.kind!="image")HomeMediaTitle(entry.name)
    }
}

/** Verified registry media remains available even before a recursive
 * cloud index supplies an item of that type. No artificial cover is generated. */
@Composable
private fun HomeRegistryMediaTile(entry:NexusRegistry.Item,onRead:(Uri,String,String,Int)->Unit,
                                  prominent:Boolean=false){
    val context=LocalContext.current
    var loading by remember(entry.locationId,entry.sha256){mutableStateOf(true)}
    val preview by key(entry.locationId,entry.sha256){produceState<Bitmap?>(null,entry.locationId,entry.sha256){
        value=try{kotlinx.coroutines.runInterruptible(Dispatchers.IO){NexusContentThumbnail.load(context,entry)}}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){null}
        catch(_:OutOfMemoryError){null}
        finally{loading=false}
    }}
    val image=entry.mime.startsWith("image/")
    val video=entry.mime.startsWith("video/")
    val ratio=if(video)16f/9f else if(image)if(prominent)16f/9f else .80f else .70f
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable{
        onRead(NexusLibraryProvider.uriForItem(context,entry),entry.mime,entry.displayName,-1)
    }){
        HomeMediaFrame(preview,entry.displayName,if(video)"video" else if(image)"image" else "book",
            loading,Modifier.fillMaxWidth().aspectRatio(ratio))
        if(!image)HomeMediaTitle(entry.displayName)
    }
}

@Composable
private fun HomeMediaTitle(name:String){
    Text(name.substringBeforeLast('.',name).replace('_',' '),
        Modifier.fillMaxWidth().height(42.dp).padding(horizontal=5.dp,vertical=4.dp),
        color=NexusVisual.text,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
}

/** A stable media slot is reserved before the preview resolves. Missing
 * pixels are never silently counted as a loaded image. Original viewers
 * retain their own aspect-ratio/zoom policy; only Home posters are cropped. */
@Composable
private fun HomeMediaFrame(preview:Bitmap?,name:String,kind:String,loading:Boolean,modifier:Modifier){
    Box(modifier.background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
        if(preview!=null){
            Image(preview.asImageBitmap(),name,Modifier.fillMaxSize(),
                contentScale=if(kind in setOf("image","video"))ContentScale.Crop else ContentScale.Fit)
            if(kind=="video")Text("▶",color=androidx.compose.ui.graphics.Color.White,fontSize=24.sp)
        }else{
            Column(Modifier.fillMaxWidth().padding(8.dp),horizontalAlignment=Alignment.CenterHorizontally,
                verticalArrangement=Arrangement.spacedBy(6.dp)){
                NexusMediaGlyph(kind,NexusVisual.muted,Modifier.size(26.dp))
                if(kind=="image")Text(name.substringBeforeLast('.',name),color=NexusVisual.text,fontSize=12.sp,
                    maxLines=2,overflow=TextOverflow.Ellipsis,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                if(loading)LinearProgressIndicator(Modifier.width(38.dp).height(2.dp))
                else Text(if(kind in setOf("book","comic","pdf"))"Cover unavailable" else "Preview unavailable",
                    color=NexusVisual.muted,fontSize=10.sp)
            }
        }
    }
}

/** Actual existing media covers, never a downloaded library duplicate. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinuationPreview(entry:NexusRegistry.Continuation,video:Boolean,enabled:Boolean,onOpen:()->Unit){
    val context=LocalContext.current
    val activity=context as Activity
    var loading by remember(entry.identity(),entry.uri()){mutableStateOf(true)}
    val preview by key(entry.identity(),entry.uri()){produceState<Bitmap?>(null,entry.identity(),entry.uri()){
        try { value=withContext(Dispatchers.IO){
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
        } } finally { loading=false }
    }}
    Column(Modifier.width(if(video)256.dp else 112.dp).clip(RoundedCornerShape(6.dp))
        .combinedClickable(enabled=enabled,onClick=onOpen,onLongClick={
            NexusFileDetails.show(activity,entry.uri(),entry.mime(),entry.name())
        })){
        HomeMediaFrame(preview,entry.name(),if(video)"video" else "book",loading,
            Modifier.fillMaxWidth().height(156.dp))
        HomeMediaTitle(entry.name())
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
            com.openlocal.office.core.FgCloudRevision.matchesProviderSeconds(modified,expected[3].toLongOrNull()?:-1L)
    } else true
    client.requireScope(file.scope)
    check(metadata.optString("path") == file.path && metadata.optInt("isdir", 0) == 0 &&
        metadata.optLong("size", -1L) == file.size && revisionMatches) {
        "The original changed. Open the current file from Library."
    }
}
