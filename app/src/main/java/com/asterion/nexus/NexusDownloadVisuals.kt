package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.yield
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject

/** Reusable actual catalogue cover. Cache reads and image decoding never
 * run in composition; missing remote previews are derived using the
 * authenticated acquisition route, not a second original downloader. */
private val downloadPreviewDispatcher=Dispatchers.IO.limitedParallelism(3)
private suspend fun <T> downloadVisualRead(block:()->T):T?=try{
    runInterruptible(downloadPreviewDispatcher,block)
}catch(cancel:CancellationException){throw cancel}
catch(_:Exception){null}catch(_:OutOfMemoryError){null}

@Composable
private fun rememberDownloadViewResume():Int{
    val owner=LocalLifecycleOwner.current.lifecycle
    var value by remember{mutableIntStateOf(0)}
    DisposableEffect(owner){
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_RESUME)value++}
        owner.addObserver(observer)
        onDispose{owner.removeObserver(observer)}
    }
    return value
}
@Composable
internal fun NexusDownloadPreview(
    work:NexusDownloadV11Contract.Work,modifier:Modifier=Modifier,crop:Boolean=true
){
    val app=LocalContext.current.applicationContext
    val resume=rememberDownloadViewResume()
    val witness=remember(work.id,work.metadata){
        val m=runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())
        listOf("cover","preview","thumbnail","thumbnailUrl","coverUrl","poster","image","previewReferer","workUrl","url","page","account")
            .map{m.optString(it)}.joinToString("\u0000")
    }
    val image by produceState<Bitmap?>(null,work.id,witness,resume){
        // A current exact source is rechecked on entry/resume. Do not retain
        // a previous account's pixels after logout or source revision change.
        value=null
        val cached=downloadVisualRead{NexusDownloadPreviewCache.loadWork(app,work,false)}
        if(cached!=null){value=cached;return@produceState}
        value=downloadVisualRead{NexusDownloadPreviewCache.loadWork(app,work,true)}
    }
    DownloadPreviewSurface(image,work.title,modifier,crop)
}
@Composable
internal fun NexusDownloadPreview(
    url:String?,referer:String,modifier:Modifier=Modifier,crop:Boolean=true
){
    val app=LocalContext.current.applicationContext
    val resume=rememberDownloadViewResume()
    val image by produceState<Bitmap?>(null,url,referer,resume){
        value=null
        val ref=NexusDownloadPreviewCache.raw(url,referer)?:return@produceState
        value=downloadVisualRead{NexusDownloadPreviewCache.loadRaw(app,ref)}
    }
    DownloadPreviewSurface(image,null,modifier,crop)
}
@Composable internal fun NexusDownloadMemberPreview(
    work:NexusDownloadV11Contract.Work,member:NexusDownloadV11Contract.Member,
    modifier:Modifier=Modifier,onAvailable:(Boolean)->Unit={}
){
    val app=LocalContext.current.applicationContext
    val resume=rememberDownloadViewResume()
    val image by produceState<Bitmap?>(null,work.id,member.id,member.metadata,member.sha256,resume){
        value=null
        val cached=downloadVisualRead{NexusDownloadPreviewCache.loadMember(app,work,member,false)}
        value=cached?:downloadVisualRead{NexusDownloadPreviewCache.loadMember(app,work,member,true)}
    }
    val available=image!=null
    LaunchedEffect(available){onAvailable(available)}
    DownloadPreviewSurface(image,member.name,modifier,false)
}
@Composable private fun DownloadPreviewSurface(image:Bitmap?,description:String?,modifier:Modifier,crop:Boolean){
    Box(modifier.background(NexusVisual.canvas)){
        image?.takeUnless{it.isRecycled}?.let{bitmap->
            Image(bitmap.asImageBitmap(),description,Modifier.fillMaxSize(),contentScale=if(crop)ContentScale.Crop else ContentScale.Fit)
        }
    }
}

