package com.asterion.nexus

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.launch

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
    // Rotation is settled at entry, not by repeated recompositions or by
    // the background snapshot update. The first new local-day return
    // settles a new rotation exactly like a physical folder.
    val bannerDay=remember(navigationKey,seriesId,characterId){java.time.LocalDate.now().toEpochDay()}
    val rootChrome=LocalNexusGalleryRoot.current
    val entryChrome=LocalNexusRequestChrome.current
    LaunchedEffect(seriesId,characterId,path){entryChrome()}
    DisposableEffect(rootChrome){rootChrome(false);onDispose{rootChrome(true)}}
    val metadataFilter=remember(filterDraft){NexusGalleryFilter.decode(filterDraft)}
    var snapshotId by rememberSaveable(account,path,filterDraft,filenameQuery){mutableStateOf<String?>(null)}
    var snapshot by remember(account,path,filterDraft,filenameQuery){mutableStateOf<NexusGalleryProjection.SeriesSnapshot?>(null)}
    var snapshotFailed by remember(account,path){mutableStateOf(false)}
    var snapshotBuilding by remember(account,path){mutableStateOf(true)}
    var selectedPhoto by rememberSaveable(account,path,seriesId,characterId){mutableStateOf<String?>(null)}
    val selectionKey="series:"+org.json.JSONArray(listOf(navigationKey,seriesId,characterId)).toString()
    var selectedVersions by rememberSaveable(selectionKey){mutableStateOf(arrayListOf<String>())}
    var bulkRef by remember(selectionKey){mutableStateOf<NexusGalleryBulkSelection.Ref?>(null)}
    var bulkBusy by remember(selectionKey){mutableStateOf(false)}
    var bulkIssue by remember(selectionKey){mutableStateOf<String?>(null)}
    val operations=rememberCoroutineScope()
    val selectionActive=selectedVersions.isNotEmpty()||bulkRef!=null||bulkBusy
    val selectionChrome=LocalNexusContextualChrome.current
    DisposableEffect(selectionActive,selectionChrome){selectionChrome(selectionActive);onDispose{selectionChrome(false)}}
    LaunchedEffect(selectionKey){
        bulkRef=runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.activeId(activity,selectionKey)?.let{
            NexusGalleryBulkSelection.resume(activity,it,account,path,selectionKey)
        }}
    }
    fun clearSelection(){
        if(bulkBusy)return
        val prior=bulkRef
        if(prior?.state in setOf("AUTHORIZED","RUNNING","PAUSED")){return}
        selectedVersions=arrayListOf();bulkRef=null;bulkIssue=null
        if(prior!=null)operations.launch{runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.clear(activity,prior)}}
    }
    BackHandler(enabled=selectionActive){clearSelection()}
    val cardHandoff=remember(account,path,seriesId,characterId){NexusHomeHandoff()}
    DisposableEffect(cardHandoff){onDispose{cardHandoff.cancel()}}
    val latestSnapshot by rememberUpdatedState(snapshot)
    val viewing by rememberUpdatedState(selectedPhoto!=null||selectionActive)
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
    val autoRefresh by rememberUpdatedState(selectedPhoto==null&&!selectionActive&&!snapshotBuilding)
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
                if(character==null&&request!="photos"){
                    val next=NexusGalleryProjection.seriesGroups(activity,retained,account,path,series,filter,previous.groups.lastOrNull(),40)
                    val direct=if(series!=null&&!next.hasMore)NexusGalleryProjection.seriesDirectOriginals(activity,retained,account,path,series,"",60)else null
                    previous.copy(groups=previous.groups+next.rows,photos=direct?.rows?:previous.photos,moreGroups=next.hasMore,
                        morePhotos=direct?.hasMore?:false,loading=false,error=false)
                }else if(character==null){
                    val next=NexusGalleryProjection.seriesDirectOriginals(activity,retained,account,path,checkNotNull(series),previous.photos.lastOrNull()?.path.orEmpty(),60)
                    previous.copy(photos=previous.photos+next.rows,morePhotos=next.hasMore,loading=false,error=false)
                }else{
                    val next=NexusGalleryProjection.seriesOriginals(activity,retained,account,path,checkNotNull(series),character,
                        previous.photos.lastOrNull()?.path.orEmpty(),60)
                    previous.copy(photos=previous.photos+next.rows,morePhotos=next.hasMore,loading=false,error=false)
                }
            }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){page=previous.copy(loading=false,error=true)}
    }
    fun version(row:FgTeraboxSearchIndex.HomeMedia)="$account:${row.path}:${row.objectId}:${row.size}:${row.modified}"+(row.checksum?.let{":$it"}?:"")
    var bulkVisible by remember(selectionKey){mutableStateOf(emptySet<String>())}
    LaunchedEffect(bulkRef,page.photos.size){
        val current=bulkRef
        bulkVisible=if(current==null)emptySet() else runInterruptible(Dispatchers.IO){
            NexusGalleryBulkSelection.selectedVisible(activity,current,page.photos.map(::version))
        }
    }
    fun toggle(photo:FgTeraboxSearchIndex.HomeMedia){
        val identity=version(photo)
        val issued=bulkRef
        if(bulkBusy)return
        if(issued==null)selectedVersions=ArrayList(if(identity in selectedVersions)selectedVersions-identity else selectedVersions+identity)
        else if(issued.state=="SELECTED"){
            bulkBusy=true;operations.launch{
                try{bulkRef=runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.toggle(activity,issued,identity)}}
                catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){bulkIssue="Selection could not be updated"}
                finally{bulkBusy=false}
            }
        }
    }
    fun selectAll(){
        val retained=snapshot?:return;val subject=series?:return
        if(bulkBusy||bulkRef!=null)return
        bulkBusy=true;bulkIssue=null
        operations.launch{
            try{
                val issued=runInterruptible(Dispatchers.IO){
                    NexusGalleryBulkSelection.create(activity,account,path,selectionKey,retained.id,"",readPage={cursor->
                        val after=if(cursor==retained.id)"" else cursor
                        val part=if(character==null)NexusGalleryProjection.seriesDirectOriginals(activity,retained,account,path,subject,after,256)
                            else NexusGalleryProjection.seriesOriginals(activity,retained,account,path,subject,character,after,256)
                        part.rows to (if(part.hasMore)part.rows.last().path else null)
                    }).also{NexusGalleryBulkSelection.activate(activity,it)}
                }
                bulkRef=issued;selectedVersions=arrayListOf()
            }catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){bulkIssue="Could not prepare exact selection"}
            finally{bulkBusy=false}
        }
    }
    val pickedPhotos=page.photos.filter{version(it) in selectedVersions}
    val canOperate=!bulkBusy&&((bulkRef?.count?:0)>0||pickedPhotos.isNotEmpty()&&pickedPhotos.size==selectedVersions.size)
    fun act(mode:String){
        val issued=bulkRef
        if(!canOperate)return
        if(issued!=null)NexusCloudTreeActions.showBulk(activity,issued,requestedMode=mode,updated={bulkRef=it},changed={
            clearSelection();revision++
        })
        else{
            val exact=pickedPhotos.mapNotNull{row->row.objectId.toLongOrNull()?.takeIf{it>0}?.let{
                NexusCloudTreeOrganization.Pick(account,row.path,it,false,row.size,row.modified,row.checksum)
            }}
            if(exact.size!=pickedPhotos.size){bulkIssue="Exact selected originals unavailable";return}
            NexusCloudTreeActions.performSelected(activity,exact,pickedPhotos.map{it.uri()},mode){clearSelection();revision++}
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
    LaunchedEffect(selectedVersions,page.photos.size,page.loading,page.error,page.morePhotos,page.moreGroups){
        if(selectedVersions.isNotEmpty()&&!page.loading&&!page.error&&pickedPhotos.size<selectedVersions.size)more()
    }
    val anchorScope="gallery-persistent:"+org.json.JSONArray(listOf("series",account,path,filterDraft,filenameQuery,seriesId,characterId,filter)).toString()
    data class GalleryEntry(val group:NexusGalleryProjection.SeriesGroup?=null,val photo:FgTeraboxSearchIndex.HomeMedia?=null){
        val key get()=group?.let{"group:"+it.id}?:galleryWitness(checkNotNull(photo).uri().toString())
    }
    val entries=remember(page.groups,page.photos){page.groups.map{GalleryEntry(group=it)}+page.photos.map{GalleryEntry(photo=it)}}
    var density by rememberSaveable{mutableIntStateOf(NexusGalleryPreferences.density(activity))}
    val settingRevision=NexusGalleryPreferences.changeRevision()
    LaunchedEffect(settingRevision){density=NexusGalleryPreferences.density(activity)}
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
    BoxWithConstraints(modifier.fillMaxSize()){
        val bandHeight=maxHeight/6
        NexusAdaptiveGallery(entries,density,{next->
            density=next;activity.getSharedPreferences(NexusGalleryPreferences.FILE,android.content.Context.MODE_PRIVATE)
                .edit().putInt(NexusGalleryPreferences.DENSITY,next).apply()
        },Modifier.fillMaxSize(),keyOf={it.key},initialRatio={if(it.group!=null)8f else 1f},
            onVisible={position->if(position>=entries.size-12)more()},anchorScope=anchorScope,
            entriesComplete=!page.loading&&!page.moreGroups&&!page.morePhotos&&!page.error&&snapshot!=null,
            restoreCanPage=!page.loading&&!page.error&&(page.moreGroups||page.morePhotos),onMissingAnchor=::more,
            allowAnimation=false,fullRow={it.group!=null},fixedHeight={if(it.group!=null)bandHeight else null}){entry,cell,ratio->
            val g=entry.group
            if(g!=null){
                val snapshotForGroup=snapshot
                val banner=seriesBanner(activity,snapshotForGroup,account,path,series,g.id,navigationKey,bannerDay)
                Box(cell.background(NexusVisual.imageBackdrop).clickable{
                    if(selectionActive)return@clickable
                    if(series==null){seriesId=g.id;seriesName=g.name}
                    else {characterId=g.id;characterName=g.name}
                }){
                    banner?.let{Image(it.bitmap.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=it.scale,alignment=it.alignment)}
                    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha=.65f),Color.Transparent))))
                    Text(g.name,Modifier.align(Alignment.CenterStart).padding(horizontal=20.dp),color=NexusVisual.text,style=MaterialTheme.typography.titleMedium)
                }
            }else{
                val original=checkNotNull(entry.photo)
                val uri=remember(original){original.uri()}
                val bitmap=seriesPreview(activity,uri)
                bitmap?.let{image->SideEffect{ratio(image.width.toFloat()/image.height.coerceAtLeast(1))}}
                Box(cell.background(NexusVisual.imageBackdrop).combinedClickable(
                    onClickLabel="Open original",onLongClick={toggle(original)},onClick={
                        if(selectionActive){toggle(original);return@combinedClickable}
                        cardHandoff.cancel()
                        val selected=galleryWitness(uri.toString())
                        if(NexusCardMarker.possible("image/*",original.name)){
                            val ticket=cardHandoff.begin()
                            val issuedSnapshot=snapshot
                            fun current()=cardHandoff.accepts(ticket)&&snapshot==issuedSnapshot&&selectedPhoto==null
                            NexusCardOpen.openIfCard(activity,uri,original.name,Runnable{if(current())selectedPhoto=selected},::current)
                        }else selectedPhoto=selected
                    }),contentAlignment=Alignment.Center){
                    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                        if(bitmap!=null)Image(bitmap.asImageBitmap(),original.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                        else Text(original.name,style=MaterialTheme.typography.labelSmall)
                        if(version(original) in selectedVersions||version(original) in bulkVisible)Text("✓",Modifier.align(Alignment.TopEnd).padding(10.dp),color=NexusVisual.text)
                    }
                }
            }
        }
        if(selectionActive){
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha=.78f),Color.Transparent))).padding(6.dp),verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick=::clearSelection,enabled=!bulkBusy){Text("×")}
                Text(bulkIssue?:if(bulkBusy)"Preparing selection…" else "${bulkRef?.count?:selectedVersions.size.toLong()} selected",Modifier.weight(1f),color=NexusVisual.text)
                if(bulkRef==null)TextButton(onClick=::selectAll,enabled=!bulkBusy){Text("Select all")}
            }
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=.85f)))).padding(16.dp),horizontalArrangement=Arrangement.SpaceBetween){
                val issued=bulkRef
                if(issued?.state in setOf("AUTHORIZED","RUNNING","PAUSED"))TextButton(onClick={act(issued?.mode?:"Copy")},enabled=canOperate){Text("Resume ${issued?.mode}")}
                else listOf("Copy","Move","Delete").forEach{mode->TextButton(onClick={act(mode)},enabled=canOperate){Text(mode,color=if(mode=="Delete")Color(0xffCF9FA3) else NexusVisual.text)}}
            }
        }else if(LocalNexusChromeVisible.current){
            Row(Modifier.align(Alignment.TopStart).fillMaxWidth().background(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha=.65f),Color.Transparent)))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top+WindowInsetsSides.Horizontal))
                .padding(start=4.dp,top=10.dp,end=0.dp),
                verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick={if(series!=null)up() else onClose()}){Text("‹",color=NexusVisual.text)}
                Text(if(series==null)path.substringAfterLast('/') else if(character==null)seriesName else characterName,
                    Modifier.weight(1f),color=NexusVisual.text,maxLines=1,overflow=TextOverflow.Ellipsis)
                Spacer(Modifier.width(96.dp))
            }
        }
        if(page.loading||snapshotBuilding)LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp))
        if(snapshotFailed||page.error)TextButton(onClick={if(snapshot==null)revision++ else sequence++},modifier=Modifier.align(Alignment.Center)){Text("Retry")}
        if(snapshot!=null&&!page.loading&&!page.error&&page.groups.isEmpty()&&page.photos.isEmpty())
            Text("No matching illustrations",Modifier.align(Alignment.Center),color=NexusVisual.muted)
    }
}

