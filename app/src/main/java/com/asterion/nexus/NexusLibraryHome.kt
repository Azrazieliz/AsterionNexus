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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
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
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

@Composable
internal fun NexusLibraryHome(
    modifier: Modifier,
    refresh: Boolean,
    onRoute: (String) -> Unit,
    onRead: (Uri, String, String, Int) -> Unit,
    onOpenFolder:(NexusFolderTarget)->Unit,
    onOpenFile:()->Unit,
    onLibraryRefresh:()->Unit,
    customization:Boolean=false,
    onCloseCustomization:()->Unit={}
) {
    val activity = LocalContext.current as Activity
    val registry = remember(activity) { NexusRegistry(activity) }
    val prefs = remember(activity) { activity.getSharedPreferences("nexus_home", Context.MODE_PRIVATE) }
    var continuation by remember { mutableStateOf(prefs.getBoolean("continuation", true)) }
    var showRecent by remember { mutableStateOf(prefs.getBoolean("recent_media", true)) }
    var showRecommendations by remember { mutableStateOf(prefs.getBoolean("recommendations", true)) }
    var suggestionEpoch by remember{mutableIntStateOf(0)}
    var acquiring by remember{mutableStateOf(false)}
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
    val locations by produceState(emptyList<NexusFolderVisit>(),refresh,resumeEpoch){
        value=withContext(Dispatchers.IO){
            val connected=FgTeraboxClient.accounts(activity).map{it.scope}.toSet()
            NexusFolderVisits.recent(activity,connected)
        }
    }
    val recommendations by produceState(emptyList<AsterionContentSuggestions.Pick>(),refresh,resumeEpoch,showRecommendations,suggestionEpoch){
        value=if(!showRecommendations)emptyList() else try{
            kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                AsterionContentSuggestions.homeRecommendations(activity).filter{!it.preview.isNullOrBlank()}.take(6)
            }
        }catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){emptyList()}
    }
    var assemblyUnavailable by remember{mutableStateOf(false)}
    val assembly by produceState<androidx.work.WorkInfo?>(null,activity,resumeEpoch){
        assemblyUnavailable=false
        try{
            androidx.work.WorkManager.getInstance(activity.applicationContext)
                .getWorkInfosForUniqueWorkFlow(NexusEpisodeAssemblyWorker.WORK).collect{jobs->
                    value=jobs.firstOrNull{!it.state.isFinished}
                        ?:jobs.maxByOrNull{NexusEpisodeAssemblyWorker.submissionTime(it.tags)}
                            ?.takeIf{it.state==androidx.work.WorkInfo.State.FAILED}
                }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){value=null;assemblyUnavailable=true}
    }
    val downloadActivity by produceState<Map<String,com.azrael.pixivdumpsync.UnifiedDownloadsUi.NexusQueueTotals>>(emptyMap(),refresh,resumeEpoch){
        // Coalesce the existing cross-process invalidation signal rather than
        // rebuild Home at every transfer byte checkpoint.
        val updates=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        val observer=object:android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())){
            override fun onChange(selfChange:Boolean){updates.trySend(Unit)}
        }
        try{
            activity.contentResolver.registerContentObserver(
                com.azrael.pixivdumpsync.DownloadStateSignals.uri(activity),false,observer)
            updates.trySend(Unit)
            for(signal in updates){
                value=try{
                    kotlinx.coroutines.runInterruptible(Dispatchers.IO){com.azrael.pixivdumpsync.UnifiedDownloadsUi.totalsForNexus(activity)}
                }catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){emptyMap()}
                kotlinx.coroutines.delay(2000L)
            }
        }finally{
            updates.close();runCatching{activity.contentResolver.unregisterContentObserver(observer)}
        }
    }
    val reading by produceState(emptyList<NexusRegistry.Continuation>(), refresh, continuation,resumeEpoch) {
        value = if (continuation) withContext(Dispatchers.IO) {
            runCatching { registry.recentContinuation(false, 4) }.getOrDefault(emptyList())
        } else emptyList()
    }
    var localMediaFailed by remember{mutableStateOf(false)}
    val recentMedia by produceState<Map<String,List<NexusRegistry.Item>>?>(null,refresh,resumeEpoch,showRecent) {
        if(!showRecent){value=emptyMap();return@produceState}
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
    val cloudHome by produceState(emptyList<FgTeraboxSearchIndex.HomeMedia>(),refresh,resumeEpoch,showRecent){
        if(!showRecent){value=emptyList();homeLoading=false;return@produceState}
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
            val failures=mutableSetOf<String>()
            val cached=withContext(Dispatchers.IO){
                folders.flatMap{account->
                    runCatching{
                        buildList<FgTeraboxSearchIndex.HomeMedia>{
                            addAll(FgTeraboxSearchIndex.cachedHomeDirectoryMedia(account.client,account.paths))
                            for(kind in listOf("image","video","book","comic","pdf"))
                                addAll(FgTeraboxSearchIndex.cachedHomeMedia(activity,account.client,kind,8))
                        }
                    }.getOrElse{failure->
                        if(failure is CancellationException)throw failure
                        failures+=account.scope;emptyList()
                    }
                }
            }
            fun ordered(items:List<FgTeraboxSearchIndex.HomeMedia>) =
                items.distinctBy{it.scope+":"+it.path}.sortedByDescending{it.modified}
            value = ordered(cached)
            unavailableAccounts=failures.size
            for(account in folders){
                val present=value.filter{it.scope==account.scope}.map{
                    when(it.kind){"image"->"image";"video"->"video";else->"reading"}
                }.toSet()
                val missing=setOf("image","video","reading")-present
                if(missing.isEmpty())continue
                try{
                    // Home uses retained metadata on ordinary re-entry.
                    // A missing shelf gets a bounded account-specific probe,
                    // not a new account-wide indexing pass on each frame.
                    val available=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                        val key="home_probe:"+account.scope
                        val now=System.currentTimeMillis()
                        if(now-prefs.getLong(key,0L) in 0 until 10*60_000L)
                            emptyList()
                        else{
                            prefs.edit().putLong(key,now).apply()
                            FgTeraboxSearchIndex.homeDirectoryMedia(account.client,account.paths,true,missing)
                        }
                    }
                    value=ordered(value+available)
                    failures.remove(account.scope)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){failures+=account.scope}
                unavailableAccounts=failures.size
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
    val cloudBooks=cloudHome.filter{it.kind in setOf("book","comic","pdf")&&it.uri().toString() !in readingUris}.take(6)
    fun recentRegistry(category:String,continuing:List<NexusRegistry.Continuation>,listed:Boolean):List<NexusRegistry.Item>{
        val continuingHashes=continuing.mapNotNull{entry->
            entry.uri().takeIf{it.authority==activity.packageName+".library"&&
                it.pathSegments.firstOrNull()=="original"}?.lastPathSegment
        }.toSet()
        return recentMedia?.get(category).orEmpty().filter{
            it.sha256 !in continuingHashes&&(!listed||it.sourceKind!="cloud-verified")
        }.take(if(category=="Books")6 else 4)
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
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("Recent library media",Modifier.weight(1f))
                androidx.compose.material3.Switch(checked=showRecent,onCheckedChange={
                    showRecent=it;prefs.edit().putBoolean("recent_media",it).apply()
                })
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("Recommendations",Modifier.weight(1f))
                androidx.compose.material3.Switch(checked=showRecommendations,onCheckedChange={
                    showRecommendations=it;prefs.edit().putBoolean("recommendations",it).apply()
                })
            }
        }},confirmButton={TextButton(onClick=onCloseCustomization){Text("Close")}})
    // Actual destinations and active work precede a bounded selection of
    // media. No repeated module directory or placeholder media shelves.
    LazyColumn(modifier=modifier,
        contentPadding=PaddingValues(start=10.dp,end=10.dp,top=8.dp,bottom=12.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        item(key="locations"){
            Column{
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(if(locations.isEmpty())"Library" else "Frequently opened",Modifier.weight(1f),
                        color=NexusVisual.text,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
                    TextButton(onClick=onOpenFile){Text("Open file")}
                    TextButton(onClick={onRoute("Folders")}){Text("Browse")}
                }
                if(locations.isNotEmpty())LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    items(locations,key={it.target.scope+":"+it.target.path}){entry->
                        Surface(Modifier.width(150.dp).clickable{onOpenFolder(entry.target)},
                            color=NexusVisual.panel,shape=RoundedCornerShape(10.dp)){
                            Row(Modifier.padding(10.dp),verticalAlignment=Alignment.CenterVertically){
                                NexusMediaGlyph("folder",NexusVisual.silver,Modifier.size(24.dp))
                                Column(Modifier.weight(1f).padding(start=8.dp)){
                                    Text(entry.target.path.substringAfterLast('/'),fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                                    val parent=entry.target.path.substringBeforeLast('/').ifBlank{"/"}
                                    if(parent!="/")Text(parent.substringAfterLast('/'),fontSize=11.sp,color=NexusVisual.muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
        val active=downloadActivity.values.sumOf{it.active}
        val queued=downloadActivity.values.sumOf{it.queued}
        val paused=downloadActivity.values.sumOf{it.paused+it.held}
        if(active+queued+paused>0)item(key="download-activity"){
            Surface(Modifier.fillMaxWidth().clickable{onRoute("Transfers")},color=NexusVisual.panel,shape=RoundedCornerShape(10.dp)){
                Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text("Downloads",fontWeight=FontWeight.Medium)
                        Text(listOfNotNull("$active downloading".takeIf{active>0},"$queued queued".takeIf{queued>0},
                            "$paused paused or held".takeIf{paused>0}).joinToString(" · "),color=NexusVisual.muted,fontSize=12.sp)
                    }
                    Text("Open",color=NexusVisual.silver,fontSize=12.sp)
                }
            }
        }
        if(assemblyUnavailable)item(key="assembly-unavailable"){
            TextButton(onClick={onRoute("EpisodeAssembly")}){Text("Episode assembly status unavailable — open queue")}
        }
        assembly?.let{work->
            item(key="assembly-activity"){
                Surface(Modifier.fillMaxWidth().clickable{onRoute("EpisodeAssembly")},color=NexusVisual.panel,
                    shape=RoundedCornerShape(10.dp)){
                    Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text("Episode assembly",fontWeight=FontWeight.Medium)
                            val progress=work.progress
                            val description=when(work.state){
                                androidx.work.WorkInfo.State.RUNNING->assemblyStageLabel(progress.getString("stage"),
                                    progress.getInt("episode",0),progress.getInt("total",0))
                                androidx.work.WorkInfo.State.FAILED->work.outputData.getString("problem")?:"Assembly needs attention"
                                else->"Assembly queued"
                            }
                            Text(description,color=NexusVisual.muted,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                        Text("Open",color=NexusVisual.silver,fontSize=12.sp)
                    }
                }
            }
        }
        if(reading.isNotEmpty()||watching.isNotEmpty()){
            item(key="continuing"){
                Column{
                    HomeShelfHeader("Continue",null,{})
                    val entries=(reading.map{it to false}+watching.map{it to true})
                        .sortedByDescending{it.first.updatedAt()}
                    LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        items(entries,key={(entry,video)->"$video:${entry.uri()}"}){(entry,video)->
                            ContinuationPreview(entry,video,!video||!opening){
                                if(!video)onRead(entry.uri(),entry.mime(),entry.name(),entry.position().toInt())
                                else{
                                    opening=true;status=""
                                    tasks.launch{
                                        try{
                                            withContext(Dispatchers.IO){checkPlaybackSource(activity,entry)}
                                            val original=NexusFileOpen.PlaybackItem(entry.uri(),entry.mime(),entry.name(),entry.identity())
                                            NexusFileOpen.openPlaybackQueue(activity,listOf(original),0,entry.position())
                                        }catch(e:CancellationException){throw e}
                                        catch(e:Exception){status=e.message?:"Could not resume video"}
                                        finally{opening=false}
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if(showRecent&&(cloudArtwork.isNotEmpty()||recentArtwork.isNotEmpty()))
            item(key="art-heading"){HomeShelfHeader("Recent artwork",null,{})}
        if(showRecent&&cloudArtwork.isNotEmpty()){
            cloudArtwork.chunked(3).forEachIndexed{row,entries->
                item(key="art-row:"+row){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        entries.forEach{entry->Box(Modifier.weight(1f)){HomeCloudMediaTile(entry,onRead)}}
                        repeat(3-entries.size){Spacer(Modifier.weight(1f))}
                    }
                }
            }
        }else if(showRecent&&recentArtwork.isNotEmpty()){
            recentArtwork.chunked(3).forEachIndexed{row,entries->
                item(key="device-art-row:"+row){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        entries.forEach{entry->Box(Modifier.weight(1f)){HomeRegistryMediaTile(entry,onRead)}}
                        repeat(3-entries.size){Spacer(Modifier.weight(1f))}
                    }
                }
            }
        }
        if(showRecent&&(cloudVideos.isNotEmpty()||recentVideos.isNotEmpty())){
            item(key="video-heading"){HomeShelfHeader("Recent videos",null,{})}
            val entries=cloudVideos.map{it to null}+recentVideos.take((4-cloudVideos.size).coerceAtLeast(0)).map{null to it}
            entries.chunked(2).forEachIndexed{row,tiles->
                item(key="videos:"+row){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        tiles.forEach{(cloud,local)->Box(Modifier.weight(1f)){
                            if(cloud!=null)HomeCloudMediaTile(cloud,onRead)
                            else if(local!=null)HomeRegistryMediaTile(local,onRead)
                        }}
                        if(tiles.size==1)Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        if(showRecent&&(cloudBooks.isNotEmpty()||recentBooks.isNotEmpty())){
            item(key="reading-heading"){HomeShelfHeader("Recent books & comics",null,{})}
            val entries=cloudBooks.map{it to null}+recentBooks.take((6-cloudBooks.size).coerceAtLeast(0)).map{null to it}
            entries.chunked(3).forEachIndexed{row,tiles->
                item(key="books:"+row){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        tiles.forEach{(cloud,local)->Box(Modifier.weight(1f)){
                            if(cloud!=null)HomeCloudMediaTile(cloud,onRead)
                            else if(local!=null)HomeRegistryMediaTile(local,onRead)
                        }}
                        repeat(3-tiles.size){Spacer(Modifier.weight(1f))}
                    }
                }
            }
        }
        if(showRecent&&(homeLoading||(recentMedia==null&&!localMediaFailed)))item(key="loading-library"){
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        }
        if(showRecommendations&&recommendations.isNotEmpty())item(key="recommendations"){
            Column{
                HomeShelfHeader("Suggestions","More"){onRoute("Suggestions")}
                LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    items(recommendations,key={it.url}){pick->
                        val entry=NexusUnifiedEntry(pick.title,pick.reason,pick.source,web=pick.url,preview=pick.preview,
                            area=pick.area,kind=pick.kind,origin=pick.origin,filename=pick.filename,creators=pick.creators)
                        Box(Modifier.width(154.dp)){
                            NexusSearchTile(entry,onDismissRecommendation={
                                AsterionContentSuggestions.noteRecommendation(activity,pick.url,pick.title,false)
                                suggestionEpoch++
                            }){
                                if(!acquiring){
                                    acquiring=true;status="Resolving selected original"
                                    tasks.launch{
                                        try{
                                            status=withContext(Dispatchers.IO){acquireNexusEntry(activity,entry)}
                                            AsterionContentSuggestions.noteRecommendation(activity,pick.url,pick.title,true)
                                            suggestionEpoch++;onLibraryRefresh()
                                        }catch(cancelled:CancellationException){throw cancelled}
                                        catch(failure:Exception){status=failure.message?:"Original unavailable"}
                                        finally{acquiring=false}
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if(status.isNotBlank())item(key="home-status"){Text(status,color=NexusVisual.muted,fontSize=12.sp)}
        if(unavailableAccounts>0||localMediaFailed)item(key="home-unavailable"){
            Text("Some library media could not be loaded. Existing originals are retained.",
                color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(6.dp))
        }
    }
}

@Composable
private fun HomeShelfHeader(title:String,action:String?,onAction:()->Unit){
    Row(Modifier.fillMaxWidth().padding(horizontal=2.dp),verticalAlignment=Alignment.CenterVertically){
        Text(title,Modifier.weight(1f),color=NexusVisual.text,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
        if(action!=null)TextButton(onClick=onAction){Text(action,fontSize=13.sp)}
    }
}

@Composable
private fun HomeEmptyShelf(loading:Boolean,message:String,onOpen:()->Unit){
    Surface(color=NexusVisual.panel,shape=RoundedCornerShape(8.dp),
        modifier=Modifier.fillMaxWidth().clickable(onClick=onOpen)){
        Column(Modifier.padding(12.dp)){
            Text(if(loading)"Reading library catalogue…" else message,color=NexusVisual.muted,fontSize=12.sp)
            if(loading)LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=6.dp).height(2.dp))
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
                    NexusBookCovers.load(context,uri,entry.name,entry.size,entry.modified,entry.objectId)
                }
            }catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
            catch(_:OutOfMemoryError){null}
        }else NexusMediaPreviews.progressive(context,uri,homeMediaKey(entry),entry.size,entry.modified,
            entry.parent,entry.page,entry.objectId,warm){value=it}
        } finally { loading=false }
    }}
    val ratio=when(entry.kind){
        "video"->.72f
        "image"->if(prominent)16f/9f else 1f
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
    val ratio=if(video).72f else if(image)if(prominent)16f/9f else 1f else .70f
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
                        NexusBookCovers.load(context,uri,entry.name(),file.size,
                            revision?.get(3)?.toLongOrNull()?:0L,revision?.get(1).orEmpty())
                    }
                }else {
                    val item=NexusRegistry(context).find(uri.lastPathSegment)
                    item?.let{NexusContentThumbnail.load(context,it)}
                }
            }.getOrNull()
        } } finally { loading=false }
    }}
    Column(Modifier.width(if(video)172.dp else 100.dp).clip(RoundedCornerShape(6.dp))
        .combinedClickable(enabled=enabled,onClick=onOpen,onLongClick={
            NexusFileDetails.show(activity,entry.uri(),entry.mime(),entry.name())
        })){
        HomeMediaFrame(preview,entry.name(),if(video)"video" else "book",loading,
            Modifier.fillMaxWidth().height(132.dp))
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