private data class DownloadBandArt(val key:String,val image:Bitmap,val alignment:Alignment)
private object DownloadBandResolver {
    private fun art(key:String,image:Bitmap)=DownloadBandArt(key,image,folderBannerAlignment(image))
    private fun work(c:Context,id:String,module:String,network:Boolean):DownloadBandArt?{
        val actual=NexusDownloadV11Store(c).use{store->
            if(!store.readableDatabase.rawQuery("SELECT 1 FROM works WHERE id=? AND module=? AND removed=0",arrayOf(id,module)).use{it.moveToFirst()})
                return@use null
            store.work(id)
        }?:return null
        return NexusDownloadPreviewCache.loadWork(c,actual,network)?.let{art("work:$id",it)}
    }
    private fun gallery(c:Context,account:String,id:Long,bytes:Long,md5:String):DownloadBandArt?{
        val pin=FgTeraboxSearchIndex.currentExactObjectLocation(c,account,id,bytes,md5)?:return null
        val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(account,pin)
        val image=NexusMediaPreviews.cachedCloudDisk(c,uri,NexusMediaPreviews.bookCover(pin.path),queueMissing=false)?:return null
        return art(JSONObject().put("account",account).put("id",id).put("bytes",bytes).put("md5",md5).put("path",pin.path).toString(),image)
    }
    private fun galleryRow(c:Context,row:FgTeraboxSearchIndex.HomeMedia):DownloadBandArt?{
        val image=NexusMediaPreviews.cachedCloudDisk(c,row.uri(),NexusMediaPreviews.bookCover(row.path),queueMissing=false)?:return null
        return art(JSONObject().put("account",row.scope).put("id",row.objectId).put("bytes",row.size)
            .put("modified",row.modified).put("md5",row.checksum).put("path",row.path).toString(),image)
    }
    fun restore(c:Context,module:String,key:String?):DownloadBandArt?{
        if(key.isNullOrBlank())return null
        if(key.startsWith("work:"))return work(c,key.removePrefix("work:"),module,false)
        return runCatching{JSONObject(key).let{g->
            val destination=NexusDownloadV11Store(c).use{it.destination(module,"default")}?:return null
            if(destination.account!=g.getString("account"))return null
            val prefix=destination.path.trimEnd('/')+"/"
            val checksum=g.optString("md5").takeIf{it.matches(Regex("[a-f0-9]{32}"))}
            if(checksum!=null){
                val actual=FgTeraboxSearchIndex.currentExactObjectLocation(c,destination.account,g.getLong("id"),g.getLong("bytes"),checksum)?:return null
                if(!actual.path.startsWith(prefix))return null
                gallery(c,destination.account,actual.objectId,actual.size,checkNotNull(actual.md5))
            }else{
                // Historical path/version-only previews remain usable when
                // the exact current indexed revision still agrees.
                val path=g.getString("path")
                if(!path.startsWith(prefix))return null
                FgTeraboxSearchIndex.cachedPreparedFolderBanners(c,destination.account,destination.path,listOf(path))
                    .singleOrNull{it.objectId==g.optString("id")&&it.size==g.getLong("bytes")&&it.modified==g.optLong("modified")}
                    ?.let{galleryRow(c,it)}
            }
        }}.getOrNull()
    }
    /** Prepared previews are indexed, not guessed from a file name or
     * discovered by rereading originals. Rotate from the prior path and wrap
     * once, while preserving the previous valid frame when no alternative exists. */
    private fun preparedGallery(c:Context,module:String,prior:String?):DownloadBandArt?{
        val destination=NexusDownloadV11Store(c).use{it.destination(module,"default")}?:return null
        val start=runCatching{JSONObject(prior.orEmpty()).optString("path")}.getOrDefault("")
        var after=start
        var wrapped=start.isEmpty()
        while(true){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Banderole cancelled")
            val paths=NexusPreviewPreparation.bannerReadyPaths(c,destination.account,destination.path,after,32)
            if(paths.isEmpty()){
                if(wrapped)return null
                wrapped=true;after="";continue
            }
            val rows=FgTeraboxSearchIndex.cachedPreparedFolderBanners(c,destination.account,destination.path,paths)
            for(row in rows){
                if(row.path==start||wrapped&&start.isNotEmpty()&&row.path>=start)continue
                galleryRow(c,row)?.let{return it}
            }
            after=paths.last()
            if(wrapped&&start.isNotEmpty()&&after>=start)return null
        }
    }
    private fun preparedCatalogue(c:Context,module:String,rotation:String,prior:String?):DownloadBandArt?{
        val start=prior?.takeIf{it.startsWith("work:")}?.removePrefix("work:")?.let(NexusDownloadVisualPolicy::key)
            ?:NexusDownloadVisualPolicy.key(rotation+module)
        var after=start
        var wrapped=false
        NexusDownloadVisualStore(c).use{hints->
            while(true){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Banderole cancelled")
                val page=hints.hints(module,after)
                if(page.isEmpty()){
                    if(wrapped)return null
                    wrapped=true;after="";continue
                }
                for(row in page){
                    if(wrapped&&row.order>=start)return null
                    if("work:"+row.id==prior)continue
                    work(c,row.id,module,false)?.let{return it}
                }
                after=page.last().order
            }
        }
    }
    fun choose(c:Context,module:String,rotation:String,prior:String?,alreadyPrepared:Boolean):DownloadBandArt?{
        preparedCatalogue(c,module,rotation,prior)?.let{return it}
        preparedGallery(c,module,prior)?.let{return it}
        if(alreadyPrepared)return null // prepared reopen never opens a remote source
        // First opening may predate the new metadata hint index. Recover a
        // bounded local catalogue window and adopt existing durable art first.
        // This is a representative selection, not an inventory limit.
        val rows=NexusDownloadV11Store(c).use{it.catalogueSlice(module,null,null,false,null,32).rows}
        for(row in rows)work(c,row.id,module,false)?.let{return it}
        // With no retained frame, one genuine catalogue preview can become the
        // representative. Its cache and route checks are the shared pipeline.
        // Never start an original transfer to fill a decorative band.
        val first=NexusDownloadV11Store(c).use{store->rows.firstOrNull{NexusDownloadPreviewCache.ref(c,store,it)!=null}}
        return first?.let{work(c,it.id,module,true)}
    }
}

