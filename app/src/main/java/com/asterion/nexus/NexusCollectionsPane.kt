package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog as NativeAlertDialog
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runInterruptible
import androidx.compose.foundation.pager.HorizontalPager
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
import androidx.activity.compose.BackHandler
import com.ailm.android.runtime.FusionSmartCollections
import com.ailm.android.runtime.FusionCollectionOrder
import com.ailm.android.runtime.StandaloneRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

private val collectionReads = CollectionReadGate()

private suspend fun <T> collectionQuery(read: () -> T): T =
    retryCollectionRead({ it is SQLiteDatabaseLockedException }) {
        collectionReads.query { runInterruptible(Dispatchers.IO) { read() } }
    }

private fun collectionReadMessage(error: Exception): String = when (error) {
    is SQLiteDatabaseLockedException -> "Collections are busy. Try again shortly."
    is SQLiteException -> "Could not read collections. Please try again."
    else -> "Collections could not be loaded. Please refresh."
}

private data class CollectionMedia(val key:String,val uri:Uri,val title:String,val mime:String,
                                   val sha:String?=null,val imageId:Int?=null,
                                   val continuation:NexusRegistry.Continuation?=null,val bytes:Long=-1,val modified:Long=0,val tie:String=key,
                                   val locationId:Long?=null,val coreEntry:FusionSmartCollections.Entry?=null)
private data class CollectionPageResult(val entries:List<CollectionMedia>,val core:Int?,val local:Long?,val continuationKey:String,
    val coreRows:List<CollectionMedia>,val localRows:List<CollectionMedia>,val coreStamp:String,val localStamp:String)
private fun continuationMedia(row:NexusRegistry.Continuation):CollectionMedia{
    val uri=row.uri()
    val sha=uri.lastPathSegment?.takeIf{uri.pathSegments.firstOrNull()=="original"&&it.matches(Regex("[0-9a-f]{64}"))}
    return CollectionMedia("continuation:"+uri,uri,row.name(),row.mime(),sha=sha,continuation=row,bytes=row.originalBytes(),modified=row.originalModified())
}
private fun registryKind(rule:FusionSmartCollections.Rule?):Pair<String,String>?=when(rule?.kind){
    "media_type"->"media_type" to rule.value
    "local_rating"->"local_rating" to rule.minRating.toString()
    "offline_pin","continue_reading","continue_watching","related_output"->rule.kind to ""
    else->null
}
private val builtins=listOf(
    FusionSmartCollections.Collection("virtual-watching","Continue watching","smart",FusionSmartCollections.Rule("continue_watching",""),true),
    FusionSmartCollections.Collection("virtual-reading","Continue reading","smart",FusionSmartCollections.Rule("continue_reading",""),true),
    FusionSmartCollections.Collection("virtual-pins","Offline pins","smart",FusionSmartCollections.Rule("offline_pin",""),true),
    FusionSmartCollections.Collection("virtual-editions","Related editions and outputs","smart",FusionSmartCollections.Rule("related_output",""),true),
    FusionSmartCollections.Collection("virtual-rated","Highly rated artwork","smart",FusionSmartCollections.Rule("manual_rating","",80),true)
)
private fun localMedia(ctx:android.content.Context,item:NexusRegistry.Item)=CollectionMedia("sha:"+item.sha256,NexusLibraryProvider.uriFor(ctx,item.sha256),item.displayName,item.mime,item.sha256,
    bytes=item.length,tie="registry:"+item.locationId.toString().padStart(19,'0'),locationId=item.locationId)
private fun coreMedia(item:FusionSmartCollections.Entry)=CollectionMedia("core:"+item.imageId,NexusMediaPreviews.source(item.uri)?:Uri.parse(item.uri),item.filename,item.mime,imageId=item.imageId,
    bytes=item.bytes,modified=item.modified,tie="core:"+item.imageId.toString().padStart(19,'0'),coreEntry=item)
