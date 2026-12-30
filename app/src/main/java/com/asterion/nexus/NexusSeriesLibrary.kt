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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

private fun NexusSeriesLibraryQuery.Original.originalUri():Uri =
    if(account==null)Uri.parse(uri) else FgTeraboxDocumentsProvider.uriForAccountVersion(
        account,checkNotNull(path),bytes,remoteId.toString(),modified,checkNotNull(checksum))

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun NexusSeriesLibrary(modifier:Modifier,account:String,refresh:Boolean,
    onOpen:(Uri,String,String,Int)->Unit,folderPath:String?=null,onClose:()->Unit={}){
    val activity=LocalContext.current as Activity
    var seriesId by rememberSaveable(account,folderPath){mutableStateOf("")}
    var seriesName by rememberSaveable(account,folderPath){mutableStateOf("")}
    var characterId by rememberSaveable(account,folderPath){mutableStateOf("")}
    var characterName by rememberSaveable(account,folderPath){mutableStateOf("")}
    var filter by rememberSaveable(account,folderPath,seriesId){mutableStateOf("")}
    var revision by remember{mutableIntStateOf(0)}
    val series=seriesId.takeIf{it.isNotEmpty()}
    val character=characterId.takeIf{it.isNotEmpty()}
    fun up(){
        if(character!=null){characterId="";characterName=""}
        else {seriesId="";seriesName=""}
    }
    BackHandler(enabled=series!=null){up()}
    data class Page(val groups:List<NexusSeriesLibraryQuery.Group> = emptyList(),
        val photos:List<NexusSeriesLibraryQuery.Original> = emptyList(),val moreGroups:Boolean=false,
        val morePhotos:Boolean=false,val error:Boolean=false,val loading:Boolean=true)
    val pageKey=listOf(account,folderPath,seriesId,characterId,filter,revision)
    var page by remember(pageKey){mutableStateOf(Page())}
    var request by remember(pageKey){mutableStateOf("initial")}
    var sequence by remember(pageKey){mutableIntStateOf(0)}
    LaunchedEffect(pageKey,sequence){
        if(filter.isNotEmpty()&&sequence==0)kotlinx.coroutines.delay(240L)
        val previous=page
        val nextRequest=request
        page=previous.copy(loading=true,error=false)
        try{
            page=runInterruptible(Dispatchers.IO){
                StandaloneRuntime.initialize(activity.applicationContext)
                val q=StandaloneRuntime.nexusSeriesLibraryQuery()
                run{
                    val readGroups=character==null&&nextRequest!="photos"
                    val readPhotos=character!=null&&nextRequest!="groups"
                    val groups=if(readGroups)q.groups(account,series,filter,previous.groups.lastOrNull(),41,folderPath=folderPath) else emptyList()
                    val photos=if(readPhotos)q.originals(account,checkNotNull(series),character,previous.photos.lastOrNull()?.imageId?:0,61,folderPath=folderPath) else emptyList()
                    Page(previous.groups+groups.take(40),previous.photos+photos.take(60),
                        if(readGroups)groups.size>40 else previous.moreGroups,
                        if(readPhotos)photos.size>60 else previous.morePhotos,loading=false)
                }
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){page=previous.copy(error=true,loading=false)}
    }
    var selectedPhoto by rememberSaveable(account,folderPath,seriesId,characterId){mutableStateOf<String?>(null)}
    val autoRefresh by rememberUpdatedState(!page.loading&&selectedPhoto==null)
    LaunchedEffect(account,folderPath,seriesId,characterId,filter){
        var stamp:String?=null
        while(true){
            val next=runCatching{runInterruptible(Dispatchers.IO){
                StandaloneRuntime.initialize(activity.applicationContext)
                StandaloneRuntime.nexusSeriesLibraryQuery().revision()
            }}.getOrNull()
            if(next!=null&&stamp!=null&&next!=stamp&&autoRefresh){revision++;stamp=next}
            else if(stamp==null)stamp=next
            kotlinx.coroutines.delay(5000L)
        }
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
    val lastVisible by remember(grid){derivedStateOf{grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
    LaunchedEffect(lastVisible,page.groups.size,page.photos.size,page.loading,page.error){
        if(lastVisible>=page.groups.size+page.photos.size-12)more()
    }
    selectedPhoto?.let{chosen->
        val items=page.photos.map{photo->NexusGalleryItem("series:"+photo.imageId,photo.originalUri(),photo.mime,photo.filename)}
        NexusGalleryDialog(items,chosen,page.morePhotos,page.loading,page.error,
            onMore=::more,onRetry={sequence++},onClose={selectedPhoto=null},
            pageProgress=page.photos.lastOrNull()?.imageId,preview={item->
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
        if(page.loading)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(page.error)Text("Could not read the accepted Library index. Refresh to retry.",Modifier.padding(12.dp))
        if(!page.loading&&!page.error&&page.groups.isEmpty()&&page.photos.isEmpty())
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
            items(page.photos,key={"original:"+it.imageId}){original->
                val uri=remember(original){original.originalUri()}
                val bitmap=seriesPreview(activity,uri)
                Column(Modifier.fillMaxWidth().combinedClickable(
                    onClickLabel="Open original",onClick={selectedPhoto="series:"+original.imageId})){
                    Box(Modifier.fillMaxWidth().aspectRatio(.85f),contentAlignment=Alignment.Center){
                        if(bitmap!=null)Image(bitmap.asImageBitmap(),original.filename,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                        else Text("Preview pending",style=MaterialTheme.typography.labelSmall)
                    }
                    Text(original.filename,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelSmall)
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