@Composable private fun rememberDownloadCatalogueChange():Int{
    val app=LocalContext.current.applicationContext
    var revision by remember{mutableIntStateOf(0)}
    DisposableEffect(app){
        val handler=android.os.Handler(android.os.Looper.getMainLooper())
        var pending=false
        val changed=Runnable{pending=false;revision++}
        val observer=object:android.database.ContentObserver(handler){
            override fun onChange(selfChange:Boolean){if(!pending)pending=handler.postDelayed(changed,750L)}
        }
        val uri=Uri.parse("content://"+app.packageName+".download-events/revision11")
        runCatching{app.contentResolver.registerContentObserver(uri,false,observer)}
        onDispose{handler.removeCallbacks(changed);runCatching{app.contentResolver.unregisterContentObserver(observer)}}
    }
    return revision
}

@Composable internal fun NexusDownloadModulesPane(modifier:Modifier=Modifier,onModule:(String)->Unit){
    val app=LocalContext.current.applicationContext
    val list=rememberLazyListState()
    val interaction by rememberUpdatedState(LocalNexusContentInteraction.current)
    val day=rememberNexusBannerDay("download-modules",false)
    val rotation=remember(day){NexusDownloadVisualPolicy.rotation(day,NexusBannerRotation.launchId)}
    var modules by remember{mutableStateOf(NexusDownloadV11Contract.modules)}
    val resume=rememberDownloadViewResume()
    val revision=rememberDownloadCatalogueChange()
    LaunchedEffect(app,resume,revision){
        downloadVisualRead{NexusDownloadV11Store(app).use{it.modules()}}?.let{modules=it}
    }
    BoxWithConstraints(modifier.fillMaxSize().background(NexusVisual.canvas)){
        val bandHeight=NexusDownloadVisualPolicy.bands(maxHeight.value).dp
        LazyColumn(Modifier.fillMaxSize(),state=list){
            items(modules,key={it}){module->
                DownloadModuleBand(module,rotation,revision,resume,Modifier.fillMaxWidth().height(bandHeight)){
                    interaction();onModule(module)
                }
            }
        }
    }
}
@Composable private fun DownloadModuleBand(module:String,rotation:String,revision:Int,resume:Int,modifier:Modifier,onClick:()->Unit){
    val app=LocalContext.current.applicationContext
    val prefs=remember(app){app.getSharedPreferences("nexus_download_banderoles",Context.MODE_PRIVATE)}
    val key=remember(module){NexusDownloadVisualPolicy.key(module)}
    val currentRevision by rememberUpdatedState(revision)
    val art by produceState<DownloadBandArt?>(null,module,rotation,resume){
        val prior=prefs.getString("$key:art",null)
        val existing=downloadVisualRead{DownloadBandResolver.restore(app,module,prior)}
        value=existing
        if(existing!=null&&prefs.getString("$key:rotation",null)==rotation)return@produceState
        val chosen=downloadVisualRead{DownloadBandResolver.choose(app,module,rotation,prior,existing!=null)}?:existing
        if(chosen!=null){
            value=chosen
            prefs.edit().putString("$key:art",chosen.key).putString("$key:rotation",rotation).apply()
        }else{
            // Empty/new catalogues remain honest. A later real cache/publication
            // can fill the band; a chosen frame never rotates mid-browse.
            while(value==null){
                val seen=currentRevision
                val destination=downloadVisualRead{NexusDownloadV11Store(app).use{it.destination(module,"default")}}
                val catalogueChanged=if(destination==null){
                    snapshotFlow{currentRevision}.first{it!=seen};true
                }else NexusPreviewPreparation.watch(destination.account,destination.path.trimEnd('/')+"/").use{watch->
                    val version=watch.version()
                    coroutineScope{
                        val catalogue=async{snapshotFlow{currentRevision}.first{it!=seen}}
                        val ready=async{watch.awaitChange(version)}
                        select<Boolean>{
                            catalogue.onAwait{ready.cancel();true}
                            ready.onAwait{catalogue.cancel();false}
                        }
                    }
                }
                val prepared=downloadVisualRead{DownloadBandResolver.choose(app,module,rotation,null,!catalogueChanged)}
                if(prepared!=null){
                    value=prepared
                    prefs.edit().putString("$key:art",prepared.key).putString("$key:rotation",rotation).apply()
                }
            }
        }
    }
    Box(modifier.clickable(onClick=onClick).background(NexusVisual.canvas)){
        art?.let{frame->Image(frame.image.asImageBitmap(),null,Modifier.fillMaxSize(),
            contentScale=ContentScale.Crop,alignment=frame.alignment)}
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha=.68f),Color.Black.copy(alpha=.12f)))))
        Text(module,Modifier.align(Alignment.CenterStart).padding(horizontal=22.dp),
            color=NexusVisual.text,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,
            maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}