private fun requireCurrentCollectionItem(ctx:android.content.Context,item:CollectionMedia) {
    val entry=item.coreEntry?:return
    check(StandaloneRuntime.nexusSmartCollections(ctx).stillVisible(entry)){
        "Collection item or access changed. Refresh the collection."
    }
}
private fun collectionCover(ctx:android.content.Context,item:CollectionMedia):Bitmap?{
    requireCurrentCollectionItem(ctx,item)
    val cover=decodeCollectionCover(ctx,item)
    requireCurrentCollectionItem(ctx,item)
    return cover
}
private fun decodeCollectionCover(ctx:android.content.Context,item:CollectionMedia):Bitmap?{
    return runCatching{
    if(item.sha!=null){
        val original=NexusRegistry(ctx).find(item.sha)?:return null
        return NexusContentThumbnail.load(ctx,original)
    }
    if(item.mime.startsWith("video/")&&item.uri.authority!=com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
        val file=if(item.uri.scheme=="file")item.uri.path?.let{java.io.File(it)} else null
        return com.openlocal.office.core.FgRounderVideoPreviews.local(ctx,item.uri,file?.length()?:-1L,file?.lastModified()?:0L)
            .use{com.openlocal.office.core.FgRounderOriginalPreviews.decodePreview(it)}
    }
    if(item.mime.startsWith("image/")||item.mime.startsWith("video/"))
        return NexusMediaPreviews.load(ctx,item.uri)
    com.openlocal.office.core.ReaderCovers.open(ctx,item.uri,item.title,
        com.openlocal.office.core.FgTeraboxDocumentsProvider.sizeHint(item.uri),0L)
        .use{com.openlocal.office.core.FgRounderOriginalPreviews.decodePreview(it)}
    }.getOrNull()
}

