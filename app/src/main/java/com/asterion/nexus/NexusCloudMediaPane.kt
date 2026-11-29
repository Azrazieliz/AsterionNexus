package com.asterion.nexus

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import com.openlocal.office.core.ReaderCovers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

private data class CloudMedia(
    val scope:String,val name:String,val path:String,val parent:String,
    val size:Long,val modified:Long,val listingPage:Int,val folder:Boolean=false
){
    val key get()=scope+":"+path
    val mime get()=FgTeraboxClient.mime(name)
    val uri get()=FgTeraboxDocumentsProvider.uriForAccount(scope,path,size)
}

@Composable
internal fun NexusCloudMediaPane(category:String,query:String,previewEnabled:Boolean,accountScope:String,onOpen:(android.net.Uri,String,String,Int)->Unit,onManageSources:()->Unit){
    val ctx=LocalContext.current
    val accounts=remember(ctx){FgTeraboxClient.accounts(ctx)}
    val preferences=remember(ctx){ctx.getSharedPreferences("nexus_folder_views",0)}
    val folderKey="folder:"+category+":"+accountScope
    val ownerKey="scope:"+category+":"+accountScope
    var folder by rememberSaveable(category,accountScope){mutableStateOf(preferences.getString(folderKey,"/")?:"/")}
    var folderScope by rememberSaveable(category,accountScope){mutableStateOf(preferences.getString(ownerKey,"")?:"")}
    var revision by remember{mutableIntStateOf(0)}
    val scope=rememberCoroutineScope()
    val pages=remember{mutableStateMapOf<String,List<CloudMedia>>()}
    val next=remember{mutableStateMapOf<String,Int>()}
    val errors=remember{mutableStateMapOf<String,String>()}
    var waiting by remember{mutableStateOf(false)}
    var initialized by remember{mutableStateOf(false)}
    var density by rememberSaveable{mutableIntStateOf(3)}
    val generation=remember{AtomicInteger()}
    val selected=accounts.filter{(accountScope.isEmpty()||it.scope==accountScope)&&(folderScope.isEmpty()||it.scope==folderScope)}
    fun navigate(path:String,owner:String){
        folder=path;folderScope=owner
        preferences.edit().putString(folderKey,path).putString(ownerKey,owner).apply()
    }
    fun up(){
        val parent=folder.substringBeforeLast('/',"").ifBlank{"/"}
        navigate(parent,if(parent=="/")"" else folderScope)
    }
    androidx.activity.compose.BackHandler(enabled=folder!="/"){up()}
    fun load(reset:Boolean=false){
        if(waiting&&!reset)return
        val request=generation.get()
        val path=folder
        waiting=true
        scope.launch{
            try{
                for(account in selected){
                    if(generation.get()!=request)break
                    val page=if(reset)1 else next[account.scope]?:0
                    if(page==0)continue
                    val result=runCatching{withContext(Dispatchers.IO){
                        val client=FgTeraboxClient.forScope(ctx,account.scope)
                        client.requireScope(account.scope)
                        val raw=client.listPageCached(path,page)
                        client.requireScope(account.scope)
                        val rows=buildList{
                            for(i in 0 until raw.length()){
                                val entry=raw.optJSONObject(i)?:continue
                                val child=entry.optString("path")
                                if(!NexusFolderPolicy.directChild(path,child))continue
                                val directory=entry.optInt("isdir",0)==1
                                val size=entry.optLong("size",-1)
                                if(!directory&&size<0)continue
                                add(CloudMedia(account.scope,entry.optString("server_filename",child.substringAfterLast('/')),
                                    child,path,size,entry.optLong("server_mtime"),page,directory))
                            }
                        }
                        rows to (if(raw.length()>=100)page+1 else 0)
                    }}
                    if(generation.get()!=request)break
                    result.onSuccess{(rows,following)->
                        pages[account.scope]=((if(reset)emptyList() else pages[account.scope].orEmpty())+rows).distinctBy{it.key}
                        next[account.scope]=following;errors.remove(account.scope)
                    }.onFailure{error->
                        if(error is kotlinx.coroutines.CancellationException)throw error
                        errors[account.scope]="Folder could not be read"
                    }
                }
            }finally{if(generation.get()==request){waiting=false;initialized=true}}
        }
    }
    LaunchedEffect(folder,folderScope,accountScope,category,revision){
        generation.incrementAndGet();pages.clear();next.clear();errors.clear();waiting=false;initialized=false
        load(true)
    }
    DisposableEffect(Unit){onDispose{generation.incrementAndGet()}}
    val allRows=selected.flatMap{pages[it.scope].orEmpty()}
    val folders=allRows.filter{it.folder}
    val rows=allRows.filter{!it.folder&&NexusFolderPolicy.visible(category,it.path,it.mime,false)&&
        (query.isBlank()||it.name.contains(query,true))}
    val visibleFolders=folders.filter{query.isBlank()||it.name.contains(query,true)}
    val hasMore=next.values.any{it>0}
    val failed=errors.isNotEmpty()
    val waitingForFirst=!initialized
    // Empty category pages must not hide later children in the same directory.
    LaunchedEffect(waiting,initialized,rows.size,visibleFolders.size,hasMore,failed){
        if(initialized&&!waiting&&!failed&&hasMore&&rows.isEmpty()&&visibleFolders.isEmpty())load()
    }
    Column(Modifier.fillMaxSize()){
        if(accounts.isNotEmpty()){
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                if(folder!="/")TextButton(onClick={up()}){Text("‹",fontSize=24.sp)}
                Text(if(folder=="/")"Folders" else folder.substringAfterLast('/'),
                    color=NexusVisual.text,style=MaterialTheme.typography.titleSmall,
                    modifier=Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                if(category=="Gallery")TextButton(onClick={density=if(density>=5)2 else density+1}){Text(density.toString()+" columns",fontSize=11.sp)}
                if(failed)TextButton(onClick={revision++}){Text("Retry")}
            }
            if(waiting&&!waitingForFirst)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp),color=NexusVisual.silver,trackColor=NexusVisual.panel)
        }
        if(visibleFolders.isNotEmpty()&&rows.isNotEmpty()){
            LazyRow(contentPadding=PaddingValues(horizontal=6.dp,vertical=5.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                rowItems(visibleFolders,key={it.key}){item->
                    Box(Modifier.width(136.dp).height(78.dp).clip(RoundedCornerShape(8.dp)).background(NexusVisual.panel)
                        .clickable{navigate(item.path,item.scope)}.padding(9.dp),contentAlignment=Alignment.CenterStart){
                        Text(item.name,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if(rows.isEmpty()&&visibleFolders.isNotEmpty()){
            val grid=rememberLazyGridState()
            val nearEnd by remember{derivedStateOf{grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
            LaunchedEffect(nearEnd,visibleFolders.size,hasMore,waiting){if(hasMore&&!waiting&&nearEnd>=visibleFolders.lastIndex-3)load()}
            LazyVerticalGrid(state=grid,columns=GridCells.Fixed(2),modifier=Modifier.weight(1f),
                contentPadding=PaddingValues(8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                items(visibleFolders,key={it.key}){item->
                    Column(Modifier.fillMaxWidth().heightIn(min=100.dp).clip(RoundedCornerShape(10.dp))
                        .background(NexusVisual.panel).clickable{navigate(item.path,item.scope)}.padding(14.dp),
                        verticalArrangement=Arrangement.Center){
                        Text(item.name,color=NexusVisual.text,style=MaterialTheme.typography.titleMedium,maxLines=3,overflow=TextOverflow.Ellipsis)
                        if(selected.size>1)Text(selected.firstOrNull{it.scope==item.scope}?.label.orEmpty(),color=NexusVisual.muted,fontSize=11.sp)
                    }
                }
            }
        }else if(rows.isEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                when{
                    accounts.isEmpty()->TextButton(onClick=onManageSources){Text("Connect TeraBox")}
                    failed->Text("This folder is unavailable. Retry or check account access.",color=NexusVisual.muted)
                    waiting||waitingForFirst->CircularProgressIndicator(color=NexusVisual.silver)
                    else->Text("No matching media in this folder",color=NexusVisual.muted)
                }
            }
        }else if(category=="Gallery"){
            val grid=rememberLazyStaggeredGridState()
            val nearEnd by remember{derivedStateOf{grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
            LaunchedEffect(nearEnd,rows.size,hasMore){if(hasMore&&nearEnd>=rows.lastIndex-5)load()}
            LazyVerticalStaggeredGrid(state=grid,columns=StaggeredGridCells.Fixed(density),modifier=Modifier.weight(1f),
                contentPadding=PaddingValues(2.dp),horizontalArrangement=Arrangement.spacedBy(2.dp),verticalItemSpacing=2.dp){
                staggeredItems(rows,key={it.key}){item->CloudGalleryTile(item){onOpen(item.uri,item.mime,item.name,-1)}}
            }
        }else if(category=="Books"){
            val pager=rememberPagerState(pageCount={rows.size})
            LaunchedEffect(pager.settledPage,rows.size,hasMore){if(hasMore&&pager.settledPage>=rows.lastIndex-2)load()}
            HorizontalPager(state=pager,contentPadding=PaddingValues(horizontal=18.dp),pageSpacing=8.dp,
                modifier=Modifier.weight(1f).fillMaxWidth(),key={rows[it].key}){index->
                val item=rows[index]
                Column(Modifier.fillMaxSize().clickable{onOpen(item.uri,item.mime,item.name,-1)},horizontalAlignment=Alignment.CenterHorizontally){
                    Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){CloudPoster(item,true)}
                    Text(item.name,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(8.dp))
                }
            }
        }else if(category=="Videos"){
            val pager=rememberPagerState(pageCount={rows.size})
            LaunchedEffect(pager.settledPage,rows.size,hasMore){if(hasMore&&pager.settledPage>=rows.lastIndex-2)load()}
            VerticalPager(state=pager,modifier=Modifier.weight(1f).fillMaxWidth(),key={rows[it].key}){index->
                val item=rows[index]
                val accessibility=ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
                val active=previewEnabled&&!pager.isScrollInProgress&&index==pager.settledPage&&android.animation.ValueAnimator.areAnimatorsEnabled()&&accessibility?.isTouchExplorationEnabled!=true
                var player by remember(item.key){mutableStateOf<android.widget.VideoView?>(null)}
                var failed by remember(item.key,active){mutableStateOf(false)}
                Box(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop)){
                    CloudPoster(item,false)
                    if(active&&!failed)AndroidView(factory={c->android.widget.VideoView(c).apply{
                        player=this
                        setOnPreparedListener{media->media.setVolume(0f,0f);media.isLooping=true;start()}
                        setOnErrorListener{_,_,_->failed=true;true}
                        setVideoURI(item.uri)
                    }},modifier=Modifier.fillMaxSize(),onReset=null,onRelease={v->v.stopPlayback();if(player===v)player=null},update={})
                    Box(Modifier.fillMaxSize().clickable{
                        val position=runCatching{player?.currentPosition?.toLong()?:0L}.getOrDefault(0L)
                        player?.pause()
                        NexusFileOpen.openAt(ctx as Activity,item.uri,item.mime,item.name,position)
                    })
                    Text(item.name,color=NexusVisual.text,modifier=Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(NexusVisual.panel).padding(16.dp))
                }
            }
        }else{
            val grid=rememberLazyGridState()
            val nearEnd by remember{derivedStateOf{grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
            LaunchedEffect(nearEnd,rows.size,hasMore){if(hasMore&&nearEnd>=rows.lastIndex-5)load()}
            LazyVerticalGrid(state=grid,columns=GridCells.Adaptive(140.dp),modifier=Modifier.weight(1f),
                contentPadding=PaddingValues(8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                items(rows,key={it.key}){item->
                    Column(Modifier.fillMaxWidth().clickable{onOpen(item.uri,item.mime,item.name,-1)}){
                        Box(Modifier.fillMaxWidth().height(116.dp),contentAlignment=Alignment.Center){CloudPoster(item,false)}
                        Text(item.name,maxLines=2,overflow=TextOverflow.Ellipsis,color=NexusVisual.text)
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudPoster(item:CloudMedia,book:Boolean){
    val ctx=LocalContext.current
    val bitmap by produceState<Bitmap?>(null,item.key,item.modified){
        value=withContext(Dispatchers.IO){
            runCatching{
                val client=FgTeraboxClient.forScope(ctx,item.scope)
                client.requireScope(item.scope)
                val result=if(book)ReaderCovers.open(ctx,item.uri,item.name,item.size,item.modified).use{BitmapFactory.decodeStream(it)}
                else if(item.mime.startsWith("image/")||item.mime.startsWith("video/"))client.openThumbnail(item.path,item.parent,item.listingPage).use{BitmapFactory.decodeStream(it)}
                else null
                client.requireScope(item.scope)
                result
            }.getOrNull()
        }
    }
    Box(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
        if(bitmap!=null)Image(bitmap!!.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        else Text(if(book)"Cover unavailable" else item.name.substringAfterLast('.', "FILE").uppercase(),color=NexusVisual.muted)
    }
}

@Composable
private fun CloudGalleryTile(item:CloudMedia,onOpen:()->Unit){
    val ctx=LocalContext.current
    val bitmap by produceState<Bitmap?>(null,item.key,item.modified){
        value=withContext(Dispatchers.IO){runCatching{
            val client=FgTeraboxClient.forScope(ctx,item.scope)
            client.requireScope(item.scope)
            val image=client.openThumbnail(item.path,item.parent,item.listingPage).use{BitmapFactory.decodeStream(it)}
            client.requireScope(item.scope);image
        }.getOrNull()}
    }
    val image=bitmap
    Box(Modifier.fillMaxWidth().aspectRatio(image?.let{it.width.toFloat()/it.height.coerceAtLeast(1)}?.coerceIn(0.35f,3.0f)?:0.8f)
        .background(NexusVisual.imageBackdrop).clickable(onClick=onOpen),contentAlignment=Alignment.Center){
        if(image!=null)Image(image.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        else Text("Preview unavailable",modifier=Modifier.padding(8.dp),maxLines=2,color=NexusVisual.muted,fontSize=10.sp)
    }
}
