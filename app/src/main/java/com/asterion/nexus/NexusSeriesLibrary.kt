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

@Composable internal fun NexusLibraryModes(series:Boolean,onFolders:()->Unit,onSeries:()->Unit){
    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        FilterChip(selected=!series,onClick=onFolders,label={Text("Folders")})
        FilterChip(selected=series,onClick=onSeries,label={Text("Series")})
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun NexusSeriesLibrary(modifier:Modifier,account:String,refresh:Boolean,
    onOpen:(Uri,String,String,Int)->Unit){
    val activity=LocalContext.current as Activity
    var seriesId by rememberSaveable(account){mutableStateOf("")}
    var seriesName by rememberSaveable(account){mutableStateOf("")}
    var characterId by rememberSaveable(account){mutableStateOf("")}
    var characterName by rememberSaveable(account){mutableStateOf("")}
    var filter by rememberSaveable(account,seriesId){mutableStateOf("")}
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
    val pageKey=listOf(account,seriesId,characterId,filter,revision)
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
                    val readPhotos=series!=null&&nextRequest!="groups"
                    val groups=if(readGroups)q.groups(account,series,filter,previous.groups.lastOrNull(),41) else emptyList()
                    val photos=if(readPhotos)q.originals(account,checkNotNull(series),character,previous.photos.lastOrNull()?.imageId?:0,61) else emptyList()
                    Page(previous.groups+groups.take(40),previous.photos+photos.take(60),
                        if(readGroups)groups.size>40 else previous.moreGroups,
                        if(readPhotos)photos.size>60 else previous.morePhotos,loading=false)
                }
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){page=previous.copy(error=true,loading=false)}
    }
    val autoRefresh by rememberUpdatedState(sequence==0&&!page.loading)
    LaunchedEffect(account,seriesId,characterId,filter){
        var stamp:String?=null
        while(true){
            val next=runCatching{runInterruptible(Dispatchers.IO){
                StandaloneRuntime.initialize(activity.applicationContext)
                StandaloneRuntime.nexusSeriesLibraryQuery().revision()
            }}.getOrNull()
            if(next!=null&&stamp!=null&&next!=stamp&&autoRefresh)revision++
            stamp=next?:stamp
            kotlinx.coroutines.delay(5000L)
        }
    }
    Column(modifier){
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
            if(series!=null)TextButton(onClick=::up){Text("‹ Back")}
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
        LazyVerticalGrid(GridCells.Adaptive(124.dp),Modifier.weight(1f).fillMaxWidth(),
            contentPadding=PaddingValues(8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp),
            verticalArrangement=Arrangement.spacedBy(6.dp)){
            items(page.groups,key={"group:"+it.id}){g->
                OutlinedButton(onClick={
                    if(series==null){seriesId=g.id;seriesName=g.name}
                    else {characterId=g.id;characterName=g.name}
                },modifier=Modifier.fillMaxWidth().heightIn(min=64.dp)){Text(g.name,maxLines=3,overflow=TextOverflow.Ellipsis)}
            }
            if(page.moreGroups)item(span={GridItemSpan(maxLineSpan)}){TextButton(enabled=!page.loading,onClick={request="groups";sequence++}){Text("More "+if(series==null)"series" else "characters")}}
            if(page.photos.isNotEmpty()&&character==null)item(span={GridItemSpan(maxLineSpan)}){Text("All originals in $seriesName",style=MaterialTheme.typography.titleMedium)}
            items(page.photos,key={"original:"+it.imageId}){original->
                val uri=remember(original){original.originalUri()}
                val warm=remember(uri){NexusMediaPreviews.cachedSelection(activity,uri)}
                val preview=homePreview(uri.toString(),warm){put,fail->
                    if(warm==null){if(refresh)NexusMediaPreviews.thumbnailOnly(activity,uri)?.let(put)?:fail() else fail()}
                }
                Column(Modifier.fillMaxWidth().combinedClickable(
                    onClickLabel="Open original",onLongClickLabel="File details",
                    onClick={onOpen(uri,original.mime,original.filename,-1)},
                    onLongClick={if(original.account!=null)NexusFileDetails.showCloud(activity,uri,original.mime,original.filename){revision++}
                        else NexusFileDetails.show(activity,uri,original.mime,original.filename)})){
                    Box(Modifier.fillMaxWidth().aspectRatio(.85f),contentAlignment=Alignment.Center){
                        val bitmap=preview.image
                        if(bitmap!=null)Image(bitmap.asImageBitmap(),original.filename,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                        else if(preview.loading)CircularProgressIndicator(Modifier.size(24.dp))
                        else TextButton(onClick=preview.retry){Text("Retry preview")}
                    }
                    Text(original.filename,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelSmall)
                }
            }
            if(page.morePhotos)item(span={GridItemSpan(maxLineSpan)}){TextButton(enabled=!page.loading,onClick={request="photos";sequence++}){Text("More originals")}}
        }
    }
}