@Composable
internal fun NexusCollectionsPane(onOpen:(Uri,String,String,Int)->Unit,onCoreRoute:(String)->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var saved by remember{mutableStateOf<List<FusionSmartCollections.Collection>>(emptyList())}
    var selected by remember{mutableStateOf<FusionSmartCollections.Collection?>(null)}
    var create by remember{mutableStateOf(false)}
    var folders by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("")}
    var retryRead by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var moreDefs by remember{mutableStateOf(false)}
    var previewEpoch by remember{mutableIntStateOf(0)}
    var entries by remember{mutableStateOf<List<CollectionMedia>>(emptyList())}
    var coreAfter by remember{mutableStateOf<Int?>(0)}
    var localAfter by remember{mutableStateOf<Long?>(0L)}
    var continuationAfter by remember{mutableStateOf("")}
    var coreRows by remember{mutableStateOf<List<CollectionMedia>>(emptyList())}
    var localRows by remember{mutableStateOf<List<CollectionMedia>>(emptyList())}
    var coreStamp by remember{mutableStateOf("")}
    var localStamp by remember{mutableStateOf("")}
    val views=remember{ctx.getSharedPreferences("nexus_collection_views_v1",android.content.Context.MODE_PRIVATE)}
    var order by remember{mutableStateOf("Collection order")}
    var metadata by remember{mutableStateOf(NexusFolderMetadataFilter())}
    var orderMenu by remember{mutableStateOf(false)}
    var filterDialog by remember{mutableStateOf(false)}
    fun select(c:FusionSmartCollections.Collection){
        val saved=runCatching{org.json.JSONObject(views.getString(c.id,"{}").orEmpty())}.getOrDefault(org.json.JSONObject())
        order=saved.optString("order","Collection order").takeIf{it in FusionCollectionOrder.ORDERS}?:"Collection order"
        metadata=runCatching{NexusFolderMetadataFilter(saved.optString("name"),
            if(saved.isNull("minimum"))null else saved.getLong("minimum"),if(saved.isNull("maximum"))null else saved.getLong("maximum"))}.getOrDefault(NexusFolderMetadataFilter())
        selected=c;entries=emptyList();coreRows=emptyList();localRows=emptyList();coreAfter=0;localAfter=0
        continuationAfter="";coreStamp="";localStamp="";status="";retryRead=false
    }
    fun refresh(reset:Boolean=true){
        if(busy)return
        busy=true;retryRead=false
        scope.launch{
            try{
                val offset=if(reset)0 else saved.size
                val rows=collectionQuery{StandaloneRuntime.nexusSmartCollections(ctx).list(60,offset)}
                saved=if(reset)rows else saved+rows
                moreDefs=rows.size==60;status=""
                if(reset)previewEpoch++
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){status=collectionReadMessage(e);retryRead=true}
            finally{busy=false}
        }
    }
    fun load(reset:Boolean=false){
        val c=selected?:return
        if(busy)return
        val ca=if(reset)0 else coreAfter
        val continued=c.rule?.kind in setOf("continue_reading","continue_watching")
        val la=if(reset){if(continued)Long.MAX_VALUE else 0L}else localAfter
        val cursor=if(reset)"" else continuationAfter
        val capturedOrder=order;val capturedMetadata=metadata
        val view=FusionCollectionOrder.View(capturedOrder,capturedMetadata.name,capturedMetadata.minimum,capturedMetadata.maximum)
        val previousCore=if(reset)emptyList()else coreRows
        val previousLocal=if(reset)emptyList()else localRows
        val expectedCore=coreStamp;val expectedLocal=localStamp
        busy=true;retryRead=false
        scope.launch{
            try{
                val result=collectionQuery{
                    val all=mutableListOf<CollectionMedia>()
                    var observedCore="none";var observedLocal="none"
                    var freshCore=emptyList<CollectionMedia>();var freshLocal=emptyList<CollectionMedia>()
                    var nextCore:Int?=null;var nextLocal:Long?=null;var nextContinuation=""
                    if(c.kind=="manual"||c.rule?.coreRule==true){
                        StandaloneRuntime.nexusSmartCollections(ctx).let{store->
                            observedCore=store.viewStamp()
                            check(reset||observedCore==expectedCore){"Collection changed · refresh the view"}
                            val page=if(ca==null)null else if(c.id=="virtual-rated")store.previewRule(c.rule!!,ca,60,view)else store.page(c.id,ca,60,view)
                            check(observedCore==store.viewStamp()){"Collection changed during query · refresh the view"}
                            nextCore=page?.next;freshCore=page?.entries.orEmpty().map(::coreMedia);all.addAll(freshCore)
                        }
                    }
                    val registryRule=if(c.kind=="manual")"manual" to c.id else registryKind(c.rule)
                    if(registryRule!=null){
                        val registry=NexusRegistry(ctx)
                        observedLocal=if(continued)registry.historyViewStamp() else registry.collectionViewStamp()
                        check(reset||observedLocal==expectedLocal){"Collection changed · refresh the view"}
                        if(la!=null&&continued){
                            if(capturedOrder!="Collection order"||capturedMetadata.active){
                                val page=registry.continuationViewPage(c.rule?.kind=="continue_watching",view,cursor,60)
                                freshLocal=page.items().map(::continuationMedia)
                                nextLocal=if(page.hasMore())Long.MAX_VALUE else null;nextContinuation=page.nextCursor()
                            }else{
                                val page=registry.continuationPage(c.rule?.kind=="continue_watching",la,cursor,60)
                                freshLocal=page.items().map(::continuationMedia)
                                nextLocal=if(page.hasMore())page.nextUpdatedAt() else null;nextContinuation=page.nextKey()
                            }
                            all.addAll(freshLocal)
                        }else if(la!=null){
                            val rows=registry.collectionPage(registryRule.first,registryRule.second,la,60,view)
                            freshLocal=rows.map{localMedia(ctx,it)};all.addAll(freshLocal)
                            nextLocal=if(rows.size==60)rows.last().locationId else null
                        }
                        check(observedLocal==(if(continued)registry.historyViewStamp() else registry.collectionViewStamp())){"Collection changed during query · refresh the view"}
                    }
                    if(observedCore!="none")check(observedCore==StandaloneRuntime.nexusSmartCollections(ctx).viewStamp()){"Collection changed · refresh the view"}
                    if(observedLocal!="none")check(observedLocal==NexusRegistry(ctx).let{if(continued)it.historyViewStamp() else it.collectionViewStamp()}){"Collection changed · refresh the view"}
                    val accumulatedCore=previousCore+freshCore;val accumulatedLocal=previousLocal+freshLocal
                    val visible=if(capturedOrder=="Collection order"||continued)(if(reset)emptyList()else entries)+all else
                        NexusSearchOrder.prefix(capturedOrder,listOf(NexusSearchOrder.Stream(accumulatedCore,nextCore!=null),
                            NexusSearchOrder.Stream(accumulatedLocal,nextLocal!=null)),Int.MAX_VALUE){
                            NexusSearchOrder.Value(it.title,it.bytes,it.modified,false,it.tie)
                        }.rows
                    CollectionPageResult(visible,nextCore,nextLocal,nextContinuation,accumulatedCore,accumulatedLocal,observedCore,observedLocal)
                }
                if(selected?.id==c.id&&order==capturedOrder&&metadata==capturedMetadata){
                    entries=result.entries.distinctBy{it.uri.toString()}
                    coreAfter=result.core;localAfter=result.local;continuationAfter=result.continuationKey;status=""
                    coreRows=result.coreRows;localRows=result.localRows;coreStamp=result.coreStamp;localStamp=result.localStamp
                    views.edit().putString(c.id,org.json.JSONObject().put("order",order).put("name",metadata.name)
                        .put("minimum",metadata.minimum?:org.json.JSONObject.NULL).put("maximum",metadata.maximum?:org.json.JSONObject.NULL).toString()).apply()
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){
                if(selected?.id==c.id&&order==capturedOrder&&metadata==capturedMetadata){
                    status=if(e is IllegalStateException&&e.message?.startsWith("Collection ")==true)
                        "Collection changed. Refresh to see the latest items." else collectionReadMessage(e)
                    retryRead=true
                }
            }
            finally{busy=false}
        }
    }
    fun expireSelection(){
        entries=emptyList();coreRows=emptyList();localRows=emptyList()
        coreAfter=null;localAfter=null;retryRead=true;previewEpoch++
        status="Collection or access changed. Refresh the collection."
    }
    fun withCurrent(item:CollectionMedia,action:()->Unit){
        val id=selected?.id?:return
        if(busy)return
        if(item.coreEntry==null){action();return}
        busy=true
        scope.launch{
            try{
                collectionQuery{requireCurrentCollectionItem(ctx,item)}
                if(selected?.id==id&&item in entries)action()
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){if(selected?.id==id)expireSelection()}
            finally{busy=false}
        }
    }
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME){
                previewEpoch++
                val id=selected?.id
                val expected=coreStamp
                if(id!=null&&expected.isNotBlank()&&expected!="none")scope.launch{
                    val observed=try{collectionQuery{StandaloneRuntime.nexusSmartCollections(ctx).viewStamp()}}
                        catch(cancelled:CancellationException){throw cancelled}
                        catch(e:Exception){null}
                    if(selected?.id==id&&expected==coreStamp&&observed!=expected)expireSelection()
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(Unit){refresh()}
    BackHandler(enabled=selected!=null||folders){
        if(selected!=null){selected=null;entries=emptyList();status=""}else folders=false
    }
    if(folders){
        Box(Modifier.fillMaxSize()){
            com.ailm.android.ui.screens.NexusCorePane("Collections",onCoreRoute)
            NexusFloatingPill(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(6.dp)){
                NexusFloatingAction("Back","Back to collections"){folders=false}
            }
        }
        return
    }
    val chosen=selected
    var collectionOptions by remember{mutableStateOf(false)}
    Box(Modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize()){
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(status.isNotEmpty()){
            Text(status,color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(8.dp))
            if(retryRead)TextButton(enabled=!busy,onClick={if(chosen==null)refresh() else load(true)}){Text("Refresh collections")}
        }
        if(chosen==null){
            LazyColumn(contentPadding=PaddingValues(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                items(builtins+saved,key={it.id}){c->
                    CollectionRow(c,enabled=!busy,revision=previewEpoch){select(c)}
                }
                if(moreDefs)item{TextButton(onClick={refresh(false)},enabled=!busy){Text("More collections")}}
            }
        }else if(!chosen.supported){
            Text("This imported collection has an unsupported rule format. Existing records are preserved.",modifier=Modifier.padding(12.dp))
        }else{
            LaunchedEffect(chosen.id){load(true)}
            val collectionRule=if(chosen.kind=="manual")"manual" to chosen.id else registryKind(chosen.rule)
            val canAssemble=collectionRule!=null&&entries.count{it.sha!=null&&it.mime.startsWith("video/")}>=2
            val assemble:()->Unit={
                if(!busy&&collectionRule!=null){
                busy=true
                scope.launch{
                    try{
                        val videos=withContext(Dispatchers.IO){
                            val registry=NexusRegistry(ctx)
                            val result=mutableListOf<NexusRegistry.Item>();var after=0L
                            repeat(100){
                                val page=registry.collectionPage(collectionRule.first,collectionRule.second,after,100)
                                result.addAll(page.filter{it.mime.startsWith("video/")})
                                if(result.size>100)error("Choose a smaller collection (maximum 100 videos)")
                                if(page.size<100)return@withContext result
                                after=page.last().locationId
                            }
                            error("Collection exceeds scan limit; choose a smaller collection")
                        }
                        if(videos.isEmpty())status="No registered videos in this collection"
                        else{
                            val checked=BooleanArray(videos.size)
                            val dialog=NativeAlertDialog.Builder(ctx).setTitle("Select videos in collection order")
                                .setMultiChoiceItems(videos.map{it.displayName}.toTypedArray(),checked){_,i,on->checked[i]=on}
                                .setNegativeButton("Cancel",null)
                                .setPositiveButton("Prepare assembly"){_,_->
                                    val ids=videos.filterIndexed{i,_->checked[i]}.map{it.sha256}
                                    if(ids.size>=2)NexusVideoEditActivity.open(ctx,ids,chosen.name,automatic=true)
                                    else status="Select at least two videos"
                                }.create()
                            dialog.show()
                        }
                    }catch(e:Exception){status=e.message?:"Collection scan failed"}
                    finally{busy=false}
                }
                }
            }

            if(entries.isEmpty()&&!busy&&status.isEmpty())Text("No matching indexed items",modifier=Modifier.padding(16.dp))
            if(entries.isNotEmpty()){
                val pager=rememberPagerState(pageCount={entries.size})
                LaunchedEffect(pager.settledPage,entries.size,busy,filterDialog,orderMenu){
                    if(!busy&&status.isEmpty()&&!filterDialog&&!orderMenu&&pager.settledPage>=entries.lastIndex-3&&(coreAfter!=null||localAfter!=null))load()
                }
                Box(Modifier.weight(1f).fillMaxWidth()){
                HorizontalPager(state=pager,contentPadding=PaddingValues(0.dp),pageSpacing=2.dp,modifier=Modifier.fillMaxSize(),key={entries[it].key}){index->
                    val media=entries[index]
                    val preview by key(media.key,coreStamp,previewEpoch){produceState<Bitmap?>(null,media.key,coreStamp,previewEpoch){
                        try{value=runInterruptible(Dispatchers.IO){collectionCover(ctx,media)}}
                        catch(cancelled:CancellationException){throw cancelled}
                        catch(e:Exception){if(selected?.id==chosen.id&&media in entries)expireSelection()}
                    }}
                    Box(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop).clickable(enabled=!busy){
                        val continuation=media.continuation
                        if(continuation!=null){
                            busy=true;status=""
                            scope.launch{
                                try{
                                    runInterruptible(Dispatchers.IO){checkPlaybackSource(ctx,continuation)}
                                    if(selected?.id==chosen.id){
                                        if(media.mime.startsWith("video/"))NexusFileOpen.openPlaybackQueue(ctx as Activity,
                                            listOf(NexusFileOpen.PlaybackItem(media.uri,media.mime,media.title,continuation.identity())),0,continuation.position())
                                        else NexusFileOpen.resumeReading(ctx as Activity,continuation)
                                    }
                                }catch(cancelled:CancellationException){throw cancelled}
                                catch(failure:Exception){if(selected?.id==chosen.id)status=failure.message?:"Could not resume this original"}
                                finally{busy=false}
                            }
                        }else withCurrent(media){onOpen(media.uri,media.mime,media.title,-1)}
                    },contentAlignment=Alignment.Center){
                        if(preview!=null)Image(preview!!.asImageBitmap(),media.title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                        else Text(media.title,modifier=Modifier.padding(12.dp))
                    }
                }
                val current=entries.getOrNull(pager.currentPage)
                if(LocalNexusChromeVisible.current&&current!=null){
                    var mediaOptions by remember{mutableStateOf(false)}
                    NexusFloatingPill(Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(6.dp)){
                        Box{
                            NexusFloatingAction("More","Collection item actions"){mediaOptions=true}
                            DropdownMenu(expanded=mediaOptions,onDismissRequest={mediaOptions=false}){
                                DropdownMenuItem(text={Text(current.title,maxLines=2,overflow=TextOverflow.Ellipsis)},enabled=false,onClick={})
                                DropdownMenuItem(text={Text((pager.currentPage+1).toString()+" / "+entries.size)},enabled=false,onClick={})
                                DropdownMenuItem(text={Text("File actions")},onClick={mediaOptions=false;withCurrent(current){NexusFileDetails.show(ctx as android.app.Activity,current.uri,current.mime,current.title)}})
                                if(canAssemble)DropdownMenuItem(text={Text("Assemble videos")},enabled=!busy,onClick={mediaOptions=false;assemble()})
                                if(chosen.kind=="manual")DropdownMenuItem(text={Text("Remove from collection")},enabled=!busy,onClick={
                                    mediaOptions=false;busy=true
                                    val related=(coreRows+localRows+current).filter{it.uri==current.uri}
                                    val imageIds=related.mapNotNull{it.imageId}.toMutableSet()
                                    val shas=related.mapNotNull{it.sha}.toMutableSet()
                                    if(current.uri.authority==ctx.packageName+".library"&&current.uri.pathSegments.size==2&&current.uri.pathSegments[0]=="original")
                                        current.uri.lastPathSegment?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}?.let{shas.add(it)}
                                    val expectedCore=coreStamp;val expectedLocal=localStamp
                                    scope.launch{
                                        try{
                                            val rebased=withContext(Dispatchers.IO){
                                                var coreStable=false;var nextCore=""
                                                StandaloneRuntime.nexusSmartCollections(ctx).let{store->
                                                    val before=store.viewStamp()
                                                    val uris=listOfNotNull(current.uri.toString(),current.uri.path?.takeIf{current.uri.scheme=="file"}).distinct()
                                                    imageIds.addAll(store.memberIdsForUris(chosen.id,uris))
                                                    val removed=imageIds.sumOf{store.removeCount(chosen.id,it)}
                                                    nextCore=store.viewStamp();coreStable=NexusCollectionEdit.canRebase(expectedCore,before,nextCore,removed)
                                                }
                                                val registry=NexusRegistry(ctx);val before=registry.collectionViewStamp()
                                                val removed=shas.sumOf{registry.removeCollectionMemberCount(chosen.id,it)}
                                                val nextLocal=registry.collectionViewStamp()
                                                val coreCurrent=StandaloneRuntime.nexusSmartCollections(ctx).viewStamp()
                                                Triple(nextCore,nextLocal,coreStable&&nextCore==coreCurrent&&NexusCollectionEdit.canRebase(expectedLocal,before,nextLocal,removed))
                                            }
                                            if(selected?.id==chosen.id){
                                                fun removed(item:CollectionMedia)=item.uri==current.uri||item.imageId in imageIds||item.sha in shas
                                                coreRows=coreRows.filterNot(::removed);localRows=localRows.filterNot(::removed);entries=entries.filterNot(::removed)
                                                if(rebased.third){
                                                    coreStamp=rebased.first;localStamp=rebased.second
                                                    if(coreAfter!=null)coreAfter=coreRows.lastOrNull()?.imageId?:0
                                                    if(localAfter!=null)localAfter=localRows.lastOrNull()?.locationId?:0L
                                                    status=""
                                                }else status="Membership removed. The collection also changed; refresh to load more."
                                            }
                                        }catch(e:Exception){status="Collection change interrupted. Refresh to verify the remaining membership."}
                                        finally{busy=false}
                                    }
                                })
                            }
                        }
                    }
                }
                }
            }
        }
    }
    if(LocalNexusChromeVisible.current)NexusFloatingPill(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(6.dp)){
        Box{
            NexusFloatingAction("Folder","Collection navigation and options"){collectionOptions=true}
            DropdownMenu(expanded=collectionOptions,onDismissRequest={collectionOptions=false}){
                if(chosen!=null){
                    DropdownMenuItem(text={Text(chosen.name)},enabled=false,onClick={})
                    DropdownMenuItem(text={Text("All collections")},onClick={collectionOptions=false;selected=null;entries=emptyList();status=""})
                    DropdownMenuItem(text={Text("Refresh")},enabled=!busy,onClick={collectionOptions=false;load(true)})
                    DropdownMenuItem(text={Text(if(order=="Collection order"&&chosen.rule?.kind in setOf("continue_reading","continue_watching"))"Last opened" else order)},enabled=!busy,onClick={collectionOptions=false;orderMenu=true})
                    DropdownMenuItem(text={Text(if(metadata.active)"Filters active" else "Filter collection")},enabled=!busy,onClick={collectionOptions=false;filterDialog=true})
                }else{
                    DropdownMenuItem(text={Text("Artwork collections")},onClick={collectionOptions=false;folders=true})
                    DropdownMenuItem(text={Text("New collection")},enabled=!busy,onClick={collectionOptions=false;create=true})
                    DropdownMenuItem(text={Text("Refresh")},enabled=!busy,onClick={collectionOptions=false;refresh()})
                }
            }
        }
    }
    }

    if(create)CreateCollectionDialog(onClose={create=false},onCreated={create=false;refresh()})
    if(orderMenu)AlertDialog(onDismissRequest={orderMenu=false},title={Text("Sort collection")},text={
        Column{FusionCollectionOrder.ORDERS.forEach{value->TextButton(enabled=!busy,onClick={orderMenu=false;order=value;entries=emptyList();load(true)}){
            Text(if(value=="Collection order"&&chosen?.rule?.kind in setOf("continue_reading","continue_watching"))"Last opened" else value)
        }}}
    },confirmButton={TextButton(onClick={orderMenu=false}){Text("Cancel")}})
    if(filterDialog)NexusFolderMetadataFilterDialog(metadata,{filterDialog=false},"Filter collection"){value->
        metadata=value;entries=emptyList();load(true)
    }
}
private data class CollectionSummary(
    val candidates:List<CollectionMedia> = emptyList(),
    val count:String = "Loading…",
    val cover:Bitmap? = null,
    val failed:Boolean = false
)