@Composable private fun seriesPreview(activity:Activity,uri:Uri):android.graphics.Bitmap?{
    val initial=remember(uri){NexusMediaPreviews.cachedSelection(activity,uri)}
    val preview by produceState(initial,uri){
        // The exact local revision readiness watch drives redisplay; no
        // network original is requested merely to lay out a virtual tile.
        while(value==null){
            value=runInterruptible(Dispatchers.IO){NexusMediaPreviews.cachedCloudDisk(activity,uri)}
            if(value==null)NexusPreviewPreparation.awaitPreviewChange()
        }
    }
    return preview
}


/** Persistent virtual representative. Membership is checked against the
 * actual immutable projection and only local verified preview derivatives
 * are admitted. Exact prior lookup avoids a prefix scan of a huge group. */
@Composable
private fun seriesBanner(activity:Activity,snapshot:NexusGalleryProjection.SeriesSnapshot?,account:String,path:String,
                         series:String?,group:String,navigationKey:String,day:Long):FolderBanner?{
    val identity=remember(account,path,series,group,navigationKey){
        NexusCorpusProtocol.digest(org.json.JSONArray(listOf("series-banner",account,path,series,group,navigationKey)).toString())
    }
    val rotation=remember(identity,day){day.toString()+":"+NexusBannerRotation.launchId}
    val prefs=remember(activity){activity.getSharedPreferences("nexus_folder_banners",android.content.Context.MODE_PRIVATE)}
    val banner by produceState<FolderBanner?>(null,identity,snapshot?.id,rotation){
        val retained=snapshot?:return@produceState
        val prior=prefs.getString(identity+":path","").orEmpty()
        val previousRotation=prefs.getString(identity+":rotation","")
        fun media(row:FgTeraboxSearchIndex.HomeMedia)=CloudMedia(row.scope,row.name,row.path,row.parent,
            row.size,row.modified,row.page,false,row.objectId,row.checksum)
        fun candidate(row:FgTeraboxSearchIndex.HomeMedia):Pair<CloudMedia,android.graphics.Bitmap>? {
            val item=media(row)
            val pixels=NexusMediaPreviews.cachedCloudDisk(activity,item.uri,queueMissing=false)?:return null
            return item to pixels
        }
        val existing=try{runInterruptible(Dispatchers.IO){
            if(prior.isEmpty())null else NexusGalleryProjection.seriesRepresentative(activity,retained,account,path,series,group,
                limit=1,exactPath=prior).rows.firstOrNull()?.let(::candidate)
        }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
        if(existing!=null){
            val (item,pixels)=existing
            value=FolderBanner(pixels,folderBannerAlignment(pixels),ContentScale.Crop)
            value=try{runInterruptible(Dispatchers.IO){subjectAwareBanner(activity,item,pixels)}}
                catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){value}
            if(previousRotation==rotation)return@produceState
        }else value=null
        NexusPreviewPreparation.watch(account,path.trimEnd('/')+"/").use{watch->
            while(true){
                val epoch=watch.version()
                val selected=try{runInterruptible(Dispatchers.IO){
                    // Each row is an actual member of this Series or this
                    // Character, not representative art of another subject.
                    // Traverse after the prior path, then wrap once. Skip
                    // unprepared/corrupt derivatives, never fetch originals.
                    fun scan(start:String,stop:String?):Pair<CloudMedia,android.graphics.Bitmap>?{
                        var after=start
                        while(true){
                            val candidates=NexusGalleryProjection.seriesRepresentative(activity,retained,account,path,series,group,after)
                            for(row in candidates.rows){
                                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Virtual banner cancelled")
                                if(stop!=null&&row.path>=stop)return null
                                if(row.path==prior)continue
                                candidate(row)?.let{return it}
                            }
                            if(!candidates.hasMore)return null
                            after=candidates.rows.last().path
                        }
                    }
                    scan(prior,null)?:if(prior.isNotEmpty())scan("",prior)?:existing else existing
                }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
                if(selected!=null){
                    val(item,pixels)=selected
                    value=FolderBanner(pixels,folderBannerAlignment(pixels),ContentScale.Crop)
                    prefs.edit().putString(identity+":path",item.path).putString(identity+":rotation",rotation).apply()
                    value=try{runInterruptible(Dispatchers.IO){subjectAwareBanner(activity,item,pixels)}}
                        catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){value}
                    break
                }
                watch.awaitChange(epoch)
            }
        }
    }
    return banner
}
