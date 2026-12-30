package com.asterion.nexus

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.NexusSeriesLibraryQuery
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun NexusSeriesLibrary(modifier:Modifier,account:String,refresh:Boolean,
    onOpen:(Uri,String,String,Int)->Unit,folderPath:String?=null,onClose:()->Unit={},
    filterDraft:String="",filenameQuery:String=""){
    if(folderPath==null||!NexusFolderPolicy.seriesEligible(folderPath,false)){
        LaunchedEffect(folderPath){onClose()}
        return
    }
    val activity=LocalContext.current as Activity
    val navigationKey=org.json.JSONArray(listOf(account,folderPath,filterDraft,filenameQuery)).toString()
    val navigation=remember(activity){activity.getSharedPreferences("nexus_gallery_series_navigation",android.content.Context.MODE_PRIVATE)}
    val saved=remember(navigationKey){runCatching{org.json.JSONArray(navigation.getString(navigationKey,null))}.getOrNull()}
    var seriesId by rememberSaveable(navigationKey){mutableStateOf(saved?.optString(0).orEmpty())}
    var seriesName by rememberSaveable(navigationKey){mutableStateOf(saved?.optString(1).orEmpty())}
    var characterId by rememberSaveable(navigationKey){mutableStateOf(saved?.optString(2).orEmpty())}
    var characterName by rememberSaveable(navigationKey){mutableStateOf(saved?.optString(3).orEmpty())}
    var filter by rememberSaveable(navigationKey,seriesId){mutableStateOf(navigation.getString("find:$navigationKey:$seriesId","").orEmpty())}
    LaunchedEffect(navigationKey,seriesId,seriesName,characterId,characterName,filter){
        navigation.edit().putString(navigationKey,org.json.JSONArray(listOf(seriesId,seriesName,characterId,characterName)).toString())
            .putString("find:$navigationKey:$seriesId",filter).apply()
    }
    var revision by remember{mutableIntStateOf(0)}
    val series=seriesId.takeIf{it.isNotEmpty()}
    val character=characterId.takeIf{it.isNotEmpty()}
    fun up(){
        if(character!=null){characterId="";characterName=""}
        else {seriesId="";seriesName=""}
    }
    BackHandler(enabled=series!=null){up()}
    val path=folderPath?:return
    val metadataFilter=remember(filterDraft){NexusGalleryFilter.decode(filterDraft)}
    var snapshotId by rememberSaveable(account,path,filterDraft,filenameQuery){mutableStateOf<String?>(null)}
    var snapshot by remember(account,path,filterDraft,filenameQuery){mutableStateOf<NexusGalleryProjection.SeriesSnapshot?>(null)}
    var snapshotFailed by remember(account,path){mutableStateOf(false)}
    var snapshotBuilding by remember(account,path){mutableStateOf(true)}
    var selectedPhoto by rememberSaveable(account,path,seriesId,characterId){mutableStateOf<String?>(null)}
    val cardHandoff=remember(account,path,seriesId,characterId){NexusHomeHandoff()}
    DisposableEffect(cardHandoff){onDispose{cardHandoff.cancel()}}
    val latestSnapshot by rememberUpdatedState(snapshot)
    val viewing by rememberUpdatedState(selectedPhoto!=null)
    // A Series snapshot is immutable private metadata, not an original.
    // Disposal on activity recreation must not destroy the currently issued
    // sequence. Its ordinary age-based reclamation remains in the projector.
    fun openIndex()=FgTeraboxSearchIndex(activity,FgTeraboxClient.forScope(activity,account),account,null)
    LaunchedEffect(account,path,filterDraft,filenameQuery,revision){
        snapshotBuilding=true;snapshotFailed=false
        try{
            val next=runInterruptible(Dispatchers.IO){
                val retained=if(snapshot==null) snapshotId?.let{id->NexusGalleryProjection.resumeSeries(activity,id,account,path,metadataFilter,filenameQuery)}else null
                // A saved opened original is tied to the exact issued
                // sequence. Never substitute a newly reclassified snapshot.
                if(retained==null&&snapshot==null&&snapshotId!=null&&viewing)throw java.io.IOException("Saved Series view unavailable")
                retained?:openIndex().use{NexusGalleryProjection.buildSeries(activity,it,account,path,metadataFilter,filenameQuery)}
            }
            if(next==null)snapshotFailed=true
            else if(viewing&&snapshot!=null){
                runInterruptible(Dispatchers.IO){NexusGalleryProjection.closeSeries(activity,next)}
            }else{
                val prior=snapshot;snapshot=next;snapshotId=next.id
                prior?.takeIf{it.id!=next.id}?.let{runInterruptible(Dispatchers.IO){NexusGalleryProjection.closeSeries(activity,it)}}
            }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){snapshotFailed=true}
        finally{snapshotBuilding=false}
    }
    // Preserve the frozen sequence while the original is being viewed. New
    // inventory and corrected identities update automatically after closing.
    val autoRefresh by rememberUpdatedState(selectedPhoto==null&&!snapshotBuilding)
    LaunchedEffect(account,path,filterDraft,filenameQuery){
        while(true){
            kotlinx.coroutines.delay(5000L)
            val current=latestSnapshot
            if(!autoRefresh)continue
            val changed=runCatching{runInterruptible(Dispatchers.IO){
                openIndex().use{index->
                    val frontier=index.previewFrontier()
                    current==null||current.inventoryRevision!=frontier.revision||
                        current.complete!=frontier.complete||
                        current.knowledgeRevision!=StandaloneRuntime.nexusGallerySeriesRevision(activity)
                }
            }}.getOrDefault(false)
            if(changed)revision++
        }
    }
    data class Page(val groups:List<NexusGalleryProjection.SeriesGroup> = emptyList(),
        val photos:List<FgTeraboxSearchIndex.HomeMedia> = emptyList(),val moreGroups:Boolean=false,
        val morePhotos:Boolean=false,val error:Boolean=false,val loading:Boolean=true)
    val pageKey=listOf(snapshot?.id,seriesId,characterId,filter)
    var page by remember(pageKey){mutableStateOf(Page())}
    var request by remember(pageKey){mutableStateOf("initial")}
    var sequence by remember(pageKey){mutableIntStateOf(0)}
    LaunchedEffect(pageKey,sequence){
        val retained=snapshot?:return@LaunchedEffect
        if(filter.isNotEmpty()&&sequence==0)kotlinx.coroutines.delay(240L)
        val previous=page
        page=previous.copy(loading=true,error=false)
        try{
            page=runInterruptible(Dispatchers.IO){
                if(character==null){
                    val next=NexusGalleryProjection.seriesGroups(activity,retained,account,path,series,filter,previous.groups.lastOrNull(),40)
                    previous.copy(groups=previous.groups+next.rows,moreGroups=next.hasMore,loading=false,error=false)
                }else{
                    val next=NexusGalleryProjection.seriesOriginals(activity,retained,account,path,checkNotNull(series),character,
                        previous.photos.lastOrNull()?.path.orEmpty(),60)
                    previous.copy(photos=previous.photos+next.rows,morePhotos=next.hasMore,loading=false,error=false)
                }
            }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){page=previous.copy(loading=false,error=true)}
    }
    fun more(){
        if(!page.loading&&!page.error){
            when {
                page.moreGroups -> {page=page.copy(loading=true);request="groups";sequence++}
                page.morePhotos -> {page=page.copy(loading=true);request="photos";sequence++}
            }
        }
    }
    val grid=key(seriesId,characterId,filter){rememberLazyGridState()}
    val anchorKeys=page.groups.map{"group:"+it.id}+page.photos.map{galleryWitness(it.uri().toString())}
    val anchorScope="gallery-persistent:"+org.json.JSONArray(listOf("series",account,path,filterDraft,filenameQuery,seriesId,characterId,filter)).toString()
    NexusRestoreGridAnchor(grid,anchorKeys,anchorScope,!page.loading&&!page.moreGroups&&!page.morePhotos&&!page.error&&snapshot!=null,
        !page.loading&&!page.error&&(page.moreGroups||page.morePhotos),::more)
    val lastVisible by remember(grid){derivedStateOf{grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
    LaunchedEffect(lastVisible,page.groups.size,page.photos.size,page.loading,page.error){
        if(lastVisible>=page.groups.size+page.photos.size-12)more()
    }
    // After process death, rejoin the exact saved original by fetching pages
    // until its version witness is present, never substituting another file.
    LaunchedEffect(selectedPhoto,page.photos.size,page.loading,page.error,page.morePhotos){
        val chosen=selectedPhoto?:return@LaunchedEffect
        if(!page.loading&&!page.error&&page.photos.none{galleryWitness(it.uri().toString())==chosen}){
            if(page.morePhotos)more()
        }
    }
    selectedPhoto?.let{chosen->
        val items=page.photos.map{photo->NexusGalleryItem(galleryWitness(photo.uri().toString()),photo.uri(),"image/*",photo.name)}
        NexusGalleryDialog(items,chosen,page.morePhotos,page.loading||snapshotBuilding,page.error||snapshotFailed,
            onMore=::more,onRetry={if(snapshot==null)revision++ else sequence++},onClose={selectedPhoto=null},
            pageProgress=page.photos.lastOrNull()?.path,preview={item->
                seriesPreview(activity,item.uri)
            })
    }
    Column(modifier){
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
            TextButton(onClick={if(series!=null)up() else onClose()}){Text("‹ Back")}
            Text(if(series==null)"Series" else if(character==null)seriesName else "$seriesName / $characterName",
                Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,maxLines=2,overflow=TextOverflow.Ellipsis)
            TextButton(onClick={revision++}){Text("Refresh")}
        }
        if(character==null)OutlinedTextField(filter,{filter=it},Modifier.fillMaxWidth().padding(horizontal=12.dp),
            singleLine=true,label={Text(if(series==null)"Find series" else "Find character")})
        if(page.loading||snapshotBuilding)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(metadataFilter.active)Text("Active Gallery filters",Modifier.padding(horizontal=12.dp),style=MaterialTheme.typography.labelSmall)
        if(snapshot?.complete==false)Text("Library indexing continues; newly indexed illustrations will appear automatically.",Modifier.padding(12.dp),style=MaterialTheme.typography.labelSmall)
        if(snapshotFailed)Text("The retained inventory is unavailable or changed during preparation. Retrying automatically.",Modifier.padding(12.dp))
        if(page.error)Text("Could not read the accepted Library index. Refresh to retry.",Modifier.padding(12.dp))
        if(snapshot!=null&&!page.loading&&!page.error&&page.groups.isEmpty()&&page.photos.isEmpty())
            Text("No accepted originals in this view yet.",Modifier.padding(12.dp))
        LazyVerticalGrid(GridCells.Adaptive(124.dp),Modifier.weight(1f).fillMaxWidth(),state=grid,
            contentPadding=PaddingValues(8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp),
            verticalArrangement=Arrangement.spacedBy(6.dp)){
            items(page.groups,key={"group:"+it.id}){g->
                OutlinedButton(onClick={
                    if(series==null){seriesId=g.id;seriesName=g.name}
                    else {characterId=g.id;characterName=g.name}
                },modifier=Modifier.fillMaxWidth().heightIn(min=64.dp)){Text(g.name,maxLines=3,overflow=TextOverflow.Ellipsis)}
            }
            if(page.photos.isNotEmpty()&&character==null)item(span={GridItemSpan(maxLineSpan)}){Text("All originals in $seriesName",style=MaterialTheme.typography.titleMedium)}
            items(page.photos,key={galleryWitness(it.uri().toString())}){original->
                val uri=remember(original){original.uri()}
                val bitmap=seriesPreview(activity,uri)
                Column(Modifier.fillMaxWidth().combinedClickable(
                    onClickLabel="Open original",onClick={
                        cardHandoff.cancel()
                        val selected=galleryWitness(uri.toString())
                        if(NexusCardMarker.possible("image/*",original.name)){
                            val ticket=cardHandoff.begin()
                            val issuedSnapshot=snapshot
                            fun current()=cardHandoff.accepts(ticket)&&snapshot==issuedSnapshot&&selectedPhoto==null
                            NexusCardOpen.openIfCard(activity,uri,original.name,Runnable{if(current())selectedPhoto=selected},::current)
                        }else selectedPhoto=selected
                    })){
                    Box(Modifier.fillMaxWidth().aspectRatio(.85f),contentAlignment=Alignment.Center){
                        if(bitmap!=null)Image(bitmap.asImageBitmap(),original.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                        else Text("Preview pending",style=MaterialTheme.typography.labelSmall)
                    }
                    Text(original.name,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable private fun seriesPreview(activity:Activity,uri:Uri):android.graphics.Bitmap?{
    val initial=remember(uri){NexusMediaPreviews.cachedSelection(activity,uri)}
    val preview by produceState(initial,uri){
        while(value==null){
            value=runInterruptible(Dispatchers.IO){NexusMediaPreviews.cachedCloudDisk(activity,uri)}
            if(value==null)kotlinx.coroutines.delay(5000L)
        }
    }
    return preview
}