/** Sample the same complete set of stores as the collection viewer. A
 * truncated page is a lower bound, never a guessed total or an empty tile. */
private fun collectionSummary(ctx:android.content.Context,c:FusionSmartCollections.Collection):CollectionSummary{
    if(!c.supported)return CollectionSummary(count="Imported rule unavailable")
    val limit=8
    val candidates=mutableListOf<CollectionMedia>()
    var more=false
    val core=if(c.kind=="manual"||c.rule?.coreRule==true)StandaloneRuntime.nexusSmartCollections(ctx) else null
    val before=core?.viewStamp()
    if(core!=null){
        val page=if(c.id=="virtual-rated")core.previewRule(c.rule!!,0,limit) else core.page(c.id,0,limit)
        candidates.addAll(page.entries.map(::coreMedia))
        more=page.next!=null
    }
    val rule=if(c.kind=="manual")"manual" to c.id else registryKind(c.rule)
    if(rule!=null){
        val registry=NexusRegistry(ctx)
        if(rule.first=="continue_reading"||rule.first=="continue_watching"){
            val page=registry.continuationPage(rule.first=="continue_watching",Long.MAX_VALUE,"",limit)
            candidates.addAll(page.items().map(::continuationMedia))
            more=page.hasMore()
        }else{
            val rows=registry.collectionPage(rule.first,rule.second,0,limit+1)
            candidates.addAll(rows.take(limit).map{localMedia(ctx,it)})
            more=more||rows.size>limit
        }
    }
    check(before==core?.viewStamp()){"Collection changed during query; refresh the view"}
    val unique=candidates.distinctBy{it.uri.toString()}
    return CollectionSummary(unique.take(3),collectionCount(unique.size,more))
}