private data class SuggestionWindow(val rows:List<NexusDownloadV11Contract.Work>,val next:NexusDownloadV11Store.CatalogueCursor?)
private object DownloadSuggestions {
    fun key(work:NexusDownloadV11Contract.Work)=NexusDownloadVisualPolicy.discoveryDismissal(work.module,work.identity,work.edition)
    fun key(row:NexusDownloadV11SourceReview.Recommendation)=NexusDownloadVisualPolicy.reviewDismissal(row.key,row.evidenceIds)
    fun label(work:NexusDownloadV11Contract.Work):String{
        val meta=runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())
        val details=listOf("gameKind","bookKind","bookFormat","audioFormat").associateWith{meta.optString(it)}
        return listOf(work.module,NexusDownloadVisualPolicy.suggestionKind(work.module,work.kind,details)).filter{it.isNotBlank()}.joinToString(" · ")
    }
    private fun eligible(work:NexusDownloadV11Contract.Work):Boolean{
        val meta=runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())
        if(meta.optString("resolvedTo").isNotBlank()||!work.completeInventory)return false
        if(work.module=="Games")return !work.explicit&&!NexusDownloadV11Specialist.gameUpdate(work)
        return meta.optBoolean("preferenceExploration")||
            meta.optString("preferenceProjection")==NexusDownloadV11Preference.SCHEMA&&meta.optBoolean("preferenceEligible")
    }
    private fun available(store:NexusDownloadV11Store,dismissals:NexusDownloadVisualStore,work:NexusDownloadV11Contract.Work):Boolean =
        eligible(work)&&!dismissals.dismissed(key(work))&&store.status(work.id).state !in setOf("removed","complete","unknown")
    /** Bounded catalogue window, even if an old large catalogue has no
     * recommendation. The visible continuation, not a blocking full scan,
     * requests the next window. */
    fun page(c:Context,after:NexusDownloadV11Store.CatalogueCursor?):SuggestionWindow =
        NexusDownloadVisualStore(c).use{dismissals->NexusDownloadV11Store(c).use{store->
            val slice=store.catalogueSlice(null,null,null,false,after,40)
            SuggestionWindow(slice.rows.filter{
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Suggestion inspection cancelled")
                available(store,dismissals,it)
            }.distinctBy(::key),slice.next)
        }}
    /** Recheck exactly the retained screen rows. Do not reopen original
     * member collections or infer ownership from a UI action. */
    fun current(c:Context,ids:List<String>):Map<String,NexusDownloadV11Contract.Work> =
        NexusDownloadVisualStore(c).use{dismissals->NexusDownloadV11Store(c).use{store->
            if(ids.isEmpty())return@use emptyMap()
            val marks=ids.joinToString(","){"?"}
            val summaries=store.readableDatabase.rawQuery("""SELECT id,source_id,module,title,identity,edition,inventory,
                metadata,kind,score,explicit,followed,required FROM works WHERE id IN ($marks)
                AND removed=0 AND instr(metadata,'"searchCandidate":true')=0
                AND kind NOT IN ('paid-only','access-conflict')""",ids.toTypedArray()).use{r->buildList{
                while(r.moveToNext())add(NexusDownloadV11Contract.Work(r.getString(0),r.getString(1),r.getString(2),
                    r.getString(3),r.getString(4),r.getString(5),emptyList(),r.getInt(6)!=0,r.getString(7),
                    r.getString(8),if(r.isNull(9))null else r.getInt(9),r.getInt(10)!=0,r.getInt(11)!=0,r.getInt(12)!=0))
            }}
            summaries.filter{available(store,dismissals,it)}.associateBy{it.id}
        }}
    fun reviews(c:Context):List<NexusDownloadV11SourceReview.Recommendation>{
        val witness=NexusPersonalUnderstanding.revision(c)
        val current=NexusDownloadV11SourceReview.suggestions(c)
        if(witness!=NexusPersonalUnderstanding.revision(c))throw java.io.IOException("Preference evidence changed during source review")
        // The source-review cache is evidence-indexed. Recheck mutable
        // relationship authority independently of that cache: local removal
        // or a verified completed following roster must actually change.
        return NexusDownloadVisualStore(c).use{d->NexusDownloadV11Store(c).use{store->
            val objectives=store.objectives().filter{it.enabled}.mapTo(hashSetOf()){it.id}
            NexusDownloadV11ArtCatalogue(c).use{roster->current.filterNot{row->
                if(d.dismissed(key(row)))return@filterNot true
                when{
                    row.key.startsWith("site:")->NexusDownloadSourceReviewIdentity.websiteId(row.key,row.module)?.let{
                        store.source(it,row.module)
                    }?.let{!it.enabled||NexusDownloadV11WebsitePolicy.removed(it)}?:true
                    row.key.startsWith("subject:")->row.key.substringAfter(':') !in objectives
                    row.key.startsWith("artist:")||row.key.startsWith("follow:")->{
                        val parts=row.key.split(':')
                        val source=(row.sourceId?:row.followSource)?.let{store.source(it,row.module)}
                        val account=source?.let{roster.latestAccount(it.id)}
                        if(source==null||!source.enabled||NexusDownloadV11WebsitePolicy.removed(source))true
                        else if(account!=null&&row.relationshipAccount!=account)true
                        else if(account==null||roster.head(source.id,account)==null)false // no verified new roster, retain recommendation
                        else if(parts.getOrNull(1)=="Pixiv"&&com.azrael.pixivdumpsync.SessionStore.verifiedAccount(c)!=account)true
                        else {
                            val following=roster.hasArtist(source.id,account,row.followId?:parts.last())
                            if(row.followSource!=null)following else !following
                        }
                    }
                    else->false
                }
            }}
        }}
    }
}
@Composable internal fun NexusDownloadSuggestionsPane(
    modifier:Modifier=Modifier,
    onOpen:(NexusDownloadV11Contract.Work)->Unit,
    onFollow:(NexusDownloadV11SourceReview.Recommendation)->Unit,
    onRemove:(NexusDownloadV11SourceReview.Recommendation)->Unit,
    actionRevision:Int=0
){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val list=rememberLazyListState()
    val resume=rememberDownloadViewResume()
    val interaction by rememberUpdatedState(LocalNexusContentInteraction.current)
    val rows=remember{mutableStateListOf<NexusDownloadV11Contract.Work>()}
    val dismissedNow=remember{hashSetOf<String>()}
    val revision=rememberDownloadCatalogueChange()
    var reviewRetry by remember{mutableIntStateOf(0)}
    val latestEvent by rememberUpdatedState(Triple(resume,revision,actionRevision))
    var reviews by remember{mutableStateOf<List<NexusDownloadV11SourceReview.Recommendation>>(emptyList())}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf(false)}
    var loaded by remember{mutableStateOf(false)}
    var next by remember{mutableStateOf<NexusDownloadV11Store.CatalogueCursor?>(null)}
    var request by remember{mutableIntStateOf(0)}
    var reviewError by remember{mutableStateOf(false)}
    var reviewsLoaded by remember{mutableStateOf(false)}
    fun dismiss(key:String){
        scope.launch{
            val ok=downloadVisualRead{NexusDownloadVisualStore(app).use{it.dismiss(key)};true}==true
            if(ok){
                dismissedNow.add(key)
                rows.removeAll{DownloadSuggestions.key(it)==key}
                reviews=reviews.filterNot{DownloadSuggestions.key(it)==key}
            }
        }
    }
    // Collect conflated actual events rather than repeatedly cancelling a
    // pending read on every transfer notification. Keep old visible rows
    // until their verified replacement is ready; LazyColumn stable keys
    // anchor the current visible item through insertion/removal.
    LaunchedEffect(app){
        snapshotFlow{latestEvent to reviewRetry}.conflate().collect{
            val actual=downloadVisualRead{DownloadSuggestions.reviews(app)}
            if(actual!=null){reviews=actual.filterNot{DownloadSuggestions.key(it) in dismissedNow};reviewError=false;reviewsLoaded=true}else reviewError=true
        }
    }
    fun merge(page:SuggestionWindow){
        val current=rows.mapTo(hashSetOf()){DownloadSuggestions.key(it)}
        val ids=rows.mapTo(hashSetOf()){it.id}
        rows.addAll(page.rows.filter{DownloadSuggestions.key(it) !in dismissedNow&&ids.add(it.id)&&current.add(DownloadSuggestions.key(it))})
    }
    LaunchedEffect(app){
        snapshotFlow{latestEvent}.conflate().collect{
            if(!loaded)return@collect
            val visible=list.layoutInfo.visibleItemsInfo.mapNotNull{(it.key as? String)?.takeIf{it.startsWith("work:")}?.removePrefix("work:")}
            val retained=(visible+rows.map{it.id}).distinct()
            for(chunk in retained.chunked(40)){
                val actual=downloadVisualRead{DownloadSuggestions.current(app,chunk)}?:continue
                for(id in chunk){
                    val index=rows.indexOfFirst{it.id==id}
                    if(index<0)continue
                    val work=actual[id]
                    if(work==null||DownloadSuggestions.key(work) in dismissedNow)rows.removeAt(index)
                    else if(rows.none{it.id!=id&&DownloadSuggestions.key(it)==DownloadSuggestions.key(work)})rows[index]=work
                    else rows.removeAt(index)
                }
                yield()
            }
            val head=downloadVisualRead{DownloadSuggestions.page(app,null)}
            if(head!=null){
                merge(head)
                // A catalogue which was empty can now contain more than
                // one page. Resume from its newly observed local frontier.
                if(retained.isEmpty()&&next==null)next=head.next
            }
        }
    }
    LaunchedEffect(app,request){
        if(busy||loaded&&next==null)return@LaunchedEffect
        busy=true;error=false
        try{
            val page=downloadVisualRead{DownloadSuggestions.page(app,if(loaded)next else null)}
            if(page!=null){
                merge(page)
                next=page.next;loaded=true
            }else error=true
        }finally{busy=false}
    }
    LaunchedEffect(list,loaded,next,busy,error){
        snapshotFlow{list.layoutInfo.visibleItemsInfo.lastOrNull()?.key}.collectLatest{key->
            if(key=="suggest-more"&&!busy&&!error&&(!loaded||next!=null))request++
        }
    }
    val keys=rows.map{"work:"+it.id}+reviews.map{"review:"+it.key}
    NexusRestoreListAnchor(list,keys,"download-suggestions",loaded&&next==null&&reviewsLoaded,
        !busy&&!error&&(!loaded||next!=null),{request++},null,keys)
    BoxWithConstraints(modifier.fillMaxSize().background(NexusVisual.canvas)){
        val heroHeight=(maxHeight*.54f).coerceIn(260.dp,500.dp)
        val bandHeight=(maxHeight/6f).coerceAtLeast(116.dp)
        LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(bottom=84.dp)){
            items(rows,key={"work:"+it.id}){work->
                val hero=work.id==rows.firstOrNull()?.id
                Box(Modifier.fillMaxWidth().height(if(hero)heroHeight else bandHeight).clickable{interaction();onOpen(work)}){
                    NexusDownloadPreview(work,Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(if(hero)Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=.85f)))
                        else Brush.horizontalGradient(listOf(Color.Black.copy(alpha=.84f),Color.Black.copy(alpha=.12f)))))
                    Column(Modifier.align(if(hero)Alignment.BottomStart else Alignment.CenterStart).fillMaxWidth()
                        .padding(horizontal=22.dp,vertical=if(hero)20.dp else 12.dp)){
                        if(hero)Text(DownloadSuggestions.label(work),color=NexusVisual.muted,fontSize=13.sp)
                        Text(work.title,color=NexusVisual.text,style=if(hero)MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
                            fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(!hero)Text(DownloadSuggestions.label(work),color=NexusVisual.muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        if(hero)Spacer(Modifier.height(20.dp))
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            Text("Dismiss",Modifier.clickable{dismiss(DownloadSuggestions.key(work))}.padding(vertical=10.dp),
                                color=NexusVisual.muted,fontSize=13.sp)
                            Text(if(work.module=="Games")"View game" else "View work",
                                Modifier.clickable{interaction();onOpen(work)}.padding(vertical=10.dp),
                                color=NexusVisual.accent,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                        }
                    }
                }
            }
            items(reviews,key={"review:"+it.key}){row->
                val follow=row.followSource!=null&&row.followProfile!=null
                Column(Modifier.fillMaxWidth().padding(horizontal=22.dp,vertical=20.dp)){
                    Text(row.module+" · "+row.kind,color=NexusVisual.muted,fontSize=12.sp)
                    Text(row.label,color=NexusVisual.text,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                    val personal=row.rated-row.suggestedCohorts
                    val observations=if(row.suggestedCohorts==0)"${row.rated} personally evaluated works"
                        else "${row.rated} assessed works ($personal personal, ${row.suggestedCohorts} suggested)"
                    Text("${row.poorlyRated} of $observations "+if(follow)"were above +50." else "were below −50.",
                        color=NexusVisual.muted,fontSize=13.sp,modifier=Modifier.padding(top=6.dp,bottom=8.dp))
                    if(!follow)Text("Consider removing this source or subject. Saved works stay.",color=NexusVisual.muted,fontSize=13.sp)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Text("Dismiss",Modifier.clickable{dismiss(DownloadSuggestions.key(row))}.padding(vertical=12.dp),
                            color=NexusVisual.muted,fontSize=14.sp)
                        Text(if(follow)"Follow" else "Review removal",Modifier.clickable{
                            interaction();if(follow)onFollow(row)else onRemove(row)
                        }.padding(vertical=12.dp),color=NexusVisual.accent,fontSize=14.sp)
                    }
                }
            }
            if(!loaded||next!=null||error)item("suggest-more"){
                Text(if(error)"Suggestions unavailable · Retry" else "Reading discoveries…",
                    Modifier.fillMaxWidth().clickable(enabled=error){request++}.padding(20.dp),
                    color=if(error)NexusVisual.accent else NexusVisual.muted,fontSize=13.sp)
            }
            if(reviewError)item("review-retry"){
                Text("Source recommendations unavailable · Retry",Modifier.clickable{reviewRetry++}.padding(20.dp),color=NexusVisual.accent,fontSize=13.sp)
            }
            if(loaded&&next==null&&rows.isEmpty()&&reviews.isEmpty()&&!reviewError)item("nothing"){
                Text("No current suggestions supported by retained evidence.",Modifier.padding(22.dp),
                    color=NexusVisual.muted,style=MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