private fun collectionContext(c:FusionSmartCollections.Collection):String=when(c.rule?.kind){
    "continue_watching","continue_reading"->"Last opened"
    "local_rating","manual_rating"->"Rated "+c.rule?.minRating+" or higher"
    "offline_pin"->"Pinned for offline use"
    "related_output"->"Linked originals"
    "media_type"->c.rule?.value.orEmpty()
    "character","series","tag","artist"->"By "+c.rule?.kind
    else->if(c.kind=="manual")"Manual" else "Imported"
}

@Composable
private fun CollectionRow(c:FusionSmartCollections.Collection,enabled:Boolean,revision:Int,onOpen:()->Unit){
    val ctx=LocalContext.current
    var retry by remember(c.id){mutableIntStateOf(0)}
    val summary by key(c,revision,retry){produceState(CollectionSummary(),c,revision,retry){
        try{
            val snapshot=collectionQuery{collectionSummary(ctx,c)}
            value=snapshot
            // Never serialize decoding or original access behind the read gate.
            for(item in snapshot.candidates){
                val bitmap=runInterruptible(Dispatchers.IO){collectionCover(ctx,item)}?:continue
                value=snapshot.copy(cover=bitmap)
                break
            }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception){value=CollectionSummary(count=collectionReadMessage(error),failed=true)}
    }}
    Surface(shape=androidx.compose.foundation.shape.RoundedCornerShape(12.dp),color=MaterialTheme.colorScheme.surfaceVariant){
        Row(Modifier.fillMaxWidth().clickable(enabled=enabled,onClick=onOpen).padding(12.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            summary.cover?.let{Image(it.asImageBitmap(),null,Modifier.size(64.dp),contentScale=ContentScale.Crop)}
            Column(Modifier.weight(1f)){
                Text(c.name,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleSmall)
                val titles=summary.candidates.take(2).joinToString(" · "){it.title.substringAfterLast('/')}
                if(titles.isNotBlank())Text(titles,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium)
                Text(if(!c.supported||summary.failed)summary.count else summary.count+" · "+collectionContext(c),
                    style=MaterialTheme.typography.bodySmall,color=if(summary.failed)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if(summary.failed)TextButton(enabled=enabled,onClick={retry++}){Text("Retry")}
        }
    }
}
@Composable
private fun CreateCollectionDialog(onClose:()->Unit,onCreated:()->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var name by remember{mutableStateOf("")}
    var type by remember{mutableStateOf("manual")}
    var query by remember{mutableStateOf("")}
    var choice by remember{mutableStateOf<FusionSmartCollections.Option?>(null)}
    var opts by remember{mutableStateOf<List<FusionSmartCollections.Option>>(emptyList())}
    var rating by remember{mutableStateOf(80f)}
    var media by remember{mutableStateOf("books")}
    var busy by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("")}
    val canonical=type in setOf("character","series","tag","artist")
    val types=listOf("manual","character","series","tag","artist","manual_rating","local_rating","media_type","offline_pin","continue_reading","continue_watching","related_output")
    LaunchedEffect(type,query){
        opts=emptyList()
        if(canonical){
            kotlinx.coroutines.delay(200)
            try{opts=collectionQuery{StandaloneRuntime.nexusSmartCollections(ctx).options(type,query)}}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){status="Canonical choices unavailable"}
        }
    }
    AlertDialog(onDismissRequest={if(!busy)onClose()},title={Text("New collection")},text={
        LazyColumn(Modifier.heightIn(max=480.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            item{OutlinedTextField(name,{name=it},label={Text("Name")},singleLine=true)}
            items(types){t->Row(verticalAlignment=Alignment.CenterVertically){
                RadioButton(selected=type==t,onClick={type=t;query="";choice=null},enabled=!busy)
                Text(t.replace('_',' '))
            }}
            if(canonical){
                item{OutlinedTextField(query,{query=it;choice=null},label={Text("Search canonical identity")},singleLine=true)}
                choice?.let{item{Text("Selected: "+it.title+" · "+it.id)}}
                items(opts,key={it.id}){opt->
                    TextButton(onClick={choice=opt}){Text(opt.title+" · "+opt.id)}
                }
            }
            if(type=="manual_rating"||type=="local_rating")item{
                Text("Minimum manual rating: "+rating.toInt());Slider(rating,{rating=it},valueRange=0f..100f)
            }
            if(type=="media_type")items(listOf("image","video","audio","books","assets")){m->Row(verticalAlignment=Alignment.CenterVertically){
                RadioButton(selected=media==m,onClick={media=m});Text(m)
            }}
            if(status.isNotEmpty())item{Text(status,color=MaterialTheme.colorScheme.error)}
        }
    },confirmButton={TextButton(enabled=name.isNotBlank()&&!busy&&(!canonical||choice!=null),onClick={
        val rule=when{
            type=="manual"->null
            canonical->FusionSmartCollections.Rule(type,choice!!.id)
            type=="manual_rating"||type=="local_rating"->FusionSmartCollections.Rule(type,"",rating.toInt())
            type=="media_type"->FusionSmartCollections.Rule(type,media)
            else->FusionSmartCollections.Rule(type,"")
        }
        busy=true;scope.launch{
            runCatching{withContext(Dispatchers.IO){StandaloneRuntime.nexusSmartCollections(ctx).create(name,rule)}}
                .onSuccess{onCreated()}.onFailure{
                    if(it is CancellationException)throw it
                    status=if(it is SQLiteException)"Collection save interrupted. Refresh to check before trying again."
                        else it.message?:"Collection not saved"
                }
            busy=false
        }
    }){Text("Create")}},dismissButton={TextButton(enabled=!busy,onClick=onClose){Text("Cancel")}})
}

object NexusCollectionActions{
    private val worker=Executors.newSingleThreadExecutor()
    fun add(activity:Activity,uri:Uri,mime:String){
        worker.execute{
            val result=runCatching{
                val ctx=activity.applicationContext
                val remote=uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY
                val sha=if(NexusArchiveOperation.available(ctx,uri))uri.lastPathSegment else if(remote)NexusCloudIdentity.known(ctx,uri) else null
                val core=if(mime.startsWith("image/")&&(!remote||sha!=null)){
                    StandaloneRuntime.initialize(ctx);StandaloneRuntime.nexusArtworkId(if(remote)"" else uri.toString(),sha)
                }else null
                check(core!=null||sha!=null){"Verified item required; verify cloud identity in file details first"}
                val collections=StandaloneRuntime.nexusSmartCollections(ctx).list(200).filter{c->c.kind=="manual"}
                Triple(core,sha,collections)
            }
            activity.runOnUiThread{
                if(activity.isDestroyed||activity.isFinishing)return@runOnUiThread
                result.onFailure{NativeAlertDialog.Builder(activity).setMessage(if(it is SQLiteException)collectionReadMessage(it) else it.message?:"Collection unavailable").setPositiveButton("Close",null).show()}
                result.onSuccess{(core,sha,rows)->
                    if(rows.isEmpty())NativeAlertDialog.Builder(activity).setMessage("Create a manual collection in Library / Collections first.").setPositiveButton("Close",null).show()
                    else NativeAlertDialog.Builder(activity).setTitle("Add to collection").setItems(rows.map{it.name}.toTypedArray()){_,index->
                        worker.execute{
                            val added=runCatching{
                                if(core!=null)StandaloneRuntime.nexusSmartCollections(activity.applicationContext).add(rows[index].id,core)
                                else NexusRegistry(activity).addCollectionMember(rows[index].id,sha!!)
                            }
                            activity.runOnUiThread{
                                if(!activity.isFinishing&&!activity.isDestroyed)NativeAlertDialog.Builder(activity).setMessage(if(added.isSuccess)"Collection updated." else "Membership not saved.").setPositiveButton("Close",null).show()
                            }
                        }
                    }.setNegativeButton("Cancel",null).show()
                }
            }
        }
    }
}
